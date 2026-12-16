package com.atsuishio.superbwarfare.physics

import net.minecraft.util.Mth
import org.joml.Quaternionf
import kotlin.math.abs
import kotlin.math.cos

/**
 * Shared attitude and pose guards for ground vehicles:
 * 1. Detects real external entity pose edits without gimbal-lock false positives on overturned hulls.
 * 2. Computes chassis uprightness and hysteresis overturn state uniformly for tracked and wheeled trees.
 */
internal object VehiclePoseGuard {
    data class EulerPose(val yawDeg: Float, val pitchDeg: Float, val rollDeg: Float)

    private const val EXTERNAL_ROTATION_THRESHOLD_DEG = 7.5f
    private const val EXTERNAL_ROTATION_GIMBAL_THRESHOLD_DEG = 12.0
    private const val GIMBAL_PITCH_LIMIT_DEG = 80.0f

    /** Local +Y axis projected onto world +Y: +1 upright, 0 sideways, -1 upside down. */
    fun chassisUpY(rotation: Quaternionf): Float =
        1.0f - 2.0f * (rotation.x * rotation.x + rotation.z * rotation.z)

    /** Hysteresis overturn state: enters when tilt > ~75 deg, exits once recovered past ~63 deg. */
    fun nextOverturned(wasOverturned: Boolean, upY: Double): Boolean =
        if (wasOverturned) upY < OVERTURN_EXIT_UP_Y else upY < OVERTURN_ENTER_UP_Y

    const val OVERTURN_ENTER_UP_Y = 0.25
    const val OVERTURN_EXIT_UP_Y = 0.45

    fun externallyRotated(entity: Quaternionf, applied: Quaternionf): Boolean =
        abs(entity.dot(applied)) < cos(Math.toRadians(7.5).toFloat())

    fun externallyRotatedEuler(current: EulerPose, applied: EulerPose): Boolean {
        val componentsWithinThreshold =
            abs(Mth.wrapDegrees(current.yawDeg - applied.yawDeg)) <= EXTERNAL_ROTATION_THRESHOLD_DEG &&
                abs(Mth.wrapDegrees(current.pitchDeg - applied.pitchDeg)) <= EXTERNAL_ROTATION_THRESHOLD_DEG &&
                abs(Mth.wrapDegrees(current.rollDeg - applied.rollDeg)) <= EXTERNAL_ROTATION_THRESHOLD_DEG
        if (componentsWithinThreshold) return false
        if (abs(current.pitchDeg) > GIMBAL_PITCH_LIMIT_DEG || abs(applied.pitchDeg) > GIMBAL_PITCH_LIMIT_DEG) {
            val qCurrent = quaternionFromEuler(current)
            val qApplied = quaternionFromEuler(applied)
            return abs(qCurrent.dot(qApplied)) < cos(Math.toRadians(EXTERNAL_ROTATION_GIMBAL_THRESHOLD_DEG).toFloat())
        }
        return true
    }

    /**
     * Compares [current] Euler angles against the authoritative applied [appliedRotation] quaternion as well
     * as [appliedEuler] so gimbal-lock Euler wraparounds at ±90° pitch or ±180° roll never reset a looping aircraft.
     */
    fun externallyRotatedWithQuaternion(
        current: EulerPose,
        appliedEuler: EulerPose,
        appliedRotation: Quaternionf?,
    ): Boolean {
        if (!externallyRotatedEuler(current, appliedEuler)) return false
        if (appliedRotation == null || !appliedRotation.isFinite) return true
        val qCurrent = quaternionFromEuler(current)
        return abs(qCurrent.dot(appliedRotation)) < cos(Math.toRadians(EXTERNAL_ROTATION_GIMBAL_THRESHOLD_DEG).toFloat())
    }

    private fun quaternionFromEuler(pose: EulerPose): Quaternionf = Quaternionf().rotationYXZ(
        Math.toRadians(-pose.yawDeg.toDouble()).toFloat(),
        Math.toRadians(pose.pitchDeg.toDouble()).toFloat(),
        Math.toRadians(pose.rollDeg.toDouble()).toFloat(),
    ).normalize()
}
