package com.atsuishio.superbwarfare.physics.ground

import org.joml.Vector3d
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** Targets constrain surface slip, not chassis speed. The motor's force budget still determines acceleration. */
internal object GroundRolling {
    /** Reserve part of the tyre friction circle for steering instead of saturating the driven axle. */
    fun corneringShare(speed: Double, steer: Double, wheelbase: Double, gravity: Double): Double {
        val lateral = speed * speed * abs(tan(steer)) / wheelbase.coerceAtLeast(0.1)
        val used = (lateral / gravity).coerceAtMost(0.9)
        return sqrt(1.0 - used * used)
    }

    fun motorTarget(road: Double, demand: Double, dt: Double, acceleration: Double): Double {
        val lead = acceleration * dt + 0.14 + min(0.65, abs(road) * 0.035)
        return demand.coerceIn(road - lead, road + lead)
    }

    /** Keep the inner track braking and the outer track pulling even at cruise, including coasting turns. */
    fun trackCenter(road: Double, demand: Double, turn: Double, dt: Double, acceleration: Double): Double {
        val straight = motorTarget(road, demand, dt, acceleration)
        if (abs(turn) < 0.01) return straight
        if (demand == 0.0 && abs(road) < 0.25) return 0.0
        val lead = 0.45 * abs(turn)
        return straight.coerceIn(road - lead, road + lead)
    }

    fun parkingBrake(driverSeated: Boolean, debugDriveActive: Boolean) = !driverSeated && !debugDriveActive

    /** Resist translation at the centre of mass without opposing the yaw of a pivot turn. */
    fun lateralAcceleration(slip: Double, support: Double, gravity: Double): Double {
        val limit = 0.8 * gravity * support.coerceIn(0.0, 1.0)
        return (-slip * 7.0).coerceIn(-limit, limit)
    }

    /** End stations have the greatest yaw lever arm and must scrub sideways during skid steering. */
    fun trackLateralScale(station: Double, steering: Double, speed: Double = 0.0): Float {
        val end = abs(station).coerceAtMost(1.0)
        val scrub = 1.0 - 0.9 * (1.0 - end) * (1.0 - end)
        val turning = (abs(steering) * 3.0).coerceAtMost(1.0)
        val moving = ((abs(speed) - 0.5) / 4.5).coerceIn(0.0, 1.0)
        // Keep end scrub for pivot turns but retain much more side grip at road speed.
        return (1.0 + 0.4 * moving - (0.94 - 0.12 * moving) * scrub * turning).toFloat()
    }
}

/** Project the solved hub displacement onto its rolling direction. Suspension and lateral slide do not roll a tyre. */
internal class HubOdometer {
    private val previous = Vector3d()
    private val tangent = Vector3d()
    private var ready = false

    fun advance(x: Double, y: Double, z: Double, forward: Vector3d, left: Vector3d, steer: Double): Double {
        val c = cos(steer)
        val s = sin(steer)
        val tx = forward.x * c + left.x * s
        val ty = forward.y * c + left.y * s
        val tz = forward.z * c + left.z * s
        val distance = if (ready) 0.5 * ((x - previous.x) * (tx + tangent.x) +
            (y - previous.y) * (ty + tangent.y) + (z - previous.z) * (tz + tangent.z)) else 0.0
        previous.set(x, y, z)
        tangent.set(tx, ty, tz)
        ready = true
        return distance.takeIf { it.isFinite() } ?: 0.0
    }
}
