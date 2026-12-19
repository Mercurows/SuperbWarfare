package com.atsuishio.superbwarfare.physics.tracked

import cn.solarmoon.spark_core.physics.articulation.MultiBodyAttachment
import cn.solarmoon.spark_core.physics.articulation.MultiBodyQueries
import cn.solarmoon.spark_core.physics.articulation.Vector3d
import com.atsuishio.superbwarfare.data.vehicle.subdata.StabilizerType
import com.atsuishio.superbwarfare.entity.vehicle.turret.TurretFireControl
import com.jme3.bullet.MultiBody
import com.jme3.bullet.MultiBodySpace
import net.minecraft.world.phys.Vec3
import org.joml.Quaterniond
import org.joml.Quaternionf
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 60 Hz 物理稳像仪每步输入（可复用可变对象，物理线程热路径零堆分配）。
 *
 * 描述当前炮座世界姿态四元数（车体姿态 × 炮座绑定倾角）、车体世界角速度与操作员的世界瞄准方向。
 */
internal class TurretStabilizerInput {
    var mode: StabilizerType = StabilizerType.NONE
    var hasWorldAim: Boolean = false
    var aimDirX: Double = 0.0
    var aimDirY: Double = 0.0
    var aimDirZ: Double = 1.0
    var mountQuatX: Double = 0.0
    var mountQuatY: Double = 0.0
    var mountQuatZ: Double = 0.0
    var mountQuatW: Double = 1.0
    var hullOmegaX: Double = 0.0
    var hullOmegaY: Double = 0.0
    var hullOmegaZ: Double = 0.0

    fun clear() {
        mode = StabilizerType.NONE
        hasWorldAim = false
    }

    fun set(
        stabilizerMode: StabilizerType,
        worldAimDir: Vec3?,
        hullRotation: Quaternionf,
        hullOmegaWorldX: Double,
        hullOmegaWorldY: Double,
        hullOmegaWorldZ: Double,
        mountPitchRad: Double = 0.0,
        mountRollRad: Double = 0.0,
    ) {
        mode = stabilizerMode
        if (stabilizerMode == StabilizerType.NONE || worldAimDir == null) {
            hasWorldAim = false
            return
        }
        val lenSq = worldAimDir.lengthSqr()
        if (!lenSq.isFinite() || lenSq < 1.0e-10) {
            hasWorldAim = false
            return
        }
        val invLen = 1.0 / sqrt(lenSq)
        aimDirX = worldAimDir.x * invLen
        aimDirY = worldAimDir.y * invLen
        aimDirZ = worldAimDir.z * invLen
        hasWorldAim = true

        // 组合炮座世界姿态 q_mount = q_hull * R_x(mountPitch) * R_z(mountRoll)
        if (mountPitchRad != 0.0 || mountRollRad != 0.0) {
            scratchQuat.set(
                hullRotation.x.toDouble(),
                hullRotation.y.toDouble(),
                hullRotation.z.toDouble(),
                hullRotation.w.toDouble(),
            ).normalize()
            if (mountPitchRad != 0.0) scratchQuat.rotateX(mountPitchRad)
            if (mountRollRad != 0.0) scratchQuat.rotateZ(mountRollRad)
            scratchQuat.normalize()
            mountQuatX = scratchQuat.x
            mountQuatY = scratchQuat.y
            mountQuatZ = scratchQuat.z
            mountQuatW = scratchQuat.w
        } else {
            mountQuatX = hullRotation.x.toDouble()
            mountQuatY = hullRotation.y.toDouble()
            mountQuatZ = hullRotation.z.toDouble()
            mountQuatW = hullRotation.w.toDouble()
        }
        hullOmegaX = if (hullOmegaWorldX.isFinite()) hullOmegaWorldX else 0.0
        hullOmegaY = if (hullOmegaWorldY.isFinite()) hullOmegaWorldY else 0.0
        hullOmegaZ = if (hullOmegaWorldZ.isFinite()) hullOmegaWorldZ else 0.0
    }

    private val scratchQuat = Quaterniond()
}

/** One servoed revolute joint: its link, command limits, gains and torque cap. */
internal data class ServoJoint(
    val link: Int,
    val limits: ServoLimits,
    val gains: ServoGains,
    val maxTorqueNm: Double,
)

