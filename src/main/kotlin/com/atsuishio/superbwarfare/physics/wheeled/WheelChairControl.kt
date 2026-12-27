package com.atsuishio.superbwarfare.physics.wheeled

import com.jme3.math.Vector3f
import net.minecraft.world.phys.Vec3
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max

/** A jump consumes one solved support contact, not the generic (possibly floating) grounded flag. */
internal class WheelChairControl {
    /** Minecraft head yaw is clockwise. Physics positive yaw turns +Z towards +X. */
    fun gazeRate(headDegrees: Double, forwardX: Double, forwardZ: Double): Double {
        val error = Math.IEEEremainder(-Math.toRadians(headDegrees) - atan2(forwardX, forwardZ), 2 * Math.PI)
        if (kotlin.math.abs(error) < .008) return 0.0
        // Original chair closed 40% of the remaining angle per tick, capped at 5 degrees.
        val limit = Math.toRadians(100.0)
        return (error * 8.0).coerceIn(-limit, limit)
    }

    fun gazeSteer(rate: Double, speed: Double, wheelbase: Double): Double {
        val angle = atan2(rate * wheelbase, max(1.0, kotlin.math.abs(speed)))
        return if (speed < -.1) -angle else angle
    }

    private var touching = false
    private var turnLean = 0.0
    private var pendingJump: Vec3? = null
    var hullContact = false

    // Count server ticks on the same support signal that authorizes a jump.
    @Synchronized fun tickJumpCooldown(remaining: Int): Int =
        if (remaining > 0 && touching && pendingJump == null) remaining - 1 else remaining

    companion object {
        /** Fade the table's differential turn into normal steering as it starts rolling. */
        fun tablePivotRate(steer: Double, throttle: Double, speed: Double): Double {
            if (throttle != 0.0) return 0.0
            val share = ((1.0 - speed) / .75).coerceIn(0.0, 1.0)
            return steer * Math.toRadians(90.0) * share
        }

        fun launch(vertical: Double, horizontal: Double, yawDegrees: Double, forward: Int, left: Int): Vec3 {
            val yaw = Math.toRadians(yawDegrees)
            val scale = horizontal / max(1.0, hypot(forward.toDouble(), left.toDouble()))
            val c = kotlin.math.cos(yaw)
            val s = kotlin.math.sin(yaw)
            return Vec3((left * c - forward * s) * scale, vertical, (forward * c + left * s) * scale)
        }

        /** Horizontal delta in m/s. Redirect fast launches without adding speed or clipping momentum. */
        fun airCorrection(yaw: Double, forward: Int, left: Int, vx: Double, vz: Double, dt: Double): Vec3 {
            if (forward == 0 && left == 0) return Vec3.ZERO
            val input = launch(0.0, 5.2 * dt, yaw, forward, left)
            val x = vx + input.x
            val z = vz + input.z
            val limit = max(4.5, hypot(vx, vz))
            val scale = limit / max(limit, hypot(x, z))
            return Vec3(x * scale - vx, 0.0, z * scale - vz)
        }
    }

    fun requestJump(speed: Double) = requestJump(Vec3(0.0, speed, 0.0))

    @Synchronized fun requestJump(jump: Vec3): Boolean {
        if (!touching || pendingJump != null || !jump.x.isFinite() || !jump.z.isFinite() ||
            !jump.y.isFinite() || jump.y <= 0.0) return false
        pendingJump = jump
        return true
    }

    @Synchronized fun takeJump(): Vec3? {
        val jump = pendingJump ?: return null
        pendingJump = null
        touching = false
        return jump
    }

    @Synchronized fun afterSolve(wheelContact: Boolean) {
        touching = wheelContact || hullContact
        hullContact = false
    }

    @Synchronized fun reset() {
        clearTurnLean()
        touching = false
        hullContact = false
        pendingJump = null
    }

    fun clearTurnLean() { turnLean = 0.0 }

    /** Signed lateral acceleration v × yaw rate. A forward left turn lifts the left side. */
    fun updateTurnLean(speed: Double, yawRate: Double, gravity: Double, dt: Double) {
        if (!touching) return clearTurnLean()
        val lateralG = (speed * yawRate / gravity).coerceIn(-1.0, 1.0)
        val target = lateralG * Math.toRadians(12.0)
        turnLean += (target - turnLean) * (1.0 - exp(-dt / .09))
    }

    /** +X is left. A positive left key lowers that side by rotating about -Z. */
    fun leanAcceleration(input: Double, angle: Double, rate: Double): Double {
        val limit = Math.toRadians(22.0)
        val target = (turnLean - input.coerceIn(-1.0, 1.0) * Math.toRadians(14.0)).coerceIn(-limit, limit)
        // Rigid wheels have to pivot the chair about the outside tyre against gravity.
        val gain = if (touching) 3.0 else 1.0
        return ((220.0 * (target - angle) - 25.0 * rate) * gain).coerceIn(-120.0, 120.0)
    }

    /** One tilt cone for pitch, roll and diagonal lean. No pose or velocity clamping. */
    fun balanceTorque(rollInput: Double?, left: Vec3, upY: Double, forward: Vec3, omega: Vec3,
                      inertiaX: Double, inertiaZ: Double, viewPitch: Double? = null): Vector3f {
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
        // Hand control back to the existing anti-tip response on steep or inverted poses.
        val manual = if (rollInput != null && tilt < Math.toRadians(40.0)) {
            val blend = ((Math.toRadians(40.0) - tilt) / Math.toRadians(12.0)).coerceAtMost(1.0)
            blend * leanAcceleration(rollInput, atan2(left.y, upY), roll)
        } else 0.0
        val damping = 4.5 + 9.0 * edge
        val airborneAim = viewPitch != null && upY > .25
        val ax = if (viewPitch != null && upY > .25) {
            val angle = atan2(-forward.y, hypot(forward.x, forward.z))
            val target = Math.toRadians(viewPitch.coerceIn(-45.0, 45.0))
            ((target - angle) * 100.0 - 20.0 * pitch).coerceIn(-65.0, 65.0)
        } else (x * restore - damping * pitch).coerceIn(-140.0, 140.0)
        val az = if (airborneAim) {
            (-80.0 * atan2(left.y, upY) - 18.0 * roll).coerceIn(-65.0, 65.0)
        } else (z * restore - damping * roll + manual).coerceIn(-140.0, 140.0)
        val world = left.scale(ax * inertiaX).add(forward.scale(az * inertiaZ))
        return Vector3f(world.x.toFloat(), world.y.toFloat(), world.z.toFloat())
    }
}
