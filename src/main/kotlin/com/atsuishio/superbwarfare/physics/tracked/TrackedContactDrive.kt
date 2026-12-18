package com.atsuishio.superbwarfare.physics.tracked

import cn.solarmoon.spark_core.physics.articulation.Vector3d
import com.jme3.bullet.collision.ContactPointFlag
import com.jme3.bullet.collision.ManifoldPoints
import com.jme3.math.Vector3f
import net.minecraft.world.phys.Vec3
import kotlin.math.min
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Bounds a contact-motion command by the authored torque.
 *
 * Contact motion is a target surface speed, not a force. The Coulomb coefficient
 * written on that contact is what limits the tangential impulse. This keeps
 * `MaxDriveTorque` / `MaxBrakeTorque` from being ignored while still refusing to
 * apply a net force to the chassis or a fixed wheel.
 */
internal object TrackedContactDrive {
    /**
     * Load-weighted belt speed on one side. Each loaded contact measures
     * t · (v + ω × r) along its own tangent. Accumulate the equivalent linear
     * and angular coefficients so the next step can use the latest hull motion.
     */
    class SupportMotion {
        private var origin = Vec3.ZERO
        private val linear = org.joml.Vector3d()
        private val angular = org.joml.Vector3d()
        private var loadNs = 0.0

        fun begin(basePosition: Vec3) {
            origin = basePosition
            linear.zero()
            angular.zero()
            loadNs = 0.0
        }

        fun record(point: Vec3, tangent: Vec3, normalImpulseNs: Double) {
            if (normalImpulseNs <= 0.0) return
            val rx = point.x - origin.x
            val ry = point.y - origin.y
            val rz = point.z - origin.z
            val tx = tangent.x * normalImpulseNs
            val ty = tangent.y * normalImpulseNs
            val tz = tangent.z * normalImpulseNs
            linear.add(tx, ty, tz)
            angular.add(ry * tz - rz * ty, rz * tx - rx * tz, rx * ty - ry * tx)
            loadNs += normalImpulseNs
        }

        fun speedMps(
            velocity: Vector3d,
            angularVelocity: Vector3d,
            fallbackMps: Double,
            upAxis: Vector3d? = null,
        ): Double {
            if (loadNs <= 0.0) return fallbackMps
            val translation = linear.dot(velocity.x(), velocity.y(), velocity.z())
            // 若提供车身局部 up 轴，则仅保留真实偏航转向角速度 ω_yaw = (ω·u)u，
            // 剥离冲坡抬头/低头角速度 ω_pitch 乘以车底臂长 r_y 制造的虚假接触线速度污染。
            val rotation = if (upAxis != null) {
                val yawRate = angularVelocity.x() * upAxis.x() +
                    angularVelocity.y() * upAxis.y() +
                    angularVelocity.z() * upAxis.z()
                angular.dot(upAxis.x() * yawRate, upAxis.y() * yawRate, upAxis.z() * yawRate)
            } else {
                angular.dot(angularVelocity.x(), angularVelocity.y(), angularVelocity.z())
            }
            return (translation + rotation) / loadNs
        }

        /** Signed rise per metre travelled forward, weighted by the actual load on both tracks. */
        fun combinedRise(other: SupportMotion): Double {
            val load = loadNs + other.loadNs
            return if (load > 0.0) (linear.y + other.linear.y) / load else 0.0
        }
    }

    /** cos(atan(2)), with tolerance for single-precision mesh normals at the 2:1 grade. */
    const val MIN_SUPPORT_NORMAL_Y = 0.4472135955 - 0.0001
    /** Steep lip / grouser bite threshold (~75.5°): lets front/rear guide wheels climb block edges without scaling vertical walls. */
    const val MIN_CLIMB_BITE_NORMAL_Y = 0.25

    // At a convex lip Bullet returns an edge normal between the tread and riser.
    // Use the supporting face for eligibility and the actual contact plane for traction.
    fun hasSupport(normalY: Double, faceY: Float): Boolean =
        normalY > 0.0 && maxOf(normalY, faceY.toDouble()) >= MIN_SUPPORT_NORMAL_Y

    /** True for a steep convex lip steeper than 2:1 where upward grouser bite still assists climb-out. */
    fun hasClimbBite(normalY: Double, faceY: Float): Boolean =
        !hasSupport(normalY, faceY) && normalY >= MIN_CLIMB_BITE_NORMAL_Y

