package com.atsuishio.superbwarfare.physics

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp

/**
 * 船舶螺旋桨的运动学状态（仅物理线程写入）：
 * 油门为正时正转，倒车（油门为负）时反转；转速经一阶惯性平滑，
 * 换向时先减速到零再反向，停机后平滑降速到零。
 *
 * [phaseRad] 统一回绕到 `[0, 2π)`，[signedRpm] 保留方向，客户端据此推进渲染相位。
 */
internal class ShipPropellerSpin {
    /** 有向角速度，单位 rad/s。 */
    var omegaRadPerS: Double = 0.0
        private set

    /** 归一化到 `[-1, 1]` 的有向转速，倒车为负。 */
    val signedRpm: Float
        get() = (omegaRadPerS / MAX_VISUAL_OMEGA_RAD_PER_S).coerceIn(-1.0, 1.0).toFloat()

    /** 旋转相位，单位 rad，范围 `[0, 2π)`。 */
    var phaseRad: Double = 0.0
        private set

    /**
     * @param throttle 平滑油门，范围 `[-1, 1]`，负值表示倒车。
     * @param powered 发动机是否处于点火运转状态。
     * @param dt 物理步长（秒）。
     */
    fun step(throttle: Double, powered: Boolean, dt: Double) {
        if (!dt.isFinite() || dt <= 0.0) return
        val command = if (powered) throttle.coerceIn(-1.0, 1.0) else 0.0
        val targetOmega = when {
            !powered -> 0.0
            command > 0.0 -> IDLE_OMEGA_RAD_PER_S + command * MAX_OMEGA_RAD_PER_S
            command < 0.0 -> -IDLE_OMEGA_RAD_PER_S + command * MAX_OMEGA_RAD_PER_S
            // 空挡怠速仍缓慢正转。
            else -> IDLE_OMEGA_RAD_PER_S
        }
        omegaRadPerS += (targetOmega - omegaRadPerS) * (1.0 - exp(-RESPONSE_PER_S * dt))
        if (abs(omegaRadPerS) < 1.0e-6) omegaRadPerS = 0.0
        phaseRad = (phaseRad + omegaRadPerS * dt).mod(TURN)
    }

    /** 脱离物理世界时停转，但保留当前相位。 */
    fun stop() {
        omegaRadPerS = 0.0
    }

    companion object {
        const val MAX_OMEGA_RAD_PER_S = 18.0
        const val IDLE_OMEGA_RAD_PER_S = 0.2
        const val RESPONSE_PER_S = 8.0

        /** 满油门正转时的最大视觉角速度（rad/s）。 */
        const val MAX_VISUAL_OMEGA_RAD_PER_S = MAX_OMEGA_RAD_PER_S + IDLE_OMEGA_RAD_PER_S

        /** 客户端每个游戏刻（50 ms）按 `signedRpm` 推进的相位（rad）。 */
        const val CLIENT_TICK_RADIANS = (MAX_VISUAL_OMEGA_RAD_PER_S * 0.05).toFloat()

        private const val TURN = 2.0 * PI
    }
}
