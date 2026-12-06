package com.atsuishio.superbwarfare.entity.vehicle.utils

import kotlin.math.*

/**
 * Stateless fixed-wing flight director. Distances are blocks, time is ticks, angles are radians.
 * Body convention: Ry(-yaw) Rx(pitch) Rz(bank); positive pitch is nose DOWN.
 * Called BEFORE aircraftEngine samples its force axes, with the previous post-gravity velocity.
 * No world/entity dependencies: the same controller can be exercised in a headless simulator.
 */
object AircraftLoiterController {
    data class State(
        val x: Double, val y: Double, val z: Double,
        val vx: Double, val vy: Double, val vz: Double,
        val yaw: Double, val pitch: Double, val bank: Double,
        val power: Double,
        val motion: Motion = Motion(),
    )

    data class Config(
        val centerX: Double, val altitude: Double, val centerZ: Double, val radius: Double,
        val gravity: Double = 0.06,
        val liftSpeed: Double = 1.0, val resistance: Double = 1.0, val speedRate: Double = 1.0,
        val yawSpeed: Double = 1.0, val pitchSpeed: Double = 1.0, val rollSpeed: Double = 1.0,
        val clampPitchDegrees: Double = 514.0, val clampRollDegrees: Double = 514.0,
        val damageMultiplier: Double = 1.0,
        val allowPotentialConversion: Boolean = true,
        val powerIncrement: Double = 1.0, val powerDecrement: Double = 1.0,
        val attitudeRampTicks: Double = 8.0,
    )

    /** Applied angular velocities (rad/tick) and last measured velocity-course for servo lag compensation.
     * Carried through real and forecast flight alike; NaN course means a freshly reset history.
     */
    data class Motion(val yawRate: Double = 0.0, val pitchRate: Double = 0.0, val bankRate: Double = 0.0,
        val course: Double = Double.NaN)

    data class Command(val yaw: Double, val pitch: Double, val bank: Double, val power: Double,
        val motion: Motion = Motion()) {
        fun applyTo(state: State): State = state.copy(yaw = yaw, pitch = pitch, bank = bank,
            power = power.toFloat().toDouble(), motion = motion)
    }

    private const val CLIMB_RATIO = 0.2
    private const val VERTICAL_GAIN = 0.08

    fun wrap(angle: Double): Double = atan2(sin(angle), cos(angle))

    /** Acceleration-bounded angular servo. Static steps accelerate, cruise, then ease into the target.
     * A moving/reversing target may cause a small inertial overshoot; never snap the angle/rate to it.
     * Bank remains noncyclic: recover through level rather than the inverted +/-pi seam.
     */
    fun inertialAngle(current: Double, target: Double, previousRate: Double, rateDegrees: Double,
        rampTicks: Double = 8.0, cyclic: Boolean = false): Double {
        val limit = Math.toRadians(rateDegrees.coerceAtLeast(0.0))
        if (limit == 0.0) return current
        val ramp = rampTicks.coerceAtLeast(1.0)
        val error = if (cyclic) wrap(target - current) else target - current
        val desiredRate = (error / ramp).coerceIn(-limit, limit)
        val rate = previousRate.coerceIn(-limit, limit)
        val nextRate = (rate + (desiredRate - rate).coerceIn(-limit / ramp, limit / ramp)).coerceIn(-limit, limit)
        return current + nextRate
    }

    /** Same powered-airborne W/boost and S increments as aircraftEngine, not a fast AI actuator.
     * Boost multiplies Increment by 1.6, NOT the throttle step after integration; use Float order too.
     */
    fun throttle(current: Double, target: Double, c: Config): Double {
        val up = (0.006f * (c.powerIncrement.coerceAtLeast(0.0).toFloat() * if (target > 1.0) 1.6f else 1f)).toDouble()
        val down = (0.006f * c.powerDecrement.coerceAtLeast(0.0).toFloat()).toDouble()
        return current + (target.coerceIn(0.0, 3.0) - current).coerceIn(-down, up)
    }