    private val inverseSqrtTwo = 1.0 / sqrt(2.0)

    /** A belt moves perpendicular to its axle, in the real contact plane.
     * The contact response hook uses this cross product, rather than projecting
     * chassis forward onto a side face and manufacturing sideways traction. */
    fun beltDirection(normal: Vec3, axle: Vec3, forward: Vec3): Vec3? {
        if (listOf(normal, axle, forward).any { !it.x.isFinite() || !it.y.isFinite() || !it.z.isFinite() }) return null
        val direction = axle.cross(normal)
        if (direction.lengthSqr() < 1e-10) return null
        val alignment = direction.dot(forward)
        if (abs(alignment) < 1e-8) return null
        return direction.normalize().scale(if (alignment > 0.0) 1.0 else -1.0)
    }

    /**
     * Conservative adapter for a shared two-dimensional friction
     * budget. Bullet clamps two scalar rows independently. Keeping those rows
     * on vehicle forward/lateral axes lets a sliding belt retain a full lateral
     * static-friction budget and lock skid steering.
     *
     * Orient the diagonal of the inscribed friction square along the measured
     * target-minus-contact velocity. With each row capped at mu/sqrt(2), every
     * possible resultant remains within mu*N; saturated sliding follows slip.
     * The inscribed square approximates the friction disk conservatively.
     * [surfaceVelocity] is the installed deforming surface's velocity at the
     * real contact, in world coordinates, independent of Bullet's A/B ordering.
     */
    fun slidingFrame(normal: Vec3, preferred: Vec3, targetSpeedMps: Double, surfaceVelocity: Vec3): ContactFrame? {
        if (!targetSpeedMps.isFinite() || !surfaceVelocity.x.isFinite() ||
            !surfaceVelocity.y.isFinite() || !surfaceVelocity.z.isFinite()) return null
        val forward = projectOntoPlane(normal, preferred) ?: return null
        val slip = forward.scale(targetSpeedMps).subtract(surfaceVelocity)
        val basis = contactFrame(normal, projectOntoPlane(normal, slip) ?: forward) ?: return null
        return ContactFrame(
            basis.dir1.add(basis.dir2).scale(inverseSqrtTwo),
            basis.dir1.subtract(basis.dir2).scale(inverseSqrtTwo),
        )
    }

    private class FrictionScratch {
        val prev1 = Vector3f()
        val prev2 = Vector3f()
        val cachedImpulse = Vector3f()
        val dir1 = Vector3f()
        val dir2 = Vector3f()
    }
    private val frictionScratch = ThreadLocal.withInitial { FrictionScratch() }

    /** Preserve the previous world-space friction impulse, not stale row scalars. Returns true if frame was unchanged. */
    fun setFrictionFrame(pointId: Long, frame: ContactFrame, knownFlags: Int = ManifoldPoints.getFlags(pointId)): Boolean {
        val s = frictionScratch.get()
        s.dir1.set(frame.dir1.x.toFloat(), frame.dir1.y.toFloat(), frame.dir1.z.toFloat())
        s.dir2.set(frame.dir2.x.toFloat(), frame.dir2.y.toFloat(), frame.dir2.z.toFloat())
        if (knownFlags and ContactPointFlag.LATERAL_FRICTION != 0) {
            ManifoldPoints.getLateralFrictionDir1(pointId, s.prev1)
            // 平地行驶（dir2 水平）时 dir1 未变即标架未变；斜坡侧倾（|dir2.y| > 0.02）时一并校验 dir2
            val checkDir2 = kotlin.math.abs(s.dir2.y) > 0.02f
            if (s.prev1.dot(s.dir1) >= 0.999995f) {
                if (!checkDir2) return true
                ManifoldPoints.getLateralFrictionDir2(pointId, s.prev2)
                if (s.prev2.dot(s.dir2) >= 0.999995f) return true
            } else {
                ManifoldPoints.getLateralFrictionDir2(pointId, s.prev2)
            }
            val imp1 = ManifoldPoints.getAppliedImpulseLateral1(pointId)
            val imp2 = ManifoldPoints.getAppliedImpulseLateral2(pointId)
            s.cachedImpulse.set(
                s.prev1.x * imp1 + s.prev2.x * imp2,
                s.prev1.y * imp1 + s.prev2.y * imp2,
                s.prev1.z * imp1 + s.prev2.z * imp2,
            )
            ManifoldPoints.setAppliedImpulseLateral1(pointId, s.cachedImpulse.dot(s.dir1))
            ManifoldPoints.setAppliedImpulseLateral2(pointId, s.cachedImpulse.dot(s.dir2))
        } else {
            ManifoldPoints.setAppliedImpulseLateral1(pointId, 0f)
            ManifoldPoints.setAppliedImpulseLateral2(pointId, 0f)
        }
        ManifoldPoints.setLateralFrictionDir1(pointId, s.dir1)
        ManifoldPoints.setLateralFrictionDir2(pointId, s.dir2)
        return false
    }