/** The barrel's prismatic recoil slide; positive coordinate is rearward travel in metres. */
internal data class RecoilSlide(
    val link: Int,
    val massKg: Double,
    val maxStrokeM: Double,
    val stiffnessNPerM: Double,
    val recoilDampingNsPerM: Double,
    val returnDampingNsPerM: Double,
    /** Constant force toward battery, newtons; the slide stop at zero stroke carries what is unused. */
    val preloadN: Double,
    val maxForceN: Double,
)

/** Joint-space view of the gun mount at one instant. */
internal data class GunMountState(
    val turretYawRad: Double,
    val barrelPitchRad: Double,
    val recoilM: Double,
    val recoilVelocityMps: Double,
    /** True only on the step a command was pulled back to its blocked joint. */
    val turretSlipped: Boolean,
    val barrelSlipped: Boolean,
    /** The blocked direction held across the slip cycle, see [BlockedLatch]. */
    val turretBlockedDirection: Int,
    val barrelBlockedDirection: Int,
)

/**
 * Drives the `turret -> cradle -> recoil slide` joints of one multibody tree.
 *
 * Each step the owner calls [applyRecoil] first (it changes joint velocities at once)
 * and then [prepare], which reads those velocities to command the finite-torque servo rows
 * and to pick the recuperator's recoil or return damping. All calls belong to the physics
 * thread of the tree's world. Command state survives a space rebuild; rows do not, so the
 * owner calls [bind] again and closes what it returned with the rest of its bindings.
 */
