package com.atsuishio.superbwarfare.physics.ground

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign

/** Arcade step assist, shared by both ground drivetrains. Run once per physics step per vehicle. */
internal class GroundStepAssist {
    data class Effort(val pitch: Double, val lift: Double, val push: Double)

    private var direction = 0.0
    private var contactTime = 0.0
    private var blockedTime = 0.0
    private val recovery = GroundSpeedRecovery()

    fun step(
        dt: Double, throttle: Double, speedLimit: Double, face: Double, supported: Boolean,
        noseY: Double, pitchRate: Double, horizontalSpeed: Double, verticalSpeed: Double,
        ramp: RampClearance? = null, unevenContact: Boolean = false,
        steering: Double = 0.0, gravity: Double = 9.81,
    ): Effort? {
        val dir = throttle.sign
        if (dir != direction || abs(throttle) < 0.01) {
            direction = dir
            contactTime = 0.0
            blockedTime = 0.0
        }
        val speed = horizontalSpeed * dir
        val grade = noseY * dir
        val demand = (abs(throttle) * 4.0).coerceAtMost(1.0)
        val limit = abs(speedLimit)
        val preview = if (ramp?.continuous == true) ramp.strength else 0.0
        val riseScale = ramp?.riseScale ?: 1.0
        val touching = supported && (face > 0.1 || preview > 0.0)
        val rough = touching || unevenContact || abs(verticalSpeed) > 0.8 || abs(pitchRate) > 0.32
        val restore = recovery.step(dt, throttle, limit, speed, grade, supported, rough, steering, gravity,
            risingTerrain = ramp != null)
        if (abs(throttle) < 0.01) return null
        val approachSpeed = recovery.approachSpeed
        contactTime = if (touching) 0.12 else max(0.0, contactTime - dt)
        // A single curb at speed needs very little help. Build extra torque only while stuck.
        blockedTime = if (touching && speed < 2.5 && verticalSpeed < 1.0) {
            min(0.35, blockedTime + dt)
        } else max(0.0, blockedTime - dt * 3.0)
        if (!supported || grade > 0.88 || grade < -0.40) return null
        if (contactTime <= 0.0) return if (restore > 0.0) Effort(0.0, 0.0, dir * restore) else null

        if (ramp != null && ramp.continuous && preview > 0.0) {
            // Follow the measured gap. As the rear reaches the crest, transfer support
            // aft instead of continuing to pitch the leading end into the air.
            val pitchRateTarget = ((ramp.leading - ramp.trailing) * 1.15).coerceIn(-0.95, 1.35) * riseScale
            val noseLimit = ((0.78 - grade) / 0.18).coerceIn(0.0, 1.0)
            val pitch = ((min(pitchRateTarget, 1.35 * noseLimit) - pitchRate * dir) * 0.70)
                .coerceIn(-0.58, 0.74)
            val travel = min(limit, max(6.0 * demand, approachSpeed))
            val horizontalTarget = travel * kotlin.math.sqrt(1.0 - grade * grade)
            val climbSpeed = (min(travel, max(0.0, speed)) * grade + 1.65 * preview * riseScale).coerceIn(0.0, 5.0)
            val lift = (0.52 * (climbSpeed - verticalSpeed)).coerceIn(0.0, 0.72) * riseScale
            val push = ((horizontalTarget - speed) * 0.55).coerceIn(0.0, 1.05)
            val strength = demand * preview
            return Effort(-dir * pitch * strength, lift * strength, dir * max(restore, push * strength))
        }

        val stalled = (blockedTime / 0.35) * ((2.5 - speed) / 1.5).coerceIn(0.0, 1.0)
        val rate = pitchRate * dir
        val target = 0.22 * riseScale + 0.49 * stalled
        val desiredRate = if (touching) ((target - grade) * 3.0).coerceIn(0.0, 0.48 + 0.5 * stalled) else 0.0
        val pitch = ((desiredRate - rate) * 0.65).coerceIn(-0.48, 0.14 + 0.42 * stalled)
        val rise = (1.0 - verticalSpeed / (1.15 + .45 * stalled)).coerceIn(0.0, 1.0)
        val strength = demand * contactTime / 0.12
        // After the edge only horizontal recovery and pitch damping may continue.
        val torque = if (pitch <= 0.0) pitch else if (touching) pitch * rise else 0.0
        val lift = if (touching) (0.075 * riseScale + 0.625 * stalled) * rise else 0.0
        val travel = min(limit, max(4.0 * demand, approachSpeed))
        val horizontalTarget = travel * kotlin.math.sqrt(1.0 - grade * grade)
        val push = if (touching) ((horizontalTarget - speed) * 0.38).coerceIn(0.0, 0.85) else 0.0
        return Effort(-dir * torque * strength, lift * strength, dir * max(restore, push * strength))
    }
}
