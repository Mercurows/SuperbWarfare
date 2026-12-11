package com.atsuishio.superbwarfare.entity.vehicle.utils

/** Pure crush-response tuning; game vehicle mass is measured in tonnes. */
object VehicleCrushResponse {
    data class Response(val pressure: Double, val movementScale: Double, val damageScale: Double) {
        val pinned: Boolean get() = movementScale <= 0.0
    }

    fun evaluate(clearance: Double, requiredClearance: Double, mass: Double): Response {
        if (!clearance.isFinite() || !requiredClearance.isFinite() || requiredClearance <= 0.0 ||
            !mass.isFinite() || mass <= 0.0
        ) {
            return Response(0.0, 1.0, 0.0)
        }

        val compression = (1.0 - clearance.coerceAtLeast(0.0) / requiredClearance).coerceIn(0.0, 1.0)
        // The two mass scales retain an escape margin for light vehicles while making heavy ones dangerous.
        val weight = mass / (mass + 0.05) * (0.35 + 0.65 * mass / (mass + 5.0))
        val pressure = compression * weight
        val normalized = (pressure / 0.85).coerceIn(0.0, 1.0)
        val smooth = normalized * normalized * (3.0 - 2.0 * normalized)
        // Smoothstep may round to 1 just below the threshold: only actual saturation may pin.
        val boundedSmooth = if (normalized < 1.0) smooth.coerceIn(0.0, 0.9999999999999999) else 1.0
        return Response(pressure, 1.0 - boundedSmooth, boundedSmooth * boundedSmooth)
    }
}
