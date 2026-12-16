package com.atsuishio.superbwarfare.physics.tracked

import kotlin.math.max
import kotlin.math.pow

/** Backward-Euler linearization of the authored passive force at this solve.
 * Positive coordinate/rate compresses the suspension; the wheel impulse is
 * negative. Force bounds apply to the spring/damper, independently of the
 * mechanical travel stops.
 */
internal object TrackedImplicitSuspension {
    data class Row(val targetMps: Float, val compliance: Float, val maxImpulseNs: Float)

    fun row(s: CompiledSuspension, travel: Double, rate: Double, dt: Double): Row {
        require(travel.isFinite() && rate.isFinite() && dt.isFinite() && dt > 0)
        val q = travel.coerceIn(-s.travelDown, s.travelUp)
        val start = s.travelUp * s.bumpStopStart.coerceIn(0.0, .99)
        val span = max(s.travelUp - start, 1e-4)
        val t = ((q - start) / span).coerceIn(0.0, 1.0)
        val headroom = max(0.0, s.maxForceN - s.stiffnessNPerM * s.travelUp)
        val exponent = max(1.0, s.bumpStopExponent)
        val force = s.stiffnessNPerM * q + headroom * t.pow(exponent)
        val tangent = s.stiffnessNPerM + if (q > start) headroom * exponent * t.pow(exponent - 1) / span else 0.0
        val damping = if (rate >= 0) s.compressionDampingNsPerM else s.reboundDampingNsPerM
        if (q <= start && q == travel) {
            // Preserve the production spring's arithmetic below the bump band.
            // Adding independent stops must not perturb an unchanged loaded
            // spring through different float-rounding of its RHS.
            val k = s.stiffnessNPerM.toFloat(); val c = damping.toFloat(); val h = dt.toFloat()
            val denominator = c + h * k
            return Row(-k * travel.toFloat() / denominator, 1 / (h * denominator), (h * s.maxForceN).toFloat())
        }
        val denominator = damping + dt * tangent
        return Row((-force / denominator).toFloat(), (1 / (dt * denominator)).toFloat(), (dt * s.maxForceN).toFloat())
    }

    /** Integral of the same spring/bump law, including constant force outside
     * the travel window. Stops are separate unilateral mechanical constraints.
     */
    fun energy(s: CompiledSuspension, travel: Double): Double {
        val q = travel.coerceIn(-s.travelDown, s.travelUp)
        val start = s.travelUp * s.bumpStopStart.coerceIn(0.0, .99)
        val span = max(s.travelUp - start, 1e-4)
        val t = ((q - start) / span).coerceIn(0.0, 1.0)
        val headroom = max(0.0, s.maxForceN - s.stiffnessNPerM * s.travelUp)
        val exponent = max(1.0, s.bumpStopExponent)
        val potential = .5 * s.stiffnessNPerM * q * q + headroom * span * t.pow(exponent + 1) / (exponent + 1)
        val endForce = s.stiffnessNPerM * q + headroom * t.pow(exponent)
        return potential + endForce * (travel - q)
    }
}
