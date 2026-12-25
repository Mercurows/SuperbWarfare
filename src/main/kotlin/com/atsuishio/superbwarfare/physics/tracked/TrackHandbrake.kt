package com.atsuishio.superbwarfare.physics.tracked

import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelSide
import kotlin.math.abs
import kotlin.math.exp

internal class TrackHandbrake {
    private var engaged = false
    private var inside: WheelSide? = null
    private var slide = 0.0

    fun update(dt: Double, brake: Boolean, steer: Double, speed: Double, supported: Boolean) {
        engaged = brake
        // Brake selection follows the keys immediately, even with the engine off.
        inside = when {
            !brake -> null
            steer > .05 -> WheelSide.LEFT
            steer < -.05 -> WheelSide.RIGHT
            else -> null
        }
        val target = if (inside != null && supported) ((abs(speed) - 3.0) / 5.0).coerceIn(0.0, 1.0) else 0.0
        val response = if (target > slide) .055 else .16
        slide += (target - slide) * (1.0 - exp(-dt / response))
        if (slide < .001) slide = 0.0
    }

    fun locked(side: WheelSide) = engaged && (inside == null || side == inside)
    /** 当前是否在转向侧启用了单边手刹（而非直线制动）。 */
    val steeringEngaged: Boolean get() = inside != null

    // Let the ends scrub sideways while the middle still resists a broadside slide.
    fun lateralGrip(station: Double) = (1.0 - slide * (.55 + .35 * abs(station).coerceAtMost(1.0))).toFloat()
    fun lateralDamping() = 1.0 - .85 * slide
}
