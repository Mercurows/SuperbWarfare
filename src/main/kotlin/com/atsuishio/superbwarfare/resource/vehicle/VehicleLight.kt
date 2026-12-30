package com.atsuishio.superbwarfare.resource.vehicle

import com.atsuishio.superbwarfare.data.ModColor
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.cos

@Serializable
data class LightCone @JvmOverloads constructor(
    @SerialName("OuterAngle") val outerAngle: Float = 40f,
    @SerialName("InnerAngle") val innerAngle: Float = 24f,
    @SerialName("Beam") val beam: Boolean = true,
) {
    init {
        require(outerAngle in 1f..170f && innerAngle in 0f..(outerAngle - 0.1f)) { "Invalid cone angles" }
    }

    fun outerCos(): Float = cos(Math.toRadians(outerAngle * 0.5)).toFloat()
    fun innerCos(): Float = cos(Math.toRadians(innerAngle * 0.5)).toFloat()
}

@Serializable
data class LightBlink @JvmOverloads constructor(
    @SerialName("PeriodTicks") val periodTicks: Int = 20,
    @SerialName("OnTicks") val onTicks: Int = 10,
    @SerialName("PhaseTicks") val phaseTicks: Int = 0,
) {
    init {
        require(periodTicks in 8..1200 && onTicks in 1 until periodTicks) { "Invalid blink timing" }
    }

    fun factor(time: Long, antiFlash: Boolean): Float = when {
        antiFlash -> onTicks.toFloat() / periodTicks
        Math.floorMod(time + phaseTicks, periodTicks) < onTicks -> 1f
        else -> 0f
    }
}

@Serializable
data class VehicleLight @JvmOverloads constructor(
    @SerialName("Id") val id: String,
    @SerialName("Bone") val bone: String,
    @SerialName("Color") val color: ModColor = ModColor(0xFFFFFF),
    @SerialName("Range") val range: Float = 16f,
    @SerialName("Intensity") val intensity: Float = 1f,
    @SerialName("Shape") val shape: Shape = Shape.SPOT,
    @SerialName("Cone") val cone: LightCone? = null,
    @SerialName("Trigger") val trigger: Trigger = Trigger.MANUAL,
    @SerialName("RequireManual") val requireManual: Boolean = false,
    @SerialName("Blink") val blink: LightBlink? = null,
) {
    @Serializable
    enum class Shape {
        @SerialName("Spot")
        SPOT,

        @SerialName("Point")
        POINT,
    }

    @Serializable
    enum class Trigger {
        @SerialName("Manual")
        MANUAL,

        @SerialName("Reverse")
        REVERSE,

        @SerialName("Brake")
        BRAKE,

        @SerialName("Left")
        LEFT,

        @SerialName("Right")
        RIGHT,

        @SerialName("Always")
        ALWAYS,

        @SerialName("Script")
        SCRIPT,
    }

    init {
        require(ID.matches(id) && bone.isNotBlank()) { "Invalid Id or Bone" }
        require(range in 1f..256f && intensity in 0f..100f) { "Invalid Range or Intensity" }
    }

    fun colorRgb(): Int = color.get() and 0xFFFFFF

    companion object {
        private val ID = Regex("[a-z0-9_][a-z0-9_.-]{0,63}")
    }
}
