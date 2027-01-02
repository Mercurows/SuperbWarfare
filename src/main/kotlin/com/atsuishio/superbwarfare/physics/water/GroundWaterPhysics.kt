package com.atsuishio.superbwarfare.physics.water

import com.atsuishio.superbwarfare.physics.NativeAmphibiousPlan
import com.atsuishio.superbwarfare.physics.ground.GroundDriveOutput
import com.atsuishio.superbwarfare.physics.ground.GroundWaterState
import org.joml.Quaternionf
import org.joml.Vector3f
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign

/** Physics-thread solver. Only the drive controller can request propulsion; drag and buoyancy are passive. */
internal class GroundWaterPhysics(private val plan: NativeAmphibiousPlan) {
    private val config = plan.driveConfig
    private val mass = config.massKg
    private val weight = mass * config.gravity
    private val ext = plan.hullHalfExtents
    private val water = WaterDisplacement(plan.buoyancyPointsComLocal, plan.heightM, mass, config.gravity)
    private val forward = Vector3f()
    private val up = water.up
    private val lateral = Vector3f()
    private val angular = Vector3f()
    private val extra = Vector3f()
    val force = water.force
    val torque = water.torque
    val wetPoints get() = water.wetPoints
    val flowProbe get() = water.flowProbe

    fun locateSamples(samples: FluidSampleBuffer, x: Double, y: Double, z: Double, orientation: Quaternionf) =
        water.locateSamples(samples, x, y, z, orientation)

    /** [velocity] is the horizontal velocity relative to local flow, with unmodified vertical velocity. */
    fun solve(
        samples: FluidSampleBuffer, orientation: Quaternionf, velocity: Vector3f, angularVelocity: Vector3f,
        inverseInertia: Vector3f, drive: GroundDriveOutput?, supported: Boolean, wrecked: Boolean,
        engineRecovery: Double, dt: Double,
    ): GroundWaterState {
        val buoyancy = config.buoyancy * (if (wrecked) 0.25 else 1.0)
        water.solve(samples, orientation, velocity, angularVelocity, buoyancy)
        if (wetPoints == 0) return DRY
        val wet = water.wet
        val densityWet = water.densityWet
        val deepest = water.deepest
        val floatSupport = (densityWet * buoyancy).coerceAtMost(1.0)
        val enabled = up.y >= 0.25f && !wrecked
        val scale = if (!enabled) 0.0 else 0.72 + 0.28 * engineRecovery

        forward.set(0f, 0f, 1f).rotate(orientation)
        lateral.set(1f, 0f, 0f).rotate(orientation)
        val pitch = atan2(forward.y.toDouble(), hypot(forward.x.toDouble(), forward.z.toDouble()))
        val roll = atan2(lateral.y.toDouble(), up.y.toDouble())
        // Keep thrust horizontal even when the bow is raised against a bank.
        forward.y = 0f
        if (forward.lengthSquared() < 1e-6f) forward.set(-lateral.z, 0f, lateral.x)
        forward.normalize()
        lateral.set(forward.z, 0f, -forward.x)
        val speed = velocity.dot(forward).toDouble()
        val slip = velocity.dot(lateral).toDouble()
        val wettedHeight = plan.heightM * densityWet
        val longitudinalDrag = drag(speed, 2 * ext.x * wettedHeight, 0.45, dt)
        val lateralDrag = drag(slip, 2 * ext.z * wettedHeight, 1.1, dt)
        val propulsion = if (enabled) drive?.waterForceN ?: 0.0 else 0.0
        force.fma((propulsion - longitudinalDrag).toFloat(), forward)
        force.fma(-lateralDrag.toFloat(), lateral)

        orientation.transformInverse(angularVelocity, angular)
        val ix = inertia(inverseInertia.x, ext.y, ext.z)
        val iy = inertia(inverseInertia.y, ext.x, ext.z)
        val iz = inertia(inverseInertia.z, ext.x, ext.y)
        // Riverbed support relaxes automatic levelling; a submerged tank must still follow the slope.
        val level = if (enabled && !supported && buoyancy > 1.0) floatSupport else 0.0
        val pitchAccel = (pitch * 14.0 * level - angular.x * 2.0 * wet).coerceIn(-7.0, 7.0)
        val rollAccel = (-roll * 17.0 * level - angular.z * 2.0 * wet).coerceIn(-10.0, 10.0)
        val steer = if (enabled) drive?.waterSteer ?: 0.0 else 0.0
        val reverse = speed < -0.4 && (drive?.effectiveThrottle ?: 0.0) < 0.0
        val targetYaw = steer * plan.maxYawRateRadPerS * (if (reverse) -1.0 else 1.0)
        val damping = (if (supported) 1.4 else 4.8) * wet
        // The controller reserves at most 25% of shaft power for water steering, including pivot turns.
        val yawLimit = config.ratedPowerW * 0.25 * abs(steer) / max(abs(angular.y.toDouble()), 0.25)
        val yawDrive = (iy * targetYaw * damping).coerceIn(-yawLimit, yawLimit)
        extra.set((ix * pitchAccel).toFloat(), (yawDrive - iy * angular.y * damping).toFloat(), (iz * rollAccel).toFloat())
        torque.add(extra.rotate(orientation))
        return GroundWaterState(wet, floatSupport, deepest, speed, abs(longitudinalDrag), scale)
    }

