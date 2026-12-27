package com.atsuishio.superbwarfare.entity.vehicle.utils

import net.minecraft.util.Mth

/*
 * Pure gun laying arithmetic, shared by the server's per-tick aiming and the client's per-frame
 * prediction so both settle on the same angles. Angles are degrees relative to the hull with the
 * signs of `turretYRot` (yaw) and `turretXRot` (pitch, positive lowers the muzzle).
 */

/** One lay of the main gun. */
data class GunAngles(val yawDeg: Float, val pitchDeg: Float)

/** Commanded travel limits. A yaw range wider than one turn means a continuous turret. */
internal data class GunLayLimits(
    val minYawDeg: Float,
    val maxYawDeg: Float,
    val minPitchDeg: Float,
    val maxPitchDeg: Float,
)

/** Largest change one aiming call may make on each axis, and the pitch loop gain. */
internal data class GunLayStep(val yawDeg: Float, val pitchDeg: Float, val pitchGain: Float) {
    /** The same traverse rates applied for [factor] times as long. */
    fun scaled(factor: Float) = copy(yawDeg = yawDeg * factor, pitchDeg = pitchDeg * factor)
}

/**
 * One aiming step toward a target. Both errors are `barrel angle - target angle` measured with
 * `getYRotFromVector` / `getXRotFromVector` after the sign flip aiming uses: the yaw error is then
 * `current - goal` in `turretYRot` terms, and the pitch error `goal - current` in `turretXRot` terms.
 */
internal fun stepGunLay(
    current: GunAngles,
    yawErrorDeg: Float,
    pitchErrorDeg: Float,
    step: GunLayStep,
    limits: GunLayLimits,
): GunAngles = GunAngles(
    yawDeg = Mth.clamp(
        current.yawDeg - Mth.clamp(yawErrorDeg, -step.yawDeg, step.yawDeg),
        limits.minYawDeg,
        limits.maxYawDeg,
    ),
    pitchDeg = Mth.clamp(
        current.pitchDeg + Mth.clamp(step.pitchGain * pitchErrorDeg, -step.pitchDeg, step.pitchDeg),
        limits.minPitchDeg,
        limits.maxPitchDeg,
    ),
)

/**
 * Keeps a predicted lay honest against the mount the server solved.
 *
 * The prediction may lead the mount by at most [leadDeg] on each axis, so a mount that does not
 * follow cannot be hidden. A blocked direction is `+1` or `-1` (the way the mount cannot move) or
 * `0`: no lead is allowed into a block, while moving away from it stays immediate.
 */
internal fun reconcileGunLay(
    predicted: GunAngles,
    mount: GunAngles,
    yawBlockedDirection: Int,
    pitchBlockedDirection: Int,
    leadDeg: Float,
    goal: GunAngles? = null,
    previous: GunAngles = predicted,
    continuousYaw: Boolean = true,
): GunAngles {
    fun axis(value: Float, solved: Float, target: Float?, from: Float, blocked: Int, continuous: Boolean): Float {
        val ahead = if (continuous) Mth.wrapDegrees(value - solved) else value - solved
        var allowed = Mth.clamp(ahead, -leadDeg, leadDeg)
        if (blocked != 0 && allowed * blocked > 0f) allowed = 0f
        // Adjust the unwrapped value, so a continuous turret keeps its turn count.
        val corrected = value - ahead + allowed
        if (blocked != 0 || target == null) return corrected
        // A late snapshot from the previous swing may be well beyond the current goal.
        // Preserve pullback toward a lagging mount, but never pull the display past the goal.
        val remaining = if (continuous) Mth.wrapDegrees(target - from) else target - from
        val end = from + remaining
        return when {
            remaining > 0f -> minOf(corrected, end)
            remaining < 0f -> maxOf(corrected, end)
            else -> end
        }
    }
    return GunAngles(
        yawDeg = axis(predicted.yawDeg, mount.yawDeg, goal?.yawDeg, previous.yawDeg, yawBlockedDirection, continuousYaw),
        pitchDeg = axis(predicted.pitchDeg, mount.pitchDeg, goal?.pitchDeg, previous.pitchDeg, pitchBlockedDirection, false),
    )
}

/** The same wrap the entity tick applies to `turretYRot`, which stays in (-360, 360]. */
internal fun wrapGunYaw(yawDeg: Float): Float {
    var wrapped = yawDeg
    while (wrapped > 360f) wrapped -= 720f
    while (wrapped <= -360f) wrapped += 720f
    return wrapped
}
