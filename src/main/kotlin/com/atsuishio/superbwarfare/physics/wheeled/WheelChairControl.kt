package com.atsuishio.superbwarfare.physics.wheeled

import com.jme3.math.Vector3f
import com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainSurface
import net.minecraft.world.phys.Vec3
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

/** A jump consumes one solved support contact, not the generic (possibly floating) grounded flag. */
internal class WheelChairControl {
    private var touching = false
    private var pendingSpeed = 0.0
    var hullContact = false

    @Synchronized fun requestJump(speed: Double): Boolean {
        if (!touching || pendingSpeed > 0.0 || !speed.isFinite() || speed <= 0.0) return false
        pendingSpeed = speed
        return true
    }

    @Synchronized fun takeJump(): Double {
        val speed = pendingSpeed
        pendingSpeed = 0.0
        if (speed > 0.0) touching = false
        return speed
    }

    @Synchronized fun afterSolve(wheelContact: Boolean) {
        touching = wheelContact || hullContact
        hullContact = false
    }

    @Synchronized fun reset() {
        touching = false
        hullContact = false
        pendingSpeed = 0.0
    }

    /** One tilt cone for pitch, roll and diagonal lean. No pose or velocity clamping. */
    fun balanceTorque(rollInput: Double, left: Vec3, upY: Double, forward: Vec3, omega: Vec3,
                      inertiaX: Double, inertiaZ: Double): Vector3f {
        val sinTilt = hypot(forward.y, left.y)
        val tilt = atan2(sinTilt, upY)
        // Local components of up × worldUp. Roll out of the upside-down singularity.
        val x = if (sinTilt > 1e-5) forward.y / sinTilt else 0.0
        val z = if (sinTilt > 1e-5) -left.y / sinTilt else if (upY < 0.0) 1.0 else 0.0
        val pitch = omega.dot(left) - omega.y * left.y
        val roll = omega.dot(forward) - omega.y * forward.y
        val outward = max(0.0, -x * pitch - z * roll)
        // Gentle near vertical. Progressively brake outward motion before 60°;
        // beyond it, keep pushing inward without snapping back after an impact.
        val edge = ((tilt - Math.toRadians(40.0)) / Math.toRadians(20.0)).coerceIn(0.0, 1.5)
        val gentleRestore = (5.0 / 3.0) * tilt
        val restore = (gentleRestore + 56.0 * edge * edge + 22.0 * edge * outward).coerceAtMost(125.0)
        val manual = rollInput * (if (touching) 10.0 else 32.0)
        val damping = 4.5 + 9.0 * edge
        val ax = (x * restore - damping * pitch).coerceIn(-140.0, 140.0)
        val az = (z * restore - damping * roll + manual).coerceIn(-140.0, 140.0)
        val world = left.scale(ax * inertiaX).add(forward.scale(az * inertiaZ))
        return Vector3f(world.x.toFloat(), world.y.toFloat(), world.z.toFloat())
    }

    // Right steer is negative yaw. Keep the same world turn direction in reverse.
    fun gazeYawRate(steering: Double, speed: Double, airborne: Boolean): Double {
        val rate = -steering * (3.1 / (1.0 + 0.075 * speed))
        return if (airborne) rate * 0.85 else rate
    }

    /** Minimum vertical speed for a small caster. Keep the guard inside the tyre so
     * ordinary contacts, including those on a banked wheel, still carry the load. */
    fun casterFloorSpeed(surface: TrackedTerrainSurface, center: Vec3, velocity: Vec3, axleY: Double,
                         radius: Double, halfWidth: Double, dt: Double): Double? {
        val extent = sqrt(radius * radius * (1.0 - axleY * axleY).coerceAtLeast(0.0) +
            halfWidth * halfWidth * axleY * axleY)
        val clearance = extent * 0.72
        val next = center.add(velocity.scale(dt))
        val floor = surface.supportHeightAt(center.x, center.z, center.y - clearance, center.y + radius * 1.5)
        if (floor != null) {
            // A corner already buried in the mesh must be able to rise, never be pulled down.
            return ((floor + clearance - center.y) * 0.25 / dt).coerceAtMost(1.2)
        }
        if (velocity.y >= 0.0) return null
        val landing = surface.supportHeightAt(next.x, next.z, next.y - clearance, center.y) ?: return null
        return ((landing + clearance - center.y) / dt).coerceAtMost(0.0)
    }
}
