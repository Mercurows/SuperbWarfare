package com.atsuishio.superbwarfare.physics.air

import com.atsuishio.superbwarfare.physics.DeckMotion
import cn.solarmoon.spark_core.physics.PhysicsHost
import cn.solarmoon.spark_core.physics.articulation.MultiBodyAttachment
import cn.solarmoon.spark_core.physics.articulation.MultiBodyDefinition
import cn.solarmoon.spark_core.physics.articulation.MultiBodyInitialState
import cn.solarmoon.spark_core.physics.articulation.MultiBodyQueries
import cn.solarmoon.spark_core.physics.articulation.Rotation3d
import cn.solarmoon.spark_core.physics.articulation.Vector3d
import cn.solarmoon.spark_core.physics.body.BodyRuntime
import cn.solarmoon.spark_core.physics.body.CollisionGroups
import cn.solarmoon.spark_core.physics.body.collideWithOwnerGroups
import cn.solarmoon.spark_core.physics.body.name
import cn.solarmoon.spark_core.physics.body.owner
import cn.solarmoon.spark_core.physics.body.onResolvedContact
import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import cn.solarmoon.spark_core.util.Subscription
import com.atsuishio.superbwarfare.physics.DriveFrame
import com.atsuishio.superbwarfare.physics.RigidState
import com.atsuishio.superbwarfare.physics.VehiclePhysicsRenderState
import com.atsuishio.superbwarfare.physics.VehiclePhysicsSpec
import com.atsuishio.superbwarfare.physics.VehicleTreeRuntime
import com.atsuishio.superbwarfare.physics.joml
import com.atsuishio.superbwarfare.physics.tracked.GunMountAssembly
import com.atsuishio.superbwarfare.physics.tracked.GunMountState
import com.atsuishio.superbwarfare.physics.tracked.TrackedCollisionDebug
import com.atsuishio.superbwarfare.physics.tracked.TrackedDebugInspectable
import com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainDebugMesh
import com.atsuishio.superbwarfare.physics.tracked.TreeImpulseEvent
import com.atsuishio.superbwarfare.physics.tracked.TreeImpulses
import com.atsuishio.superbwarfare.physics.tracked.TurretArticulationController
import com.atsuishio.superbwarfare.physics.tracked.linkMaterial
import com.atsuishio.superbwarfare.physics.tracked.toArticulation
import com.jme3.bullet.MultiBody
import com.jme3.bullet.MultiBodySpace
import com.jme3.bullet.collision.PhysicsRayTestResult
import com.jme3.bullet.collision.shapes.CollisionShape
import com.jme3.bullet.objects.MultiBodyCollider
import com.jme3.math.Vector3f
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import java.util.Queue
import kotlin.math.max
import com.atsuishio.superbwarfare.data.vehicle.subdata.StabilizerType
import com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainDebugService
import com.atsuishio.superbwarfare.physics.tracked.TurretStabilizerInput
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/**
 * 空中载具多体树运行时（统一服务全部直升机、固定翼及超轻飞行器）。
 *
 * 将机身主树作为根体（0 原生伪阻尼，完全交由真实 6-DOF 气动/旋翼动力学驱动），
 * 通过 [LandingGearAssembly] 挂载油气减震机轮或机身滑撬，并通过 [AirTerrainModeController]
 * 直接接入 SparkCore 原生 [CollisionGroups.DRIVABLE] 地形，实现零堆分配 60 Hz 仿真。
 */
