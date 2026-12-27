package com.atsuishio.superbwarfare.physics.ground

import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sign

/** Signed horizontal force as a fraction of weight. Only build it during sustained low progress. */
internal class GroundRecovery {
    private var stalled = 0.0
    private var direction = 0.0

    fun step(dt: Double, throttle: Double, speed: Double, target: Double, touching: Int,
             driven: Int, highCentered: Boolean, braking: Boolean): Double {
        val dir = throttle.sign
        val limit = min(3.5, abs(target) * .8)
        if (direction != dir) stalled = 0.0
        direction = dir
        // While crossing a narrow support the last rollers can lift off before the
        // opposite end lands. The underside must still be bearing on the terrain.
        if (braking || driven <= 0 || touching >= driven || (touching <= 0 && !highCentered) ||
            abs(throttle) < .1 || limit <= 0.0 || abs(speed) >= limit) {
            stalled = 0.0
            return 0.0
        }
        // Ordinary launches should clear crawl speed before the extra traction builds.
        stalled = if (abs(speed) < 1.2) min(.4, stalled + dt) else (stalled - dt).coerceAtLeast(0.0)
        val ramp = ((stalled - .08) / .32).coerceIn(0.0, 1.0)
        val missing = 1.0 - touching.toDouble() / driven
        val strength = if (highCentered) min(1.4, 2.4 * missing) else min(.95, 1.6 * missing)
        val fade = ((limit - abs(speed)) / (limit * .65)).coerceIn(0.0, 1.0)
        return throttle * ramp * strength * fade
    }
}
