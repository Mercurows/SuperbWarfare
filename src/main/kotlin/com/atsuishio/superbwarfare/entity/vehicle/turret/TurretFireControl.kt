package com.atsuishio.superbwarfare.entity.vehicle.turret

import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineType
import com.atsuishio.superbwarfare.data.vehicle.subdata.StabilizerType
import com.atsuishio.superbwarfare.data.vehicle.subdata.TurretInfo
import org.joml.Matrix4d
import org.joml.Vector3d
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.sqrt

/**
 * 写实载具炮塔火控公共算法（无 Minecraft Entity 依赖，供客户端、服务端、物理伺服与单元测试复用）。
 *
 * 覆盖：
 * 1. 分级稳像仪解析（`NONE` / `VERTICAL` / `TWO_PLANE` + JSON `StabilizerType` 覆写）；
 * 2. 连续与有限位炮塔的安全角差路径规划（有限位绝不穿越止挡禁区）；
 * 3. 车体局部四元数/矩阵逆解（含 3° 等安装倾角，彻底杜绝世界欧拉角相减的坡面正反馈）；
 * 4. 二阶限速限加速度无过冲平滑追随（告别 20Hz 目标蒸发与 1 tick 急停卡顿）；
 * 5. 按炮塔实际转动惯量自适配伺服扭矩与滑移容差（告别轻型炮塔 350,000 N·m 核动力扭矩与高转速误触 slipped）。
 */
internal object TurretFireControl {

    /** 连续炮塔的最小单侧半跨度门限（度）：显式有限多圈如 [-225, 225] 不误判为连续无止挡。 */
    const val CONTINUOUS_HALF_SPAN_DEG = 359.5f

    /**
     * 解析炮塔最终生效的稳像等级（还原 SBW 原版规则，保留 JSON `StabilizerType` 显式覆写）：
     * 1. JSON 显式配置了 `StabilizerType` 时严格遵守；
     * 2. 否则直接按 SBW 原版 `turret.stabilized` 判定（true -> 双向稳像，false -> 无稳像）。
     */
    fun resolveStabilizerType(
        vehicleId: String,
        engineType: EngineType?,
        turret: TurretInfo,
    ): StabilizerType {
        turret.stabilizerType?.let { return it }
        return if (turret.stabilized) StabilizerType.TWO_PLANE else StabilizerType.NONE
    }

    /**
     * 判断偏航范围是否属于无止挡的连续 360° 旋转炮塔。
     *
     * 注意：`fh_77bw` 配置为 `[-225, 225]`（跨度 450° 但两端均有明确机械限位），
     * 不能仅按 `max - min >= 359.5` 误判为连续炮塔；只有当双端均达到/超过 `±359.5°`
     *（如默认的 `[-Float.MAX_VALUE, Float.MAX_VALUE]` 或 `[-514, 514]` / `[-360, 360]`）时才是连续炮塔。
     */
    fun isContinuousYaw(minYawDeg: Float, maxYawDeg: Float): Boolean {
        if (!minYawDeg.isFinite() || !maxYawDeg.isFinite()) return true
        return minYawDeg <= -CONTINUOUS_HALF_SPAN_DEG && maxYawDeg >= CONTINUOUS_HALF_SPAN_DEG
    }

    /** 把任意角度规范化到 `[-180, 180)`。 */
    fun wrapDegrees(value: Float): Float {
        if (!value.isFinite()) return 0f
        var wrapped = value % 360f
        if (wrapped >= 180f) wrapped -= 360f
        if (wrapped < -180f) wrapped += 360f
        return wrapped
    }

