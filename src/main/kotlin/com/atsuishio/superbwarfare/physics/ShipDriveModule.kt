package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.physics.ground.engineSpeedScale
import cn.solarmoon.spark_core.physics.PhysicsHost
import cn.solarmoon.spark_core.physics.body.onPrePhysicsTick
import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import cn.solarmoon.spark_core.util.Subscription
import com.atsuishio.superbwarfare.compat.movingplatform.MovingPlatformCompat
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.physics.ground.GroundEngine
import net.minecraft.core.BlockPos
import com.atsuishio.superbwarfare.physics.water.FluidSampleBuffer
import com.atsuishio.superbwarfare.physics.water.SparkFluidSampler
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Quaternion
import com.jme3.math.Vector3f
import com.simsilica.mathd.Vec3d
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import kotlin.math.*

/** Spark sampling and server-side controls for the marine drive. */
internal class ShipDriveModule(
    val plan: NativeShipPlan,
) : NativeAssemblyModule {

    @Volatile
    private var requestedThrottle: Double = 0.0

    @Volatile
    private var requestedSteer: Double = 0.0

    @Volatile
    private var requestedSprint: Boolean = false

    @Volatile
    private var driverSeated: Boolean = false

    @Volatile
    private var enginePowered: Boolean = false


    @Volatile
    private var wrecked: Boolean = false

    @Volatile
    private var debugDriveActive: Boolean = false

    @Volatile
    private var debugDriveUntilTick: Long = Long.MIN_VALUE

    @Volatile
    var latestRenderState: VehiclePhysicsRenderState = VehiclePhysicsRenderState()
        private set

    @Volatile
    private var latestInWater: Boolean = false

    @Volatile
    private var latestSubmergedPoints: Int = 0

    @Volatile
    private var latestWetRatio: Double = 0.0

    @Volatile
    private var latestThrottleSmoothed: Double = 0.0

    @Volatile
    private var latestSteerSmoothed: Double = 0.0

    // 物理线程独占状态与零分配 scratch
    private val sampleBuffer = FluidSampleBuffer(plan.buoyancyPointsComLocal.size)
    private val solver = ShipHydrodynamics(plan)
    private val motor = GroundEngine(marine = true)
    private val propeller = ShipPropellerSpin()
    @Volatile private var flow = Vec3.ZERO
    @Volatile private var flowProbe: BlockPos? = null
    private var throttleSmoothed: Double = 0.0
    @Volatile private var mainEngineRecovery = 1.0
    private var steerSmoothed: Double = 0.0
    private var inWater: Boolean = false
    private var submergedCount: Int = 0
    private var wetRatio: Double = 0.0

    private val tmpPosDp = Vec3d()
    private val tmpQuatJme = Quaternion()
    private val tmpQuat = Quaternionf()
    private val tmpVel = Vector3f()
    private val relative = org.joml.Vector3f()
    private val angular = org.joml.Vector3f()
    private val inertia = org.joml.Vector3f()
    private val dryRate = Vec3d()

    override val extraBodyCount: Int get() = 0
    override val extraJointCount: Int get() = 0

    override fun terrainPadXZ(): Double = 1.0
    override fun terrainPadY(): Double = 1.5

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
    ): List<Subscription> {
        val sub = hull.onPrePhysicsTick {
            val dt = stepSecondsProvider().toDouble()
            if (dt.isFinite() && dt > 0.0) {
                stepHydrodynamics(physics, hull, dt, wakeAll)
            }
        }
        return listOf(sub)
    }

    override fun onServerTick(entity: VehicleEntity, level: ServerLevel) {
        mainEngineRecovery = entity.mainEngineRecovery
        val hasDriver = entity.getActiveDriver() != null
        val isWreck = entity.isWreck

        driverSeated = hasDriver
        wrecked = isWreck
        flow = flowProbe?.let { pos ->
            level.chunkSource.getChunkNow(pos.x shr 4, pos.z shr 4)?.getFluidState(pos)?.getFlow(level, pos)
        } ?: Vec3.ZERO

        if (debugDriveActive && level.gameTime >= debugDriveUntilTick) {
            debugDriveActive = false
            requestedThrottle = 0.0
            requestedSteer = 0.0
            requestedSprint = false
        }

        val activeControl = debugDriveActive || (hasDriver && !isWreck)
        val load = abs(latestThrottleSmoothed).coerceIn(0.0, 1.0)
        if (hasDriver && !debugDriveActive) motor.tickMotor(entity, load, sqrt(load)) else motor.stop()
        enginePowered = debugDriveActive || motor.running
        if (!activeControl) {
            requestedThrottle = 0.0
            requestedSteer = 0.0
            requestedSprint = false
        }

        // 将平滑油门与舵角回写到实体字段，保持引擎声效、耗能与客户端舵/方向盘动画同步。
        // 螺旋桨相位由 VehiclePhysicsStateMessage 携带，不再写 synced propellerRot：
        // 那个字段每服务端 tick 广播会覆盖客户端基于 propellerRotO → propellerRot 的插值。
        val thr = latestThrottleSmoothed.toFloat()
        entity.power = if (abs(thr) < 1.0e-3f) 0f else thr
        entity.rudderRot = (-latestSteerSmoothed * MAX_RUDDER_RAD).toFloat()
    }

    override fun onPostPhysicsStep(
        hull: PhysicsRigidBody,
        hullPlan: NativeHullPlan,
        frame: Long,
        wakeAll: () -> Unit,
    ) {
        hull.getLinearVelocity(tmpVel)
        val speedMps = sqrt((tmpVel.x * tmpVel.x + tmpVel.y * tmpVel.y + tmpVel.z * tmpVel.z).toDouble()).toFloat()
        latestInWater = inWater
        latestSubmergedPoints = submergedCount
        latestWetRatio = wetRatio
        latestThrottleSmoothed = throttleSmoothed
        latestSteerSmoothed = steerSmoothed

        val airMirror = AirRenderState(
            rotorPhaseRad = propeller.phaseRad.toFloat(),
            rotorRpm = propeller.signedRpm,
            powerDisplay = throttleSmoothed.toFloat(),
            // 复用 flapRudder 通道把舵角（度）随 VehiclePhysicsStateMessage 同步给客户端渲染器。
            flapRudder = Math.toDegrees(-steerSmoothed * MAX_RUDDER_RAD).toFloat(),
            airspeedMps = speedMps,
        )
        latestRenderState = VehiclePhysicsRenderState(
            physicsFrame = frame,
            grounded = inWater || MovingPlatformCompat.grounded(hull, false),
            air = airMirror,
        )
    }

    override fun onCloseOnServerThread(entity: VehicleEntity?) {
        requestedThrottle = 0.0
        requestedSteer = 0.0
        requestedSprint = false
        debugDriveActive = false
        motor.stop()
        entity?.power = 0f
    }

    override fun onDetachedOnPhysicsThread() {
        inWater = false
        submergedCount = 0
        wetRatio = 0.0
        throttleSmoothed = 0.0
        steerSmoothed = 0.0
        propeller.stop()
    }

    override fun diagnosticStatusSuffix(): String =
        "(ship:inWater=$latestInWater,sub=$latestSubmergedPoints/${NativeShipPlan.BUOYANCY_POINT_COUNT}," +
            "wet=${"%.2f".format(latestWetRatio)},thr=${"%.2f".format(latestThrottleSmoothed)}," +
            "steer=${"%.2f".format(latestSteerSmoothed)})"

    override fun describeAttachLog(): String =
        "ship(hullMassKg=${"%.3f".format(plan.hullMassKg)},draftM=${"%.3f".format(plan.designDraftM)}," +
            "maxFwdMps=${"%.1f".format(plan.maxForwardSpeedMps)},points=${plan.buoyancyPointsComLocal.size})"

    fun setDriverInput(session: VehicleBody, throttle: Double, steer: Double, sprint: Boolean) {
        if (debugDriveActive) return
        val clampedThrottle = throttle.coerceIn(-1.0, 1.0)
        val clampedSteer = steer.coerceIn(-1.0, 1.0)
        val changed = abs(clampedThrottle - requestedThrottle) > 1.0e-3 ||
            abs(clampedSteer - requestedSteer) > 1.0e-3 ||
            sprint != requestedSprint
        requestedThrottle = clampedThrottle
        requestedSteer = clampedSteer
        requestedSprint = sprint
        if (changed && (abs(clampedThrottle) > 1.0e-3 || abs(clampedSteer) > 1.0e-3)) {
            wakeAssembly(session)
        }
    }

    fun debugDrive(
        session: VehicleBody,
        level: ServerLevel,
        throttle: Double,
        steer: Double,
        sprint: Boolean,
        durationTicks: Int,
    ): Boolean {
        val clampedTicks = durationTicks.coerceIn(1, 20 * 60)
        requestedThrottle = throttle.coerceIn(-1.0, 1.0)
        requestedSteer = steer.coerceIn(-1.0, 1.0)
        requestedSprint = sprint
        debugDriveUntilTick = level.gameTime + clampedTicks
        debugDriveActive = true
        enginePowered = true
        wakeAssembly(session)
        return true
    }

    private fun wakeAssembly(session: VehicleBody) {
        session.submitPhysics("wake ship assembly") { _, _ ->
            session.wakeAllBodiesOnPhysicsThread()
        }
    }

    /** 60 Hz 物理线程水动力主循环。 */
    private fun stepHydrodynamics(
        physics: PhysicsLevel,
        hull: PhysicsRigidBody,
        dt: Double,
        wakeAll: () -> Unit,
    ) {
        hull.getPhysicsLocationDp(tmpPosDp)
        hull.getPhysicsRotation(tmpQuatJme)
        tmpQuat.set(tmpQuatJme.x, tmpQuatJme.y, tmpQuatJme.z, tmpQuatJme.w).normalize()
        val water = solver.water
        water.locateSamples(sampleBuffer, tmpPosDp.x, tmpPosDp.y, tmpPosDp.z, tmpQuat)
        val wet = SparkFluidSampler.sampleBatch(physics, sampleBuffer, sampleBuffer.capacity) > 0
        val powered = enginePowered && (driverSeated || debugDriveActive) && !wrecked
        val drive = powered && wet && water.up.y > .35f
        val recovery = mainEngineRecovery
        val speedScale = engineSpeedScale(recovery)
        val target = if (drive) requestedThrottle * speedScale else 0.0
        throttleSmoothed = throttleSmoothed.coerceIn(-speedScale, speedScale)
        throttleSmoothed += (target - throttleSmoothed) * (1 - exp(-3.2 * dt))
        steerSmoothed += ((if (drive) requestedSteer else 0.0) - steerSmoothed) * (1 - exp(-5.0 * dt))
        // 螺旋桨转速带方向跟随平滑油门：倒车为负转速、相位反向；换向经过一阶惯性平滑过零。
        propeller.step(throttleSmoothed, powered, dt)

        if (wet) {
            val current = flow
            hull.getLinearVelocity(tmpVel)
            relative.set(tmpVel.x - current.x.toFloat(), tmpVel.y, tmpVel.z - current.z.toFloat())
            hull.getAngularVelocity(tmpVel)
            angular.set(tmpVel.x, tmpVel.y, tmpVel.z)
            hull.getInverseInertiaLocal(tmpVel)
            inertia.set(tmpVel.x, tmpVel.y, tmpVel.z)
            solver.solve(sampleBuffer, tmpQuat, relative, angular, inertia,
                if (drive) throttleSmoothed else 0.0, if (drive) steerSmoothed else 0.0, requestedSprint, wrecked, recovery)
        }
        submergedCount = if (wet) water.wetPoints else 0
        inWater = submergedCount > 0
        wetRatio = if (inWater) water.wet else 0.0
        val friction = if (inWater) plan.waterFriction else plan.landFriction
        if (hull.friction != friction) hull.friction = friction
        if (!inWater) {
            flowProbe = null
            // Damp rotation relative to the deck without applying any water thrust.
            val rate = MovingPlatformCompat.relativeAngular(hull, dryRate)
            if (hull.isActive && rate.x * rate.x + rate.y * rate.y + rate.z * rate.z > .001) {
                hull.getInverseInertiaLocal(tmpVel)
                angular.set(rate.x.toFloat(), rate.y.toFloat(), rate.z.toFloat())
                tmpQuat.transformInverse(angular)
                angular.set(
                    if (tmpVel.x > 0f) -1.6f * angular.x / tmpVel.x else 0f,
                    if (tmpVel.y > 0f) -1.8f * angular.y / tmpVel.y else 0f,
                    if (tmpVel.z > 0f) -1.6f * angular.z / tmpVel.z else 0f,
                ).rotate(tmpQuat)
                if (angular.isFinite) hull.applyTorque(tmpVel.set(angular.x, angular.y, angular.z))
            }
            return
        }
        val i = water.flowProbe * 3
        val points = sampleBuffer.points
        flowProbe = BlockPos.containing(points[i], points[i + 1], points[i + 2])
        if (!hull.isActive) wakeAll()
        val force = water.force
        val torque = water.torque
        if (force.isFinite) hull.applyCentralForce(tmpVel.set(force.x, force.y, force.z))
        if (torque.isFinite) hull.applyTorque(tmpVel.set(torque.x, torque.y, torque.z))
    }

    companion object {
        private const val MAX_RUDDER_RAD = .50
    }
}
