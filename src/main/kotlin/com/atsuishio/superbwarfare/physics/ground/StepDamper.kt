package com.atsuishio.superbwarfare.physics.ground

import com.jme3.bullet.joints.New6Dof
import kotlin.math.abs

/** Per-wheel damping on stair impacts. Positive travel is compression from loaded ride height. */
internal class StepDamper {
    private var previousM = Double.NaN
    private var remainingS = 0.0
    private var appliedScale = 1.0

    fun apply(joint: New6Dof, suspension: ResolvedCornerSuspension?, travelM: Float, dt: Double, onSteps: Boolean) {
        if (suspension == null || suspension.rigid) return
        val scale = step(travelM.toDouble(), suspension.limitUpM, dt, onSteps,
            suspension.extraReboundDampingNsPerM / suspension.baseDampingNsPerM)
        if (scale == appliedScale || (scale != 1.0 && abs(scale - appliedScale) < 0.01)) return
        joint.setDamping(1, (suspension.baseDampingNsPerM * scale).toFloat(), false)
        appliedScale = scale
    }

    fun step(travelM: Double, limitUpM: Double, dt: Double, onSteps: Boolean, extraRebound: Double): Double {
        val velocity = (travelM - previousM) / dt
        previousM = travelM
        // Keep damping the last rebound even when the probe has already cleared the crest.
        remainingS = if (onSteps) 0.16 else (remainingS - dt).coerceAtLeast(0.0)
        if (remainingS == 0.0 || !velocity.isFinite()) return 1.0
        val impact = ((abs(velocity) - 0.08) / 0.72).coerceIn(0.0, 1.0) * (remainingS / 0.08).coerceAtMost(1.0)
        if (velocity > 0.0) {
            // Leave room to brake the wheel before it hits the hard stop.
            val room = ((limitUpM - travelM - velocity * dt) / (0.4 * limitUpM)).coerceIn(0.0, 1.0)
            return 1.0 - 0.42 * impact * room
        }
        // Resist spring kick, then let the wheel extend freely to follow the terrain.
        val compressed = (travelM / (0.3 * limitUpM)).coerceIn(0.0, 1.0)
        return 1.0 + extraRebound.coerceIn(0.45, 0.7) * impact * compressed
    }
}