    fun frictionCoefficient(
        authoredFriction: Double,
        torqueNm: Double,
        radiusM: Double,
        supportedMassKg: Double,
        gravity: Double = 9.81,
    ): Double {
        if (!authoredFriction.isFinite() || authoredFriction <= 0.0) return 0.0
        val authored = authoredFriction.coerceIn(0.0, 10.0)
        if (!torqueNm.isFinite() || torqueNm <= 0.0 || !radiusM.isFinite() || radiusM <= 0.05 ||
            !supportedMassKg.isFinite() || supportedMassKg <= 0.0 || !gravity.isFinite() || gravity <= 0.0
        ) {
            return authored
        }
        val muFromTorque = (torqueNm / radiusM) / (supportedMassKg * gravity)
        if (!muFromTorque.isFinite() || muFromTorque <= 0.0) return 0.0
        return min(authored, muFromTorque).coerceIn(0.0, 10.0)
    }

    /**
     * Orthonormal pair of directions Bullet uses for the two friction rows of a
     * contact point.
     *
     * Both directions must lie in the real contact plane and be perpendicular to
     * each other. The previous code projected the chassis forward onto the plane
     * and then crossed it with the normal. That is degenerate in exactly the case
     * the step assist exists for: driving straight at a vertical riser makes the
     * forward projection zero, the fallback kept a vector parallel to the normal,
     * and `normal × tangent` collapsed to a zero "lateral" axis. Writing such a
     * frame asked the solver to build friction rows along the normal.
     *
     * Returns `null` when [preferred] has no usable in-plane component. The
     * caller must then leave the contact alone: inventing a direction would let
     * an unassisted belt crawl up a face it is only pressed against.
     */
    fun contactFrame(normal: Vec3, preferred: Vec3): ContactFrame? {
        if (!normal.x.isFinite() || !normal.y.isFinite() || !normal.z.isFinite()) return null
        if (!preferred.x.isFinite() || !preferred.y.isFinite() || !preferred.z.isFinite()) return null
        if (normal.lengthSqr() < 1.0e-12) return null
        val n = normal.normalize()
        val projected = preferred.subtract(n.scale(preferred.dot(n)))
        if (projected.lengthSqr() < 1.0e-10) return null
        val dir1 = projected.normalize()
        val dir2 = n.cross(dir1)
        if (dir2.lengthSqr() < 1.0e-10) return null
        return ContactFrame(dir1, dir2.normalize())
    }

    /**
     * Unit in-plane direction of [preferred], or `null` when there is none.
     *
     * Separate from [contactFrame] because a caller may need the drive
     * direction before it knows which contact frame to write.
     */
    fun projectOntoPlane(normal: Vec3, preferred: Vec3): Vec3? {
        if (!normal.x.isFinite() || !normal.y.isFinite() || !normal.z.isFinite()) return null
        if (!preferred.x.isFinite() || !preferred.y.isFinite() || !preferred.z.isFinite()) return null
        if (normal.lengthSqr() < 1.0e-12) return null
        val n = normal.normalize()
        val projected = preferred.subtract(n.scale(preferred.dot(n)))
        return if (projected.lengthSqr() < 1.0e-10) null else projected.normalize()
    }

