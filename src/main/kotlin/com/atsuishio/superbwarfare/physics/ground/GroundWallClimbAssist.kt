package com.atsuishio.superbwarfare.physics.ground

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign

/**
 * 车体/车轮顶住墙面时的辅助抬头力矩。
 *
 * 与 [GroundStepAssist] 的台阶辅助独立：这里不要求 `stepContact` 台阶信号，只要真实接触面在
 * 前进方向有水平法线（[wallFacing] > 0，含被车体先碰到的阶角），且车辆持续向墙内挤、实际轮速
 * 仍在向驱动方向旋转，就按引擎驱动力给出抬头（倒车时为抬尾）力矩。
 */
internal class GroundWallClimbAssist {
    private var direction = 0.0
    private var pressedSeconds = 0.0

    fun reset() {
        direction = 0.0
        pressedSeconds = 0.0
    }

    /**
     * 返回与 [GroundStepAssist.Effort.pitch] 同约定的无量纲抬头力矩系数
     * （最终扭矩 = 系数 × `weightN × arm`；负值绕车辆右轴产生抬头）。
     */
    fun step(
        dt: Double,
        throttle: Double,
        forwardSpeedMps: Double,
        noseY: Double,
        pitchRate: Double,
        driveForceN: Double,
        weightN: Double,
        supported: Boolean,
        wallFacing: Double,
        wheelTreadMps: Double,
        reversingBrake: Boolean = false,
    ): Double {
        if (!dt.isFinite() || dt <= 0.0) return 0.0
        val dir = if (throttle.isFinite() && abs(throttle) >= 0.02) throttle.sign else 0.0
        if (dir == 0.0) {
            reset()
            return 0.0
        }
        if (direction != dir) {
            direction = dir
            pressedSeconds = 0.0
        }

        val wall = if (wallFacing.isFinite()) wallFacing.coerceIn(0.0, 1.0) else 0.0
        val speed = if (forwardSpeedMps.isFinite()) forwardSpeedMps * dir else Double.POSITIVE_INFINITY
        val tread = if (wheelTreadMps.isFinite()) wheelTreadMps * dir else 0.0
        val engine = if (driveForceN.isFinite()) driveForceN.coerceAtLeast(0.0) else 0.0
        val weight = if (weightN.isFinite() && weightN > 1.0e-6) weightN else 1.0

        // 轮子必须真的在向驱动方向旋转；空转、被刹车锁死或倒转时不抬。
        val pushing = supported && !reversingBrake && wall > 0.10 && engine > 0.0 &&
            tread > 0.05 && speed < BLOCKED_SPEED_MPS
        if (!pushing) {
            pressedSeconds = max(0.0, pressedSeconds - dt * 3.0)
            return 0.0
        }

        pressedSeconds = min(1.0, pressedSeconds + dt)
        val ramp = ((pressedSeconds - 0.06) / 0.30).coerceIn(0.0, 1.0)
        if (ramp <= 0.0) return 0.0

        val blocked = ((BLOCKED_SPEED_MPS - speed) / BLOCKED_SPEED_MPS).coerceIn(0.0, 1.0)
        val spin = ((tread - 0.05) / 2.0).coerceIn(0.0, 1.0)
        val incline = ((0.62 - noseY * dir) / 0.32).coerceIn(0.0, 1.0)
        // pitchRate 为正表示车头正在上扬；已经抬头时不再叠加，让前轮有机会落到台上。
        val rate = (1.0 - pitchRate * dir / 0.85).coerceIn(0.0, 1.0)
        // 以引擎驱动力为预算，但最多按约半个 g 计，避免低挡位扭矩或轻车直接翻过去。
        val engineBudget = (engine / weight).coerceIn(0.0, 0.85)

        return -dir * engineBudget * 2.85 * wall * blocked * spin * ramp * incline * rate
    }

    private companion object {
        const val BLOCKED_SPEED_MPS = 1.5
    }
}
