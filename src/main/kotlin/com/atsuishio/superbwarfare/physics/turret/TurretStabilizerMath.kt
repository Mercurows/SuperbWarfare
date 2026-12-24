package com.atsuishio.superbwarfare.physics.turret

import com.atsuishio.superbwarfare.data.vehicle.subdata.StabilizerType
import com.atsuishio.superbwarfare.entity.vehicle.turret.TurretFireControl
import org.joml.Quaterniond
import org.joml.Vector3d
import kotlin.math.IEEErem
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 单步炮塔稳像与原生伺服前馈解算输出。
 */
internal data class TurretStabilizerStepOutput(
    /** 步首逆解得到的炮座局部几何目标偏航角（rad）。 */
    val targetYawRad: Float,
    /** 步首逆解得到的炮座局部几何目标俯仰角（rad）。 */
    val targetPitchRad: Float,
    /** 预测的偏航轴目标角变化率（rad/s，已做机械止挡保护）。 */
    val yawFeedforwardRadPerS: Float,
    /** 预测的俯仰轴目标角变化率（rad/s，已做机械止挡保护）。 */
    val pitchFeedforwardRadPerS: Float,
    /** 叠加 `1 / ERP` 提前量后的偏航逻辑伺服目标角（rad；写回 Bullet 电机前需扣除参考帧偏置并取负）。 */
    val servoTargetYawRad: Float,
    /** 叠加 `1 / ERP` 提前量后的俯仰逻辑伺服目标角（rad；写回 Bullet 电机前需取负）。 */
    val servoTargetPitchRad: Float,
    /** 当前步是否偏离死区或存在有效角速度扰动（用于休眠岛保活判断）。 */
    val activeCorrection: Boolean,
)

/**
 * 炮塔物理稳像仪纯数学解算器（与 Bullet / Minecraft 解耦，适配 Spark Core 2.0 服务端 100 Hz 及任意动态步长）。
 *
 * 每物理子步基于父刚体实时世界四元数与世界角速度完成两项计算：
 * 1. **步首与下一步预测逆解**：
 *    - [StabilizerType.TWO_PLANE]：在当前父姿态与一步外推姿态 `exp(ω_parent · dt) · q_parent` 下分别求解
 *      世界瞄准方向在炮座局部系中的偏航/俯仰角，差分得到完整包含三维俯仰/横滚耦合的精确角速度前馈；
 *    - [StabilizerType.VERTICAL]：偏航轴保持局部目标角且不加前馈，俯仰轴在当前与下一步炮塔方位平面内
 *      闭式锁定目标世界仰角并差分得出俯仰角速度前馈；
 * 2. **原生 Spring2 伺服目标超前（[ServoFeedforward]）**：
 *    全程保持 Bullet `New6Dof` 原生位置伺服模式（`setServoEnabled(true)`），利用求解器有效 `ERP`
 *    按 `1 / ERP` 步提前 `ServoTarget`，在真实最大角速度、最大力矩与机械行程限位内消除稳态跟踪滞后。
 */
internal object TurretStabilizerMath {
    private const val LIMIT_GUARD_MARGIN_RAD: Double = 0.02
    private const val ANGLE_DEADBAND_RAD: Double = 0.0012
    private const val FEEDFORWARD_DEADBAND_RAD_PER_S: Double = 0.004
    private const val HORIZ_POLE_EPSILON: Double = 1.0e-4