    /**
     * Candidate free-roll decay for `RollingResistance`.
     *
     * **Not called by the runtime.** Two velocity-target implementations were
     * measured in a GameTest and both injected energy into this mechanism: a
     * target based on the run's own surface speed braked the hull hard, and a
     * target based on the hull's speed acted as a throttle and made the vehicle
     * accelerate after the driver released the controls. The maths is kept only
     * as a documented candidate for a future contact model that can express a
     * passive loss; `RollingResistance` is therefore **not implemented**.
     *
     * This is a **speed decay**, not a friction coefficient: the
     * `RollingLoss` is a fraction of the free rolling speed, not Coulomb
     * contact friction.
     *
     * The exponent is bounded: a non-positive or non-finite loss returns the
     * current speed unchanged, and an absurd loss is clamped so one substep can
     * never reverse the belt.
     */
    fun coastTarget(
        currentSurfaceSpeedMps: Double,
        rollingLoss: Double,
        tps: Double = 60.0,
    ): Double {
        if (!currentSurfaceSpeedMps.isFinite()) return 0.0
        if (!rollingLoss.isFinite() || rollingLoss <= 0.0) return currentSurfaceSpeedMps
        if (!tps.isFinite() || tps <= 0.0) return currentSurfaceSpeedMps
        val loss = rollingLoss.coerceIn(0.0, 1.0)
        val factor = exp(-loss / tps)
        if (!factor.isFinite() || factor <= 0.0 || factor > 1.0) return currentSurfaceSpeedMps
        val decayed = currentSurfaceSpeedMps * factor
        return if (!decayed.isFinite()) 0.0 else decayed
    }

    /**
     * 计算接触轮在满足斜坡法向不穿透约束 `(v_base + dq * u) · n = 0` 时的真实无滑移沿坡切向速度。
     *
     * 原理：当水平车速为 `v_z` 的带竖直棱柱悬架负重轮撞入倾角 `θ` 的上坡面时，轮子沿悬架导轨
     * 被迫以 `dq = -(v_base · n) / (u · n)` 向上收缩以贴合坡面，其真实沿坡切向速度为
     * `v_kin = v_base · t + dq * (u · t) = v_z / cos(θ)`（2:1 斜坡为 `1.118 * v_z`）。
     * 若仅取 `v_base · t = v_z * cos(θ)` 会低估 `1 / cos²(θ)` 倍，导致 Bullet 双边摩擦行在入坡瞬间
     * 对前轮施加高达 `-17 kN·s` 的反向自锁急刹。
     *
     * 纯平地 (`u · t = 0`) 与下坡脱离 (`v_base · n >= 0`) 时自动退化为精确的 `v_base · t`。
     */
    internal fun kinematicSlopeSpeed(
        baseVel: Vec3,
        normal: Vec3,
        tangent: Vec3,
        upAxis: Vec3 = Vec3(0.0, 1.0, 0.0),
    ): Double {
        val baseProj = baseVel.dot(tangent)
        val intoSurface = -(baseVel.dot(normal))
        if (intoSurface <= 1.0e-4) return baseProj
        val uDotN = upAxis.dot(normal)
        if (uDotN < MIN_SUPPORT_NORMAL_Y) return baseProj
        val uDotT = upAxis.dot(tangent)
        if (abs(uDotT) <= 1.0e-4) return baseProj
        val requiredSuspensionRate = (intoSurface / uDotN).coerceAtMost(24.0)
        return baseProj + requiredSuspensionRate * uDotT
    }

    /**
     * 生产与测试统一的轮地驱动接触目标计算：
     * - 平地：严格受 [steadyLimitMps] 封顶，不注入额外超速能量；
     * - 入坡压入折角（`kinematicSpeed` 因悬架几何抬升超过 `commandedTargetMps`，且车辆水平车速未超稳态限速）：
     *   将目标平滑抬升至 `kinematicSpeed`（使摩擦滑移误差归零、切向刹车冲量归零而不产生额外推进），
     *   彻底根治高速入坡及连续缓坡脚 `-17 kN·s` 反向库仑摩擦自锁；
     * - 松油、制动、内侧转向或真实超速时 100% 保持发动机制动。
     */
    internal fun driveContactTarget(
        commandedTargetMps: Double,
        steadyLimitMps: Double,
        baseVel: Vec3,
        normal: Vec3,
        tangent: Vec3,
        stepLeadMps: Double = 0.0,
        upAxis: Vec3 = Vec3(0.0, 1.0, 0.0),
    ): Double {
        val baseProj = baseVel.dot(tangent)
        val baseNonBraking = nonBrakingDriveTarget(commandedTargetMps, steadyLimitMps, baseProj, stepLeadMps)
        val kinSpeed = kinematicSlopeSpeed(baseVel, normal, tangent, upAxis)
        val horizSpeed = hypot(baseVel.x, baseVel.z)
        val limitMag = abs(steadyLimitMps)
        if (!kinSpeed.isFinite() || limitMag <= 0.0 || horizSpeed > limitMag + 0.65) {
            return baseNonBraking
        }
        return when {
            commandedTargetMps > 0.0 && steadyLimitMps > 0.0 && kinSpeed > baseNonBraking -> kinSpeed
            commandedTargetMps < 0.0 && steadyLimitMps < 0.0 && kinSpeed < baseNonBraking -> kinSpeed
            else -> baseNonBraking
        }
    }