    /**
     * 计算从 [currentDeg] 转向目标角 [rawTargetDeg] 的安全角差（度）：
     * - 连续炮塔：返回 `[-180, 180)` 最短弧；
     * - 有限位炮塔：将 `rawTargetDeg + 360k` 中落入 `[minDeg, maxDeg]` 的候选角与区间端点比较，
     *   严格沿区间内部路径运动，彻底杜绝靠在止挡边时最短弧指向止挡外侧导致死锁。
     */
    fun safeYawDelta(
        currentDeg: Float,
        rawTargetDeg: Float,
        minDeg: Float,
        maxDeg: Float,
        continuous: Boolean = isContinuousYaw(minDeg, maxDeg),
    ): Float {
        if (!currentDeg.isFinite() || !rawTargetDeg.isFinite()) return 0f
        if (continuous) return wrapDegrees(rawTargetDeg - currentDeg)
        val clampedCurrent = currentDeg.coerceIn(minDeg, maxDeg)
        val base = rawTargetDeg - 360f * kotlin.math.floor(((rawTargetDeg - minDeg) / 360f).toDouble()).toFloat()
        var bestTarget: Float? = null
        var bestDist = Float.POSITIVE_INFINITY
        var candidate = base
        // 扫描所有落入 [minDeg, maxDeg] 的同向等效角（覆盖如 [-225, 225] 多于一圈但有限位的情况）
        while (candidate <= maxDeg + 1e-3f) {
            if (candidate >= minDeg - 1e-3f) {
                val bounded = candidate.coerceIn(minDeg, maxDeg)
                val dist = abs(bounded - clampedCurrent)
                if (dist < bestDist) {
                    bestDist = dist
                    bestTarget = bounded
                }
            }
            candidate += 360f
        }
        val finalTarget = bestTarget ?: run {
            // 目标位于不可达禁区：比较到左右两止挡边界的最短圆周角，停靠在较近一侧限位
            val distToMin = abs(wrapDegrees(rawTargetDeg - minDeg))
            val distToMax = abs(wrapDegrees(rawTargetDeg - maxDeg))
            if (distToMin <= distToMax) minDeg else maxDeg
        }
        return finalTarget - clampedCurrent
    }

    /**
     * 将世界空间目标方向 [worldDir] 经炮座逆变换矩阵 [invMount] 精确逆解为炮座局部 `(yawDeg, pitchDeg)`。
     *
     * 即使载具处于大坡面、剧烈颠簸或侧翻/倒扣（`|roll| > 90°`），始终在局部系给出唯一无正反馈目标角。
     */
    fun worldDirectionToLocalAngles(
        worldDir: Vector3d,
        invMount: Matrix4d,
        fallbackYawDeg: Float,
    ): Pair<Float, Float> {
        val local = invMount.transformDirection(Vector3d(worldDir))
        val len = local.length()
        if (!len.isFinite() || len < 1.0e-8) return fallbackYawDeg to 0f
        local.div(len)
        val horiz = hypot(local.x, local.z)
        val yaw = if (horiz > 1.0e-4) Math.toDegrees(atan2(local.x, local.z)).toFloat() else fallbackYawDeg
        val pitch = Math.toDegrees(asin((-local.y).coerceIn(-1.0, 1.0))).toFloat()
        return yaw to pitch
    }

    /**
     * 单轴二阶梯形速度轮廓步进（限速 [maxRatePerTick]、限加速度 [maxAccelPerTick]、按制动距离平稳停准零过冲）。
     *
     * 返回 `(stepDeg, nextVelocityDegPerTick)`，供 1P/3P 持续目标追随，绝不在停手 1 tick 后蒸发剩余目标。
     */
    fun stepSmoothAxis(
        remainingDeg: Float,
        currentVelPerTick: Float,
        maxRatePerTick: Float,
        maxAccelPerTick: Float,
    ): Pair<Float, Float> {
        if (!remainingDeg.isFinite() || !maxRatePerTick.isFinite() || maxRatePerTick <= 0f) return 0f to 0f
        val safeVel = if (currentVelPerTick.isFinite()) currentVelPerTick else 0f
        val accel = maxOf(maxAccelPerTick, 0.05f)
        val absRem = abs(remainingDeg)
        if (absRem <= 1.0e-4f) return 0f to 0f
        // 按离散制动包络计算不产生过冲的最大安全速度：v_stop = sqrt(2 * a * d)
        val brakeVel = sqrt(2.0 * accel.toDouble() * absRem.toDouble()).toFloat()
        val desiredSpeed = min(maxRatePerTick, min(absRem, brakeVel.coerceAtLeast(min(absRem, accel))))
        val desiredVel = sign(remainingDeg) * desiredSpeed
        val nextVel = when {
            safeVel < desiredVel -> min(safeVel + accel, desiredVel)
            safeVel > desiredVel -> max(safeVel - accel, desiredVel)
            else -> desiredVel
        }.coerceIn(-maxRatePerTick, maxRatePerTick)
        // 若速度与剩余误差同向且一步会越过目标，则一步精准落点并清零速度
        val step = if (remainingDeg > 0f) {
            if (nextVel >= remainingDeg) return remainingDeg to 0f
            nextVel
        } else {
            if (nextVel <= remainingDeg) return remainingDeg to 0f
            nextVel
        }
        return step to nextVel
    }