    fun solveStep(
        mode: StabilizerType,
        worldAimDirX: Double,
        worldAimDirY: Double,
        worldAimDirZ: Double,
        parentQuat: Quaterniond,
        parentOmegaWorld: Vector3d,
        measuredYawRad: Double,
        measuredPitchRad: Double,
        fallbackYawRad: Double,
        fallbackPitchRad: Double,
        yawLowerRad: Float?,
        yawUpperRad: Float?,
        pitchLowerRad: Float,
        pitchUpperRad: Float,
        yawMaxRateRadPerS: Float,
        pitchMaxRateRadPerS: Float,
        dtSeconds: Double,
        jointErp: Float,
    ): TurretStabilizerStepOutput {
        val safeDt = dtSeconds.coerceIn(1.0 / 240.0, 1.0 / 15.0)
        val dtFloat = safeDt.toFloat()
        val leadSteps = ServoFeedforward.leadSteps(jointErp)

        val qMount = Quaterniond(parentQuat)
        if (qMount.lengthSquared() < 1.0e-10) qMount.identity() else qMount.normalize()
        val invMount = Quaterniond(qMount).conjugate()

        val aimLenSq = worldAimDirX * worldAimDirX + worldAimDirY * worldAimDirY + worldAimDirZ * worldAimDirZ
        val hasAim = mode != StabilizerType.NONE && aimLenSq.isFinite() && aimLenSq > 1.0e-10
        val aimX: Double
        val aimY: Double
        val aimZ: Double
        if (hasAim) {
            val invLen = 1.0 / sqrt(aimLenSq)
            aimX = worldAimDirX * invLen
            aimY = worldAimDirY * invLen
            aimZ = worldAimDirZ * invLen
        } else {
            aimX = 0.0; aimY = 0.0; aimZ = 1.0
        }

        val hasFiniteYawLimits = yawLowerRad != null && yawUpperRad != null
        val continuousYaw = !hasFiniteYawLimits || (yawUpperRad!! - yawLowerRad!!) >= (2.0 * PI - 1.0e-3).toFloat()

        var targetYaw = if (hasFiniteYawLimits) {
            fallbackYawRad.coerceIn(yawLowerRad!!.toDouble(), yawUpperRad!!.toDouble())
        } else {
            fallbackYawRad
        }
        var targetPitch = fallbackPitchRad.coerceIn(pitchLowerRad.toDouble(), pitchUpperRad.toDouble())
        var rawYawFf = 0.0
        var rawPitchFf = 0.0

        if (hasAim) {
            val omegaX = if (parentOmegaWorld.x.isFinite()) parentOmegaWorld.x else 0.0
            val omegaY = if (parentOmegaWorld.y.isFinite()) parentOmegaWorld.y else 0.0
            val omegaZ = if (parentOmegaWorld.z.isFinite()) parentOmegaWorld.z else 0.0
            val omegaSpeed = sqrt(omegaX * omegaX + omegaY * omegaY + omegaZ * omegaZ)
            val hasSpin = omegaSpeed > 1.0e-6
            val qNext = if (hasSpin) {
                val halfAngle = 0.5 * omegaSpeed * safeDt
                val sinHalfOverSpeed = sin(halfAngle) / omegaSpeed
                val delta = Quaterniond(
                    omegaX * sinHalfOverSpeed,
                    omegaY * sinHalfOverSpeed,
                    omegaZ * sinHalfOverSpeed,
                    cos(halfAngle),
                )
                delta.mul(qMount).normalize()
            } else {
                qMount
            }

            when (mode) {
                StabilizerType.TWO_PLANE -> {
                    val localNow = Vector3d(aimX, aimY, aimZ).rotate(invMount)
                    val horizNow = hypot(localNow.x, localNow.z)
                    val rawYawNow = if (horizNow > HORIZ_POLE_EPSILON) atan2(localNow.x, localNow.z) else Double.NaN
                    if (rawYawNow.isFinite()) {
                        targetYaw = mapYawTarget(
                            rawYawRad = rawYawNow,
                            measuredYawRad = measuredYawRad,
                            yawLowerRad = yawLowerRad,
                            yawUpperRad = yawUpperRad,
                            continuousYaw = continuousYaw,
                        )
                    }
                    val rawPitchNow = asin((-localNow.y).coerceIn(-1.0, 1.0))
                    targetPitch = rawPitchNow.coerceIn(pitchLowerRad.toDouble(), pitchUpperRad.toDouble())

                    if (hasSpin) {
                        val invNext = Quaterniond(qNext).conjugate()
                        val localNext = Vector3d(aimX, aimY, aimZ).rotate(invNext)
                        val horizNext = hypot(localNext.x, localNext.z)
                        if (rawYawNow.isFinite() && horizNext > HORIZ_POLE_EPSILON) {
                            val rawYawNext = atan2(localNext.x, localNext.z)
                            rawYawFf = (rawYawNext - rawYawNow).IEEErem(2.0 * PI) / safeDt
                        }
                        val rawPitchNext = asin((-localNext.y).coerceIn(-1.0, 1.0))
                        rawPitchFf = (rawPitchNext - rawPitchNow) / safeDt
                    }
                }
                StabilizerType.VERTICAL -> {
                    val rawPitchNow = solveVerticalPitchRad(aimY, qMount, measuredYawRad)
                    if (rawPitchNow.isFinite()) {
                        targetPitch = rawPitchNow.coerceIn(pitchLowerRad.toDouble(), pitchUpperRad.toDouble())
                        if (hasSpin) {
                            val rawPitchNext = solveVerticalPitchRad(aimY, qNext, measuredYawRad)
                            if (rawPitchNext.isFinite()) {
                                rawPitchFf = wrapAngleRad(rawPitchNext - rawPitchNow) / safeDt
                            }
                        }
                    }
                }
                StabilizerType.NONE -> Unit
            }
        }

        val yawErr = if (!hasFiniteYawLimits) {
            wrapAngleRad(targetYaw - measuredYawRad)
        } else {
            targetYaw.coerceIn(yawLowerRad!!.toDouble(), yawUpperRad!!.toDouble()) - measuredYawRad
        }
        val pitchErr = targetPitch - measuredPitchRad

        val yawFf = if (!hasFiniteYawLimits) {
            rawYawFf
        } else {
            guardFeedforward(rawYawFf, measuredYawRad, yawLowerRad!!.toDouble(), yawUpperRad!!.toDouble())
        }
        val pitchFf = guardFeedforward(rawPitchFf, measuredPitchRad, pitchLowerRad.toDouble(), pitchUpperRad.toDouble())

        val yawQuiet = abs(yawErr) < ANGLE_DEADBAND_RAD && abs(yawFf) < FEEDFORWARD_DEADBAND_RAD_PER_S
        val pitchQuiet = abs(pitchErr) < ANGLE_DEADBAND_RAD && abs(pitchFf) < FEEDFORWARD_DEADBAND_RAD_PER_S

        val effectiveYawFf = if (yawQuiet) 0.0 else yawFf
        val effectivePitchFf = if (pitchQuiet) 0.0 else pitchFf

        val maxYawRate = yawMaxRateRadPerS.coerceAtLeast(0.05f)
        val maxPitchRate = pitchMaxRateRadPerS.coerceAtLeast(0.05f)

        val yawLo = if (hasFiniteYawLimits) yawLowerRad!! else 1f
        val yawHi = if (hasFiniteYawLimits) yawUpperRad!! else -1f
        val advancedYaw = ServoFeedforward.advance(
            position = targetYaw.toFloat(),
            delta = (effectiveYawFf * safeDt).toFloat(),
            maxStep = maxYawRate * dtFloat,
            steps = leadSteps,
            lower = yawLo,
            upper = yawHi,
        )
        val servoTargetYaw = if (!hasFiniteYawLimits) {
            wrapAngleRad(advancedYaw.toDouble()).toFloat()
        } else {
            advancedYaw
        }
        val servoTargetPitch = ServoFeedforward.advance(
            position = targetPitch.toFloat(),
            delta = (effectivePitchFf * safeDt).toFloat(),
            maxStep = maxPitchRate * dtFloat,
            steps = leadSteps,
            lower = pitchLowerRad,
            upper = pitchUpperRad,
        )

        return TurretStabilizerStepOutput(
            targetYawRad = targetYaw.toFloat(),
            targetPitchRad = targetPitch.toFloat(),
            yawFeedforwardRadPerS = yawFf.toFloat(),
            pitchFeedforwardRadPerS = pitchFf.toFloat(),
            servoTargetYawRad = servoTargetYaw,
            servoTargetPitchRad = servoTargetPitch,
            activeCorrection = !yawQuiet || !pitchQuiet,
        )
    }

