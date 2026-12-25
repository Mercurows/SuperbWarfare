package com.atsuishio.superbwarfare.physics.ground

/**
 * 冷启动倒计时。倒计时期间引擎尚未完成启动（[GroundEngine.running] 为 false），
 * 因此模块不会向驱动控制器输入动力。
 */
internal class EngineStartupClock {
    var active = false
        private set

    private var remainingTicks = 0

    fun begin(ticks: Int) {
        remainingTicks = ticks.coerceAtLeast(0)
        active = true
    }

    fun cancel() {
        active = false
        remainingTicks = 0
    }

    /** 消耗一个游戏 tick；返回 true 表示恰好在本 tick 完成启动。 */
    fun tick(): Boolean {
        if (!active) return false
        remainingTicks--
        if (remainingTicks > 0) return false
        active = false
        remainingTicks = 0
        return true
    }
}
