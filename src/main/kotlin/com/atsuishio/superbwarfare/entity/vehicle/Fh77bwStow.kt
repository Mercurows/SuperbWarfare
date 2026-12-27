package com.atsuishio.superbwarfare.entity.vehicle

import kotlin.math.abs

/** Travel cradle interlock. All angles are relative to the mount, never the horizon. */
internal class Fh77bwStow {
    var returning = false
        private set
    var lowering = false
        private set
    private var seatedTicks = 0
    private var releaseTicks = 0

    fun updateLock(manned: Boolean, moving: Boolean, locked: Boolean, yaw: Float, pitch: Float): Boolean {
        if (manned || locked) {
            returning = false
            lowering = false
            seatedTicks = 0
            releaseTicks = if (manned && locked) releaseTicks + 1 else 0
            return locked && releaseTicks < 10
        }
        releaseTicks = 0
        // Finish even if the driver momentarily releases the throttle.
        returning = returning || moving
        if (!returning) return false
        // Allow small servo errors while descending, but lift again if knocked out of line.
        lowering = abs(yaw) <= (if (lowering) 2f else 0.5f)
        seatedTicks = if (abs(yaw) <= 0.5f && abs(pitch) <= 0.5f) seatedTicks + 1 else 0
        return seatedTicks >= 3
    }

    fun clearance(yaw: Float): Float = when {
        lowering -> 0f
        returning -> 10f * ((25f - abs(yaw)) * 0.15f).coerceIn(0f, 1f)
        else -> 10f * ((18f - abs(yaw)) * 0.4f).coerceIn(0f, 1f)
    }
}