    private fun inertia(inverse: Float, a: Double, b: Double) =
        if (inverse > 0f) 1.0 / inverse else mass * (a * a + b * b) / 3.0

    private fun drag(speed: Double, area: Double, coefficient: Double, dt: Double): Double {
        val quadratic = 0.5 * SparkFluidSampler.STANDARD_WATER_DENSITY_KG_M3 * area * coefficient * speed * speed
        // Prevent light vehicles from reversing in one substep on impact with the water.
        return speed.sign * min(quadratic, min(weight * 1.5, mass * abs(speed) * 0.5 / dt))
    }

    companion object {
        val DRY = GroundWaterState()
    }
}

/** Shared five-point displacement, including local velocity at each submerged volume. */
internal class WaterDisplacement(
    private val points: List<org.joml.Vector3d>, private val height: Double,
    mass: Double, private val gravity: Double, private val damping: Double = 4.2,
    private val probeOffset: Double = 0.08,
) {
    private val sampleMass = mass / points.size
    val up = Vector3f()
    private val arm = Vector3f()
    val force = Vector3f()
    val torque = Vector3f()
    var wetPoints = 0
        private set
    var flowProbe = -1
        private set
    var wet = 0.0
        private set
    var densityWet = 0.0
        private set
    var deepest = 0.0
        private set

    // Start just above the contact plane so that a wheel resting on the riverbed samples water, not solid terrain.
    fun locateSamples(samples: FluidSampleBuffer, x: Double, y: Double, z: Double, orientation: Quaternionf) {
        up.set(0f, 1f, 0f).rotate(orientation)
        val probeHeight = if (up.y < 0f) height - probeOffset else probeOffset
        for ((i, p) in points.withIndex()) {
            arm.set(p.x.toFloat(), (p.y + probeHeight).toFloat(), p.z.toFloat()).rotate(orientation)
            samples.setPoint(i, x + arm.x, y + arm.y, z + arm.z)
        }
    }

    fun solve(samples: FluidSampleBuffer, orientation: Quaternionf, velocity: Vector3f,
              angularVelocity: Vector3f, buoyancy: Double) {
        force.zero()
        torque.zero()
        wetPoints = 0
        flowProbe = -1
        wet = 0.0
        densityWet = 0.0
        deepest = 0.0
        // Fully displaced volume is bounded, unlike depth (used by engine flooding).
        val verticalHeight = height * max(0.1, abs(up.y.toDouble()))
        for ((i, p) in points.withIndex()) {
            if (samples.fluidIds[i] < 0) continue
            val density = samples.densityScale[i].toDouble()
            val depth = samples.surfaceY[i] - samples.points[3 * i + 1] + probeOffset * abs(up.y)
            if (depth <= 0.0 || !depth.isFinite() || density <= 0.0) continue
            val fraction = (depth / verticalHeight).coerceAtMost(1.0)
            if (flowProbe < 0) flowProbe = i
            wetPoints++
            wet += fraction
            deepest = max(deepest, depth)
            densityWet += fraction * density
            val displacedCenter = if (up.y < 0f) 1.0 - fraction * 0.5 else fraction * 0.5
            arm.set(p.x.toFloat(), (p.y + height * displacedCenter).toFloat(), p.z.toFloat()).rotate(orientation)
            val pointVy = velocity.y + angularVelocity.z * arm.x - angularVelocity.x * arm.z
            val verticalAccel = gravity * buoyancy - (pointVy * damping).coerceIn(-28.0, 28.0)
            val lift = (sampleMass * fraction * density * verticalAccel).toFloat()
            force.y += lift
            torque.x -= arm.z * lift
            torque.z += arm.x * lift
        }
        if (wetPoints == 0) return
        wet /= points.size
        densityWet /= points.size
    }
}