    /** Terrain avoidance retains the ORIGINAL lateral orbit guidance; only climb/power are overridden. */
    fun step(s: State, c: Config, avoidance: AircraftTerrainAvoidance.Guidance? = null): Command {
        val speed = hypot(s.vx, s.vz).coerceAtLeast(0.1)
        val course = if (hypot(s.vx, s.vz) > 0.01) atan2(-s.vx, s.vz) else s.yaw
        val dx = s.x - c.centerX
        val dz = s.z - c.centerZ
        val distance = hypot(dx, dz)
        val radius = c.radius.coerceAtLeast(16.0)
        // The circle centre has no radial bearing. Choose the current course as the escape radial.
        val ex = if (distance > 1.0E-6) dx / distance else -sin(course)
        val ez = if (distance > 1.0E-6) dz / distance else cos(course)
        val tx = ez
        val tz = -ex
        val bankLimit = Math.toRadians(min(35.0, c.clampRollDegrees.coerceAtLeast(0.0)))
        // A slow-roll airframe cannot track a 60-tick capture field through large bank reversals.
        // Scale the navigation horizon to its roll authority, not the actuator's physical limits.
        val turnHorizon = max(60.0, bankLimit / Math.toRadians(c.rollSpeed.coerceAtLeast(0.01)) +
            c.attitudeRampTicks.coerceAtLeast(1.0))
        val lookAhead = maxOf(40.0, speed * turnHorizon, radius * 0.25)
        val k = (distance - radius) / lookAhead
        val desiredCourse = atan2(-(tx - k * ex), tz - k * ez)
        val radialVelocity = s.vx * ex + s.vz * ez
        val tangentVelocity = s.vx * tx + s.vz * tz
        // Derivative of the smooth vector-field bearing along the actual velocity (curvature FF).
        val bearingRate = -tangentVelocity / maxOf(distance, radius * 0.1, 1.0) -
            radialVelocity / (lookAhead * (1.0 + k * k))
        val turnRate = bearingRate + wrap(desiredCourse - course) / turnHorizon
        // Lead the measured turning course by the servo's time constant. Without this feed-forward,
        // an 8-tick heading lag creates persistent outward thrust and saturates bank on small circles.
        // This is the SAME lateral director in both modes, based on real velocity, never escape course.
        val yawLimit = Math.toRadians(c.yawSpeed.coerceAtLeast(0.0))
        val measuredTurn = if (s.motion.course.isFinite()) wrap(course - s.motion.course).coerceIn(-yawLimit, yawLimit) else 0.0
        val yawTarget = course + measuredTurn * c.attitudeRampTicks.coerceAtLeast(1.0)
        val yaw = inertialAngle(s.yaw, yawTarget, s.motion.yawRate, c.yawSpeed, c.attitudeRampTicks, cyclic = true)

        // A nominal 20-degree support margin, derived from the game's L(v), not real-world g.
        val support = c.gravity.coerceAtLeast(0.0) /
            (cos(Math.toRadians(20.0)) * 0.008 * c.liftSpeed.coerceAtLeast(0.01))
        val referenceSpeed = (8.0 - 2.0 * sqrt((16.0 - support).coerceAtLeast(0.0))).coerceIn(1.0, 6.0)
        // Airspeed, not altitude, owns the throttle. Raising the nose at low power loses both.
        val powerTarget = if (avoidance != null) 2.0 else (0.9 + 1.5 * (referenceSpeed - speed)).coerceIn(0.7, 2.0)
        val power = throttle(s.power, powerTarget, c)

        // Invert actual lateral lift/projection/thrust. atan(a/g) alone drifts badly when lift changes.
        val nx = -cos(course)
        val nz = -sin(course)
        val lateralTarget = speed * turnRate
        var bankLo = -bankLimit
        var bankHi = bankLimit
        repeat(18) {
            val mid = (bankLo + bankHi) * 0.5
            val predicted = predictVelocity(s, c, yaw, s.pitch, mid, power)
            if (predicted.x * nx + predicted.z * nz < lateralTarget) bankLo = mid else bankHi = mid
        }
        // Climb shares lift with the SAME orbit turn, rather than opening a straight escape leg.
        val bank = inertialAngle(s.bank, (bankLo + bankHi) * 0.5, s.motion.bankRate, c.rollSpeed, c.attitudeRampTicks)
        val desiredVy = if (avoidance != null) {
            // Absolute clearance, NOT a blend against the old loiter altitude. Never request descent
            // before the tail has passed, including temporary clear/unknown scans and thick walls.
            ((avoidance.clearanceAltitude - s.y) * 0.08).coerceIn(0.0, speed * 0.6)
        } else ((c.altitude - s.y) * 0.025).coerceIn(-speed * CLIMB_RATIO, speed * CLIMB_RATIO)
        val nextVy = s.vy + (if (avoidance != null) 0.12 else VERTICAL_GAIN) * (desiredVy - s.vy)
        val pitchLimit = Math.toRadians(min(if (avoidance != null) 40.0 else 20.0, c.clampPitchDegrees.coerceAtLeast(0.0)))
        val pitchTarget = if (avoidance != null) {
            // Wider angles are nonmonotonic. Solve the desired attitude first, then let the same
            // inertial servo accelerate/brake toward it; never bypass the servo for an emergency.
            var bestPitch = -pitchLimit
            var bestError = Double.POSITIVE_INFINITY
            fun errorAt(candidate: Double): Double {
                val error = abs(predictVelocity(s, c, yaw, candidate, bank, power).y - nextVy)
                if (error < bestError - 1E-10 || (abs(error - bestError) <= 1E-10 && abs(candidate - s.pitch) < abs(bestPitch - s.pitch))) {
                    bestError = error
                    bestPitch = candidate
                }
                return error
            }
            repeat(33) { errorAt(-pitchLimit + 2.0 * pitchLimit * it / 32.0) }
            val interval = 2.0 * pitchLimit / 32.0
            var left = max(-pitchLimit, bestPitch - interval)
            var right = min(pitchLimit, bestPitch + interval)
            repeat(18) {
                val a = left + (right - left) / 3.0
                val b = right - (right - left) / 3.0
                if (errorAt(a) < errorAt(b)) right = b else left = a
            }
            bestPitch
        } else {
            var lo = -pitchLimit
            var hi = pitchLimit
            repeat(20) {
                val mid = (lo + hi) * 0.5
                if (predictVelocity(s, c, yaw, mid, bank, power).y > nextVy) lo = mid else hi = mid
            }
            (lo + hi) * 0.5
        }
        val pitch = inertialAngle(s.pitch, pitchTarget, s.motion.pitchRate, c.pitchSpeed, c.attitudeRampTicks)
        return Command(yaw, pitch, bank, power, Motion(wrap(yaw - s.yaw), pitch - s.pitch, bank - s.bank, course))
    }

