package com.atsuishio.superbwarfare.physics.ground

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.sqrt

/** Remember the ground speed before a bump, independently of the much shorter pitch assist. */
internal class GroundSpeedRecovery {
    private var direction = 0.0
    private var remaining = 0.0
    private var airborne = 0.0
    private var climbTime = 0.0
    var approachSpeed = 0.0
        private set

    /** Forward thrust as a fraction of weight. Speed and grade are relative to the requested direction. */
    fun step(
        dt: Double, throttle: Double, limit: Double, speed: Double, grade: Double,
        supported: Boolean, rough: Boolean, steering: Double, gravity: Double,
        risingTerrain: Boolean = false,
    ): Double {
        val dir = throttle.sign
        if (dir != direction || abs(throttle) < 0.01) {
            direction = dir
            climbTime = 0.0
            remaining = 0.0
            airborne = 0.0
            approachSpeed = 0.0
        }
        if (abs(throttle) < 0.01 || dt <= 0.0) return 0.0

        if (!supported) {
            climbTime = max(0.0, climbTime - dt)
            airborne += dt
            if (airborne > 0.3) {
                remaining = 0.0
                approachSpeed = 0.0
            }
            return 0.0
        }
        val landed = airborne in 0.015..0.3
        airborne = 0.0
        // Spaced risers can disappear from the probe between axles. Bridge those gaps
        // only while the chassis still points uphill, never on level ground after the crest.
        climbTime = if (risingTerrain && grade > 0.04) 0.35 else max(0.0, climbTime - dt)
        val climb = min(1.0, climbTime / 0.18) * ((grade - 0.04) / 0.14).coerceIn(0.0, 1.0)
        remaining = if (rough || landed || climb > 0.0) 0.8 else max(0.0, remaining - dt)

        // Consecutive hits should not make the speed target ratchet down at every block.
        // Forget old speed promptly in turns and when the driver eases off.
        val turn = abs(steering).coerceIn(0.0, 1.0)
        val decay = if (remaining > 0.0) 0.08 + 4.0 * turn else 3.0
        approachSpeed = max(speed, approachSpeed - decay * dt).coerceIn(0.0, limit)
        if (remaining <= 0.0 || (speed < 0.5 && climb == 0.0) || grade !in -0.4..0.88) return 0.0

        // Restore only the missing horizontal component. Do not inject lift or push past the target.
        val horizontal = sqrt(1.0 - grade * grade)
        val target = approachSpeed * horizontal
        val deficit = (target - speed - 0.04).coerceAtLeast(0.0)
        val accel = deficit * (1.0 - exp(-9.0 * dt)) / dt
        val fade = min(1.0, remaining / 0.28)
        val restore = if (speed >= 0.5) min(1.1 + 0.4 * climb, accel / gravity) * fade else 0.0
        // A slow entry has little momentum to restore. Supply bounded acceleration toward
        // a fraction of the requested road speed without changing the pitch/lift controller.
        val cruise = min(11.0, 0.65 * limit) * horizontal
        val boost = climb * ((cruise - speed) * 2.5 / gravity).coerceIn(0.0, 0.65)
        return max(restore, boost) * abs(throttle) * (1.0 - 0.85 * turn)
    }
}
