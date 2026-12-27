package com.atsuishio.superbwarfare.physics.tracked

import kotlin.math.min

/** A zero contact target opposes motion without driving the hull. Limit the impulse, not the velocity. */
internal class TrackedServiceBrake {
    private var pressure = 0.0

    fun step(braking: Boolean, speedMps: Double, dt: Double, massKg: Double, decelMps2: Double): Double {
        if (!braking) {
            pressure = 0.0
            return 0.0
        }
        // Build hydraulic pressure over 0.32 s. Keep static holding torque on a stopped slope.
        pressure = if (speedMps < 0.15) 1.0 else min(1.0, pressure + dt / 0.32)
        return 0.5 * massKg * decelMps2 * (0.15 + 0.85 * pressure) * dt
    }
}