    /**
     * 按炮塔实际转动惯量 [effectiveInertiaKgM2] 与目标角加速度 [maxAccelRadPerS2] 自动标定最大伺服力矩（N·m）。
     *
     * 避免轻型炮塔（如 2.5 kg TOW、140 kg 皮卡机枪）默认继承主战坦克的 `350,000 N·m` 核动力扭矩。
     */
    fun autoScaleMaxTorqueNm(
        effectiveInertiaKgM2: Double,
        maxAccelRadPerS2: Double,
        capTorqueNm: Double,
    ): Double {
        if (!effectiveInertiaKgM2.isFinite() || effectiveInertiaKgM2 <= 0.0) return capTorqueNm.coerceAtMost(200.0)
        val accel = maxAccelRadPerS2.coerceAtLeast(0.5)
        // 3.5× 惯量加速裕量 + 18 rad/s² 重力/摩擦裕量 + 35 N·m 轻载底座下限，严格不超过 capTorqueNm
        val scaled = effectiveInertiaKgM2 * accel * 3.5 + effectiveInertiaKgM2 * 18.0 + 35.0
        return scaled.coerceIn(25.0, capTorqueNm.coerceAtLeast(25.0))
    }

    /**
     * 按最高角加速度与伺服带宽自适应滑移判定带（弧度）：
     * 避免高转速轻型炮塔（如 `speedboat` 500°/s、`laser_tower` 600°/s）的正常惯性前馈角 `α / ω_n²`
     * 超过写死的 2.0° 阈值而起步误触发 `slipped` 10% 扭矩自锁。
     */
    fun adaptiveSlipHoldBandRad(
        baseBandRad: Double,
        maxAccelRadPerS2: Double,
        bandwidthHz: Double,
    ): Double {
        val omega = 2.0 * PI * bandwidthHz.coerceAtLeast(1.0)
        val feedforwardRad = maxAccelRadPerS2.coerceAtLeast(0.0) / (omega * omega)
        val safeFloor = 1.65 * feedforwardRad + Math.toRadians(0.5)
        return max(baseBandRad, safeFloor)
    }

    /**
     * 炮塔物理撞墙防风积限幅：当物理求解报告 [blockedDirection] 非零时，
     * 限制逻辑命令角相对物理实测角沿受阻方向的超前量不超过 [maxAdvanceDeg]，防止脱困瞬间积压上百度蓄力暴冲。
     */
    fun clampBlockedCommandAngle(
        commandDeg: Float,
        solvedDeg: Float,
        blockedDirection: Int,
        continuous: Boolean,
        maxAdvanceDeg: Float = 10.0f,
    ): Float {
        if (blockedDirection == 0 || !commandDeg.isFinite() || !solvedDeg.isFinite()) return commandDeg
        val lead = if (continuous) wrapDegrees(commandDeg - solvedDeg) else commandDeg - solvedDeg
        if (blockedDirection > 0 && lead > maxAdvanceDeg) {
            return commandDeg - (lead - maxAdvanceDeg)
        }
        if (blockedDirection < 0 && lead < -maxAdvanceDeg) {
            return commandDeg - (lead + maxAdvanceDeg)
        }
        return commandDeg
    }
}