internal class AirVehicleTreeRuntime(
    private val level: PhysicsLevel,
    private val host: PhysicsHost,
    private val vehicle: VehiclePhysicsSpec,
    private val airSpec: AirPhysicsSpec,
    private val hullShape: CollisionShape,
    turretShape: CollisionShape?,
    barrelShape: CollisionShape?,
    private val dynamics: AirFlightDynamics = when (airSpec.kind) {
        AirCraftKind.HELICOPTER -> HelicopterDynamics(airSpec)
        AirCraftKind.FIXED_WING -> FixedWingDynamics(airSpec)
        AirCraftKind.DRONE, AirCraftKind.FPV_DRONE -> DroneDynamics(airSpec)
        AirCraftKind.AIRSHIP -> AirshipDynamics(airSpec)
    },
) : VehicleTreeRuntime, TrackedDebugInspectable {

    private val settings = vehicle.settings
    private val nominalStepSeconds = level.stepSeconds.toDouble()
    private val gravity = settings.gravity
    private val bindings = ArrayDeque<AutoCloseable>()
    private val gunAssembly: GunMountAssembly?
    private val landingGear: LandingGearAssembly
    private val terrainController: AirTerrainModeController

    private val definition: MultiBodyDefinition
    private val baseInertia: Vector3d
    private lateinit var tree: MultiBody
    override lateinit var chassis: MultiBodyCollider
        private set
    private var space: MultiBodySpace? = null
    private var queries: MultiBodyQueries? = null
    private var gunMount: TurretArticulationController? = null
    private var rebuild: Subscription? = null
    private val hullColliders = ArrayList<MultiBodyCollider>(4)
    val impactAccumulator = AirImpactAccumulator(vehicle.massKg.toDouble())

    private var supported = false
    private var aimYawRad = 0.0
    private var aimPitchRad = 0.0
    private var aimActive = false
    private var aimWorldDir: Vec3? = null
    private var aimStabilizer = StabilizerType.NONE
    private val stabilizerInput = TurretStabilizerInput()
    @Volatile internal var captureCollisionForDiagnostics = false
    @Volatile private var collisionDebug: TrackedCollisionDebug.Snapshot? = null
    private val collisionDebugEpoch = AtomicLong()

    // 预分配每步零 GC 工作对象
    private val stepContext = AirStepContext()
    private val wrenchOut = AirWrenchOutput()
    private val tmpPos = Vector3f()
    private val tmpVel = Vector3f()
    private val tmpAngVel = Vector3f()
    private val tmpQuatJme = com.jme3.math.Quaternion()
    private val tmpRayFrom = Vector3f()
    private val tmpRayTo = Vector3f()
    private val tmpRayHits = ArrayList<PhysicsRayTestResult>(6)
    private val tmpJomlVec = org.joml.Vector3f()
    private val tmpWorldQuat = Quaternionf()

    init {
        val plan = vehicle.massPlan
        require(plan.valid) { "${vehicle.diagnosticName} air mass plan invalid: ${plan.problems}" }

        val links = ArrayList<MultiBodyDefinition.Link>()
        gunAssembly = if (vehicle.turret != null && turretShape != null) {
            val assembly = GunMountAssembly(
                vehicle.turret,
                vehicle.barrel,
                vehicle.barrelRecoil,
                mechanism = null,
                plan = plan,
            )
            assembly.appendLinks(links, BASE, turretShape, barrelShape)
            assembly
        } else {
            null
        }

        landingGear = LandingGearAssembly(nominalStepSeconds, host, airSpec, plan, gravity)
        landingGear.appendLinks(links, BASE, airSpec.bodyLocalCenter)

        val baseMassKg = (plan.chassisMassKg.toDouble() - (gunAssembly?.hullBalanceMassKg ?: 0.0))
            .coerceAtLeast(1.0)
        val rawMat = linkMaterial(hullShape, baseMassKg.toFloat())
        val safeInertia = clampPositiveInertia(rawMat.inertia(), baseMassKg, airSpec.chassisHalfExtents)
        baseInertia = safeInertia
        val baseMaterial = MultiBodyDefinition.Material(baseMassKg, safeInertia)
        definition = MultiBodyDefinition(baseMaterial, false, true, links)

        terrainController = AirTerrainModeController(level, airSpec)
        stepContext.massKg = plan.totalMassKg.toDouble()
        stepContext.gravity = gravity
        stepContext.inertiaLocal.set(
            safeInertia.x().toFloat(),
            safeInertia.y().toFloat(),
            safeInertia.z().toFloat(),
        )
    }

    override fun place(center: Vec3, state: RigidState, turretYaw: Float, barrelPitch: Float) {
        level.assertPhysicsThread()
        val current = level.physicsSpace() as MultiBodySpace
        check(!::tree.isInitialized) { "AirVehicleTreeRuntime cannot be placed twice" }

        // 空中载具原生线性/角阻尼清零，避免人造胶水阻尼干扰气动升阻与悬停惯性
        tree = definition.create(0.0, 0.0)
        val rotation = state.rotation
        val coordinates = DoubleArray(tree.countPositionVariables())
        aimYawRad = turretYaw.toDouble()
        aimPitchRad = barrelPitch.toDouble()
        gunAssembly?.let { assembly ->
            val mount = assembly.createController(turretYaw.toDouble(), barrelPitch.toDouble())
            coordinates[assembly.turretLink] = mount.initialYawRad
            if (assembly.pitchLink >= 0) coordinates[assembly.pitchLink] = mount.initialPitchRad
            gunMount = mount
        }

        MultiBodyInitialState.initialize(
            tree,
            center.toArticulation(),
            Rotation3d(rotation.x.toDouble(), rotation.y.toDouble(), rotation.z.toDouble(), rotation.w.toDouble()),
            state.velocity.toArticulation(),
            state.angularVelocity.toArticulation(),
            coordinates,
            DoubleArray(tree.countDofs()),
        )

        createColliders()
        hullColliders.forEach { it.owner = host }
        bind(current)
        rebuild = level.addPhysicsSpaceRebuildParticipant(
            beforeDestroy = ::releaseBindings,
            afterRebuild = { bind(it as MultiBodySpace) },
        )
        dynamics.reset()
    }

    private fun createColliders() {
        chassis = tree.addBaseCollider(hullShape)
        chassis.name = "sbw_air_chassis"
        chassis.collisionGroup = CollisionGroups.CHASSIS
        chassis.setCollideWithGroups(AIR_BODY_MASK)
        chassis.collideWithOwnerGroups = CollisionGroups.NONE
        chassis.friction = if (airSpec.gearLayout == LandingGearLayout.SKID) 0.22f else 0.45f
        chassis.restitution = 0.05f
        DeckMotion.attachHull(chassis)
        hullColliders += chassis

        gunAssembly?.let { assembly ->
            for (part in assembly.parts) {
                val c = tree.getLink(part.link).addCollider(part.shape)
                c.name = part.name
                c.collisionGroup = CollisionGroups.CHASSIS
                c.setCollideWithGroups(AIR_BODY_MASK)
                c.collideWithOwnerGroups = CollisionGroups.NONE
                c.friction = GunMountAssembly.GUN_COLLIDER_FRICTION
                c.restitution = GunMountAssembly.GUN_COLLIDER_RESTITUTION
                hullColliders += c
            }
        }

        landingGear.attachColliders(tree, chassis)
        for (collider in hullColliders + landingGear.wheelColliders) {
            collider.onResolvedContact { event ->
                impactAccumulator.contact(event.other.owner, event.snapshot)
            }
        }
    }

    private fun bind(current: MultiBodySpace) {
        space = current
        current.addMultiBody(tree)
        val query = MultiBodyQueries(current, tree)
        bindings.addLast(query)
        queries = query
        landingGear.bind(current, tree, bindings)
        gunMount?.bind(current, tree, nominalStepSeconds)?.forEach { bindings.addLast(it) }
    }

    override fun prepare(input: DriveFrame): Boolean {
        level.assertPhysicsThread()
        val query = queries ?: return false
        val currentSpace = space ?: return false
        val dt = level.substepStamp?.dtSeconds ?: nominalStepSeconds
        if (!dt.isFinite() || dt <= 0.0) return false

        val airIn = input.airInput
        val wantsActive = input.awake || !landingGear.supported || input.engineActive ||
            (airSpec.kind == AirCraftKind.HELICOPTER && wrenchOut.rotorRpm > 0.01f) ||
            (airIn != null && (airIn.engineActive || airIn.hasPilot ||
                abs(airIn.powerNormalized) > 1.0e-3 ||
                abs(airIn.throttleDeltaCommand) > 1.0e-3 ||
                abs(airIn.collectiveInput) > 1.0e-3 ||
                abs(airIn.pitchStick) > 1.0e-3 ||
                abs(airIn.rollStick) > 1.0e-3 ||
                abs(airIn.yawStick) > 1.0e-3 ||
                airIn.gearUpCommanded)) ||
            aimActive
        if (query.isSleeping()) {
            if (!wantsActive) {
                return true
            }
            query.wakeUp()
        }

        chassis.getPhysicsLocation(tmpPos)
        tree.baseVelocity(tmpVel)
        if (!terrainController.checkTerrainReadiness(tmpPos, tmpVel)) {
            tree.clearForcesAndTorques()
            tree.setBaseVelocity(Vector3f.ZERO)
            tree.setBaseAngularVelocity(Vector3f.ZERO)
            return false
        }

        tree.clearForcesAndTorques()
        if (wantsActive || tmpVel.lengthSquared() > 0.01f) {
            chassis.activate(true)
        }

        chassis.getPhysicsRotation(tmpQuatJme)
        tree.baseAngularVelocity(tmpAngVel)
        tmpWorldQuat.set(tmpQuatJme.x, tmpQuatJme.y, tmpQuatJme.z, tmpQuatJme.w).normalize()

        stepContext.dtSeconds = dt
        stepContext.worldPosition.set(tmpPos.x, tmpPos.y, tmpPos.z)
        stepContext.worldRotation.set(tmpWorldQuat)
        stepContext.worldVelocity.set(tmpVel.x, tmpVel.y, tmpVel.z)
        stepContext.worldAngularVelocity.set(tmpAngVel.x, tmpAngVel.y, tmpAngVel.z)

        // 转入机身局部体轴系（+X左、+Y上、+Z前）
        tmpJomlVec.set(tmpVel.x, tmpVel.y, tmpVel.z)
        tmpWorldQuat.transformInverse(tmpJomlVec)
        stepContext.localVelocity.set(tmpJomlVec)

        tmpJomlVec.set(tmpAngVel.x, tmpAngVel.y, tmpAngVel.z)
        tmpWorldQuat.transformInverse(tmpJomlVec)
        stepContext.localAngularVelocity.set(tmpJomlVec)

        stepContext.grounded = landingGear.supported
        stepContext.weightOnWheelsRatio = landingGear.weightOnWheelsRatio
        stepContext.gearDeploy = landingGear.gearDeploy
        stepContext.radarAltitudeM = measureRadarAltitude(currentSpace, tmpPos)
        stepContext.unloadedChunkAhead = terrainController.unloadedChunkAhead

        if (airIn != null) {
            stepContext.input.setFrom(airIn)
        } else {
            stepContext.input.clear()
            stepContext.input.engineActive = input.engineActive
        }

        dynamics.step(stepContext, wrenchOut)
        if (wrenchOut.forceWorld.isFinite) {
            tmpVel.set(wrenchOut.forceWorld.x, wrenchOut.forceWorld.y, wrenchOut.forceWorld.z)
            tree.addBaseForce(tmpVel)
        }
        if (wrenchOut.torqueWorld.isFinite) {
            tmpAngVel.set(wrenchOut.torqueWorld.x, wrenchOut.torqueWorld.y, wrenchOut.torqueWorld.z)
            tree.addBaseTorque(tmpAngVel)
        }

        val kin = query.kinematics()
        val positions = kin.jointPositions()
        val velocities = kin.jointVelocities()
        val steeringCmd = stepContext.input.wheelSteering()
        landingGear.prepare(
            kin = kin,
            positions = positions,
            velocities = velocities,
            dt = dt,
            forwardSpeedMps = stepContext.localVelocity.z.toDouble(),
            steeringInput = steeringCmd,
            brakeInput = stepContext.input.brakeInput || !stepContext.input.hasPilot,
            requestedGearUp = stepContext.input.gearUpCommanded,
        )

        gunMount?.let { mount ->
            stabilizerInput.set(
                stabilizerMode = aimStabilizer,
                worldAimDir = aimWorldDir,
                hullRotation = tmpWorldQuat,
                hullOmegaWorldX = stepContext.worldAngularVelocity.x.toDouble(),
                hullOmegaWorldY = stepContext.worldAngularVelocity.y.toDouble(),
                hullOmegaWorldZ = stepContext.worldAngularVelocity.z.toDouble(),
                mountPitchRad = gunAssembly?.mountPitchRad ?: 0.0,
                mountRollRad = gunAssembly?.mountRollRad ?: 0.0,
            )
            mount.prepare(
                positions,
                velocities,
                aimYawRad,
                aimPitchRad,
                dt,
                active = aimActive,
                overturned = false,
                stabilizer = stabilizerInput,
            )
        }

        terrainController.guardHighSpeedTunneling(currentSpace, tree, chassis, dt, impactAccumulator)
        return true
    }

    private fun measureRadarAltitude(currentSpace: MultiBodySpace, comPos: Vector3f): Double {
        tmpRayHits.clear()
        val bottomOffset = airSpec.chassisHalfExtents.y.toFloat() * 0.5f
        tmpRayFrom.set(comPos.x, comPos.y - bottomOffset, comPos.z)
        tmpRayTo.set(comPos.x, comPos.y - bottomOffset - RADAR_RAY_MAX_M, comPos.z)
        currentSpace.rayTest(tmpRayFrom, tmpRayTo, tmpRayHits)
        var minFrac = 1.0f
        var hitAny = false
        for (i in 0 until tmpRayHits.size) {
            val hit = tmpRayHits[i]
            val obj = hit.collisionObject ?: continue
            if (obj === chassis || obj.owner === host) continue
            if (obj.collisionGroup and CollisionGroups.DRIVABLE == 0 && !obj.isStatic) continue
            val f = hit.hitFraction
            if (f.isFinite() && f < minFrac) {
                minFrac = f
                hitAny = true
            }
        }
        return if (hitAny) (minFrac * RADAR_RAY_MAX_M).toDouble() else RADAR_RAY_MAX_M.toDouble()
    }

    override fun afterSolve() {
        level.assertPhysicsThread()
        val dt = level.substepStamp?.dtSeconds ?: nominalStepSeconds
        landingGear.afterSolve(dt, queries)
        supported = landingGear.supported
    }

    override fun wakeUp() {
        queries?.wakeUp()
        chassis.activate(true)
    }

    override fun baseMotion(): MultiBodyQueries.PointState = checkNotNull(queries).point(BASE_POINT)

    override fun rotation(): Quaternionf = chassis.getPhysicsRotation(null).joml().normalize()

    override fun isSupported(): Boolean = supported

    val currentGearDeploy: Double get() = landingGear.gearDeploy
    val airPhysicsSpec: AirPhysicsSpec get() = airSpec

    override val consumesImpulses: Boolean get() = queries != null

    override fun applyImpulses(source: Queue<TreeImpulseEvent>) {
        val query = queries ?: return
        val currentSpace = space ?: return
        if (source.isNotEmpty()) {
            query.wakeUp()
        }
        TreeImpulses.applyQueued(source, currentSpace, tree, query, gunMount, baseInertia, rotation())
    }

    override fun aimGuns(
        turretYawRad: Double,
        barrelPitchRad: Double,
        active: Boolean,
        worldAimDir: Vec3?,
        stabilizerType: StabilizerType,
    ) {
        aimYawRad = turretYawRad
        aimPitchRad = barrelPitchRad
        aimActive = active
        aimWorldDir = worldAimDir
        aimStabilizer = stabilizerType
    }

    override fun gunMountState(): GunMountState? {
        val mount = gunMount ?: return null
        val query = queries ?: return null
        return mount.state(query.jointPositions(), query.jointVelocities())
    }

    override val hasRecoilSlide: Boolean get() = (gunAssembly?.recoilLink ?: -1) >= 0

    override fun captureRunningGear(
        frame: Long,
        update: Long,
        seconds: Double,
        base: MultiBodyQueries.PointState,
        rotation: Quaternionf,
    ): VehiclePhysicsRenderState {
        val dt = level.substepStamp?.dtSeconds ?: nominalStepSeconds
        if (captureCollisionForDiagnostics ||
            TrackedTerrainDebugService.watchingAnyone()
        ) {
            collisionDebug = TrackedCollisionDebug.captureTreeSnapshot(
                epoch = collisionDebugEpoch.incrementAndGet(),
                update = update,
                vehicle = vehicle,
                tree = tree,
                base = base,
                rotation = rotation,
                gunAssembly = gunAssembly,
            ) { out, basePos, baseRot ->
                landingGear.appendDebugWheels(out, basePos, baseRot)
            }
        } else if (collisionDebug != null) {
            collisionDebug = null
        }
        return VehiclePhysicsRenderState(
            physicsFrame = frame,
            wheels = landingGear.captureWheelStates(dt),
            grounded = supported,
            air = wrenchOut.writeToRender(
                gearUpCommanded = landingGear.gearUpCommanded,
                gearDeploy = landingGear.gearDeploy.toFloat(),
                hoverEngaged = stepContext.input.hoverEngaged,
                gearCompressions = landingGear.gearCompressions(),
            ),
        )
    }

    override fun terrainDebugMesh(): TrackedTerrainDebugMesh? = null
    override fun terrainDebugEpoch(): Long = 0L
    override fun terrainInstalledHash(): Long = 0L
    override fun terrainRampCount(): Int = 0
    override fun terrainReady(): Boolean = terrainController.initialTerrainReady
    override fun collisionDebugSnapshot(): TrackedCollisionDebug.Snapshot? = collisionDebug
    override fun debugSupportSummary(): String =
        "${landingGear.debugSummary()} v=${"%.1f".format(wrenchOut.airspeedMps)} agl=${"%.1f".format(stepContext.radarAltitudeM)}"

    private fun releaseBindings() {
        while (bindings.isNotEmpty()) {
            bindings.last().close()
            bindings.removeLast()
        }
        gunMount?.unbind()
        landingGear.unbind()
        queries = null
        supported = false
    }

    override fun close() {
        level.assertPhysicsThread()
        releaseBindings()
        space?.removeMultiBody(tree)
        space = null
        rebuild?.dispose()
        rebuild = null
        landingGear.closeColliders()
        for (collider in hullColliders) {
            collider.owner = null
            BodyRuntime.remove(collider)
        }
        hullColliders.clear()
    }

    internal companion object {
        const val BASE = TreeImpulses.BASE_LINK
        val BASE_POINT = MultiBodyQueries.Point(BASE, Vector3d.ZERO)
        const val RADAR_RAY_MAX_M = 35f
        const val AIR_BODY_MASK = CollisionGroups.DRIVABLE or
            CollisionGroups.CHASSIS or
            CollisionGroups.PHYSICS_BODY or
            CollisionGroups.PAWN or
            CollisionGroups.WHEEL or
            CollisionGroups.TRACK_LINK

        /**
         * 保留 Bullet 真实 3D 复合物体主惯量的同时，为极薄机翼或单轴偏置形状提供对称正定下界，
         * 避免多体树某自由度因微惯量发生角加速度发散。
         */
        fun clampPositiveInertia(raw: Vector3d, massKg: Double, halfExtents: Vec3): Vector3d {
            val factor = (massKg / 12.0) * 0.25
            val hx2 = max(halfExtents.x, 0.35).let { it * it }
            val hy2 = max(halfExtents.y, 0.25).let { it * it }
            val hz2 = max(halfExtents.z, 0.45).let { it * it }
            val minIx = factor * (hy2 * 4.0 + hz2 * 4.0)
            val minIy = factor * (hx2 * 4.0 + hz2 * 4.0)
            val minIz = factor * (hx2 * 4.0 + hy2 * 4.0)
            return Vector3d(
                max(if (raw.x().isFinite()) raw.x() else minIx, minIx),
                max(if (raw.y().isFinite()) raw.y() else minIy, minIy),
                max(if (raw.z().isFinite()) raw.z() else minIz, minIz),
            )
        }
    }
}
