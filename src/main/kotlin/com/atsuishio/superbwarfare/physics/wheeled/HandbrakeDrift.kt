package com.atsuishio.superbwarfare.physics.wheeled

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sign

/** Per-chassis grip transfer while the driver locks the wheels in a turn. */
internal class HandbrakeDrift {
    private var slide = 0.0

    fun update(dt: Double, braking: Boolean, speed: Double, steering: Double, support: Double) {
        val target = if (braking) {
            smooth(3.0, 8.0, abs(speed)) * smooth(.08, .75, abs(steering)) * smooth(.1, .6, support)
        } else 0.0
        val response = if (target > slide) .055 else .16
        slide += (target - slide) * (1.0 - exp(-dt / response))
        if (slide < .001) slide = 0.0
    }

    // Retain the steered axles' guiding force on both two- and multi-axle vehicles.
    fun lateralScale(steered: Boolean): Float = if (steered) 1.35f else (1.35 - 1.15 * slide).toFloat()

    // Locked tyres should still slide along the road while the tail swings out.
    fun brakingScale(): Float = (1.0 - .30 * slide).toFloat()

    /** Limited yaw assist in rad/s². Back off as the body turns across its travel direction. */
    fun yawAcceleration(speed: Double, lateral: Double, steering: Double, yawRate: Double): Double {
        if (slide == 0.0 || abs(speed) <= 3.0) return 0.0
        val angleFade = 1.0 - smooth(.40, .90, abs(lateral / speed))
        val target = speed.sign * steering * 1.25 * angleFade
        return ((target - yawRate) * 6.0).coerceIn(-4.0, 4.0) * slide
    }

    private fun smooth(low: Double, high: Double, value: Double): Double {
        val t = ((value - low) / (high - low)).coerceIn(0.0, 1.0)
        return t * t * (3.0 - 2.0 * t)
    }
}