internal class TurretArticulationController(
    private val yaw: ServoJoint,
    private val pitch: ServoJoint?,
    private val recoil: RecoilSlide?,
    slipHoldBandRad: Double,
    initialYawRad: Double,
    initialPitchRad: Double,
) {
    private val yawPlanner = JointCommandPlanner(yaw.limits, slipHoldBandRad, initialYawRad)
    private val yawRamp = DirectJointRamp(yaw.limits, initialYawRad)
    private val pitchRamp = pitch?.let { DirectJointRamp(it.limits, initialPitchRad) }
    private var lastYawCommand = initialYawRad
    private var lastPitchCommand = initialPitchRad
    private val pitchPlanner = pitch?.let { JointCommandPlanner(it.limits, slipHoldBandRad, initialPitchRad) }

    private var yawServoRow: MultiBodyAttachment? = null
    private var pitchServoRow: MultiBodyAttachment? = null
    private var recoilRow: MultiBodyAttachment? = null
    private var batteryRow: MultiBodyAttachment? = null
    private var yawSlipped = false
    private var pitchSlipped = false
    private val yawBlock = BlockedLatch()
    private val pitchBlock = BlockedLatch()

    // 物理线程热路径零堆分配复用向量与四元数（供 60 Hz 稳像逆解与陀螺反旋前馈使用）
    private val scratchMountQuat = Quaterniond()
    private val scratchInvMountQuat = Quaterniond()
    private val scratchAimLocal = org.joml.Vector3d()
    private val scratchAxisWorld = org.joml.Vector3d()

    /** Joint coordinate the multibody must be initialised with, so tree and command agree. */
    val initialYawRad: Double get() = yawPlanner.angle
    val initialPitchRad: Double get() = pitchPlanner?.angle ?: 0.0

    /** Creates stops and rows for a freshly admitted tree; the caller owns closing them. */
    fun bind(space: MultiBodySpace, tree: MultiBody, stepSeconds: Double): List<AutoCloseable> {
        val created = ArrayList<AutoCloseable>(7)
        fun row(): MultiBodyAttachment = MultiBodyAttachment.weightedRow(space, tree).also { created.add(it) }
        fun stop(joint: ServoJoint) {
            if (joint.limits.continuous) return
            // The stop must out-pull the servo and arrest a joint swung by hull motion.
            val maxImpulse = joint.maxTorqueNm * stepSeconds + joint.gains.effectiveInertia * STOP_ARREST_RATE
            created.add(
                MultiBodyAttachment.jointLimit(
                    space, tree, joint.link, joint.limits.lowerRad, joint.limits.upperRad, maxImpulse,
                ),
            )
        }
        stop(yaw)
        yawServoRow = row()
        pitch?.let {
            stop(it)
            pitchServoRow = row()
        }
        recoil?.let {
            created.add(
                MultiBodyAttachment.prismaticLimit(
                    space, tree, it.link, 0.0, it.maxStrokeM, it.maxForceN * stepSeconds,
                ),
            )
            recoilRow = row()
            batteryRow = row()
        }
        return created
    }

    /** Forget rows that the owner is about to close. */
    fun unbind() {
        yawServoRow = null
        pitchServoRow = null
        recoilRow = null
        batteryRow = null
    }

    /**
     * Applies one firing recoil to the gun mount. It changes joint velocities at once, so
     * call it before [prepare] in the same step.
     */
    fun applyRecoil(
        space: MultiBodySpace,
        tree: MultiBody,
        query: MultiBodyQueries,
        event: TreeImpulseEvent.Recoil,
    ) {
        if (!event.impulseNs.isFinite() || event.impulseNs <= 0.0) return
        val cradleLink = pitch?.link ?: yaw.link
        if (event.drivesBarrelSlide) {
            val link = recoil?.link ?: cradleLink
            // A frictionless slide passes no axial load, so the barrel alone takes v = J / m at
            // this instant. Cap v below the tree's 100 m/s coordinate clamp, which would
            // otherwise silently discard momentum.
            val impulse = recoil?.let { min(event.impulseNs, MAX_SLIDE_SPEED_MPS * it.massKg) } ?: event.impulseNs
            val rearward = query.direction(link, REARWARD).toMinecraft()
            val breech = query.point(MultiBodyQueries.Point(link, Vector3d.ZERO)).position().toMinecraft()
            TreeImpulses.point(space, tree, query, link, rearward.scale(impulse), breech)
            return
        }
        if (event.worldDirection.lengthSqr() <= 1.0e-12) return
        val link = if (event.onCradle) cradleLink else yaw.link
        TreeImpulses.point(
            space, tree, query, link, event.worldDirection.normalize().scale(event.impulseNs), event.worldPoint,
        )
    }

    /**
     * Updates every row for the coming step from the live joint state.
     * [positions] and [velocities] are the per-link arrays of [MultiBodyQueries].
     * When [active] is false (unmanned vehicle) or [overturned] is true, the servo yields
     * cleanly to collisions and gravity instead of fighting external hulls or the ground.
     *
     * When [stabilizer] is provided with a non-[StabilizerType.NONE] mode and valid world aim
     * direction, the controller performs 60 Hz real-physics gyroscopic stabilization:
     * - [StabilizerType.TWO_PLANE]: real-time world-to-mount IK + hull angular velocity
     *   counter-rotation feedforward on both yaw and pitch axes, bounded by real motor rate/torque.
     * - [StabilizerType.VERTICAL]: local yaw traverse + closed-form world elevation lock and
     *   pitch axis gyroscopic feedforward.
     */
    fun prepare(
        positions: DoubleArray,
        velocities: DoubleArray,
        yawTargetRad: Double,
        pitchTargetRad: Double,
        dt: Double,
        active: Boolean = true,
        overturned: Boolean = false,
        stabilizer: TurretStabilizerInput? = null,
        directInput: Boolean = false,
    ) {
        val measuredYaw = positions[yaw.link]
        val measuredPitch = pitch?.let { positions[it.link] } ?: 0.0

        var effectiveYawTarget = yawTargetRad
        var effectivePitchTarget = pitchTargetRad
        var yawFeedforward = 0.0
        var pitchFeedforward = 0.0

        if (active && !overturned && stabilizer != null &&
            stabilizer.mode != StabilizerType.NONE && stabilizer.hasWorldAim
        ) {
            scratchMountQuat.set(
                stabilizer.mountQuatX,
                stabilizer.mountQuatY,
                stabilizer.mountQuatZ,
                stabilizer.mountQuatW,
            ).normalize()
            scratchInvMountQuat.set(scratchMountQuat).conjugate()

            // 炮座世界偏航轴 u_yaw = q_mount * (0, 1, 0)
            scratchAxisWorld.set(0.0, 1.0, 0.0)
            scratchMountQuat.transform(scratchAxisWorld)
            val uyX = scratchAxisWorld.x
            val uyY = scratchAxisWorld.y
            val uyZ = scratchAxisWorld.z

            // 炮塔当前世界俯仰轴 u_pitch = q_mount * R_y(q_yaw) * (1, 0, 0)
            val cosY = cos(measuredYaw)
            val sinY = sin(measuredYaw)
            scratchAxisWorld.set(cosY, 0.0, -sinY)
            scratchMountQuat.transform(scratchAxisWorld)
            val upX = scratchAxisWorld.x
            val upY = scratchAxisWorld.y
            val upZ = scratchAxisWorld.z

            val rawPitchFf = -(stabilizer.hullOmegaX * upX + stabilizer.hullOmegaY * upY + stabilizer.hullOmegaZ * upZ)

            if (stabilizer.mode == StabilizerType.TWO_PLANE) {
                scratchAimLocal.set(stabilizer.aimDirX, stabilizer.aimDirY, stabilizer.aimDirZ)
                scratchInvMountQuat.transform(scratchAimLocal)
                val horiz = hypot(scratchAimLocal.x, scratchAimLocal.z)
                if (horiz > 1.0e-4) {
                    val rawYawRad = atan2(scratchAimLocal.x, scratchAimLocal.z)
                    effectiveYawTarget = if (yaw.limits.continuous) {
                        rawYawRad
                    } else {
                        val deltaDeg = TurretFireControl.safeYawDelta(
                            Math.toDegrees(measuredYaw).toFloat(),
                            Math.toDegrees(rawYawRad).toFloat(),
                            Math.toDegrees(yaw.limits.lowerRad).toFloat(),
                            Math.toDegrees(yaw.limits.upperRad).toFloat(),
                            continuous = false,
                        )
                        (measuredYaw + Math.toRadians(deltaDeg.toDouble()))
                            .coerceIn(yaw.limits.lowerRad, yaw.limits.upperRad)
                    }
                }
                effectivePitchTarget = asin((-scratchAimLocal.y).coerceIn(-1.0, 1.0))

                val rawYawFf = -(stabilizer.hullOmegaX * uyX + stabilizer.hullOmegaY * uyY + stabilizer.hullOmegaZ * uyZ)
                yawFeedforward = guardFeedforward(rawYawFf, yaw.limits, measuredYaw, yawBlock.direction)
                pitch?.let { p ->
                    pitchFeedforward = guardFeedforward(rawPitchFf, p.limits, measuredPitch, pitchBlock.direction)
                }
            } else if (stabilizer.mode == StabilizerType.VERTICAL) {
                // 单向垂稳：方位角随车体转动，俯仰轴按炮塔当前世界方位平面闭式锁死目标世界仰角
                scratchAxisWorld.set(sinY, 0.0, cosY)
                scratchMountQuat.transform(scratchAxisWorld)
                val fy = scratchAxisWorld.y
                val r = hypot(fy, uyY)
                if (r > 1.0e-4) {
                    val phi = atan2(fy, uyY)
                    val ratio = (stabilizer.aimDirY / r).coerceIn(-1.0, 1.0)
                    effectivePitchTarget = wrapAngle(phi - asin(ratio))
                }
                pitch?.let { p ->
                    pitchFeedforward = guardFeedforward(rawPitchFf, p.limits, measuredPitch, pitchBlock.direction)
                }
            }
        }

        // Resample only operator increments, after IK. Keep gyro compensation live between packets,
        // and leave the original pole fallback and contact escape commands untouched.
        val changed = yawTargetRad != lastYawCommand || pitchTargetRad != lastPitchCommand
        lastYawCommand = yawTargetRad
        lastPitchCommand = pitchTargetRad
        val resample = directInput && active && !overturned && cos(effectivePitchTarget) > 0.02
        val directYaw = resample && yawBlock.direction == 0
        val directPitch = resample && pitchBlock.direction == 0
        effectiveYawTarget = yawRamp.sample(effectiveYawTarget, dt, directYaw, changed, yawFeedforward)
        effectivePitchTarget = pitchRamp?.sample(effectivePitchTarget, dt, directPitch, changed, pitchFeedforward)
            ?: effectivePitchTarget
        val yawSetpoint = drive(
            yaw, yawPlanner, yawServoRow, measuredYaw, effectiveYawTarget, dt,
            active = active, overturned = overturned, feedforwardRate = yawFeedforward,
            directInput = directYaw,
        )
        yawSlipped = yawSetpoint.slipped
        if (!active || overturned || yawSetpoint.releasedFromBlock) {
            yawBlock.clear()
        } else {
            yawBlock.update(blockedDirection(yaw, yawSetpoint, measuredYaw))
        }

        if (pitch != null && pitchPlanner != null) {
            val pitchSetpoint = drive(
                pitch, pitchPlanner, pitchServoRow, measuredPitch, effectivePitchTarget, dt,
                active = active, overturned = overturned, feedforwardRate = pitchFeedforward,
                directInput = directPitch,
            )
            pitchSlipped = pitchSetpoint.slipped
            if (!active || overturned || pitchSetpoint.releasedFromBlock) {
                pitchBlock.clear()
            } else {
                pitchBlock.update(blockedDirection(pitch, pitchSetpoint, measuredPitch))
            }
        }
        val slide = recoil ?: return
        val row = recoilRow ?: return
        // Asymmetric recuperator: the brake acts while the barrel runs rearward.
        val damping = if (velocities[slide.link] > 0.0) slide.recoilDampingNsPerM else slide.returnDampingNsPerM
        val limit = slide.maxForceN * dt
        // A spring whose rest point sits preload/k beyond battery gives force -(k q + preload).
        val gap = positions[slide.link] + slide.preloadN / slide.stiffnessNPerM
        row.updateJointRow(
            intArrayOf(slide.link), UNIT_WEIGHT, gap,
            slide.stiffnessNPerM, damping, -limit, limit, 0.0,
        )
        // The stock limit adds its row only once a bound is already crossed, so a slide that the
        // preload returns at speed v would overrun battery by up to v * dt. This one-sided row
        // (no spring, push only) caps the approach speed at q / dt; it is idle farther out.
        batteryRow?.updateJointRow(
            intArrayOf(slide.link), UNIT_WEIGHT, positions[slide.link],
            0.0, 0.0, 0.0, limit, 0.0,
        )
    }

    /** 避免稳像陀螺前馈继续向受阻墙面或机械限位外侧施压。 */
    private fun guardFeedforward(
        rawFf: Double,
        limits: ServoLimits,
        measured: Double,
        blockedDir: Int,
    ): Double {
        if (!rawFf.isFinite()) return 0.0
        var ff = rawFf
        if (blockedDir > 0 && ff > 0.0) ff = 0.0
        if (blockedDir < 0 && ff < 0.0) ff = 0.0
        if (!limits.continuous) {
            if (measured <= limits.lowerRad + LIMIT_GUARD_RAD && ff < 0.0) ff = 0.0
            if (measured >= limits.upperRad - LIMIT_GUARD_RAD && ff > 0.0) ff = 0.0
        }
        return ff.coerceIn(-limits.maxRateRadPerS, limits.maxRateRadPerS)
    }

    private fun drive(
        joint: ServoJoint,
        planner: JointCommandPlanner,
        row: MultiBodyAttachment?,
        measured: Double,
        target: Double,
        dt: Double,
        active: Boolean,
        overturned: Boolean,
        feedforwardRate: Double = 0.0,
        directInput: Boolean = false,
    ): ServoSetpoint {
        if (overturned) {
            planner.syncTo(measured)
            if (row != null) {
                val limit = joint.maxTorqueNm * OVERTURNED_TORQUE_SCALE * dt
                row.updateJointRow(
                    intArrayOf(joint.link), UNIT_WEIGHT, 0.0,
                    0.0, joint.gains.damping * OVERTURNED_DAMPING_SCALE, -limit, limit, 0.0,
                )
            }
            return ServoSetpoint(planner.angle, 0.0, 0.0, slipped = false, blocked = false)
        }
        if (!active) {
            planner.syncTo(measured)
            if (row != null) {
                // Pure passive mechanical friction detent: resists driving bump wobble while
                // allowing another vehicle's chassis to shove the barrel aside with zero snap-back.
                val passiveTorque = min(
                    joint.maxTorqueNm * PASSIVE_TORQUE_SCALE,
                    joint.gains.effectiveInertia * PASSIVE_INERTIA_ACCEL_CAP,
                )
                val limit = passiveTorque * dt
                row.updateJointRow(
                    intArrayOf(joint.link), UNIT_WEIGHT, 0.0,
                    0.0, joint.gains.damping * PASSIVE_DAMPING_SCALE, -limit, limit, 0.0,
                )
            }
            return ServoSetpoint(planner.angle, 0.0, 0.0, slipped = false, blocked = false)
        }
        val setpoint = planner.advance(target, measured, dt, targetVelocityRadPerS = feedforwardRate, directInput = directInput)
        if (row == null) return setpoint
        // Inertial feed-forward: lead the spring by the angle that yields I * alpha of torque.
        // Preserving negative deceleration lead cancels real link inertia on arrival for near-zero overshoot.
        val lead = joint.gains.effectiveInertia * setpoint.accel / joint.gains.stiffness
        // The implicit row already integrates desired velocity across this step. Its gap is
        // measured at the start; using the end setpoint here adds the same travel twice.
        val startAngle = setpoint.angle - setpoint.rate * dt
        val error = measured - (startAngle + lead)
        val gap = if (joint.limits.continuous) wrapAngle(error) else error
        // 单侧受阻力矩缩减：只衰减推向障碍物一侧的推力，未受阻反方向始终保持 100% 满额脱困力矩，
        // 彻底根治碰撞卡墙后向未受阻方向无法旋转的双向自锁 BUG。
        val fullLimit = joint.maxTorqueNm * dt
        val blockedDir = setpoint.blockedDirection
        val minImpulse = if (blockedDir < 0) -fullLimit * BLOCKED_TORQUE_SCALE else -fullLimit
        val maxImpulse = if (blockedDir > 0) fullLimit * BLOCKED_TORQUE_SCALE else fullLimit
        row.updateJointRow(
            intArrayOf(joint.link), UNIT_WEIGHT, gap,
            joint.gains.stiffness, joint.gains.damping, minImpulse, maxImpulse, setpoint.rate,
        )
        return setpoint
    }

    /** `+1`/`-1` for the side the held command sits on when [setpoint] slipped, else `0`. */
    private fun blockedDirection(joint: ServoJoint, setpoint: ServoSetpoint, measured: Double): Int =
        if (setpoint.slipped) {
            setpoint.blockedDirection.takeIf { it != 0 } ?: sign(joint.limits.travel(measured, setpoint.angle)).toInt()
        } else {
            0
        }

    fun state(positions: DoubleArray, velocities: DoubleArray): GunMountState = GunMountState(
        turretYawRad = positions[yaw.link],
        barrelPitchRad = pitch?.let { positions[it.link] } ?: 0.0,
        recoilM = recoil?.let { positions[it.link] } ?: 0.0,
        recoilVelocityMps = recoil?.let { velocities[it.link] } ?: 0.0,
        turretSlipped = yawSlipped,
        barrelSlipped = pitchSlipped,
        turretBlockedDirection = yawBlock.direction,
        barrelBlockedDirection = pitchBlock.direction,
    )

    private companion object {
        /** rad/s a joint stop can arrest within one step, on top of the servo torque. */
        const val STOP_ARREST_RATE = 10.0

        /** Highest slide speed a recoil impulse may produce, below the tree's 100 m/s clamp. */
        const val MAX_SLIDE_SPEED_MPS = 90.0

        /** Soft torque share when an active turret barrel rests against an obstacle. */
        const val BLOCKED_TORQUE_SCALE = 0.10
        /** Margin inside mechanical joint stops where outward stabilizer feedforward is inhibited. */
        val LIMIT_GUARD_RAD = Math.toRadians(0.5)
        /** Passive viscous detent share when unmanned, letting another vehicle push the barrel aside without spinning endlessly. */
        const val PASSIVE_TORQUE_SCALE = 0.04
        const val PASSIVE_INERTIA_ACCEL_CAP = 2.0
        const val PASSIVE_DAMPING_SCALE = 0.35
        /** Near-free damping share while overturned so the turret does not pry against the ground. */
        const val OVERTURNED_TORQUE_SCALE = 0.03
        const val OVERTURNED_DAMPING_SCALE = 0.15

        val REARWARD = Vector3d(0.0, 0.0, -1.0)
        val UNIT_WEIGHT = doubleArrayOf(1.0)
    }
}
