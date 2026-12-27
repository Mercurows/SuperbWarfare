package com.atsuishio.superbwarfare.physics.turret

import kotlin.math.IEEErem
import kotlin.math.PI
import kotlin.math.abs

/**
 * Bullet `New6Dof`（`btGeneric6DofSpring2Constraint`）原生位置伺服的速度前馈工具。
 *
 * Bullet 伺服在速度和力矩充足时，每物理步按有效 `ERP` 消除当前位置误差，因此跟踪变化中的目标角
 * 时天然存在约 `1 / ERP` 步的稳态滞后。本工具在不退出原生伺服模式（保持 `setServoEnabled(true)`）
 * 的前提下，按预期单步目标变化量将 `ServoTarget` 提前 `1 / ERP` 步，既抵消跟踪滞后，
 * 又完整保留原生伺服的限速、限力、停靠与休眠语义。
 *
 * 所有位置与位移均使用关节原生单位（`rad` 或 `m`），与 Minecraft / Bullet 对象解耦。
 */
internal object ServoFeedforward {
    /**
     * 将 Spring2 位置误差修正比例（ERP）换算成从步首起算的提前步数。
     *
     * @param erp 本步有效的电机 ERP（未单独覆写 `MotorErp` 时取 `world.solverInfo.jointErp()`）
     * @return 提前步数 `1 / erp`；无效输入返回 `0f`
     */
    fun leadSteps(erp: Float): Float {
        if (!erp.isFinite() || erp <= 0f) return 0f
        val steps = 1f / erp
        return if (steps.isFinite() && steps > 0f) steps else 0f
    }

    /**
     * 按期望单步位移提前伺服目标。限速仅作用于前馈分量，实际出力上限由求解器按 `MaxMotorForce` 裁剪。
     * 上下限反序（`lower > upper`）代表连续自由轴；有限轴（`lower <= upper`）输入应已归到限位所在圈。
     *
     * @param position 本步步首参考位置
     * @param delta 期望单步位移（`rate * dt`）
     * @param maxStep 伺服每步最大位移（`maxSpeed * dt`，正数）
     * @param steps 从参考位置算起的提前步数
     * @param lower 行程下限
     * @param upper 行程上限
     * @return 限位后的前馈伺服目标；无有效前馈时原样返回 [position]
     */
    fun advance(
        position: Float,
        delta: Float,
        maxStep: Float,
        steps: Float,
        lower: Float,
        upper: Float,
    ): Float {
        if (!position.isFinite() || delta == 0f || !delta.isFinite() || !(maxStep > 0f) || !(steps > 0f)) {
            return position
        }
        val clampedDelta = delta.coerceIn(-maxStep, maxStep)
        val target = position + clampedDelta * steps
        if (!target.isFinite()) return position
        return if (lower <= upper) target.coerceIn(lower, upper) else target
    }

    /**
     * 从相邻两步离散采样目标估计单步位移并给出前馈伺服目标。当前目标已落在步末，因此提前量扣除 1 步。
     * 连续旋转轴按最短弧差分，有限轴沿行程差分；跨过整个伺服减速区的跳变仅做位置跟随，不外推。
     *
     * @param previous 上一步限位后的目标；首次接管时传 `Float.NaN`
     * @param current 本步限位后的目标
     * @param angular 是否为旋转轴
     * @param maxStep 伺服每步最大位移（正数）
     * @param leadSteps 从步首算起的提前步数
     * @param lower 行程下限
     * @param upper 行程上限
     */
    fun sampledTarget(
        previous: Float,
        current: Float,
        angular: Boolean,
        maxStep: Float,
        leadSteps: Float,
        lower: Float,
        upper: Float,
    ): Float {
        if (!previous.isFinite() || previous == current || leadSteps <= 1f) return current
        var delta = current - previous
        if (angular && lower > upper && abs(delta) > PI) {
            delta = delta.toDouble().IEEErem(2.0 * PI).toFloat()
        }
        if (abs(delta) > maxStep * leadSteps) return current
        return advance(current, delta, maxStep, leadSteps - 1f, lower, upper)
    }
}
