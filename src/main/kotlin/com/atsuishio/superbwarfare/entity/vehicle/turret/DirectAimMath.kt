package com.atsuishio.superbwarfare.entity.vehicle.turret

import org.joml.Matrix4d
import org.joml.Vector3d

/** Direct-input motion math kept independent of the game runtime for regression tests. */
internal object DirectAimMath {
    /**
     * Unwrap the mouse-induced change separately from the existing local aiming error.
     * The latter includes hull/mount stabilization and may legitimately oppose the mouse.
     */
    fun yawLead(previousAimYaw: Float, currentAimYaw: Float, turretYaw: Float): Float =
        wrapDegrees(previousAimYaw - turretYaw) + wrapDegrees(currentAimYaw - previousAimYaw)

    data class Angles(val yaw: Float, val pitch: Float)

    /** Express the same world direction in a new mount frame, retaining continuous yaw. */
    fun rebase(previous: Matrix4d, current: Matrix4d, yaw: Float, pitch: Float, nearYaw: Float = yaw): Angles {
        val y = Math.toRadians(yaw.toDouble())
        val p = Math.toRadians(pitch.toDouble())
        val direction = Vector3d(Math.sin(y) * Math.cos(p), -Math.sin(p), Math.cos(y) * Math.cos(p))
        previous.transformDirection(direction)
        Matrix4d(current).invert().transformDirection(direction)
        direction.normalize()
        val horizontal = Math.hypot(direction.x, direction.z)
        val localYaw = if (horizontal > 1.0E-4) {
            nearYaw + wrapDegrees(Math.toDegrees(Math.atan2(direction.x, direction.z)).toFloat() - nearYaw)
        } else nearYaw
        return Angles(localYaw, Math.toDegrees(Math.atan2(-direction.y, horizontal)).toFloat())
    }

    data class Motion(val angles: Angles, val yawVelocity: Float, val pitchVelocity: Float)

    /** Stabilization and user inertia are transported separately, including roll/pitch. */
    fun stabilize(previous: Matrix4d?, current: Matrix4d, yaw: Float, pitch: Float,
                  yawVelocity: Float, pitchVelocity: Float): Motion {
        if (previous == null) return Motion(Angles(yaw, pitch), 0f, 0f)
        val stable = rebase(previous, current, yaw, pitch)
        val predicted = rebase(previous, current, yaw + yawVelocity, pitch + pitchVelocity, stable.yaw)
        return Motion(stable, wrapDegrees(predicted.yaw - stable.yaw), predicted.pitch - stable.pitch)
    }

    /** Compensation and user motion still share the physical motor slew budget. */
    fun limitSlew(previousYaw: Float, previousPitch: Float, yaw: Float, pitch: Float,
                  yawSpeed: Float, pitchSpeed: Float): Angles = Angles(
        previousYaw + wrapDegrees(yaw - previousYaw).coerceIn(-yawSpeed, yawSpeed),
        previousPitch + (pitch - previousPitch).coerceIn(-pitchSpeed, pitchSpeed)
    )

    fun moveTowardZero(current: Float, accel: Float): Float {
        if (!current.isFinite() || !accel.isFinite()) return 0f
        return if (current > 0f) maxOf(current - accel, 0f) else minOf(current + accel, 0f)
    }

    private fun wrapDegrees(value: Float): Float {
        val wrapped = value % 360f
        return when {
            wrapped >= 180f -> wrapped - 360f
            wrapped < -180f -> wrapped + 360f
            else -> wrapped
        }
    }
}

/** Coast in the release frame, never in the subsequently rotating hull/mount frame. */
internal class DirectAimCoast(
    rotation: Matrix4d,
    private var yaw: Float,
    private var pitch: Float,
    private var yawVelocity: Float,
    private var pitchVelocity: Float,
) {
    private val reference = Matrix4d(rotation)

    fun step(rotation: Matrix4d, nearYaw: Float, yawAccel: Float, pitchAccel: Float): DirectAimMath.Angles {
        yawVelocity = DirectAimMath.moveTowardZero(yawVelocity, yawAccel)
        pitchVelocity = DirectAimMath.moveTowardZero(pitchVelocity, pitchAccel)
        yaw += yawVelocity
        pitch += pitchVelocity
        return DirectAimMath.rebase(reference, rotation, yaw, pitch, nearYaw)
    }

    /** Cancel blocked CURRENT motor axes, not potentially rolled release-frame axes. */
    fun accept(rotation: Matrix4d, actualYaw: Float, actualPitch: Float) {
        val desired = DirectAimMath.rebase(reference, rotation, yaw, pitch, actualYaw)
        val blockedYaw = kotlin.math.abs(desired.yaw - actualYaw) > 0.001f
        val blockedPitch = kotlin.math.abs(desired.pitch - actualPitch) > 0.001f
        if (!blockedYaw && !blockedPitch) return
        val predicted = DirectAimMath.rebase(reference, rotation, yaw + yawVelocity, pitch + pitchVelocity, desired.yaw)
        yawVelocity = if (blockedYaw) 0f else predicted.yaw - desired.yaw
        pitchVelocity = if (blockedPitch) 0f else predicted.pitch - desired.pitch
        // Re-anchor only at an actual constraint: the unblocked motor keeps its easing,
        // and future mount movement cannot restart inertia on the blocked motor axis.
        reference.set(rotation)
        yaw = actualYaw
        pitch = actualPitch
    }
}