    /**
     * 在给定父刚体世界姿态 [parentQuat] 与炮塔当前局部偏航角 [measuredYawRad] 下，
     * 闭式求解炮管俯仰角以匹配目标世界方向 Y 分量 [aimY]。
     */
    private fun solveVerticalPitchRad(
        aimY: Double,
        parentQuat: Quaterniond,
        measuredYawRad: Double,
    ): Double {
        val uYaw = Vector3d(0.0, 1.0, 0.0).rotate(parentQuat)
        val zeroPitchFwd = Vector3d(sin(measuredYawRad), 0.0, cos(measuredYawRad)).rotate(parentQuat)
        val r = hypot(zeroPitchFwd.y, uYaw.y)
        if (r <= HORIZ_POLE_EPSILON) return Double.NaN
        val phi = atan2(zeroPitchFwd.y, uYaw.y)
        val ratio = (aimY / r).coerceIn(-1.0, 1.0)
        return wrapAngleRad(phi - asin(ratio))
    }

    private fun mapYawTarget(
        rawYawRad: Double,
        measuredYawRad: Double,
        yawLowerRad: Float?,
        yawUpperRad: Float?,
        continuousYaw: Boolean,
    ): Double {
        if (yawLowerRad == null || yawUpperRad == null) return rawYawRad
        val deltaDeg = TurretFireControl.safeYawDelta(
            Math.toDegrees(measuredYawRad).toFloat(),
            Math.toDegrees(rawYawRad).toFloat(),
            Math.toDegrees(yawLowerRad.toDouble()).toFloat(),
            Math.toDegrees(yawUpperRad.toDouble()).toFloat(),
            continuous = continuousYaw,
        )
        return (measuredYawRad + Math.toRadians(deltaDeg.toDouble()))
            .coerceIn(yawLowerRad.toDouble(), yawUpperRad.toDouble())
    }

    /** 接近机械止挡且前馈继续指向止挡外侧时截断前馈，防止伺服超前量持续顶在限位边。 */
    private fun guardFeedforward(
        rawRate: Double,
        measuredRad: Double,
        lowerRad: Double,
        upperRad: Double,
    ): Double {
        if (rawRate < 0.0 && measuredRad <= lowerRad + LIMIT_GUARD_MARGIN_RAD) return 0.0
        if (rawRate > 0.0 && measuredRad >= upperRad - LIMIT_GUARD_MARGIN_RAD) return 0.0
        return rawRate
    }

    /**
     * 实测偏航保留累计圈数，但 Bullet 的旋转电机只按单圈关节角计算误差。
     * 多圈角直接用于离座锁定会让电机持续追转。先换到关节参考系，再取等价的单圈目标。
     */
    fun nativeYawTargetRad(yawRad: Float, frameOffsetRad: Float): Float =
        wrapAngleRad(frameOffsetRad.toDouble() - yawRad.toDouble()).toFloat()

    fun wrapAngleRad(rad: Double): Double {
        if (!rad.isFinite()) return 0.0
        var a = (rad + PI) % (2.0 * PI)
        if (a < 0.0) a += 2.0 * PI
        return a - PI
    }
}
