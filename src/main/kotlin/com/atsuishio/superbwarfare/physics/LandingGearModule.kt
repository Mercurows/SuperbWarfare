package com.atsuishio.superbwarfare.physics

import cn.solarmoon.spark_core.physics.PhysicsHost
import cn.solarmoon.spark_core.physics.body.CollisionGroups
import cn.solarmoon.spark_core.physics.body.onPrePhysicsTick
import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import cn.solarmoon.spark_core.util.Subscription
import com.atsuishio.superbwarfare.compat.movingplatform.MovingPlatformCompat
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.physics.air.GearWheelRole
import com.atsuishio.superbwarfare.physics.terrain.SmoothTerrainContact
import com.jme3.bullet.RotationOrder
import com.jme3.bullet.joints.New6Dof
import com.jme3.bullet.joints.motors.MotorParam
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Matrix3f
import com.jme3.math.Vector3f
import com.simsilica.mathd.Vec3d
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import org.joml.Vector3d
import kotlin.math.abs

/**
 * 固定翼轮式起落架原生装配模块（挂载在 [VehicleBody] 上，与 [AirFlightModule] 并行组合）。
 *
 * 为每个起落架轮位构造独立圆柱刚体 + `New6Dof(XZY)` 油气缓冲支柱 + [SmoothTerrainContact] 平滑滑跑接触：
 * - 固定式起落架（`tom_6` / `kv_16` / `ju_87`）保持常展；
 * - 可收放起落架（`a_10a` / `ac_130h`）按 `gearRetractRatePerS` 平滑收放，收起时自动关闭轮体地形碰撞与上收行程，避免低空或机腹迫降刮蹭；
 * - 前/尾轮按滑行速度缩减转向角，接地机轮提供滚阻，主轮由减速板键制动。
 */
