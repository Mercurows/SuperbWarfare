package com.atsuishio.superbwarfare.physics

import cn.solarmoon.spark_core.physics.PhysicsHost
import cn.solarmoon.spark_core.physics.body.onPrePhysicsTick
import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import cn.solarmoon.spark_core.util.Subscription
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.physics.ground.GroundDriveConfig
import com.atsuishio.superbwarfare.physics.water.FluidSampleBuffer
import com.atsuishio.superbwarfare.physics.water.GroundWaterPhysics
import com.atsuishio.superbwarfare.physics.water.SparkFluidSampler
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Quaternion
import com.jme3.math.Vector3f
import com.simsilica.mathd.Vec3d
import net.minecraft.core.BlockPos
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import org.joml.Vector3d
import kotlin.math.max
import kotlin.math.min

/** Five displacement columns in Bullet hull COM coordinates. Even non-buoyant vehicles need drag and depth. */
internal data class NativeAmphibiousPlan(
    val vehicleId: String,
    val driveConfig: GroundDriveConfig,
    val buoyancyPointsComLocal: List<Vector3d>,
    val hullHalfExtents: Vector3d,
    val heightM: Double,
    val maxYawRateRadPerS: Double,
) {
    companion object {
        const val BUOYANCY_POINT_COUNT = 5

        fun build(
            vehicleId: String,
            driveConfig: GroundDriveConfig,
            hull: NativeHullPlan,
            wheelBottomCentersRoot: List<Pair<Vector3d, Double>>,
        ): NativeAmphibiousPlan? {
            val lower = Vector3d(Double.POSITIVE_INFINITY)
            val upper = Vector3d(Double.NEGATIVE_INFINITY)
            val corner = Vector3d()
            for (box in hull.boxes) {
                val h = box.halfExtents
                for (sx in -1..1 step 2) for (sy in -1..1 step 2) for (sz in -1..1 step 2) {
                    corner.set(sx * h.x, sy * h.y, sz * h.z).rotate(box.rotation).add(box.center).sub(hull.massCenter)
                    lower.min(corner)
                    upper.max(corner)
                }
            }
            if (!lower.isFinite || !upper.isFinite) return null
            for ((hub, radius) in wheelBottomCentersRoot) {
                corner.set(hub).sub(hull.massCenter)
                lower.x = min(lower.x, corner.x)
                upper.x = max(upper.x, corner.x)
                lower.y = min(lower.y, corner.y - radius)
                lower.z = min(lower.z, corner.z - radius)
                upper.z = max(upper.z, corner.z + radius)
            }
            val center = Vector3d(upper).add(lower).mul(0.5)
            val extent = Vector3d(upper).sub(lower).mul(0.5)
            if (!extent.isFinite || extent.y <= 0.0) return null
            val dx = extent.x * 0.85
            val dz = extent.z * 0.78
            val points = listOf(
                Vector3d(center.x, lower.y, center.z),
                Vector3d(center.x + dx, lower.y, center.z + dz),
                Vector3d(center.x - dx, lower.y, center.z + dz),
                Vector3d(center.x + dx, lower.y, center.z - dz),
                Vector3d(center.x - dx, lower.y, center.z - dz),
            )
            val yawRate = Math.toRadians(if (driveConfig.tracked) 52.0 else 44.0)
            return NativeAmphibiousPlan(vehicleId, driveConfig, points, extent, extent.y * 2.0, yawRate)
        }
    }
}

