package com.atsuishio.superbwarfare.data.gun

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** 载具 @ray 的服务端事件配置；时间单位为 tick，与 LaserEffect 的视觉寿命无关。 */
@Serializable
data class RayInfo(
    @SerialName("Mode") val mode: String = "Instant",
    @SerialName("Duration") val duration: Int = 1,
    @SerialName("Interval") val interval: Int = 1,
    @SerialName("Impact") val impact: String = "Default",
) {
    fun bounded(): RayInfo {
        val life = duration.coerceIn(1, 200)
        return copy(
            mode = if (mode.trim().equals("Sustained", true)) "Sustained" else "Instant",
            duration = life,
            interval = interval.coerceIn(1, life),
            impact = when (impact.trim().lowercase()) {
                "blast" -> "Blast"
                "arc" -> "Arc"
                "static" -> "Static"
                else -> "Default"
            },
        )
    }
}
