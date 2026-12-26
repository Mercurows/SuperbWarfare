package com.atsuishio.superbwarfare.physics.ground

import com.atsuishio.superbwarfare.compat.movingplatform.BodySupport
import com.jme3.bullet.joints.motors.MotorParam
import com.jme3.bullet.joints.motors.RotationMotor
import net.minecraft.world.phys.Vec3
import org.joml.Vector3d
import kotlin.math.*

/** Zero relative roll velocity without the angle discontinuity of a fixed limit at ±π.
 * The solver supplies only the required impulse. Normal drive reinstates the torque cap on release. */
internal fun RotationMotor.lockWheel() {
    set(MotorParam.TargetVelocity, 0f)
    set(MotorParam.MaxMotorForce, 1e9f)
}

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

    /** Opposite track forces can cancel during a pivot. Brake or launch the centre independently. */
    fun trackTransitionAcceleration(config: GroundDriveConfig, drive: GroundDriveOutput,
                                    speed: Double, yawSpeed: Double, steerInput: Double): Double {
        if (drive.driveForceN <= 0.0 || drive.pivotSpeedMps <= 0.0) return 0.0
        if (drive.effectiveThrottle == 0.0) {
            val turn = min(abs(steerInput), abs(drive.steering))
            val brake = min(config.brakePower, 0.65 * config.gravity) * turn
            return (-speed * 5.0).coerceIn(-brake, brake)
        }
        // Use measured turning speed so releasing steering and pressing throttle together also works.
        val pivot = (abs(yawSpeed) / config.pivotSpeedMps).coerceAtMost(1.0)
        val launch = (1.0 - abs(speed) / config.pivotSpeedMps).coerceIn(0.0, 1.0)
        val push = config.acceleration * drive.effectiveThrottle * pivot * launch
        val error = drive.targetSpeedMps - speed
        return if (error * push > 0.0) push.coerceIn(-abs(error) * 4.0, abs(error) * 4.0) else 0.0
    }

    /** Convert yaw error to an equivalent acceleration at the track centreline. */
    fun trackTurnAcceleration(target: Double, measured: Double, gravity: Double): Double {
        // When the hull is already turning faster than requested, brake the
        // excess yaw instead of waiting for lateral scrub to dissipate it.
        if (target == 0.0 || (target * measured > 0.0 && abs(measured) > abs(target))) {
            val brake = 0.8 * gravity
            return ((target - measured) * 12.0).coerceIn(-brake, brake)
        }
        val limit = min(0.55 * gravity, abs(target) * 4.0)
        return ((target - measured) * 4.0).coerceIn(-limit, limit)
    }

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
    var lateralDistance = 0.0
        private set
    private val previous = Vector3d()
    private val tangent = Vector3d()
    private var ready = false

    fun advance(x: Double, y: Double, z: Double, forward: Vector3d, left: Vector3d, steer: Double,
                support: BodySupport? = null): Double {
        if (support?.changedSurface == true) ready = false
        if (ready && support?.onDeck == true) {
            val shifted = support.transport(Vec3(previous.x, previous.y, previous.z))
            if (shifted == null) ready = false else previous.set(shifted.x, shifted.y, shifted.z)
        }
        val c = cos(steer)
        val s = sin(steer)
        val tx = forward.x * c + left.x * s
        val ty = forward.y * c + left.y * s
        val tz = forward.z * c + left.z * s
        // Project sideways in the steered wheel frame, not the chassis frame.
        lateralDistance = if (ready) (x - previous.x) * (left.x * c - forward.x * s) +
            (y - previous.y) * (left.y * c - forward.y * s) +
            (z - previous.z) * (left.z * c - forward.z * s) else 0.0
        val distance = if (ready) 0.5 * ((x - previous.x) * (tx + tangent.x) +
            (y - previous.y) * (ty + tangent.y) + (z - previous.z) * (tz + tangent.z)) else 0.0
        previous.set(x, y, z)
        tangent.set(tx, ty, tz)
        ready = true
        return distance.takeIf { it.isFinite() } ?: 0.0
    }
}
