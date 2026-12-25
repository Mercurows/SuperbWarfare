package com.atsuishio.superbwarfare.physics.ground

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sign

/**
 * Signed visual tread travel for one driven tyre or one continuous belt. The contact
 * solver limits motor lead to protect traction, so its axle speed alone cannot describe
 * an unloaded drivetrain. Never feed this extra travel back into contact forces.
 */
internal class DriveSpin {
    private var stalledSeconds = 0.0
    private var speed = 0.0
    private var slip = 0.0
    private var airborneSeconds = 0.0
    var slipGain = 0f
        private set

    fun advance(dt: Double, grounded: Boolean, roadDistance: Double, axleSpeed: Double,
                drive: GroundDriveOutput?, differential: Double = 0.0, locked: Boolean = false): Double {
        slipGain = 0f
        if (locked) {
            stalledSeconds = 0.0
            airborneSeconds = 0.0
            slip = 0.0
            speed = 0.0
            return 0.0
        }
        if (dt <= 0.0 || !dt.isFinite()) return 0.0
        val road = if (grounded) roadDistance / dt else 0.0
        val axle = if (axleSpeed.isFinite()) axleSpeed else road
        val target = if (drive != null && !drive.reversingBrake && !drive.flooded)
            drive.targetSpeedMps + differential else 0.0
        val direction = target.sign
        val rev = drive?.engineRev ?: 0.0
        val throttle = drive?.effectiveThrottle ?: 0.0
        // Target carries the signed throttle and gear ratio. Rev also includes
        // engine load, which can be nearly zero with all driven wheels airborne.
        val free = target * (0.75 + 0.25 * rev)
        if (!grounded) {
            airborneSeconds += dt
            // Bridge brief contact gaps on rough ground before revving up.
            if (airborneSeconds < 0.035) return speed * dt
            stalledSeconds = 0.0
            val goal = if (abs(target) > 0.01 && free * direction > axle * direction) free else axle
            val response = if (target == 0.0) 0.20 else 0.095
            speed += (goal - speed) * (1.0 - exp(-dt / response))
            return speed * dt
        }

        if (airborneSeconds >= 0.035) slip = speed - road
        airborneSeconds = 0.0
        // Require sustained low progress so an ordinary launch or a single stair
        // contact never looks like a burnout. Reversing and braking clear the timer.
        val blocked = abs(throttle) > 0.35 && target * throttle > 0.0 &&
            abs(road) < 1.0 && abs(target) > 1.5
        stalledSeconds = when {
            blocked -> minOf(0.5, stalledSeconds + dt)
            abs(throttle) < 0.01 -> 0.0
            else -> max(0.0, stalledSeconds - dt * 3.0)
        }
        val stalled = ((stalledSeconds - 0.22) / 0.28).coerceIn(0.0, 1.0)
        val scrub = abs(free) * (0.24 + 0.42 * rev) * stalled * (1.0 - abs(road)).coerceIn(0.0, 1.0)
        val measured = ((axle - road) * direction - 0.35).coerceIn(0.0, abs(target))
        val desired = direction * max(scrub, measured * 0.65)
        slip += (desired - slip) * (1.0 - exp(-dt / 0.065))
        // Legacy RunningGearSpin mix: only powered contact slip feeds the skid loop.
        if (abs(target) > 0.01) {
            slipGain = ((slip * direction - 0.15) / 2.5).coerceIn(0.0, 1.0).toFloat()
        }
        if (abs(slip) < 1e-4) slip = 0.0
        speed = road + slip
        return roadDistance + slip * dt
    }
}