/** The ground actuator runs first. Its shared power allocation is consumed here, and the next sample published. */
internal class AmphibiousBuoyancyModule(
    val plan: NativeAmphibiousPlan,
    private val groundDrive: GroundDriveModule,
) : NativeAssemblyModule {
    @Volatile private var wrecked = false
    @Volatile private var mainEngineDamaged = false
    @Volatile private var flowProbe: BlockPos? = null
    @Volatile private var flow = Vec3.ZERO
    @Volatile private var latestWetRatio = 0.0
    @Volatile private var latestSubmergedPoints = 0
    val latestInWater: Boolean get() = latestWetRatio > 0.0

    private val solver = GroundWaterPhysics(plan)
    private val samples = FluidSampleBuffer(NativeAmphibiousPlan.BUOYANCY_POINT_COUNT)
    private val position = Vec3d()
    private val rotation = Quaternion()
    private val orientation = Quaternionf()
    private val scratch = Vector3f()
    private val relativeVelocity = org.joml.Vector3f()
    private val angularVelocity = org.joml.Vector3f()
    private val inverseInertia = org.joml.Vector3f()

    override val extraBodyCount: Int get() = 0
    override val extraJointCount: Int get() = 0

    override fun constructOnServerThread(
        tag: String,
        host: PhysicsHost,
        hull: PhysicsRigidBody,
        hullPlan: NativeHullPlan,
        initialRootPosition: Vec3,
        initialRootRotation: Quaternionf,
    ): ModuleParts = ModuleParts(emptyList(), emptyList())

    override fun onAttachedOnPhysicsThread(
        physics: PhysicsLevel,
        hull: PhysicsRigidBody,
        hullPlan: NativeHullPlan,
        stepSecondsProvider: () -> Float,
        wakeAll: () -> Unit,
    ): List<Subscription> = listOf(hull.onPrePhysicsTick {
        val dt = stepSecondsProvider().toDouble()
        if (dt.isFinite() && dt > 0.0) step(physics, hull, dt, wakeAll)
    })

    override fun onServerTick(entity: VehicleEntity, level: ServerLevel) {
        wrecked = entity.isWreck
        mainEngineDamaged = entity.mainEngineDamaged
        // Spark's physics-side fluid index contains density and surface height, not current direction.
        flow = flowProbe?.let { probe ->
            level.chunkSource.getChunkNow(probe.x shr 4, probe.z shr 4)?.getFluidState(probe)?.getFlow(level, probe)
        } ?: Vec3.ZERO
    }

    override fun onPostPhysicsStep(
        hull: PhysicsRigidBody,
        hullPlan: NativeHullPlan,
        frame: Long,
        wakeAll: () -> Unit,
    ): Boolean {
        latestWetRatio = groundDrive.waterState.immersion
        latestSubmergedPoints = if (latestInWater) solver.wetPoints else 0
        // Merely touching water cannot support a non-floating vehicle sinking through the water column.
        return groundDrive.waterState.floatSupport >= 0.85
    }

    override fun onDetachedOnPhysicsThread() {
        latestWetRatio = 0.0
        groundDrive.waterState = GroundWaterPhysics.DRY
        flowProbe = null
        flow = Vec3.ZERO
    }

    override fun diagnosticStatusSuffix() = if (latestInWater) {
        "(water:sub=$latestSubmergedPoints/${NativeAmphibiousPlan.BUOYANCY_POINT_COUNT},wet=${"%.2f".format(latestWetRatio)})"
    } else ""

    override fun describeAttachLog() = "water(buoyancy=${plan.driveConfig.buoyancy},speed=${plan.driveConfig.maxWaterSpeed})"

    private fun step(physics: PhysicsLevel, hull: PhysicsRigidBody, dt: Double, wakeAll: () -> Unit) {
        hull.getPhysicsLocationDp(position)
        hull.getPhysicsRotation(rotation)
        orientation.set(rotation.x, rotation.y, rotation.z, rotation.w).normalize()
        solver.locateSamples(samples, position.x, position.y, position.z, orientation)
        if (SparkFluidSampler.sampleBatch(physics, samples, samples.capacity) == 0) {
            groundDrive.waterState = GroundWaterPhysics.DRY
            flowProbe = null
            return
        }
        val current = flow
        hull.getLinearVelocity(scratch)
        relativeVelocity.set(scratch.x - current.x.toFloat(), scratch.y, scratch.z - current.z.toFloat())
        hull.getAngularVelocity(scratch)
        angularVelocity.set(scratch.x, scratch.y, scratch.z)
        hull.getInverseInertiaLocal(scratch)
        inverseInertia.set(scratch.x, scratch.y, scratch.z)
        val state = solver.solve(samples, orientation, relativeVelocity, angularVelocity, inverseInertia,
            groundDrive.driveOutput, groundDrive.isGroundSupported, wrecked, mainEngineDamaged, dt)
        groundDrive.waterState = state
        if (solver.flowProbe < 0) {
            flowProbe = null
            return
        }
        val i = 3 * solver.flowProbe
        flowProbe = BlockPos.containing(samples.points[i], samples.points[i + 1], samples.points[i + 2])
        if (!hull.isActive) wakeAll()
        val force = solver.force
        if (force.lengthSquared() > 0f && force.isFinite) hull.applyCentralForce(scratch.set(force.x, force.y, force.z))
        val torque = solver.torque
        if (torque.lengthSquared() > 0f && torque.isFinite) hull.applyTorque(scratch.set(torque.x, torque.y, torque.z))
    }
}
