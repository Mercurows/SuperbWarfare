package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.physics.ground.engineSpeedScale
import com.atsuishio.superbwarfare.physics.water.FluidSampleBuffer
import com.atsuishio.superbwarfare.physics.water.WaterDisplacement
import org.joml.Quaternionf
import org.joml.Vector3f
import kotlin.math.*

internal data class ShipHandling(
    val startMps: Double = 3.0, val fullMps: Double = 16.0,
    val lift: Double = 0.0, val pitchDeg: Double = 5.2, val bankDeg: Double = 8.0,
    val acceleration: Double = 8.0, val keelGrip: Double = 4.5, val sprint: Double = 1.3,
) {
    // At steady speed propeller thrust balances this drag curve.
    fun resistance(ratio: Double) = (.18 * ratio + .82 * ratio * abs(ratio)).coerceIn(-2.0, 2.0)

    fun planing(speed: Double): Double {
        val t = ((speed - startMps) / (fullMps - startMps)).coerceIn(0.0, 1.0)
        return t * t * (3.0 - 2.0 * t)
    }
}

/** Physics-thread only. Velocities are relative to the sampled current. */
internal class ShipHydrodynamics(private val plan: NativeShipPlan) {
    private val mass = plan.totalMassKg.toDouble()
    private val h = plan.handling
    private val height = max(plan.hullHalfExtents.y * 2, plan.designDraftM * 1.5)
    private val buoyancy = height / plan.designDraftM
    val water = WaterDisplacement(plan.buoyancyPointsComLocal, height, mass, plan.gravityMps2,
        damping = 5.5 * buoyancy, probeOffset = .015)
    private val forward = Vector3f()
    private val side = Vector3f()
    private val omega = Vector3f()
    private val moment = Vector3f()

    fun solve(samples: FluidSampleBuffer, rotation: Quaternionf, velocity: Vector3f, angular: Vector3f,
              inverseInertia: Vector3f, throttle: Double, steering: Double, sprint: Boolean, wreck: Boolean, engineRecovery: Double = 1.0) {
        water.solve(samples, rotation, velocity, angular, if (wreck) .65 else buoyancy)
        if (water.wetPoints == 0) return
        val up = water.up
        val support = (water.densityWet * buoyancy).coerceIn(0.0, 1.0)
        val grip = (support * 2.0).coerceAtMost(1.0)
        val upright = !wreck && up.y > .35f
        forward.set(0f, 0f, 1f).rotate(rotation)
        side.set(1f, 0f, 0f).rotate(rotation)
        val pitch = asin(forward.y.toDouble().coerceIn(-1.0, 1.0))
        val roll = atan2(side.y.toDouble(), up.y.toDouble())
        forward.y = 0f
        if (forward.lengthSquared() < 1e-6f) forward.set(-side.z, 0f, side.x)
        forward.normalize()
        side.set(forward.z, 0f, -forward.x)
        val speed = velocity.dot(forward).toDouble()
        val slip = velocity.dot(side).toDouble()
        val plane = if (upright) h.planing(speed) else 0.0
        val power = if (upright) throttle else 0.0
        val rudder = if (upright) steering else 0.0
        val forwardLimit = plan.maxForwardSpeedMps * if (sprint && power > 0) 1.0 + (h.sprint - 1.0) * engineRecovery else 1.0
        val limit = if (speed < 0) plan.maxReverseSpeedMps else forwardLimit
        // Propeller thrust competes with quadratic resistance. Releasing the throttle leaves coasting drag.
        val ratio = speed / limit
        val drag = h.resistance(ratio)
        val speedScale = engineSpeedScale(engineRecovery)
        val propulsion = power * (h.resistance(speedScale) / speedScale)
        val thrust = (propulsion - drag) * h.acceleration * grip
        water.force.fma((mass * thrust).toFloat(), forward)
        water.force.fma((-mass * (slip * h.keelGrip).coerceIn(-32.0, 32.0) * grip).toFloat(), side)
        water.force.y += (mass * plan.gravityMps2 * plane * h.lift * grip).toFloat()

        rotation.transformInverse(angular, omega)
        rotation.transformInverse(water.torque, moment)
        val ext = plan.hullHalfExtents
        fun inertia(inv: Float, a: Double, b: Double) =
            if (inv > 1e-7f) 1.0 / inv else mass * (a * a + b * b) / 3.0
        val ix = inertia(inverseInertia.x, ext.y, ext.z)
        val iy = inertia(inverseInertia.y, ext.x, ext.z)
        val iz = inertia(inverseInertia.z, ext.x, ext.y)
        val authority = (abs(speed) / 4.0 + abs(power) * .3).coerceAtMost(1.0)
        val yaw = rudder * plan.maxYawRateRadPerS * authority * (if (speed < -.4) -1 else 1)
        val bank = -rudder * Math.toRadians(h.bankDeg) * (speed / plan.maxForwardSpeedMps).coerceIn(-1.0, 1.0)
        // Retain the bow/stern response to waves, reducing hydrostatic opposition to trim at speed.
        val trim = Math.toRadians(h.pitchDeg) * plane
        val pitchAccel = (pitch - trim) * 24.0 - omega.x * 7.5
        val rollAccel = (bank - roll) * 22.0 - omega.z * 7.0
        if (!wreck) {
            moment.x = (moment.x * (.45 - .35 * plane) + ix * grip * pitchAccel.coerceIn(-10.0, 10.0)).toFloat()
            moment.z = (moment.z * .35 + iz * grip * rollAccel.coerceIn(-14.0, 14.0)).toFloat()
        }
        moment.y += (iy * grip * ((yaw - omega.y) * 5.0).coerceIn(-8.0, 8.0)).toFloat()
        rotation.transform(moment, water.torque)
    }
}
