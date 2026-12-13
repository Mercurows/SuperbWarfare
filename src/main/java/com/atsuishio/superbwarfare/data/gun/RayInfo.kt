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
    @SerialName("Shape") val shape: String = "Circle",
    @SerialName("Width") val width: Double = 0.0,
    @SerialName("Height") val height: Double? = null,
    @SerialName("Rotation") val rotation: Double = 0.0,
    @SerialName("CompensatePlayers") val compensatePlayers: Boolean = true,
) {
    fun bounded(): RayInfo {
        val life = duration.coerceIn(1, 200)
        return copy(
            mode = if (mode.trim().equals("Sustained", true)) "Sustained" else "Instant",
            duration = life,
            interval = interval.coerceIn(1, life),
            shape = if (shape.trim().equals("Rectangle", true)) "Rectangle" else "Circle",
            width = if (width.isFinite() && width > 0.0) width.coerceIn(0.001, 16.0) else 0.0,
            height = height?.let { if (it.isFinite()) it.coerceIn(0.001, 16.0) else 0.001 },
            rotation = if (rotation.isFinite()) rotation % 360.0 else 0.0,
            impact = when (impact.trim().lowercase()) {
                "blast" -> "Blast"
                "arc" -> "Arc"
                "static" -> "Static"
                else -> "Default"
            },
        )
    }
}
