package com.atsuishio.superbwarfare.entity.vehicle.utils

import org.joml.Vector3dc
import kotlin.math.sqrt

/** Bounds render-frame compensation without requiring the client to match the current server tick. */
object VehicleShotPoseValidation {
    fun isPlausible(
        position: Vector3dc,
        direction: Vector3dc,
        expectedPosition: Vector3dc,
        expectedDirection: Vector3dc,
        vehiclePosition: Vector3dc,
        speed: Double,
    ): Boolean {
        if (!position.isFinite || !direction.isFinite || !expectedPosition.isFinite ||
            !expectedDirection.isFinite || !vehiclePosition.isFinite || !speed.isFinite() || speed < 0.0
        ) return false
        val lengthSquared = direction.lengthSquared()
        val expectedLengthSquared = expectedDirection.lengthSquared()
        if (lengthSquared !in 0.25..4.0 || !expectedLengthSquared.isFinite() || expectedLengthSquared < 1e-12) return false

        // Allow a rotating muzzle to move around the hull and up to four ticks of translation.
        // The hard translation cap prevents a bogus origin arbitrarily far from this vehicle.
        val radius = 4.0 + 2.0 * expectedPosition.distance(vehiclePosition) + (speed * 4.0).coerceAtMost(16.0)
        if (position.distanceSquared(expectedPosition) > radius * radius) return false
        // Reject reverse/sideways forged aim while allowing substantial interpolation/latency error.
        return direction.dot(expectedDirection) / (sqrt(lengthSquared) * sqrt(expectedLengthSquared)) >= 0.5
    }
}