    /**
     * 结合剥离俯仰后的平动/偏航测速 [noPitchSpeedMps] 与含俯仰的真实轮底测速 [fullSpeedMps]：
     * - 着陆前倾下压（轮底慢于质心，含腾空触地瞬间 [pitchRateRadPerS] > 0 绕轮轴低头俯冲）时取更保守的轮底速度，
     *   杜绝着陆瞬间 `tgt - v_wheel` 虚大引发的 `+10~14 kN·s` 暴走与偏航甩尾；
     * - 入坡抬头/回弹仰起（轮底快于质心）时取 [noPitchSpeedMps]（由 Core 单向投影屏蔽反向急刹），杜绝抬头谎报超速。
     */
    internal fun conservativeDriveSpeed(
        throttle: Float,
        noPitchSpeedMps: Double,
        fullSpeedMps: Double,
        pitchRateRadPerS: Double = 0.0,
        wheelDepthM: Double = 0.45,
    ): Double {
        if (!noPitchSpeedMps.isFinite()) return fullSpeedMps
        // 仅在显著低头俯冲着陆（pitchRate > 0.25 rad/s，即 >14°/s）时采用更保守的轮底速度，
        // 彻底根除着陆单帧 +10~14 kN·s 冲刺，同时不拖慢稳态平地（微倾 1~2°）的 3.5 m/s² 标定加速。
        if (throttle > 0f && pitchRateRadPerS.isFinite() && pitchRateRadPerS > 0.25) {
            val rawFull = if (fullSpeedMps.isFinite()) fullSpeedMps else noPitchSpeedMps
            val pitchCompensated = noPitchSpeedMps - min(pitchRateRadPerS * wheelDepthM, 0.50)
            return minOf(noPitchSpeedMps, rawFull, pitchCompensated)
        }
        return noPitchSpeedMps
    }

    /** 默认主动驱动反向滚动阻力系数（仅在 `setDriveDirection(±1)` 激活时约束反向摩擦界）。 */
    const val ACTIVE_DRIVE_ROLLING_RATIO = 0.03