internal class LandingGearModule(
    val plan: NativeAirPlan,
) : NativeAssemblyModule {

    private class GearWheelRig(
        val plan: NativeGearWheelPlan,
        val body: PhysicsRigidBody,
        val joint: New6Dof,
        val terrainContact: SmoothTerrainContact,
        val steerTorqueNm: Float,
        var collisionEnabled: Boolean = true,
        var grounded: Boolean = false,
    )

    @Volatile
    private var rigs: List<GearWheelRig> = emptyList()

    // 供 AirFlightModule 同步的控制命令（服务端或物理线程写、物理线程读）
    @Volatile
    private var gearUpCommanded: Boolean = false

    @Volatile
    private var steerRightCmd: Double = 0.0

    @Volatile
    private var brakeCmd: Boolean = false

    @Volatile
    private var parked: Boolean = true

    // 物理线程维护、供 AirFlightModule 读取的起落架实时状态
    @Volatile
    var gearDeploy: Double = 1.0
        private set

    @Volatile
    var anyWheelGrounded: Boolean = false
        private set

    @Volatile
    var weightOnWheelsRatio: Double = 0.0
        private set

    @Volatile
    var latestCompressions: List<Float> = List(plan.gearWheels.size) { 0f }
        private set

    private val tmpVel = Vec3d()
    private val tmpBrakeForce = Vector3f()
    private val tmpHullPos = Vec3d()
    private val tmpWheelPos = Vec3d()
    private val tmpHullRot = com.jme3.math.Quaternion()
    private val tmpInvQuat = Quaternionf()
    private val tmpRel = org.joml.Vector3f()

    override val extraBodyCount: Int get() = plan.gearWheels.size
    override val extraJointCount: Int get() = plan.gearWheels.size

    override fun extraTerrainSpheres(): List<TerrainFootprintSphere> =
        plan.gearWheels.map { w ->
            TerrainFootprintSphere(
                centerLocal = Vector3d(plan.hull.massCenter).add(w.hubInHullCom),
                radiusM = maxOf(w.radiusM.toDouble(), w.halfWidthM.toDouble()) + 0.35,
            )
        }

    override fun terrainPadXZ(): Double = 1.0
    override fun terrainPadY(): Double = 1.5

    fun restoreGear(up: Boolean, deploy: Float) {
        if (!plan.airSpec.hasGear) return
        gearUpCommanded = up
        gearDeploy = deploy.toDouble()
    }

    fun setGroundControls(
        gearUp: Boolean,
        steerRight: Double,
        brake: Boolean,
        parked: Boolean,
    ) {
        gearUpCommanded = if (plan.airSpec.hasGear) gearUp else false
        steerRightCmd = if (steerRight.isFinite()) steerRight.coerceIn(-1.0, 1.0) else 0.0
        brakeCmd = brake
        this.parked = parked
    }

    override fun constructOnServerThread(
        tag: String,
        host: PhysicsHost,
        hull: PhysicsRigidBody,
        hullPlan: NativeHullPlan,
        initialRootPosition: Vec3,
        initialRootRotation: Quaternionf,
    ): ModuleParts {
        val wheelTuning = RigidBodyTuning(
            friction = GEAR_TYRE_FRICTION,
            restitution = 0.0f,
            linearDamping = GEAR_LINEAR_DAMPING,
            angularDamping = GEAR_ANGULAR_DAMPING,
            linearSleepingThreshold = GEAR_SLEEP_THRESHOLD,
            angularSleepingThreshold = GEAR_SLEEP_THRESHOLD,
            ccdMotionThreshold = GEAR_CCD_MOTION_THRESHOLD,
            ccdSweptSphereRadius = GEAR_CCD_SWEPT_SPHERE_RADIUS,
        )
        val builtRigs = plan.gearWheels.map { gPlan ->
            val hubRoot = Vector3d(hullPlan.massCenter).add(gPlan.hubInHullCom)
            val body = NativeBodyBuilder.buildCylinderWheelBody(
                name = "sbw_${tag}_gear_${gPlan.index}",
                hubLocal = hubRoot,
                radiusM = gPlan.radiusM,
                halfWidthM = gPlan.halfWidthM,
                massKg = gPlan.massKg,
                host = host,
                tuning = wheelTuning,
                initialRootPosition = initialRootPosition,
                initialRootRotation = initialRootRotation,
            )
            val steerTorque = (gPlan.staticLoadN * gPlan.radiusM * 0.45f).coerceIn(3.0f, 10_000f)
            val joint = buildGearJoint(hull, body, gPlan, steerTorque)
            val terrainContact = SmoothTerrainContact.forWheel(
                radiusM = gPlan.radiusM,
                stepHeightM = GEAR_STEP_HEIGHT_M,
            )
            GearWheelRig(gPlan, body, joint, terrainContact, steerTorque)
        }
        rigs = builtRigs
        return ModuleParts(
            bodies = builtRigs.map { it.body },
            joints = builtRigs.map { it.joint },
        )
    }

    override fun onAttachedOnPhysicsThread(
        physics: PhysicsLevel,
        hull: PhysicsRigidBody,
        hullPlan: NativeHullPlan,
        stepSecondsProvider: () -> Float,
        wakeAll: () -> Unit,
    ): List<Subscription> {
        val activeRigs = rigs
        val subs = ArrayList<Subscription>(activeRigs.size * 3 + 2)
        for (rig in activeRigs) {
            subs += rig.terrainContact.attach(physics, rig.body, stepSecondsProvider)
        }
        subs += hull.onPrePhysicsTick {
            val dt = stepSecondsProvider().toDouble()
            if (dt.isFinite() && dt > 0.0) {
                stepGear(hull, activeRigs, dt, wakeAll)
            }
        }
        return subs
    }

    override fun onServerTick(entity: VehicleEntity, level: ServerLevel) = Unit

    override fun onPostPhysicsStep(
        hull: PhysicsRigidBody,
        hullPlan: NativeHullPlan,
        frame: Long,
        wakeAll: () -> Unit,
    ) {
        val activeRigs = rigs
        if (activeRigs.isEmpty()) return

        hull.getPhysicsLocationDp(tmpHullPos)
        hull.getPhysicsRotation(tmpHullRot)
        tmpInvQuat.set(tmpHullRot.x, tmpHullRot.y, tmpHullRot.z, tmpHullRot.w).normalize().conjugate()

        var groundedCount = 0
        val compressions = ArrayList<Float>(activeRigs.size)
        for (rig in activeRigs) {
            val wheelGrounded = rig.collisionEnabled && MovingPlatformCompat.grounded(rig.body,
                rig.terrainContact.grounded || rig.body.isColliding || (!rig.body.isActive && gearDeploy >= 0.5)
                )
            rig.grounded = wheelGrounded
            if (wheelGrounded) groundedCount++
            rig.body.getPhysicsLocationDp(tmpWheelPos)
            tmpRel.set(
                (tmpWheelPos.x - tmpHullPos.x).toFloat(),
                (tmpWheelPos.y - tmpHullPos.y).toFloat(),
                (tmpWheelPos.z - tmpHullPos.z).toFloat(),
            ).rotate(tmpInvQuat)
            val comp = (tmpRel.y - rig.plan.hubInHullCom.y.toFloat()).coerceIn(0f, rig.plan.travelUpM)
            compressions += if (rig.collisionEnabled) comp else 0f
        }
        anyWheelGrounded = groundedCount > 0
        weightOnWheelsRatio = groundedCount.toDouble() / activeRigs.size.toDouble()
        latestCompressions = compressions
    }

    override fun onCloseOnServerThread(entity: VehicleEntity?) {
        gearUpCommanded = false
        steerRightCmd = 0.0
        brakeCmd = false
        parked = true
    }

    override fun onDetachedOnPhysicsThread() {
        rigs = emptyList()
        anyWheelGrounded = false
        weightOnWheelsRatio = 0.0
    }

    override fun diagnosticStatusSuffix(): String {
        val gCount = if (rigs.isEmpty()) 0 else (weightOnWheelsRatio * rigs.size + 0.5).toInt()
        val gearTag = if (plan.airSpec.hasGear) ",dep=${"%.2f".format(gearDeploy)}" else ""
        return "(gear:$gCount/${rigs.size}$gearTag)"
    }

    override fun describeAttachLog(): String =
        "gear(wheels=${plan.gearWheels.size},retractable=${plan.airSpec.hasGear},gearMassKg=${"%.1f".format(plan.gearWheels.sumOf { it.massKg.toDouble() })})"

    private fun stepGear(
        hull: PhysicsRigidBody,
        activeRigs: List<GearWheelRig>,
        dt: Double,
        wakeAll: () -> Unit,
    ) {
        if (activeRigs.isEmpty()) return

        // 1. 可收放起落架收放过渡与碰撞掩码切换
        if (plan.airSpec.hasGear) {
            val targetDeploy = if (gearUpCommanded) 0.0 else 1.0
            val diff = targetDeploy - gearDeploy
            if (abs(diff) > 1.0e-4) {
                val maxStep = plan.airSpec.gearRetractRatePerS * dt
                gearDeploy = (gearDeploy + diff.coerceIn(-maxStep, maxStep)).coerceIn(0.0, 1.0)
                if (!hull.isActive) wakeAll()
            }
            val shouldCollide = gearDeploy >= RETRACT_COLLISION_THRESHOLD
            for (rig in activeRigs) {
                if (rig.collisionEnabled != shouldCollide) {
                    rig.collisionEnabled = shouldCollide
                    if (shouldCollide) {
                        rig.body.collideWithGroups = CollisionGroups.TERRAIN or CollisionGroups.PHYSICS_BODY
                        rig.joint.set(MotorParam.LowerLimit, 1, -rig.plan.travelDownM)
                        rig.joint.set(MotorParam.UpperLimit, 1, rig.plan.travelUpM)
                        rig.joint.setEquilibriumPoint(1, rig.plan.equilibriumOffsetM)
                        rig.joint.enableSpring(1, true)
                    } else {
                        rig.body.collideWithGroups = 0
                        rig.joint.enableSpring(1, false)
                        rig.joint.set(MotorParam.LowerLimit, 1, rig.plan.travelUpM * 0.85f)
                        rig.joint.set(MotorParam.UpperLimit, 1, rig.plan.travelUpM)
                    }
                    if (!rig.body.isActive) rig.body.activate()
                }
            }
        }

        MovingPlatformCompat.relativeLinear(hull, tmpVel)
        val speedMps = tmpVel.length().toDouble()
        // 停机时只锁定转向，不锁轮轴。反推经过零油门时也不应触发轮刹。
        val steeringLock = parked && anyWheelGrounded && speedMps < 0.5
        if (!hull.isActive && steeringLock) return
        // 高速滑跑自动衰减前/尾轮转向角，保证跑道加速方向稳定不甩尾。
        val speedSteerScale = (1.0 / (1.0 + speedMps * 0.085)).coerceIn(0.18, 1.0)
        val baseSteerRad = (steerRightCmd * MAX_GROUND_STEER_RAD * speedSteerScale).toFloat()

        val braking = brakeCmd
        var rollingLoadN = 0.0
        var brakedLoadN = 0.0
        for (rig in activeRigs) {
            val gPlan = rig.plan
            if (gPlan.steerable) {
                val steerMotor = rig.joint.getRotationMotor(1)
                if (steeringLock && abs(steerRightCmd) < 1.0e-3) {
                    // 停机驻车时切回零速被动锁止，避免伺服电机对静摩擦轮胎来回过冲阻碍整机岛休眠。
                    steerMotor.setServoEnabled(false)
                    steerMotor.set(MotorParam.TargetVelocity, 0f)
                    steerMotor.set(MotorParam.MaxMotorForce, rig.steerTorqueNm)
                } else {
                    // 前轮左转取正 Y、尾轮反向偏转配合机头转向；右正输入 -> 前轮向右 (-Y)、尾轮向左 (+Y)。
                    val sign = if (gPlan.role == GearWheelRole.TAIL) 1f else -1f
                    val targetAngle = if (rig.collisionEnabled) baseSteerRad * sign else 0f
                    steerMotor.setServoEnabled(true)
                    steerMotor.set(MotorParam.TargetVelocity, 3.5f)
                    steerMotor.set(MotorParam.MaxMotorForce, rig.steerTorqueNm)
                    steerMotor.set(MotorParam.ServoTarget, targetAngle)
                }
            }

            val spinMotor = rig.joint.getRotationMotor(0)
            val applyBrake = rig.collisionEnabled && gPlan.braked && braking
            if (rig.collisionEnabled && rig.grounded) {
                if (applyBrake) brakedLoadN += gPlan.staticLoadN else rollingLoadN += gPlan.staticLoadN
            }
            if (applyBrake) {
                val maxTorque = (gPlan.staticLoadN * gPlan.radiusM * 1.25f).coerceAtLeast(1.0f)
                spinMotor.set(MotorParam.TargetVelocity, 0f)
                spinMotor.set(MotorParam.MaxMotorForce, maxTorque)
            } else {
                // 滚转自由（极微弱轴承滚阻）
                val bearingDrag = (gPlan.staticLoadN * gPlan.radiusM * 0.008f).coerceIn(0.02f, 25f)
                spinMotor.set(MotorParam.TargetVelocity, 0f)
                spinMotor.set(MotorParam.MaxMotorForce, if (rig.collisionEnabled) bearingDrag else 0f)
            }
        }

        // 滚阻和制动力均与相对支撑面的水平速度反向，随甲板静止时不施力。
        if (rollingLoadN + brakedLoadN > 0.0) {
            val scale = groundResistanceScale(tmpVel.x, tmpVel.z, rollingLoadN, brakedLoadN, plan.totalMassKg.toDouble(), dt)
            if (scale > 0.0) {
                hull.applyCentralForce(tmpBrakeForce.set((-tmpVel.x * scale).toFloat(), 0f, (-tmpVel.z * scale).toFloat()))
            }
        }
    }

    private fun buildGearJoint(
        hull: PhysicsRigidBody,
        wheelBody: PhysicsRigidBody,
        gPlan: NativeGearWheelPlan,
        steerTorqueNm: Float,
    ): New6Dof {
        val pivotInHull = Vector3f(
            gPlan.hubInHullCom.x.toFloat(),
            gPlan.hubInHullCom.y.toFloat(),
            gPlan.hubInHullCom.z.toFloat(),
        )
        val joint = New6Dof(
            hull,
            wheelBody,
            pivotInHull,
            Vector3f.ZERO,
            Matrix3f(),
            Matrix3f(),
            RotationOrder.XZY,
        )
        joint.set(MotorParam.LowerLimit, 0, 0f)
        joint.set(MotorParam.UpperLimit, 0, 0f)
        joint.set(MotorParam.LowerLimit, 2, 0f)
        joint.set(MotorParam.UpperLimit, 2, 0f)

        if (plan.totalMassKg < RIGID_LIGHT_GEAR_MASS_KG) {
            // 超轻机型（如 20 kg TOM-6）：锁定短程油气弹簧竖直自由度，避免轻轮微颤阻碍休眠。
            joint.set(MotorParam.LowerLimit, 1, 0f)
            joint.set(MotorParam.UpperLimit, 1, 0f)
            joint.set(MotorParam.Bounce, 1, 0f)
            joint.enableSpring(1, false)
        } else {
            joint.set(MotorParam.LowerLimit, 1, -gPlan.travelDownM)
            joint.set(MotorParam.UpperLimit, 1, gPlan.travelUpM)
            joint.set(MotorParam.Bounce, 1, 0f)
            joint.setStiffness(1, gPlan.springStiffnessNPerM, false)
            joint.setDamping(1, gPlan.springDampingNsPerM, false)
            joint.setEquilibriumPoint(1, gPlan.equilibriumOffsetM)
            joint.enableSpring(1, true)
        }

        // 锁定 Z 轴外倾角
        joint.set(MotorParam.LowerLimit, 5, 0f)
        joint.set(MotorParam.UpperLimit, 5, 0f)

        // Y 轴转向（前/尾轮放开伺服，主轮锁死；停机初始采用被动零速锁止，滑行时切伺服转向）
        if (gPlan.steerable) {
            val maxSteer = MAX_GROUND_STEER_RAD.toFloat()
            joint.set(MotorParam.LowerLimit, 4, -maxSteer)
            joint.set(MotorParam.UpperLimit, 4, maxSteer)
            val steerMotor = joint.getRotationMotor(1)
            steerMotor.setServoEnabled(false)
            steerMotor.setMotorEnabled(true)
            steerMotor.set(MotorParam.MaxMotorForce, steerTorqueNm)
            steerMotor.set(MotorParam.TargetVelocity, 0f)
            steerMotor.set(MotorParam.ServoTarget, 0f)
        } else {
            joint.set(MotorParam.LowerLimit, 4, 0f)
            joint.set(MotorParam.UpperLimit, 4, 0f)
        }

        // X 轴自由滚动 + 按需刹车电机
        joint.set(MotorParam.LowerLimit, 3, 1f)
        joint.set(MotorParam.UpperLimit, 3, -1f)
        val spinMotor = joint.getRotationMotor(0)
        spinMotor.setServoEnabled(false)
        spinMotor.setMotorEnabled(true)
        spinMotor.set(MotorParam.TargetVelocity, 0f)
        spinMotor.set(MotorParam.MaxMotorForce, 0f)

        joint.overrideIterations(GEAR_JOINT_SOLVER_ITERATIONS)
        return joint
    }

    companion object {
        internal fun groundResistanceScale(
            vx: Double, vz: Double, rollingLoadN: Double, brakedLoadN: Double, massKg: Double, dt: Double,
        ): Double {
            val speed = kotlin.math.hypot(vx, vz)
            if (speed < 0.01 || dt <= 0.0) return 0.0
            // 正常滑行滚阻为轮载的 2.5%，低速线性减弱，避免微油门起步时反复卡停。
            val rolling = 0.025 * rollingLoadN / maxOf(speed, 0.25)
            val braking = 0.65 * brakedLoadN / speed
            // 给轮胎自身的摩擦留出余量，低速时单步至多消除一半水平动量。
            return minOf(rolling + braking, 0.5 * massKg / dt)
        }

        private const val GEAR_TYRE_FRICTION: Float = 0.95f
        private const val GEAR_LINEAR_DAMPING: Float = 0.02f
        private const val GEAR_ANGULAR_DAMPING: Float = 0.06f
        private const val GEAR_SLEEP_THRESHOLD: Float = 0.08f
        private const val GEAR_CCD_MOTION_THRESHOLD: Float = 0.20f
        private const val GEAR_CCD_SWEPT_SPHERE_RADIUS: Float = 0.08f
        private const val GEAR_STEP_HEIGHT_M: Float = 0.55f
        private const val GEAR_JOINT_SOLVER_ITERATIONS: Int = 48
        private const val RETRACT_COLLISION_THRESHOLD: Double = 0.35
        private const val MAX_GROUND_STEER_RAD: Double = 0.45
        private const val RIGID_LIGHT_GEAR_MASS_KG: Float = 80f
    }
}