    /**
     * Healthy, occupied, airborne aircraftEngine translation with keys/flaps released.
     * Includes drag, forward projection, lift, thrust, vd and ONE gravity. The automatic branch
     * explicitly disables the manual liftOffset heuristic and keeps flap inputs at zero.
     * Keep in sync with VehicleEngineUtils.aircraftEngine; unlike real aerodynamics lift is ~speed,
     * not speed squared. A real-world g*tan(bank) trim law alone cannot hold altitude in this engine.
     */
    data class Velocity(val x: Double, val y: Double, val z: Double)

    fun predictVelocity(s: State, c: Config, yaw: Double, pitch: Double, bank: Double, power: Double): Velocity {
        val sy = sin(yaw)
        val cy = cos(yaw)
        val sp = sin(pitch)
        val cp = cos(pitch)
        val sb = sin(bank)
        val cb = cos(bank)
        val fx = -sy * cp
        val fy = -sp
        val fz = cy * cp
        val ux = -cy * sb - sy * sp * cb
        val uy = cp * cb
        val uz = -sy * sb + cy * sp * cb
        val speed = sqrt(s.vx * s.vx + s.vy * s.vy + s.vz * s.vz)
        val dot = s.vx * fx + s.vy * fy + s.vz * fz
        val normalizedDot = if (speed >= 1.0E-4) dot / speed else 0.0
        // aircraftEngine stores this damping as Float.
        val damping = (0.96 - 0.0017 * c.resistance * speed * speed -
            0.00001 * (1.0 - abs(normalizedDot.toFloat()))).coerceIn(0.01, 0.99).toFloat().toDouble()
        var vx = (s.vx + 0.04 * abs(dot) * fx) * damping
        var vy = (s.vy + 0.04 * abs(dot) * fy) * damping
        var vz = (s.vz + 0.04 * abs(dot) * fz) * damping
        val dampedSpeed = sqrt(vx * vx + vy * vy + vz * vz)
        val upDot = if (dampedSpeed >= 1.0E-4) (vx * ux + vy * uy + vz * uz) / dampedSpeed else 0.0
        val lift = (1f - abs(upDot.toFloat())) * speed * 0.008 * c.liftSpeed *
            (4.0 - 0.25 * abs(dot.toFloat())).coerceIn(1.0, 4.0)
        val thrust = 0.047 * power * c.damageMultiplier * c.speedRate
        vx += lift * ux + thrust * fx
        vy += lift * uy + thrust * fy
        vz += lift * uz + thrust * fz
        val vd = -0.05 * (vx * ux + vy * uy + vz * uz)
        if (c.allowPotentialConversion && vd > 0.05 && abs(pitch) < Math.toRadians(25.0)) {
            vx += vd * fx
            vy += vd * fy
            vz += vd * fz
        }
        return Velocity(vx, vy - c.gravity, vz)
    }
}