    /**
     * 决定单侧履带摩擦分组的单向主动驱动投影方向（传给 Core `MultiBodyAttachment.setDriveDirection`）：
     * - 仅在**实际处于斜坡/入坡/混合折角过渡期**（[slopeEngaged] 为 true）且主动 `DRIVE`、未近极速、
     *   非差速内侧减速时开启单向（`+1` 前进 / `-1` 倒车），彻底消除入坡抬头/悬架收缩/混合折角导致的
     *   双边库仑摩擦自杀式反向手刹；
     * - 纯平地行驶（`slopeEngaged == false`）、`BRAKE`、`COAST`、近极速发动机制动与转向内侧减速均返回 `0`
     *   （完整双边 `[-bound, +bound]`），避免平地多轮俯仰微振经单向投影产生棘轮虚空加速。
     */
    internal fun driveGroupDirection(
        state: TrackedDriveController.DriveState,
        targetSpeedMps: Double,
        steadySpeedMps: Double,
        measuredSideSpeedMps: Double,
        slopeEngaged: Boolean = true,
        measuredFullSpeedMps: Double = measuredSideSpeedMps,
        oppositeTargetSpeedMps: Double = targetSpeedMps,
    ): Int {
        if (state != TrackedDriveController.DriveState.DRIVE) return 0
        if (!targetSpeedMps.isFinite() || !steadySpeedMps.isFinite() || !measuredSideSpeedMps.isFinite()) return 0
        // Deliberate inner-track deceleration must retain braking friction. Compare both belt
        // commands and the pitch-free speed so a landing alone cannot look like steering.
        if (abs(targetSpeedMps) < abs(oppositeTargetSpeedMps) &&
            abs(targetSpeedMps) < abs(measuredSideSpeedMps)
        ) return 0
        val pitchBounceOvershoot = if (measuredFullSpeedMps.isFinite()) {
            when {
                steadySpeedMps > 0.1 && targetSpeedMps > 0.1 -> (measuredFullSpeedMps - targetSpeedMps) > 0.22
                steadySpeedMps < -0.1 && targetSpeedMps < -0.1 -> (targetSpeedMps - measuredFullSpeedMps) > 0.22
                else -> false
            }
        } else {
            false
        }
        if (!slopeEngaged && !pitchBounceOvershoot) return 0
        // 斜坡/入坡折角过渡期（slopeEngaged）允许满速巡航入坡时保持单向主动驱动，防止满速撞坡脚首帧前轮被双边摩擦反向猛刹；
        // 纯平地（!slopeEngaged）仍维持 < steadySpeedMps - 0.05 严格防棘轮超速。
        val forwardEngageLimit = if (slopeEngaged) steadySpeedMps + 0.45 else steadySpeedMps - 0.05
        return when {
            steadySpeedMps > 0.1 && targetSpeedMps > 0.1 && measuredSideSpeedMps < forwardEngageLimit -> 1
            // 倒车下坡在低中速脱困与过阶过渡期（0..-6.5 m/s）启用单向防尾轮互锁；
            // 高速倒退（<-6.5 m/s）自动恢复双边摩擦，保留完整左右轨抗甩尾偏航阻尼与发动机制动。
            steadySpeedMps < -0.1 && targetSpeedMps < -0.1 &&
                measuredSideSpeedMps > max(steadySpeedMps + 0.05, -6.5) -> -1
            else -> 0
        }
    }

    /**
     * 防止离散折角地形（如 2:1 斜坡与 1 格宽平台/平地板交界处）中，因同一车体平动速度投影到
     * 不同坡面切向（`baseVel · preferred`）略快于全车统一驱动目标的个别负重轮，通过 Bullet
     * 双边库仑摩擦反向踩出满额急刹车把车锁死。
     *
     * 调用方传入纯平动切向投影 `baseVel.dot(preferred)`（不含俯仰 ω_pitch 与偏航 ω_yaw）：
     * - 完整保留平地轮与斜坡轮的切向投影差，彻底解除混合折角双边互锁；
     * - 剔除俯仰角速度，避免着陆抬头注入离坡加速尖峰；
     * - 剔除偏航角速度，保留直行与直线倒车时左右轨的天然抗甩尾偏航阻尼。
     * 仅在同向未超稳态限速 [steadyLimitMps] 时生效；超速/松油/内侧转向减速时发动机制动 100% 生效。
     */
    internal fun nonBrakingDriveTarget(
        commandedTargetMps: Double,
        steadyLimitMps: Double,
        localPointSpeedMps: Double,
        stepLeadMps: Double = 0.0,
    ): Double {
        if (!commandedTargetMps.isFinite() || !steadyLimitMps.isFinite() || !localPointSpeedMps.isFinite()) {
            return commandedTargetMps
        }
        val lead = if (stepLeadMps.isFinite() && stepLeadMps > 0.0 && abs(commandedTargetMps) < 4.5) {
            stepLeadMps
        } else {
            0.0
        }
        return when {
            commandedTargetMps > 0.0 && steadyLimitMps > 0.0 && localPointSpeedMps > commandedTargetMps ->
                min(localPointSpeedMps + lead, steadyLimitMps)
            commandedTargetMps < 0.0 && steadyLimitMps < 0.0 && localPointSpeedMps < commandedTargetMps ->
                max(localPointSpeedMps - lead, steadyLimitMps)
            else -> commandedTargetMps
        }
    }
}

/** Two orthonormal, in-plane directions for Bullet's friction rows. */
internal data class ContactFrame(val dir1: Vec3, val dir2: Vec3)
