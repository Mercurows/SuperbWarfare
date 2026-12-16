package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.Mod
import cn.solarmoon.spark_core.physics.PhysicsSuspensionSolver
import cn.solarmoon.spark_core.physics.SideSuspensionInput
import cn.solarmoon.spark_core.physics.VehicleControlMode
import cn.solarmoon.spark_core.physics.PhysicsHost
import cn.solarmoon.spark_core.physics.body.*
import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import cn.solarmoon.spark_core.util.PPhase
import cn.solarmoon.spark_core.physics.level.PhysicsLevelNotRunningException
import cn.solarmoon.spark_core.physics.query.sweepBody
import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelRole
import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelSide
import com.atsuishio.superbwarfare.physics.tracked.AnimatedBeltRuntime
import com.atsuishio.superbwarfare.physics.tracked.TreeImpulseEvent
import com.atsuishio.superbwarfare.physics.tracked.TerrainEnvelope
import com.atsuishio.superbwarfare.physics.tracked.TerrainMeshInstallResult
import com.atsuishio.superbwarfare.physics.tracked.TerrainMeshPlan
import com.atsuishio.superbwarfare.physics.tracked.CompiledTerrain
import com.atsuishio.superbwarfare.physics.tracked.TrackedArticulationRuntime
import com.atsuishio.superbwarfare.physics.wheeled.SteeringGeometry
import com.atsuishio.superbwarfare.physics.wheeled.WheelPlanPoint
import com.atsuishio.superbwarfare.physics.wheeled.WheeledTerrain
import com.atsuishio.superbwarfare.physics.wheeled.WheeledTreeRuntime
import com.atsuishio.superbwarfare.physics.tracked.TrackedDebugInspectable
import com.atsuishio.superbwarfare.physics.tracked.TrackedLocalTerrainController
import com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainAutoSampler
import com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainSampleResult
import com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainSampler
import com.atsuishio.superbwarfare.physics.tracked.TrackedTreeRuntime
import com.atsuishio.superbwarfare.physics.tracked.toMinecraft
import cn.solarmoon.spark_core.physics.terrain.TerrainRegionSnapshotResult
import com.jme3.bullet.MultiBodySpace
import com.jme3.bullet.RotationOrder
import com.jme3.bullet.PhysicsSpace
import com.jme3.bullet.SolverMode
import com.jme3.bullet.collision.PhysicsCollisionObject
import com.jme3.bullet.collision.shapes.CollisionShape
import com.jme3.bullet.collision.shapes.BoxCollisionShape
import com.jme3.bullet.collision.shapes.CompoundCollisionShape
import com.jme3.bullet.collision.shapes.CylinderCollisionShape
import com.jme3.bullet.collision.shapes.SphereCollisionShape
import com.jme3.bullet.joints.New6Dof
import com.jme3.bullet.joints.motors.MotorParam
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Matrix3f
import com.jme3.math.Vector3f
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.*

internal data class DriveFrame(
    val sequence: Long = 0,
    val timing: VehicleInputTiming? = null,
    val tracked: com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleRuntime.DriveCommand =
        com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleRuntime.DriveCommand.COAST,
    val mode: VehicleControlMode = VehicleControlMode.PASSIVE,
    /** Normalised demand for the left and right ground contact groups. */
    val leftDrive: Double = 0.0,
    val rightDrive: Double = 0.0,
    /**
     * Longitudinal demand of the whole vehicle, independent of the steering
     * split. A differential turn must never be able to cancel the throttle by
     * saturating one side, so this is carried explicitly instead of being
     * re-derived from [leftDrive]/[rightDrive].
     */
    val centerDrive: Double = 0.0,
    val targetSpeed: Double = 0.0,
    /** Signed steering demand. Positive is a right turn. */
    val steering: Double = 0.0,
    /** Turret yaw servo target in radians, relative to the chassis. */
    val turretYaw: Float = 0f,
    /** Barrel pitch servo target in radians, relative to the turret. */
    val barrelPitch: Float = 0f,
    /** True when a passenger actively controls the turret gun mount. */
    val turretControlled: Boolean = false,
    /** World-space unit aim direction for 60 Hz real-physics gyroscopic turret stabilization, or null. */
    val turretWorldAimDir: Vec3? = null,
    /** Active stabilizer tier (`NONE` / `VERTICAL` / `TWO_PLANE`) for the main turret. */
    val turretStabilizer: com.atsuishio.superbwarfare.data.vehicle.subdata.StabilizerType =
        com.atsuishio.superbwarfare.data.vehicle.subdata.StabilizerType.NONE,
    /** Local linear acceleration commands for flight vehicles. */
    val acceleration: Vec3 = Vec3.ZERO,
    /** Desired local angular velocity for flight attitude control. */
    val angularVelocity: Vec3 = Vec3.ZERO,
    val aerodynamicLift: Boolean = false,
    val engineActive: Boolean = false,
    val awake: Boolean = false,
    val brake: Boolean = false,
    /** 空中载具 6-DOF 飞控输入快照；地面载具为 null。 */
    val airInput: com.atsuishio.superbwarfare.physics.air.AirControlInput? = null,
    /** 水面舰艇 5 点水面高度与操舵输入快照；非船舰载具为 null。 */
    val shipInput: com.atsuishio.superbwarfare.physics.water.ShipControlInput? = null,
    /** 两栖地面载具 5 点水面高度与损伤快照；非两栖载具为 null。 */
    val amphibiousInput: com.atsuishio.superbwarfare.physics.water.AmphibiousWaterInput? = null,
)

internal data class RigidState(val frame: Long, val sequence: Long, val position: Vec3,
    val rotation: Quaternionf, val velocity: Vec3, val angularVelocity: Vec3, val grounded: Boolean)
internal data class VehicleImpact(val otherOwner: PhysicsHost?, val contact: ContactSnapshot)
data class VehiclePhysicsDiagnostic(val frame: Long, val waitingForTerrain: Boolean, val position: Vec3,
    val velocity: Vec3)

data class VehicleStabilityObservation(val samples: Int, val maxDisplacement: Double,
    val maxHorizontalSpeed: Double, val minSupportContacts: Int, val terrainLost: Boolean,
    /** Largest horizontal spin (rad/s) over the observation window. */
    val maxAngularSpeed: Double = 0.0,
    /** Largest substep change of the horizontal spin (rad/s), a jitter probe. */
    val maxAngularDelta: Double = 0.0,
    /** Substep count whose spin change exceeded the jitter threshold. */
    val angularJitterSteps: Int = 0)

/** One compound of thin-margin boxes in the owner's frame; null for an empty part list. */
internal fun compoundBoxShape(parts: List<CollisionPart>): CompoundCollisionShape? {
    if (parts.isEmpty()) return null
    return CompoundCollisionShape(parts.size).apply {
        parts.forEach { part ->
            val child = BoxCollisionShape(part.half.bullet()).apply { margin = .001f }
            val rotation = Matrix3f()
            part.rotation.bullet().toRotationMatrix(rotation)
            addChildShape(child, part.center.bullet(), rotation)
        }
    }
}

/** All native fields below are confined to PhysicsLevel's worker. */
internal class VehicleBody(
    val physics: PhysicsLevel,
    val ownerHost: PhysicsHost,
    val spec: VehiclePhysicsSpec,
    initial: RigidState,
    private val onSnapshotReady: (() -> Unit)? = null,
) {
    val clientSide: Boolean get() = spec.clientSide
    val half: Vec3 get() = spec.half
    val localCenter: Vec3 get() = spec.localCenter
    val pivot: Double get() = spec.pivot
    val settings: VehiclePhysicsSettings get() = spec.settings
    val mass: Float get() = spec.massKg
    val anchored: Boolean get() = spec.anchored
    val groundVehicle: Boolean get() = spec.groundVehicle
    val trackedVehicle: Boolean get() = spec.trackedVehicle
    val flightVehicle: Boolean get() = spec.flightVehicle
    @Volatile var state = initial
    @Volatile var command = DriveFrame(turretYaw = spec.initialTurretYaw, barrelPitch = spec.initialBarrelPitch)
    @Volatile var disposed = false
    @Volatile var ready = false
    /** Set when the tracked mechanism cannot be assembled. The hull must not become ready. */
    @Volatile var assemblyFailed = false
        private set
    @Volatile var authoritative: RigidState? = null
    @Volatile var authoritativeRender: VehiclePhysicsRenderState? = null
    val impacts = ConcurrentLinkedQueue<VehicleImpact>()
    private val impulses = ConcurrentLinkedQueue<Pair<Vec3, Vec3?>>()
    private val impulseTraces = java.util.concurrent.atomic.AtomicInteger()
    private val angularImpulses = ConcurrentLinkedQueue<Vec3>()
    private val recoils = ConcurrentLinkedQueue<TreeImpulseEvent.Recoil>()
    /** Physics-thread scratch queue handed to the multibody runtime each step. */
    private val treeImpulses = java.util.ArrayDeque<TreeImpulseEvent>()

    /** World up, never the tilted chassis axis; see the wheel oleo pair. */
    private val WORLD_UP = Vector3f(0f, 1f, 0f)
    lateinit var body: PhysicsRigidBody
        private set
    lateinit var box: BoxCollisionShape
        private set
    @Volatile var renderState = VehiclePhysicsRenderState()
        private set
    @Volatile var snapshot = VehicleSnapshot(initial, VehiclePhysicsRenderState())
        private set
    /** Game-thread deduplication watermark for [VehiclePhysics.flushSnapshot]. */
    internal var lastSentUpdate: Long = Long.MIN_VALUE
    internal var lastSentEpoch: Long = Long.MIN_VALUE
    internal var lastSentGeneration: Long = Long.MIN_VALUE
    internal var lastSentSequence: Long = Long.MIN_VALUE
    /** Coalesces worker-to-main-thread snapshot flush notifications within one step batch. */
    internal val flushQueued = java.util.concurrent.atomic.AtomicBoolean(false)
    val snapshotTimeline = VehicleSnapshotTimeline()
    @Volatile private var presentation: VehicleSnapshot? = null
    private var physicsUpdate = 0L
    private var simulationSeconds = 0.0
    private var bodyGeneration = 1L
    private var snapshotSequence = 0L
    private var lastPublishedBatchId = Long.MIN_VALUE
    private var lastPublishedStepIndex = -1
    private var lastPublishWallNanos = 0L
    private val snapshotCadence = VehicleSnapshotCadence()
    @Volatile var diagnostic: VehiclePhysicsDiagnostic? = null
        private set
    @Volatile var stabilityObservation: VehicleStabilityObservation? = null
        private set
    private var observationOrigin: Vec3? = null
    private var observationSteps = 0
    private var lastObservationSpin = 0.0
    private var observationSpinPrimed = false
    /**
     * S2 tracked running gear, present only for an engine type of TRACK.
     *
     * The chassis body above is the caller-owned hull; this runtime owns the
     * wheels, mounts, runs and end constraints. It is created after the hull is
     * in the world and closed before the hull is removed.
     */
    @Volatile var tracked: com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleRuntime? = null
        private set
    private var articulation: VehicleTreeRuntime? = null

    /**
     * The D7 material-belt runtime while one is installed, for read-only physics-thread observation.
     * Null when running the R1 animated-belt runtime, before creation, or after teardown.
     */
    internal val trackedArticulation: TrackedArticulationRuntime? get() = articulation as? TrackedArticulationRuntime

    /**
     * The R1 animated-belt + rigid-wheel runtime while one is installed, for read-only physics-thread
     * observation (wheel forces, belt tension, terrain crest loads).
     */
    internal val animatedBelt: AnimatedBeltRuntime? get() = articulation as? AnimatedBeltRuntime

    /** The wheeled multibody runtime while one is installed, for read-only physics-thread observation. */
    internal val wheeledTree: WheeledTreeRuntime? get() = articulation as? WheeledTreeRuntime

    /** 空中载具多体运行时（直升机/固定翼/无人机/飞艇），供物理线程只读诊断与着陆分级使用。 */
    internal val airTree: com.atsuishio.superbwarfare.physics.air.AirVehicleTreeRuntime?
        get() = articulation as? com.atsuishio.superbwarfare.physics.air.AirVehicleTreeRuntime

    /** 水面舰艇多体运行时（快艇/小艇），供物理线程只读诊断使用。 */
    internal val shipTree: com.atsuishio.superbwarfare.physics.water.ShipTreeRuntime?
        get() = articulation as? com.atsuishio.superbwarfare.physics.water.ShipTreeRuntime

    /** 固定炮台与牵引火炮多体运行时。 */
    internal val staticTurretTree: com.atsuishio.superbwarfare.physics.turret.StaticTurretTreeRuntime?
        get() = articulation as? com.atsuishio.superbwarfare.physics.turret.StaticTurretTreeRuntime

    internal val airSpec: com.atsuishio.superbwarfare.physics.air.AirPhysicsSpec?
        get() = spec.airSpec

    internal val shipSpec: com.atsuishio.superbwarfare.physics.water.ShipPhysicsSpec?
        get() = spec.shipSpec

    internal val amphibiousSpec: com.atsuishio.superbwarfare.physics.water.AmphibiousWaterSpec?
        get() = spec.amphibiousSpec

    internal val staticTurretSpec: com.atsuishio.superbwarfare.physics.turret.StaticTurretSpec?
        get() = spec.staticTurretSpec

    internal val currentAirGearDeploy: Double
        get() = airTree?.currentGearDeploy ?: 1.0

    /** Unified read-only debug target for `/sbwtest bt show|status` across rigid and multibody paths. */
    internal val trackedDebug: TrackedDebugInspectable? get() = tracked ?: (articulation as? TrackedDebugInspectable)

    /** What the local terrain under a pending or live multibody must cover and how it is built. */
    private class ArticulatedTerrain(
        val vehicleId: String,
        val envelope: TerrainEnvelope,
        val terrain: CompiledTerrain,
    )

    /** Set while this vehicle is a multibody tree instead of rigid bodies. */
    @Volatile private var articulatedTerrain: ArticulatedTerrain? = null
    private val articulatedRegion by lazy { TrackedTerrainSampler.allocateRegionRequestId() }
    private val articulatedPlacementQueued = AtomicBoolean()
    private var articulationRevision = 0L
    /** Idempotent teardown result; also used by the physics layer to wait. */
    private val closeFuture = java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CompletableFuture<Void>?>()
    /**
     * S4 drive demand, published from the game thread each tick.
     *
     * Kept as plain data so the physics thread never reads entity state.
     */
    val trackedCommand get() = command.tracked
    private var preparedInput: DriveFrame? = null
    private var articulationInputNanos = 0L
    private var solvedTiming: VehicleInputTiming? = null
    private val latencyWindow = VehicleLatencyWindow()
    private var nextArrivalReport = 0L
    private var nextDrawReport = 0L
    private val motionWindow = VehicleMotionWindow()
    private var nextMotionReport = 0L

    fun startStabilityObservation(steps: Int) {
        physics.submitImmediateTask {
            observationOrigin = null
            observationSteps = steps.coerceIn(1, 3600)
            // Prime on the first physics sample. The request arrives from the
            // game thread and can be consumed one substep after the moving
            // vehicle has changed its yaw rate; reading here would still make
            // that scheduling gap look like a turn spike.
            lastObservationSpin = 0.0
            observationSpinPrimed = false
            stabilityObservation = VehicleStabilityObservation(0, 0.0, 0.0, Int.MAX_VALUE, false)
        }
    }
    internal val isGrounded: Boolean get() = grounded
    private var grounded = false
    private var bodyGrounded = false
    private var leftSuspension = SideSuspensionState()
    private var rightSuspension = SideSuspensionState()
    private var terrainWaiting = false
    private var lastSequence = 0L
    private var renderLeftTravel = 0f
    private var renderRightTravel = 0f
    private var renderInitialized = false
    private var currentContactSupport = 0f
    private var previousContactSupport = 0f
    private val wheels = ArrayList<WheelRuntime>()
    private var heldMotion: List<Triple<PhysicsRigidBody, Vector3f, Vector3f>> = emptyList()
    private var hasReadyTerrain = false
    private var terrainIssue: String? = null
    private val diagnosticSteps = Integer.getInteger("superbwarfare.physics.traceSteps", 0).coerceIn(0, 3600)
    private var diagnosticSamples = 0
    private var presentationTraceSamples = 0
    private var arrivalTraceSamples = 0
    private var turretBody: PhysicsRigidBody? = null
    private var turretJoint: New6Dof? = null
    private var barrelBody: PhysicsRigidBody? = null
    private var barrelJoint: New6Dof? = null
    /** Total mass reserved for the independent wheel bodies. */
    private val wheelMassTotal: Float get() = spec.massPlan.wheelMassKg
    /** Total mass reserved for the constrained turret and barrel bodies. */
    private val articulationMassTotal: Float get() = spec.massPlan.articulationMassKg
    /**
     * Hull mass. It is a plan value, never `mass - running gear` recomputed here:
     * the plan is the only place that knows whether a tracked running gear or a
     * wheeled share already owns part of the authored mass.
     */
    private val chassisMass: Float get() = spec.massPlan.chassisMassKg
    /** Last immutable render projection accepted from the server on a client. */
    private var clientAuthoritativeRender: VehiclePhysicsRenderState? = null
    private var clientRenderTarget: VehiclePhysicsRenderState? = null
    private var clientRenderCurrent: VehiclePhysicsRenderState? = null

    private data class WheelSuspensionState(
        var travel: Float = 0f,
        var force: Float = 0f,
        var grounded: Boolean = false,
        var missedSteps: Int = 0,
        var normal: Vector3f = Vector3f.UNIT_Y.clone(),
    )

    private class WheelRuntime(
        val station: WheelStationSpec,
        val body: PhysicsRigidBody,
        val joint: New6Dof,
        val probe: SphereCollisionShape,
        var suspension: WheelSuspensionState = WheelSuspensionState(),
        var steeringAngle: Float = 0f,
        var spin: Float = 0f,
    )

    private data class SideSuspensionState(
        var travel: Float = 0f,
        var force: Float = 0f,
        var grounded: Boolean = false,
        var missedSteps: Int = 0,
        var normal: Vector3f = Vector3f.UNIT_Y.clone(),
    )

    /** Match VehicleEntity's pivoted Default transform exactly. */
    fun center(origin: Vec3, rotation: Quaternionf) =
        origin.add(0.0, pivot, 0.0).add(rotation.rotate(localCenter))
    fun origin(center: Vec3, rotation: Quaternionf) =
        center.subtract(rotation.rotate(localCenter)).add(0.0, -pivot, 0.0)

    fun markAssemblyFailed() {
        assemblyFailed = true
        ready = false
    }

    fun closeInProgress(): Boolean = closeFuture.get()?.isDone == false

    fun closeNeedsRetry(): Boolean = closeFuture.get()?.isCompletedExceptionally == true

    fun create() {
        physics.assertPhysicsThread()
        if (disposed) return
        // Server-authoritative multibody vehicles present server snapshots directly on the client
        // main thread via `present()`; skip creating a redundant kinematic client rigid body so
        // ClientPhysicsLevel does not run a duplicate 60 Hz simulation or build client terrain.
        if (presented) {
            ready = true
            return
        }
        if (trackedVehicle && !clientSide) {
            val reason = TrackedPhysicsAdmission.rejectReason(spec.trackedSpec, spec.massPlan)
            if (reason != null) {
                Mod.LOGGER.error("Tracked vehicle {} refused before body creation: {}", spec.diagnosticName, reason)
                markAssemblyFailed()
                return
            }
            val runningGear = checkNotNull(spec.trackedSpec)
            if (runningGear.animatedBelt != null &&
                System.getProperty("spark.physics.articulation.level") != "false" &&
                physics.physicsSpace() is MultiBodySpace
            ) {
                articulatedTerrain = articulatedTerrain(
                    runningGear.vehicleId, TerrainEnvelope.of(runningGear), runningGear.terrain,
                )
                return
            }
        }
        if (!clientSide && usesWheeledMultibody()) {
            articulatedTerrain = wheeledTerrain()
            return
        }
        if (!clientSide && usesAirMultibody()) {
            placeAirMultibody()
            return
        }
        if (!clientSide && usesShipMultibody()) {
            placeShipMultibody()
            return
        }
        if (!clientSide && usesStaticTurretMultibody()) {
            placeStaticTurretMultibody()
            return
        }
        createRigidVehicle(createHullShape())
    }

    /**
     * Wheeled vehicles take the multibody path under the same opt-in as the 99A. Without
     * it (the default Core build) they keep the rigid-body wheel path. Both logical sides
     * decide this part from the spec; the server also needs a multibody physics space.
     */
    private val admitsWheeledMultibody: Boolean by lazy {
        groundVehicle && !trackedVehicle && !anchored && spec.massPlan.wheelMassKg > 0f &&
            SteeringGeometry.of(spec.wheelStations.map { WheelPlanPoint(it.center.x, it.center.z) }) != null &&
            System.getProperty("spark.physics.articulation.level") != "false"
    }

    private val admitsAirMultibody: Boolean by lazy {
        spec.airSpec != null && !anchored &&
            System.getProperty("spark.physics.articulation.level") != "false"
    }

    private val admitsShipMultibody: Boolean by lazy {
        spec.shipSpec != null && !anchored &&
            System.getProperty("spark.physics.articulation.level") != "false"
    }

    private val admitsStaticTurretMultibody: Boolean by lazy {
        spec.staticTurretSpec != null && !anchored &&
            System.getProperty("spark.physics.articulation.level") != "false"
    }

    /** True on either side for a vehicle driven by the wheeled multibody tree. */
    val wheeledMultibody: Boolean
        get() = admitsWheeledMultibody && (clientSide || articulatedTerrain != null)

    /** 标识该载具在当前端正处于空中多体树物理（或客户端镜像）托管下。 */
    val airMultibody: Boolean
        get() = admitsAirMultibody && (clientSide || articulation is com.atsuishio.superbwarfare.physics.air.AirVehicleTreeRuntime)

    /** 标识该载具在当前端正处于水面舰艇多体物理（或客户端镜像）托管下。 */
    val shipMultibody: Boolean
        get() = admitsShipMultibody && (clientSide || articulation is com.atsuishio.superbwarfare.physics.water.ShipTreeRuntime)

    /** 标识该载具在当前端正处于固定炮台/牵引火炮多体物理（或客户端镜像）托管下。 */
    val staticTurretMultibody: Boolean
        get() = admitsStaticTurretMultibody && (clientSide || articulation is com.atsuishio.superbwarfare.physics.turret.StaticTurretTreeRuntime)

    /**
     * A client mirror that draws the vehicle from the server's snapshots and simulates none
     * of it: tracked vehicles, wheeled multibody, air multibody, ship multibody, and static turrets.
     */
    val presented: Boolean
        get() = clientSide && (trackedVehicle || admitsWheeledMultibody || admitsAirMultibody || admitsShipMultibody || admitsStaticTurretMultibody)

    private fun usesWheeledMultibody(): Boolean =
        admitsWheeledMultibody && physics.physicsSpace() is MultiBodySpace

    private fun usesAirMultibody(): Boolean =
        admitsAirMultibody && physics.physicsSpace() is MultiBodySpace

    private fun usesShipMultibody(): Boolean =
        admitsShipMultibody && physics.physicsSpace() is MultiBodySpace

    private fun usesStaticTurretMultibody(): Boolean =
        admitsStaticTurretMultibody && physics.physicsSpace() is MultiBodySpace

    /** Terrain policy for wheeled vehicles (proportional planar ramps over block steps), sized to this hull. */
    private fun wheeledTerrain(): ArticulatedTerrain = articulatedTerrain(
        spec.diagnosticName,
        wheeledTerrainEnvelope(),
        CompiledTerrain.compile(WheeledTerrain.definitionFor(spec)),
    )

    /** Common terrain setup for any articulated ground vehicle: expand window radius so long hulls never clip. */
    private fun articulatedTerrain(
        label: String,
        envelope: TerrainEnvelope,
        policy: CompiledTerrain,
    ): ArticulatedTerrain {
        // Lowest possible hull or wheel contact in chassis coordinates, including full droop.
        var bottomY = envelope.minY
        if (spec.collisionParts.isEmpty()) {
            bottomY = minOf(bottomY, -half.y - settings.centerOfMassOffset.y)
        }
        for (part in spec.collisionParts) {
            val localUp = part.rotation.transformInverse(org.joml.Vector3f(0f, 1f, 0f))
            val reach = abs(localUp.x) * part.half.x + abs(localUp.y) * part.half.y + abs(localUp.z) * part.half.z
            bottomY = minOf(bottomY, part.center.y - reach)
        }
        for (side in spec.trackedSpec?.sides?.values.orEmpty()) {
            for (wheel in side.wheels) {
                val rest = side.envelope?.wheelCenters?.get(wheel.index) ?: wheel.bindCenter
                val extra = spec.trackedSpec?.animatedBelt?.wheelContactExtraRadiusM ?: 0.0
                bottomY = minOf(bottomY, rest.y - wheel.radius - side.belt.thicknessM - extra - side.mount(wheel.index).limitDownM)
            }
        }
        val assembly = envelope.copy(minY = bottomY)
        val configured = policy.forVehicle(settings.bulletRamps, trackedVehicle)
        val radius = ceil(TrackedTerrainSampler.radius(assembly, configured)).toInt()
        return ArticulatedTerrain(
            label,
            assembly,
            configured.copy(windowRadiusBlocks = maxOf(configured.windowRadiusBlocks, radius)),
        )
    }

    /** Chassis-local box around the hull and every wheel over its whole suspension travel. */
    private fun wheeledTerrainEnvelope(): TerrainEnvelope {
        var minX = -half.x
        var maxX = half.x
        var minY = -half.y
        var maxY = half.y
        var minZ = -half.z
        var maxZ = half.z
        for (station in spec.wheelStations) {
            val radius = station.contactRadius
            minX = minOf(minX, station.center.x - station.halfWidth)
            maxX = maxOf(maxX, station.center.x + station.halfWidth)
            minY = minOf(minY, station.center.y - radius - settings.suspensionTravelDown)
            maxY = maxOf(maxY, station.center.y + radius + settings.suspensionTravelUp)
            minZ = minOf(minZ, station.center.z - radius)
            maxZ = maxOf(maxZ, station.center.z + radius)
        }
        return TerrainEnvelope(minX, maxX, minY, maxY, minZ, maxZ)
    }

    private fun createHullShape(): CollisionShape {
        box = BoxCollisionShape(half.bullet()).apply {
            // Keep the physical hull flush with the authored OBB/model.  The
            // default Bullet margin is large enough to create visible gaps on
            // small vehicles and can make the chassis appear to float.
            margin = .001f
        }
        val hullShape: CollisionShape = if (spec.collisionParts.isEmpty()) {
            if (settings.centerOfMassOffset == Vec3.ZERO) box else CompoundCollisionShape().apply {
                addChildShape(box, settings.centerOfMassOffset.scale(-1.0).bullet())
            }
        } else {
            CompoundCollisionShape(spec.collisionParts.size).apply {
                spec.collisionParts.forEach { part ->
                    val child = BoxCollisionShape(part.half.bullet()).apply { margin = .001f }
                    val rotation = Matrix3f()
                    part.rotation.bullet().toRotationMatrix(rotation)
                    addChildShape(child, part.center.bullet(), rotation)
                }
            }
        }
        // 纯动画履带模式车身完全使用上游 OBB，不再叠加旧物理履带链条专用的 returnSupports 托垫。
        val supports = if (spec.trackedSpec?.animatedBelt != null) {
            emptyList()
        } else {
            spec.trackedSpec?.sides?.values.orEmpty().flatMap { it.returnSupports }
        }
        return if (supports.isEmpty()) hullShape else (hullShape as? CompoundCollisionShape
            ?: CompoundCollisionShape(supports.size + 1).apply { addChildShape(hullShape, Vector3f.ZERO) }).apply {
            for (support in supports) addChildShape(
                BoxCollisionShape(support.halfExtents.bullet()).apply { margin = .001f },
                support.center.bullet(),
            )
        }
    }

    private fun createRigidVehicle(shape: CollisionShape) {
        val supports = spec.trackedSpec?.sides?.values.orEmpty().any { it.returnSupports.isNotEmpty() }
        // Tracked vehicles collide only with their local discrete Bullet
        // terrain mesh. The raw block AABB group is reserved for other physical
        // objects and must never reach a tracked hull. Non-tracked vehicles
        // keep the existing block terrain path.
        val chassisMask = if (trackedVehicle) {
            com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainCollision.TERRAIN_MESH or
                CollisionGroups.CHASSIS or CollisionGroups.PHYSICS_BODY or CollisionGroups.WHEEL or
                CollisionGroups.TRACK_LINK
        } else {
            CollisionGroups.DRIVABLE or CollisionGroups.CHASSIS or CollisionGroups.PHYSICS_BODY or
                CollisionGroups.WHEEL or CollisionGroups.TRACK_LINK
        }
        body = PhysicsRigidBody(shape, if (anchored) 0f else chassisMass).apply {
            name = "sbw_chassis"
            owner = ownerHost
            collisionGroup = CollisionGroups.CHASSIS
            setCollideWithGroups(chassisMask)
            // Only supported conventional ground vehicles enter this path.
            isContactResponse = !clientSide
            friction = settings.friction.coerceIn(0f, 10f)
            restitution = if (groundVehicle) 0f else settings.restitution.coerceIn(0f, 1f)
            setDamping(settings.linearDamping.coerceIn(0f, 1f), settings.angularDamping.coerceIn(0f, 1f))
            setSleepingThresholds(0.05f, 0.05f)
            ccdMotionThreshold = minOf(half.x, half.y, half.z).toFloat().coerceAtLeast(0.05f) * .5f
            ccdSweptSphereRadius = ccdMotionThreshold * .8f
            isKinematic = clientSide
            setProtectGravity(true)
            // Keep the vehicle's configured gravity native to each body. A
            // per-substep equivalent force continually resets sleep timers.
            setGravity(Vector3f(0f, -settings.gravity.toFloat(), 0f))
            // The axle constraints own the chassis/wheel relationship. The
            // only same-owner terrain contact allowed is the private local
            // mesh used by tracked vehicles.
            collideWithOwnerGroups = if (trackedVehicle) {
                com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainCollision.TERRAIN_MESH or
                    (if (supports && spec.trackedSpec?.sides?.values?.none { it.segmentedEnvelopeRuns } == true)
                        CollisionGroups.TRACK_LINK else 0)
            } else {
                CollisionGroups.NONE
            }
        }

        // The chassis must be in Spark before its joints are registered.  The
        // wheel bodies are created after the chassis body, but before reset so
        // the initial pose is applied to the complete constrained assembly.
        physics.addBody(body)
        if (!trackedVehicle && !presented && spec.wheelStations.isNotEmpty()) createWheelBodies()
        if (!clientSide) createArticulation()
        reset(state)
        if (trackedVehicle && !clientSide) createTrackedRuntime()
        body.onResolvedContact { event ->
            // A banked vehicle's support normal must be compared with its
            // current chassis up axis, rather than world Y.
            val chassisUp = body.getPhysicsRotation(null)
                .toRotationMatrix().mult(Vector3f.UNIT_Y, null).normalize()
            val normal = event.snapshot.normal
            val support = normal.x * chassisUp.x + normal.y * chassisUp.y + normal.z * chassisUp.z
            if (support > 0.45 || (groundVehicle && abs(normal.y) > .45f)) bodyGrounded = true
            if (support > 0.45f && event.snapshot.normalImpulse.isFinite()) {
                currentContactSupport += event.snapshot.normalImpulse / physics.stepSeconds
            }
            if (!clientSide && event.snapshot.normalImpulse > mass * 0.05)
                impacts.add(VehicleImpact(event.other.owner, event.snapshot))
        }
        body.onPrePhysicsTick { preStep() }
        body.onPostPhysicsTick {
            if (!clientSide && trackedVehicle) preparedInput?.let { input ->
                val runtime = tracked
                if (runtime?.lastConsumedDriveCommand() === input.tracked &&
                    runtime.lastPreparedSubstep() == physics.substepStamp) {
                    acknowledgeSolvedInput(input, runtime.lastDriveConsumedNanos())
                }
            }
            if (!clientSide) {
                physicsUpdate++
                simulationSeconds += physics.stepSeconds.toDouble()
            }
            previousContactSupport = currentContactSupport
            currentContactSupport = 0f
            grounded = if (trackedVehicle) {
                bodyGrounded || tracked?.beltSupported() == true
            } else {
                grounded || bodyGrounded
            }
            if (!clientSide) {
                state = readState(physics.tickCount, lastSequence)
                if (trackedVehicle) {
                    val now = System.nanoTime()
                    motionWindow.add(body.getPhysicsLocation(null).y.toDouble(), body.getLinearVelocity(null).y.toDouble(), terrainWaiting)
                    if (now >= nextMotionReport) {
                        nextMotionReport = now + 2_000_000_000L
                        Mod.LOGGER.info("[vehicle-solved-motion] vehicle={} stamp={} motion={} terrainRevision={}",
                            spec.diagnosticName, physics.substepStamp, motionWindow.drain(), tracked?.terrainRevision())
                    }
                }
            }
            if (!trackedVehicle && wheels.isNotEmpty()) updateWheelProjection()
            val visualScale = settings.suspensionVisualScale.coerceIn(0f, 1f)
            val visualLimit = settings.suspensionVisualMaxOffset.coerceIn(.005f, 1f)
            val targetLeftTravel = renderLeftTravel.coerceIn(-visualLimit, visualLimit)
            val targetRightTravel = renderRightTravel.coerceIn(-visualLimit, visualLimit)
            // Rendered suspension follows the physical target over several
            // substeps so a contact edge cannot teleport a wheel bone.
            renderLeftTravel += (targetLeftTravel - renderLeftTravel) * .24f
            renderRightTravel += (targetRightTravel - renderRightTravel) * .24f
            // Keep forces, contacts and observations at solver cadence. Only
            // allocate/transport the complete render pose at the base 60 Hz.
            if (clientSide || !trackedVehicle || snapshotCadence.advance(physics.stepSeconds.toDouble())) {
                val authoritativeRender = if (clientSide) clientRenderCurrent else null
                val trackedRender = if (trackedVehicle && !clientSide)
                    tracked?.captureRenderState(physics.tickCount, physicsUpdate, simulationSeconds) else null
                renderState = authoritativeRender ?: VehiclePhysicsRenderState(
                    physicsFrame = physics.tickCount,
                    leftTravel = renderLeftTravel,
                    rightTravel = renderRightTravel,
                    leftForce = leftSuspension.force,
                    rightForce = rightSuspension.force,
                    wheels = trackedRender?.wheelStates() ?: wheels.map { wheel ->
                        WheelRenderState(
                            index = wheel.station.index,
                            side = wheel.station.side,
                            suspensionTravel = (wheel.suspension.travel * visualScale)
                                .coerceIn(-visualLimit, visualLimit),
                            steeringAngle = wheel.steeringAngle,
                            spin = wheel.spin,
                            grounded = wheel.suspension.grounded,
                            steerable = wheel.station.steerable,
                        )
                    },
                    grounded = grounded,
                    tracked = trackedRender,
                )
                if (!clientSide) {
                    val nowNs = System.nanoTime()
                    val stepEpoch = physics.substepStamp?.epoch ?: 0L
                    snapshot = VehicleSnapshot(
                        rigid = state,
                        render = renderState,
                        timing = solvedTiming?.copy(
                            snapshotNanos = nowNs,
                            simulationLagSeconds = physics.stepProgress.lagSeconds,
                        ),
                        worldEpoch = stepEpoch,
                        bodyGeneration = bodyGeneration,
                        physicsUpdate = physicsUpdate,
                        simulationSeconds = simulationSeconds,
                        snapshotSequence = ++snapshotSequence,
                    )
                    notifySnapshotReady(nowNs)
                    if (diagnosticSamples < diagnosticSteps) com.atsuishio.superbwarfare.Mod.LOGGER.info(
                        "[vehicle-snapshot] vehicle={} stamp={} update={} revision={} seconds={}",
                        spec.diagnosticName, physics.substepStamp, snapshot.update,
                        trackedRender?.revision, snapshot.seconds)
                }
            }
            trace("step")
            diagnostic = VehiclePhysicsDiagnostic(physics.tickCount, terrainWaiting, state.position, state.velocity)
            stabilityObservation?.takeIf { it.samples < observationSteps }?.let { previous ->
                val origin = observationOrigin ?: state.position.also { observationOrigin = it }
                val spinVector = body.getAngularVelocity(null)
                val spinAxis = body.getPhysicsRotation(null).toRotationMatrix().mult(Vector3f.UNIT_Y, null)
                val signedSpin = spinVector.dot(spinAxis).toDouble()
                val spin = abs(signedSpin)
                val previousSpin = lastObservationSpin
                val spinDelta = if (observationSpinPrimed) abs(signedSpin - previousSpin) else 0.0
                lastObservationSpin = signedSpin
                observationSpinPrimed = true
                stabilityObservation = VehicleStabilityObservation(previous.samples + 1,
                    max(previous.maxDisplacement, state.position.subtract(origin).horizontalDistance()),
                    max(previous.maxHorizontalSpeed, state.velocity.horizontalDistance()),
                    min(previous.minSupportContacts, if (grounded) 1 else 0),
                    previous.terrainLost || terrainWaiting,
                    max(previous.maxAngularSpeed, spin),
                    max(previous.maxAngularDelta, spinDelta),
                    previous.angularJitterSteps + if (spinDelta > .08) 1 else 0)
            }
        }
        // A tracked server hull stays not-ready until its running gear commits.
        // A missing spec is an admission failure, not a chassis-only vehicle.
        if (!trackedVehicle || clientSide) ready = true
    }

    /**
     * Keeps terrain prepared for a pending or live multibody.
     *
     * For the R1 animated-belt runtime, builds the initial local Bullet triangle mesh
     * (including [com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainMeshPlanner]
     * planar ramps) off the game thread before placing the multibody, then hands ongoing
     * region renewal and async rebuilds to [TrackedLocalTerrainController] via
     * [TrackedTerrainAutoSampler].
     */
    fun maintainArticulatedTerrain() {
        val plan = articulatedTerrain ?: return
        if (disposed || assemblyFailed) return
        val envelope = plan.envelope
        val compiled = spec.trackedSpec
        // The animated-belt and wheeled trees drive on a private local mesh.
        if (compiled == null || compiled.animatedBelt != null) {
            // Once placed, TrackedLocalTerrainController renews the same region id and drives async rebuilds.
            if (ready) return
            val pose = state
            val spawnCenter = center(pose.position, pose.rotation)
            val window = TrackedTerrainSampler.window(spawnCenter, envelope, plan.terrain)
            physics.terrainManager.requestRegion(articulatedRegion, window, requireCollisionBodies = false)
            val snapshot = (physics.terrainManager.snapshotRegion(window) as? TerrainRegionSnapshotResult.Ready)
                ?.snapshot ?: return
            if (!articulatedPlacementQueued.compareAndSet(false, true)) return
            val forward = pose.rotation.rotate(Vec3(0.0, 0.0, 1.0))
            val input = command
            val gate = TrackedLocalTerrainController.rampGateForMotion(
                window = window,
                center = spawnCenter,
                forwardX = forward.x,
                forwardZ = forward.z,
                velX = pose.velocity.x,
                velZ = pose.velocity.z,
                up = pose.rotation.rotate(Vec3(0.0, 1.0, 0.0)),
                driveInput = terrainDriveInput(input),
                pivotDirection = terrainPivotDirection(input),
                envelope = envelope,
            )
            TrackedTerrainAutoSampler.buildAsync(
                level = physics,
                snapshot = snapshot,
                terrain = plan.terrain,
                requestId = 1L,
                runtimeGeneration = 1L,
                rampGate = gate,
                traceRegionId = if (diagnosticSteps > 0) articulatedRegion else null,
                priority = com.atsuishio.superbwarfare.physics.tracked.TerrainRefreshPriority(
                    com.atsuishio.superbwarfare.physics.tracked.TerrainRefreshUrgency.CRITICAL_BOUNDARY,
                    0.0,
                ),
                isStillValid = { !disposed && !assemblyFailed && !ready },
            ) { built ->
                if (disposed || assemblyFailed || ready) {
                    articulatedPlacementQueued.set(false)
                    return@buildAsync
                }
                if (built !is TrackedTerrainSampleResult.Ready) {
                    articulatedPlacementQueued.set(false)
                    return@buildAsync
                }
                physics.submitTask("vehicle multibody placement ${spec.diagnosticName}", PPhase.FRAME_PRE) {
                    if (!disposed && !assemblyFailed && !ready) {
                        placeWithLocalTerrain(built.plan, window, plan)
                    }
                }.whenComplete { _, error ->
                    articulatedPlacementQueued.set(false)
                    if (error != null && !disposed && !isLevelShutdown(error)) {
                        markAssemblyFailed()
                        Mod.LOGGER.error("Multibody placement failed for {}", spec.diagnosticName, error)
                    }
                }
            }
            return
        }
        val pose = state
        val bounds = TrackedTerrainSampler.window(center(pose.position, pose.rotation), envelope, compiled.terrain)
        physics.terrainManager.requestRegion(articulatedRegion, bounds)
        if (ready || !physics.terrainManager.isReady(bounds) || !articulatedPlacementQueued.compareAndSet(false, true)) return
        // Structural changes to the space (trees, attachments, tick listeners) run in FRAME_PRE, outside
        // Bullet's listener iteration (exchange 0189); the task re-checks disposal when it runs.
        physics.submitTask("vehicle multibody placement ${spec.diagnosticName}", PPhase.FRAME_PRE) {
            if (!disposed && !assemblyFailed && !ready && physics.terrainManager.isReady(bounds)) {
                placeMultibody()
            }
        }.whenComplete { _, error ->
            articulatedPlacementQueued.set(false)
            if (error != null && !disposed && !isLevelShutdown(error)) {
                markAssemblyFailed()
                Mod.LOGGER.error("Multibody placement failed for {}", spec.diagnosticName, error)
            }
        }
    }

    private fun placeWithLocalTerrain(
        initialPlan: TerrainMeshPlan,
        window: net.minecraft.world.phys.AABB,
        terrain: ArticulatedTerrain,
    ) {
        check(articulation == null)
        val initial = state
        val spawnCenter = center(initial.position, initial.rotation)
        if (!TrackedTerrainSampler.coversAssembly(window, spawnCenter, terrain.envelope)) return
        val controller = TrackedLocalTerrainController(
            level = physics,
            host = ownerHost,
            vehicleId = terrain.vehicleId,
            terrain = terrain.terrain,
            envelope = terrain.envelope,
            regionRequestId = articulatedRegion,
        )
        val input = command
        val installed = controller.installInitialPlan(initialPlan, window, spawnCenter, initial.rotation,
            initial.velocity, terrainDriveInput(input), terrainPivotDirection(input))
        if (installed == TerrainMeshInstallResult.REJECTED) {
            controller.closeNow()
            return
        }
        val runtime: VehicleTreeRuntime = if (spec.trackedSpec != null) {
            AnimatedBeltRuntime(
                physics, ownerHost, spec, createHullShape(), spec.turret?.let(::articulationShape),
                spec.barrel?.let(::articulationShape), ++articulationRevision, controller,
            )
        } else {
            WheeledTreeRuntime(
                physics, ownerHost, spec, createHullShape(), spec.turret?.let(::articulationShape),
                spec.barrel?.let(::articulationShape), controller,
            )
        }
        articulation = runtime
        try {
            runtime.place(spawnCenter, initial, command.turretYaw, command.barrelPitch)
            if (diagnosticSteps > 0) {
                runtime.chassis.onResolvedContact { controller.traceBlockingContact(it) }
            }
            if (runtime is WheeledTreeRuntime) reportHullImpacts(runtime)
            installStepHooks(runtime, controller)
            ready = true
        } catch (error: Throwable) {
            try {
                removeArticulation()
            } catch (cleanupError: Throwable) {
                error.addSuppressed(cleanupError)
            }
            throw error
        }
    }

    private fun placeMultibody() {
        check(articulation == null)
        val runtime: TrackedTreeRuntime = if (spec.trackedSpec?.animatedBelt != null) {
            AnimatedBeltRuntime(
                physics, ownerHost, spec, createHullShape(), spec.turret?.let(::articulationShape),
                spec.barrel?.let(::articulationShape), ++articulationRevision,
            )
        } else {
            TrackedArticulationRuntime(
                physics, ownerHost, spec, createHullShape(), spec.turret?.let(::articulationShape),
                spec.barrel?.let(::articulationShape), ++articulationRevision,
            )
        }
        articulation = runtime
        try {
            val initial = state
            runtime.place(center(initial.position, initial.rotation), initial, command.turretYaw, command.barrelPitch)
            installStepHooks(runtime)
            ready = true
        } catch (error: Throwable) {
            try {
                removeArticulation()
            } catch (cleanupError: Throwable) {
                error.addSuppressed(cleanupError)
            }
            throw error
        }
    }

    private fun placeAirMultibody() {
        check(articulation == null)
        val airSpec = checkNotNull(spec.airSpec)
        val runtime = com.atsuishio.superbwarfare.physics.air.AirVehicleTreeRuntime(
            physics, ownerHost, spec, airSpec, createHullShape(),
            spec.turret?.let(::articulationShape),
            spec.barrel?.let(::articulationShape),
        )
        articulation = runtime
        try {
            val initial = state
            runtime.place(center(initial.position, initial.rotation), initial, command.turretYaw, command.barrelPitch)
            installStepHooks(runtime)
            ready = true
        } catch (error: Throwable) {
            try {
                removeArticulation()
            } catch (cleanupError: Throwable) {
                error.addSuppressed(cleanupError)
            }
            throw error
        }
    }

    private fun placeShipMultibody() {
        check(articulation == null)
        val shipSpec = checkNotNull(spec.shipSpec)
        val runtime = com.atsuishio.superbwarfare.physics.water.ShipTreeRuntime(
            physics, ownerHost, spec, shipSpec, createHullShape(),
            spec.turret?.let(::articulationShape),
            spec.barrel?.let(::articulationShape),
        )
        articulation = runtime
        try {
            val initial = state
            runtime.place(center(initial.position, initial.rotation), initial, command.turretYaw, command.barrelPitch)
            reportHullImpacts(runtime)
            installStepHooks(runtime)
            ready = true
        } catch (error: Throwable) {
            try {
                removeArticulation()
            } catch (cleanupError: Throwable) {
                error.addSuppressed(cleanupError)
            }
            throw error
        }
    }

    private fun placeStaticTurretMultibody() {
        check(articulation == null)
        val turretSpec = checkNotNull(spec.staticTurretSpec)
        val runtime = com.atsuishio.superbwarfare.physics.turret.StaticTurretTreeRuntime(
            physics, ownerHost, spec, turretSpec, createHullShape(),
            spec.turret?.let(::articulationShape),
            spec.barrel?.let(::articulationShape),
        )
        articulation = runtime
        try {
            val initial = state
            runtime.place(center(initial.position, initial.rotation), initial, command.turretYaw, command.barrelPitch)
            reportHullImpacts(runtime)
            installStepHooks(runtime)
            ready = true
        } catch (error: Throwable) {
            try {
                removeArticulation()
            } catch (cleanupError: Throwable) {
                error.addSuppressed(cleanupError)
            }
            throw error
        }
    }

    /** Hull hits feed collision damage, as the rigid wheeled chassis did. */
    private fun reportHullImpacts(runtime: VehicleTreeRuntime) {
        runtime.chassis.onResolvedContact { event ->
            if (event.snapshot.normalImpulse > spec.massKg * 0.05f) {
                impacts.add(VehicleImpact(event.other.owner, event.snapshot))
            }
        }
    }

    private fun terrainDriveInput(input: DriveFrame): Double =
        if (trackedVehicle) input.tracked.throttle.toDouble() else input.centerDrive

    private fun terrainPivotDirection(input: DriveFrame): Int {
        val drive = input.tracked
        if (!trackedVehicle || !drive.powered || drive.brake || drive.throttle != 0f) return 0
        // The hull faces +Z, with the left track at +X. Right steer produces negative yaw.
        return -drive.steer.compareTo(0f)
    }

    private fun installStepHooks(runtime: VehicleTreeRuntime, localTerrain: TrackedLocalTerrainController? = null) {
        runtime.chassis.onPrePhysicsTick {
            preparedInput = null
            if (ready && !disposed) {
                val input = command
                // Loads change velocities at once and the joint rows read those velocities,
                // so the order is: aim, apply queued loads, then prepare the rows.
                runtime.aimGuns(
                    input.turretYaw.toDouble(),
                    input.barrelPitch.toDouble(),
                    input.turretControlled,
                    input.turretWorldAimDir,
                    input.turretStabilizer,
                )
                feedImpulses(runtime)
                if (runtime.prepare(input)) {
                    preparedInput = input
                    articulationInputNanos = System.nanoTime()
                }
            }
        }
        runtime.chassis.onPostPhysicsTick { onArticulationSolved(runtime, localTerrain) }
    }

    /** Moves everything the game thread queued since the last step into the multibody tree. */
    private fun feedImpulses(runtime: VehicleTreeRuntime) {
        if (!runtime.consumesImpulses) return
        while (true) {
            val (impulse, point) = impulses.poll() ?: break
            treeImpulses.add(TreeImpulseEvent.External(impulse, point))
        }
        while (true) treeImpulses.add(TreeImpulseEvent.HullSpin(angularImpulses.poll() ?: break))
        while (true) treeImpulses.add(recoils.poll() ?: break)
        runtime.applyImpulses(treeImpulses)
    }

    /**
     * True when the body that was actually assembled slides its barrel on a recoil joint. The
     * vehicle data alone cannot tell: without the multibody opt-in the same vehicle is built
     * from rigid bodies, which never consume recoil events. [articulation] is published by the
     * volatile write of [ready].
     */
    val hasRecoilSlide: Boolean
        get() = !anchored && ready && articulation?.hasRecoilSlide == true

    /** Queue one firing recoil; only meaningful for bodies with [hasRecoilSlide]. */
    fun fireRecoil(event: TreeImpulseEvent.Recoil) {
        if (!anchored && event.impulseNs.isFinite() && event.worldDirection.finite() &&
            event.worldPoint?.finite() != false
        ) {
            recoils.add(event)
        }
    }

    private fun onArticulationSolved(runtime: VehicleTreeRuntime, localTerrain: TrackedLocalTerrainController?) {
        if (disposed || !ready) return
        preparedInput?.let { acknowledgeSolvedInput(it, articulationInputNanos) }
        runtime.afterSolve()
        if (runtime is com.atsuishio.superbwarfare.physics.air.AirVehicleTreeRuntime) {
            runtime.impactAccumulator.finishStep(impacts)
        }
        val motion = runtime.baseMotion()
        val rotation = runtime.rotation()
        val center = motion.position().toMinecraft()
        val velocity = motion.velocity().toMinecraft()
        val input = preparedInput ?: command
        localTerrain?.publishSolvedPose(center, rotation, velocity, terrainDriveInput(input), terrainPivotDirection(input))
        grounded = runtime.isSupported()
        physicsUpdate++
        simulationSeconds += checkNotNull(physics.substepStamp).dtSeconds
        val solved = RigidState(physics.tickCount, lastSequence, origin(center, rotation),
            rotation, velocity, motion.angularVelocity().toMinecraft(), grounded)
        val runningGear = runtime.captureRunningGear(solved.frame, physicsUpdate, simulationSeconds, motion, rotation)
        if (diagnosticSamples < diagnosticSteps && runtime is TrackedDebugInspectable &&
            (command.centerDrive != 0.0 || command.tracked.throttle != 0f || solved.velocity.horizontalDistance() > 0.05)) {
            diagnosticSamples++
            val loads = when (runtime) {
                is AnimatedBeltRuntime -> runtime.observe().let { obs ->
                    "wheelNs=${obs.left.wheelNormalImpulsesNs.contentToString()}/${obs.right.wheelNormalImpulsesNs.contentToString()} " +
                        "crestNs=${obs.left.crestNormalImpulsesNs.contentToString()}/${obs.right.crestNormalImpulsesNs.contentToString()} " +
                        "springNs=${obs.left.springImpulsesNs.contentToString()}/${obs.right.springImpulsesNs.contentToString()} " +
                        "wheelTractionNs=${obs.left.wheelTractionNs}/${obs.right.wheelTractionNs} " +
                        "crestTractionNs=${obs.left.crestTractionNs}/${obs.right.crestTractionNs} " +
                        "pathTractionNs=${obs.left.pathTractionNs}/${obs.right.pathTractionNs} " +
                        "torqueBudgetNs=${obs.left.torqueBudgetNs}/${obs.right.torqueBudgetNs} " +
                        "pathSpeedMps=${obs.left.pathSpeedMps}/${obs.right.pathSpeedMps} " +
                        "beltTargetMps=${obs.left.targetSpeedMps}/${obs.right.targetSpeedMps}"
                }
                is WheeledTreeRuntime -> runtime.observe().wheels.joinToString {
                    "${it.side}/${it.index} normalNs=${it.groundImpulseNs} driveNs=${it.driveImpulseNs} " +
                        "surfaceMps=${it.surfaceSpeedMps} targetMps=${it.targetSurfaceSpeedMps}"
                }
                else -> runtime.debugSupportSummary()
            }
            Mod.LOGGER.info("[ground-pose] vehicle={} region={} update={} stamp={} mesh={} pos={} velocity={} rotation={} angularVelocity={} supported={} travelM={} loads={}",
                spec.diagnosticName, articulatedRegion, physicsUpdate, physics.substepStamp, runtime.terrainInstalledHash(), solved.position,
                solved.velocity, rotation, solved.angularVelocity, grounded, runningGear.wheels.map { it.suspensionTravel }, loads)
        }
        val gun = runtime.gunMountState()?.let {
            ArticulationRenderState(
                turretYawRad = it.turretYawRad.toFloat(),
                barrelPitchRad = it.barrelPitchRad.toFloat(),
                barrelRecoilM = it.recoilM.toFloat(),
                barrelRecoilVelMps = it.recoilVelocityMps.toFloat(),
                // An empty bone tells clients that no recoil slide is simulated.
                recoilBone = if (runtime.hasRecoilSlide) spec.barrelRecoil?.recoilBone ?: "" else "",
                turretBlockedDirection = it.turretBlockedDirection,
                barrelBlockedDirection = it.barrelBlockedDirection,
            )
        }
        renderState = runningGear.copy(physicsFrame = solved.frame, grounded = solved.grounded, articulation = gun)
        state = solved
        val nowNs = System.nanoTime()
        val stepEpoch = physics.substepStamp?.epoch ?: 0L
        snapshot = VehicleSnapshot(
            rigid = solved,
            render = renderState,
            timing = solvedTiming?.copy(
                snapshotNanos = nowNs,
                simulationLagSeconds = physics.stepProgress.lagSeconds,
            ),
            worldEpoch = stepEpoch,
            bodyGeneration = bodyGeneration,
            physicsUpdate = physicsUpdate,
            simulationSeconds = simulationSeconds,
            snapshotSequence = ++snapshotSequence,
        )
        notifySnapshotReady(nowNs)
        diagnostic = VehiclePhysicsDiagnostic(solved.frame, false, solved.position, solved.velocity)
    }

    /**
     * Trigger a game-thread network flush using explicit batch progress:
     * - Normal 1..3-step tick batches wait until `remainingStepsInBatch == 0` so clients receive
     *   one complete end-of-batch pose without early half-step or silent suppression under backlog;
     * - Long catch-up batches (> 3 steps) emit intermediate snapshots every 3 steps (or 35 ms wall)
     *   and always emit the final end-of-batch state to prevent client playback starvation.
     */
    private fun notifySnapshotReady(nowNanos: Long = System.nanoTime()) {
        val callback = onSnapshotReady ?: return
        if (clientSide) return
        val progress = physics.stepProgress
        if (!SnapshotPublishPolicy.shouldFlush(
                progress = progress,
                lastPublishedBatchId = lastPublishedBatchId,
                lastPublishedStepIndex = lastPublishedStepIndex,
                nowNanos = nowNanos,
                lastPublishWallNanos = lastPublishWallNanos,
            )
        ) {
            return
        }
        if (flushQueued.compareAndSet(false, true)) {
            lastPublishedBatchId = progress.batchId
            lastPublishedStepIndex = progress.stepIndexInBatch
            lastPublishWallNanos = nowNanos
            callback()
        }
    }

    private fun acknowledgeSolvedInput(input: DriveFrame, consumedNanos: Long) {
        lastSequence = input.sequence
        if (solvedTiming?.sequence != input.sequence || solvedTiming?.controllerEpoch != input.timing?.controllerEpoch) {
            solvedTiming = input.timing?.copy(consumedNanos = consumedNanos, solvedNanos = System.nanoTime())
        }
    }

    fun reset(value: RigidState) {
        if (presented) {
            if (value.position.finite() && value.velocity.finite()) state = value
            return
        }
        if ((!::body.isInitialized && articulatedTerrain == null && articulation == null) ||
            !value.position.finite() || !value.velocity.finite()
        ) return
        // Native reads and writes stay on the physics thread. The game thread
        // only queues this call; it must not wait, or it can deadlock the worker.
        if (!physics.isPhysicsThread()) {
            physics.submitTask("vehicle reset ${spec.diagnosticName}", PPhase.FRAME_PRE) { reset(value) }
            return
        }
        // A queued reset may run after teardown began; it must not touch or rebuild a disposed body.
        if (disposed) return
        bodyGeneration++
        if (articulatedTerrain != null) {
            ready = false
            articulation?.close()
            articulation = null
            state = value
            return
        }
        if (spec.airSpec != null && !clientSide && usesAirMultibody()) {
            ready = false
            articulation?.close()
            articulation = null
            state = value
            placeAirMultibody()
            return
        }
        if (spec.shipSpec != null && !clientSide && usesShipMultibody()) {
            ready = false
            articulation?.close()
            articulation = null
            state = value
            placeShipMultibody()
            return
        }
        if (spec.staticTurretSpec != null && !clientSide && usesStaticTurretMultibody()) {
            ready = false
            articulation?.close()
            articulation = null
            state = value
            placeStaticTurretMultibody()
            return
        }
        if (!clientSide) {
            heldMotion.forEach { (part, _, _) -> part.isKinematic = false }
            heldMotion = emptyList()
            terrainWaiting = false
            hasReadyTerrain = false
        }
        body.clearForces()
        body.setPhysicsLocation(center(value.position, value.rotation).bullet())
        body.setPhysicsRotation(value.rotation.bullet())
        body.setLinearVelocity((if (anchored) Vec3.ZERO else value.velocity).bullet())
        body.setAngularVelocity((if (anchored) Vec3.ZERO else value.angularVelocity).bullet())
        if (wheels.isNotEmpty()) {
            val chassisRotation = value.rotation.bullet()
            val chassisVelocity = (if (anchored) Vec3.ZERO else value.velocity).bullet()
            val chassisAngular = (if (anchored) Vec3.ZERO else value.angularVelocity).bullet()
            val chassisCenter = body.getPhysicsLocation(null)
            val chassisMatrix = chassisRotation.toRotationMatrix()
            wheels.forEach { wheel ->
                val local = wheel.station.center.bullet()
                val relative = chassisMatrix.mult(local, null)
                wheel.body.setPhysicsLocation(chassisCenter.add(relative))
                wheel.body.setPhysicsRotation(chassisRotation)
                wheel.body.setLinearVelocity(chassisVelocity.add(chassisAngular.cross(relative, null)))
                wheel.body.setAngularVelocity(chassisAngular)
                wheel.suspension = WheelSuspensionState(-settings.suspensionTravelDown)
                wheel.steeringAngle = 0f
                wheel.spin = 0f
            }
        }
        resetArticulation(value)
        previousContactSupport = 0f
        currentContactSupport = 0f
        leftSuspension = SideSuspensionState(-settings.suspensionTravelDown)
        rightSuspension = SideSuspensionState(-settings.suspensionTravelDown)
        grounded = value.grounded
        bodyGrounded = value.grounded
        if (!renderInitialized) {
            val scale = settings.suspensionVisualScale.coerceIn(0f, 1f)
            renderLeftTravel = (-settings.suspensionTravelDown * scale)
                .coerceIn(-settings.suspensionVisualMaxOffset, settings.suspensionVisualMaxOffset)
            renderRightTravel = (-settings.suspensionTravelDown * scale)
                .coerceIn(-settings.suspensionVisualMaxOffset, settings.suspensionVisualMaxOffset)
            renderInitialized = true
        }
        body.activate(true)
        state = value
        // The hull pose is already the reset pose. Re-seat the running gear in
        // this same physics-thread call so a later task cannot observe the hull
        // at the new pose and the belts at the old one.
        tracked?.resetNow()
        trace("reset")
    }

    /** Snap the articulated bodies onto the freshly placed chassis pose. */
    private fun resetArticulation(value: RigidState) {
        val chassisRotation = value.rotation.bullet()
        val chassisMatrix = chassisRotation.toRotationMatrix()
        val chassisCenter = body.getPhysicsLocation(null)
        val linear = if (anchored) Vector3f() else value.velocity.bullet()
        val angular = if (anchored) Vector3f() else value.angularVelocity.bullet()
        turretBody?.let { turret ->
            val pivot = spec.turret?.pivot ?: Vec3.ZERO
            val relative = chassisMatrix.mult(pivot.bullet(), null)
            turret.clearForces()
            turret.setPhysicsLocation(chassisCenter.add(relative))
            val yaw = com.jme3.math.Quaternion().fromAngleNormalAxis(command.turretYaw, Vector3f.UNIT_Y)
            turret.setPhysicsRotation(chassisRotation.mult(yaw))
            turret.setLinearVelocity(linear.add(angular.cross(relative, null)))
            turret.setAngularVelocity(angular)
            turret.activate(true)
        }
        barrelBody?.let { barrel ->
            val turret = turretBody ?: body
            val parentRotation = turret.getPhysicsRotation(null)
            val pivot = spec.barrel?.pivot ?: Vec3.ZERO
            val relative = parentRotation.toRotationMatrix().mult(pivot.bullet(), null)
            barrel.clearForces()
            barrel.setPhysicsLocation(turret.getPhysicsLocation(null).add(relative))
            val pitch = com.jme3.math.Quaternion().fromAngleNormalAxis(command.barrelPitch, Vector3f.UNIT_X)
            barrel.setPhysicsRotation(parentRotation.mult(pitch))
            barrel.setLinearVelocity(turret.getLinearVelocity(null).add(turret.getAngularVelocity(null).cross(relative, null)))
            barrel.setAngularVelocity(turret.getAngularVelocity(null))
            barrel.activate(true)
        }
    }

    fun readState(frame: Long, sequence: Long): RigidState {
        val raw = body.getPhysicsRotation(null).joml()
        val q = if (raw.isFinite && raw.lengthSquared() > .0001f) raw.normalize() else Quaternionf()
        val position = body.getPhysicsLocation(null).minecraft()
        val velocity = body.getLinearVelocity(null).minecraft().let { if (it.finite()) it.limited(500.0) else Vec3.ZERO }
        val angular = body.getAngularVelocity(null).minecraft().let { if (it.finite()) it.limited(30.0) else Vec3.ZERO }
        return RigidState(frame, sequence, origin(position, q), q, velocity, angular, grounded)
    }

    fun impulse(value: Vec3, point: Vec3? = null) {
        if (!anchored && value.finite() && (point == null || point.finite())) {
            if (diagnosticSteps > 0 && value.lengthSqr() > 1.0 && impulseTraces.getAndIncrement() < 64)
                com.atsuishio.superbwarfare.Mod.LOGGER.info(
                    "[vehicle-impulse] {} value={} point={} source={}", spec.diagnosticName, value, point,
                    Throwable().stackTrace.take(12).joinToString(" <- "))
            impulses.add(value to point)
        }
    }

    /** Queue a delta in angular velocity; the physics thread converts it to a torque impulse. */
    fun angularImpulse(value: Vec3) {
        if (!anchored && value.finite()) angularImpulses.add(value.limited(30.0))
    }

    private fun preStep() {
        preparedInput = null
        if (disposed) return
        if (clientSide) {
            if (presented) {
                presentation?.let { sample ->
                    state = sample.rigid
                    clientRenderCurrent = sample.render
                    // Presentation updates only the client kinematic mirror.
                    // They are not assembly resets and do not clear forces,
                    // reseat articulation, or reset suspension history.
                    body.setPhysicsLocation(center(state.position, state.rotation).bullet())
                    body.setPhysicsRotation(state.rotation.bullet())
                }
                return
            }
            if (physics.tickCount % 3L == 1L) {
                authoritative?.let { state = it; authoritative = null }
                reset(state)
                authoritativeRender?.let { value ->
                    val scale = settings.suspensionVisualScale.coerceIn(.001f, 1f)
                    leftSuspension = SideSuspensionState(value.leftTravel / scale, value.leftForce,
                        value.grounded, 0, Vector3f.UNIT_Y.clone())
                    rightSuspension = SideSuspensionState(value.rightTravel / scale, value.rightForce,
                        value.grounded, 0, Vector3f.UNIT_Y.clone())
                    grounded = value.grounded
                    clientRenderTarget = value
                    if (clientRenderCurrent == null) clientRenderCurrent = value
                    authoritativeRender = null
                }
            }
            clientRenderTarget?.let { target ->
                clientRenderCurrent = (clientRenderCurrent ?: target).interpolate(target, .35f, spec.trackAnimationLength)
            }
            return
        }
        // Trace before queued inputs and before the custom contact solver so a
        // velocity discontinuity can be attributed without changing dynamics.
        trace("pre-step")
        val velocity = body.getLinearVelocity(null).minecraft()
        val bound = body.boundingBox(null)
        val extent = bound.getExtent(null)
        val pos = body.getPhysicsLocation(null)
        var readyBox = net.minecraft.world.phys.AABB(pos.x-extent.x.toDouble(), pos.y-extent.y.toDouble(), pos.z-extent.z.toDouble(),
            pos.x+extent.x.toDouble(), pos.y+extent.y.toDouble(), pos.z+extent.z.toDouble())
        readyBox = readyBox
            .expandTowards(velocity.scale(0.1))
            .inflate(.1, (settings.suspensionTravelUp + settings.suspensionTravelDown + .5).toDouble(), .1)
        // A tracked vehicle's terrain authority is its private Bullet mesh,
        // never the global block-AABB cache. Non-tracked vehicles keep the
        // existing block terrain readiness gate.
        val trackedTerrainReady = !trackedVehicle || tracked?.terrainReady() == true
        terrainIssue = if (trackedVehicle) {
            if (trackedTerrainReady) null else "tracked-mesh"
        } else {
            physics.terrainManager.readinessIssue(readyBox)
        }
        val terrainReady = trackedTerrainReady && (trackedVehicle || terrainIssue == null)
        if (!terrainReady) {
            if (trackedVehicle) {
                // The tracked runtime owns this wait. It factor-locks the
                // chassis, wheels and belt runs (`TrackedTerrainWaitController`)
                // instead of parking them, because a tracked assembly already has
                // mounts and run-end joints and Bullet rejects a joint between two
                // kinematic bodies. Converting the hull here would leave the whole
                // mechanism invalid rather than merely paused, and it would also
                // fight the runtime's own release, which restores factors the hull
                // never had.
                if (!terrainWaiting) trace("tracked-terrain-wait")
                terrainWaiting = true
                grounded = false
                return
            }
            val capture = !terrainWaiting && !hasReadyTerrain
            if (capture) {
                heldMotion = assembly().filter { !it.isStatic }.map { Triple(it, it.getLinearVelocity(null), it.getAngularVelocity(null)) }
                heldMotion.forEach { (part, _, _) ->
                    part.clearForces()
                    part.isKinematic = true
                    part.setLinearVelocity(Vector3f())
                    part.setAngularVelocity(Vector3f())
                }
                trace("initial-terrain-wait")
            }
            if (!terrainWaiting && hasReadyTerrain) trace("runtime-terrain-loss")
            terrainWaiting = true
            grounded = false
            if (!hasReadyTerrain) return
        }
        if (terrainReady && terrainWaiting) {
            heldMotion.forEach { (part, linear, angular) ->
                part.isKinematic = false
                part.setLinearVelocity(linear)
                part.setAngularVelocity(angular)
                part.activate(true)
            }
            heldMotion = emptyList()
            terrainWaiting = false
            trace("terrain-ready")
        }
        if (terrainReady) hasReadyTerrain = true
        while (true) {
            val (j, point) = impulses.poll() ?: break
            if (point == null) body.applyCentralImpulse(j.bullet())
            else body.applyImpulse(j.bullet(), point.bullet().subtract(body.getPhysicsLocation(null)))
            body.activate(true)
        }
        while (true) {
            val delta = angularImpulses.poll() ?: break
            val inverse = body.getInverseInertiaLocal(null)
            val torqueImpulse = Vector3f(
                if (inverse.x > 1e-6f) delta.x.toFloat() / inverse.x else 0f,
                if (inverse.y > 1e-6f) delta.y.toFloat() / inverse.y else 0f,
                if (inverse.z > 1e-6f) delta.z.toFloat() / inverse.z else 0f,
            )
            body.applyTorqueImpulse(torqueImpulse)
            body.activate(true)
        }
        stabilizeGroundAngularVelocity()
        trace("pre-contact")
        bodyGrounded = false
        val input = command
        if (!anchored) {
            val space = body.collisionSpace as PhysicsSpace
            if (terrainReady && groundVehicle && settings.suspensionEnabled && !trackedVehicle && spec.suspensionSides.isNotEmpty()) {
                applyWheelSuspension(body, space)
            }
            // Tracked running gear owns its own bilateral rows: one per compiled
            // station, applied as internal pairs between hull and wheel body.
            if (trackedVehicle) {
                // The shared runtime kernel consumes this after every body Pre
                // publisher. It prepares suspension, demand and geometry once
                // before collision generation, independent of listener order.
                preparedInput = input
                tracked?.setDriveCommand(input.tracked)
            }
            // Suspension contact is sampled before traction so the first input
            // frame after placement can use the actual support state.
            applyDrive(body, space, input)
            driveArticulation(input)
        }
        trace("forces")
        if (!trackedVehicle) lastSequence = input.sequence
        if (!groundVehicle || !settings.suspensionEnabled) grounded = false
    }

    /** Client main thread publishes one immutable tick pose to the worker. */
    fun present(value: VehicleSnapshot) {
        check(presented)
        state = value.rigid
        renderState = value.render
        presentation = value
        if (presentationTraceSamples < diagnosticSteps) {
            presentationTraceSamples++
            com.atsuishio.superbwarfare.Mod.LOGGER.info(
                "[vehicle-presentation] vehicle={} tickNanos={} update={} revision={} seconds={} rotation={} timeline={}",
                spec.diagnosticName, System.nanoTime(), value.update, value.render.tracked?.revision,
                value.seconds, value.rigid.rotation, snapshotTimeline.observation())
        }
    }

    /** Packet handling enqueues only; its timestamp is distinct from the client playback tick. */
    fun acceptSnapshot(value: VehicleSnapshot) {
        val accepted = snapshotTimeline.accept(value)
        val now = System.nanoTime()
        val received = value.receivedNanos.takeIf { it != 0L } ?: now
        if (accepted) latencyWindow.arrived(value.timing, received)
        if (accepted && value.timing != null && now >= nextArrivalReport) {
            nextArrivalReport = now + 2_000_000_000L
            val t = value.timing
            Mod.LOGGER.info("[vehicle-latency-arrival] vehicle={} sequence={} serverQueueMs={} commandMs={} consumeMs={} solveMs={} publishMs={} sendMs={} clientQueueMs={} simulationLagMs={} timeline={}",
                spec.diagnosticName, t.sequence, (t.handledNanos-t.receivedNanos)/1e6,
                (t.publishedNanos-t.handledNanos)/1e6, (t.consumedNanos-t.publishedNanos)/1e6,
                (t.solvedNanos-t.consumedNanos)/1e6, (t.snapshotNanos-t.solvedNanos)/1e6,
                (t.sentNanos-t.snapshotNanos)/1e6, (now-received)/1e6, t.simulationLagSeconds*1000, snapshotTimeline.observation())
        }
        if (arrivalTraceSamples < diagnosticSteps) {
            arrivalTraceSamples++
            com.atsuishio.superbwarfare.Mod.LOGGER.info(
                "[vehicle-arrival] vehicle={} arrivalNanos={} accepted={} update={} revision={} seconds={} timeline={}",
                spec.diagnosticName, System.nanoTime(), accepted, value.update, value.render.tracked?.revision,
                value.seconds, snapshotTimeline.observation())
        }
    }

    fun observeDraw(value: VehicleSnapshot) {
        val source = value.source ?: return
        val now = System.nanoTime()
        val draws = latencyWindow.drawn(source, now)
        if (draws.isNotEmpty() && now >= nextDrawReport) {
            nextDrawReport = now + 2_000_000_000L
            Mod.LOGGER.info("[vehicle-latency-draw] vehicle={} samples={} previousSeconds={} nextSeconds={} alpha={} timeline={}",
                spec.diagnosticName, "arrival=${latencyWindow.arrivalDistribution()} playback=${latencyWindow.playbackDistribution()} " +
                    "first=${latencyWindow.distribution()} complete=${latencyWindow.distribution(true)} latest=$draws ${latencyWindow.retention()}",
                source.previousSeconds, source.nextSeconds, source.alpha, snapshotTimeline.observation())
        }
    }

    fun sampledInput(sequence: Long, sampledNanos: Long) { latencyWindow.sampled(sequence, sampledNanos) }

    /** Keep invalid angular states from poisoning the physics worker. */
    private fun stabilizeGroundAngularVelocity() {
        // The tracked mechanism must expose its actual solved angular state;
        // clamping only the hull would break assembly momentum and mask spikes.
        if (!groundVehicle || anchored || trackedVehicle) return
        val angular = body.getAngularVelocity(null)
        if (!angular.x.isFinite() || !angular.y.isFinite() || !angular.z.isFinite()) {
            body.setAngularVelocity(Vector3f())
            return
        }
        val limit = settings.angularVelocityLimit.coerceAtLeast(.25f)
        if (angular.length() > limit && angular.length().isFinite()) {
            body.setAngularVelocity(angular.normalize().mult(limit))
        }
    }

    fun applyDrive(target: PhysicsRigidBody, space: PhysicsSpace, input: DriveFrame) {
        val q = target.getPhysicsRotation(null)
        // A body that is still falling must not sleep just because the driver
        // has not entered the vehicle yet. Gravity and suspension are the
        // simulation input in that state.
        // Wake a sleeping hull once. Calling activate every substep resets
        // Bullet's deactivation timer, so a supported vehicle never settles.
        val shouldWake = input.awake || input.acceleration.lengthSqr() > .01 || (groundVehicle && !grounded)
        if (shouldWake && !target.isActive) target.activate(true)
        if (groundVehicle) {
            // WHEEL traction is the wheel bodies' native friction reacting to
            // the spin motor. Tracked vehicles have no drive path until the
            // TrackRun runtime is wired.
            if (!trackedVehicle) applyWheelDrive(input)
        } else {
            val localAcceleration = input.acceleration
            target.applyCentralForce(q.toRotationMatrix().mult(localAcceleration.bullet(), null).multLocal(mass))
            if (input.aerodynamicLift && input.engineActive && spec.fixedWing) {
                val localVelocity = q.inverse().toRotationMatrix().mult(target.getLinearVelocity(null), null)
                val speed = max(localVelocity.z, 0f)
                val liftRatio = ((speed - 4f) / 12f).coerceIn(0f, 1.2f)
                val throttleRatio = (localAcceleration.z / 8.0).coerceIn(0.0, 1.5)
                val liftAcceleration = settings.gravity.toFloat() * liftRatio * throttleRatio
                if (liftAcceleration > 0f) {
                    target.applyCentralForce(q.toRotationMatrix().mult(Vector3f(0f, (liftAcceleration * mass).toFloat(), 0f), null))
                }
            }
            val desired = q.toRotationMatrix().mult(input.angularVelocity.bullet(), null)
            val error = desired.subtract(target.getAngularVelocity(null))
            val localError = q.inverse().toRotationMatrix().mult(error, null)
            val inverse = target.getInverseInertiaLocal(null)
            val gain = 18f
            val torque = Vector3f(
                if (inverse.x > 1e-6f) localError.x * gain / inverse.x else 0f,
                if (inverse.y > 1e-6f) localError.y * gain / inverse.y else 0f,
                if (inverse.z > 1e-6f) localError.z * gain / inverse.z else 0f)
            val maxTorque = settings.maxSteeringTorque.coerceAtLeast(1f)
            if (torque.lengthSquared() > maxTorque * maxTorque) torque.normalize().multLocal(maxTorque)
            target.applyTorque(q.toRotationMatrix().mult(torque, null))
        }
    }

    private fun contactVelocity(part: PhysicsRigidBody?, point: Vector3f): Vector3f =
        if (part == null || part.isStatic) Vector3f() else part.getLinearVelocity(null)
            .add(part.getAngularVelocity(null).cross(point.subtract(part.getPhysicsLocation(null)), null))

    private fun predictedContactVelocity(part: PhysicsRigidBody?, point: Vector3f, dt: Float): Vector3f {
        val velocity = contactVelocity(part, point)
        if (part == null || !part.isDynamic) return velocity
        val linearDelta = part.totalAppliedForce(null).mult(dt / part.mass)
        val angularDelta = part.getInverseInertiaWorld(null).mult(part.totalAppliedTorque(null), null).mult(dt)
        return velocity.add(linearDelta).add(angularDelta.cross(point.subtract(part.getPhysicsLocation(null)), null))
    }

    private fun inverseEffectiveMass(part: PhysicsRigidBody?, point: Vector3f, axis: Vector3f): Float {
        if (part == null || !part.isDynamic) return 0f
        val r = point.subtract(part.getPhysicsLocation(null))
        val angular = part.getInverseInertiaWorld(null).mult(r.cross(axis, null), null).cross(r, null)
        return 1f / part.mass + axis.dot(angular)
    }

    /**
     * Build the S2 tracked running gear for this hull.
     *
     * The compiled spec is required: a tracked vehicle without one must not be
     * given a wheeled suspension as a fallback. Assembly is queued on the physics
     * thread by the runtime itself, so this returns immediately.
     */
    private fun createTrackedRuntime() {
        val compiled = spec.trackedSpec ?: run {
            Mod.LOGGER.error(
                "Tracked vehicle {} has no compiled running gear; it stays out of the physics path",
                spec.diagnosticName,
            )
            return
        }
        val runtime = com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleRuntime(
            physics,
            ownerHost,
            compiled,
            body,
            Vector3f(0f, -settings.gravity.toFloat(), 0f),
            terrainPolicy = compiled.terrain.forVehicle(settings.bulletRamps, tracked = true),
        )
        tracked = runtime
        val hullParts = if (spec.collisionParts.isNotEmpty()) {
            spec.collisionParts
        } else {
            listOf(CollisionPart(half, settings.centerOfMassOffset.scale(-1.0)))
        }
        runtime.setDebugCollisionParts(hullParts)
        // The body origin in the vehicle data frame: the client maps chassis-local
        // debug edges through getVehicleTransform(partialTick) * (origin + local).
        runtime.setDebugFrame(spec.localCenter.add(0.0, spec.pivot, 0.0)) {
            buildList {
                val turretSpec = spec.turret
                val barrelSpec = spec.barrel
                turretBody?.let { if (turretSpec != null) add(it to turretSpec.parts) }
                barrelBody?.let { if (barrelSpec != null) add(it to barrelSpec.parts) }
            }
        }
        runtime.create().whenComplete { _, error ->
            if (disposed) return@whenComplete
            if (error != null) {
                Mod.LOGGER.error("Tracked running gear failed to assemble for {}", spec.diagnosticName, error)
                // Keep the failed runtime so closeAsync can finish its rollback.
                markAssemblyFailed()
            } else {
                ready = true
            }
        }
    }

    /** Create one dynamic wheel body and one constrained axle for every WHEEL station. */
    private fun createWheelBodies() {
        physics.assertPhysicsThread()
        val wheelMass = (wheelMassTotal / spec.wheelStations.size.coerceAtLeast(1))
            .coerceIn(.05f, wheelMassTotal.coerceAtLeast(.05f))
        spec.wheelStations.forEach { station ->
            val radius = station.radius.toFloat().coerceIn(.05f, 2f)
            val halfWidth = station.halfWidth.toFloat().coerceIn(.05f, 2f)
            val shape = CylinderCollisionShape(Vector3f(halfWidth, radius, radius), 0).apply { margin = .001f }
            val wheel = PhysicsRigidBody(shape, wheelMass).apply {
                // Station indices restart on each side, and a host keys bodies by name.
                name = "sbw_wheel_${station.side.name.lowercase()}_${station.index}"
                owner = ownerHost
                collisionGroup = CollisionGroups.WHEEL
                setCollideWithGroups(CollisionGroups.DRIVABLE or CollisionGroups.PHYSICS_BODY or CollisionGroups.CHASSIS)
                collideWithOwnerGroups = CollisionGroups.NONE
                isContactResponse = !clientSide
                friction = settings.friction.coerceIn(0f, 10f)
                restitution = 0f
                setDamping((settings.linearDamping * 1.5f).coerceIn(0f, 1f), settings.angularDamping.coerceIn(0f, 1f))
                setSleepingThresholds(.02f, .02f)
                ccdMotionThreshold = radius * .5f
                ccdSweptSphereRadius = radius * .45f
                isKinematic = clientSide
                setProtectGravity(true)
                setGravity(Vector3f(0f, -settings.gravity.toFloat(), 0f))
            }
            val joint = New6Dof(
                body,
                wheel,
                station.center.bullet(),
                Vector3f(),
                Matrix3f(),
                Matrix3f(),
                RotationOrder.XYZ,
            ).also { dof ->
                PhysicsJoints.lock(dof, PhysicsJoints.LIN_X)
                PhysicsJoints.lock(dof, PhysicsJoints.LIN_Z)
                PhysicsJoints.limit(dof, PhysicsJoints.LIN_Y,
                    -settings.suspensionTravelDown.coerceAtLeast(.001f),
                    settings.suspensionTravelUp.coerceAtLeast(.001f))
                PhysicsJoints.free(dof, PhysicsJoints.ANG_X)
                if (station.steerable) {
                    PhysicsJoints.limit(dof, PhysicsJoints.ANG_Y,
                        -settings.wheelSteeringAngle.coerceAtLeast(.01f),
                        settings.wheelSteeringAngle.coerceAtLeast(.01f))
                } else {
                    PhysicsJoints.lock(dof, PhysicsJoints.ANG_Y)
                }
                PhysicsJoints.lock(dof, PhysicsJoints.ANG_Z)
                dof.enableSpring(PhysicsJoints.LIN_Y, false)
            }
            val probe = SphereCollisionShape(radius).apply { margin = .001f }
            val runtime = WheelRuntime(station, wheel, joint, probe)
            wheels += runtime
            physics.addBody(wheel)
            physics.addJoint(joint)
        }
    }

    /**
     * Create the constrained turret and barrel bodies. Both are children of the
     * chassis hierarchy: the turret yaws about the authored turret pivot, the
     * barrel pitches about the authored barrel pivot inside the turret frame.
     * The bodies exist only on the server, because the renderer keeps reading
     * the authoritative entity angles instead of the raw Bullet rotation.
     */
    private fun createArticulation() {
        physics.assertPhysicsThread()
        if (anchored || !settings.articulationEnabled) return
        val turretSpec = spec.turret ?: return
        val barrelSpec = spec.barrel
        // Mass comes from the plan, not from a second local split, so the hull
        // and the articulated bodies cannot disagree about who owns what.
        val turretMass = spec.massPlan.turretMassKg
        val barrelMass = spec.massPlan.barrelMassKg
        if (turretMass <= 0f) return

        val turretShape = articulationShape(turretSpec) ?: return
        val turret = articulationBody("sbw_turret", turretShape, turretMass)
        turretBody = turret
        turretJoint = articulationJoint(body, turret, turretSpec)
        physics.addBody(turret)
        physics.addJoint(turretJoint!!)

        if (barrelSpec != null && barrelMass > 0f) {
            val barrelShape = articulationShape(barrelSpec) ?: return
            val barrel = articulationBody("sbw_barrel", barrelShape, barrelMass)
            barrelBody = barrel
            barrelJoint = articulationJoint(turret, barrel, barrelSpec)
            physics.addBody(barrel)
            physics.addJoint(barrelJoint!!)
        }
    }

    private fun articulationJoint(parent: PhysicsRigidBody, child: PhysicsRigidBody, articulation: ArticulationSpec): New6Dof =
        New6Dof(
            parent,
            child,
            articulation.pivot.bullet(),
            Vector3f(),
            Matrix3f(),
            Matrix3f(),
            RotationOrder.XYZ,
        ).also { dof ->
            PhysicsJoints.lock(dof, PhysicsJoints.LIN_X)
            PhysicsJoints.lock(dof, PhysicsJoints.LIN_Y)
            PhysicsJoints.lock(dof, PhysicsJoints.LIN_Z)
            val free = when (articulation.axis) {
                0 -> PhysicsJoints.ANG_X
                2 -> PhysicsJoints.ANG_Z
                else -> PhysicsJoints.ANG_Y
            }
            PhysicsJoints.limit(dof, free, articulation.lowerLimit.toFloat(), articulation.upperLimit.toFloat())
            if (free != PhysicsJoints.ANG_X) PhysicsJoints.lock(dof, PhysicsJoints.ANG_X)
            if (free != PhysicsJoints.ANG_Y) PhysicsJoints.lock(dof, PhysicsJoints.ANG_Y)
            if (free != PhysicsJoints.ANG_Z) PhysicsJoints.lock(dof, PhysicsJoints.ANG_Z)
            dof.enableSpring(PhysicsJoints.LIN_X, false)
            dof.enableSpring(PhysicsJoints.LIN_Y, false)
            dof.enableSpring(PhysicsJoints.LIN_Z, false)
        }

    private fun articulationShape(articulation: ArticulationSpec): CollisionShape? =
        compoundBoxShape(articulation.parts)

    private fun articulationBody(name: String, shape: CollisionShape, bodyMass: Float): PhysicsRigidBody =
        PhysicsRigidBody(shape, bodyMass.coerceAtLeast(.1f)).apply {
            this.name = name
            owner = ownerHost
            collisionGroup = CollisionGroups.CHASSIS
            setCollideWithGroups(if (trackedVehicle) {
                com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainCollision.TERRAIN_MESH or
                    CollisionGroups.PHYSICS_BODY or CollisionGroups.CHASSIS or CollisionGroups.WHEEL
            } else {
                CollisionGroups.DRIVABLE or CollisionGroups.PHYSICS_BODY or
                    CollisionGroups.CHASSIS or CollisionGroups.WHEEL
            })
            // Same-owner contacts (the chassis and the wheels) must never fight
            // the revolute constraint; terrain and other vehicles still collide.
            collideWithOwnerGroups = if (trackedVehicle) {
                com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainCollision.TERRAIN_MESH
            } else {
                CollisionGroups.NONE
            }
            isContactResponse = true
            friction = settings.friction.coerceIn(0f, 10f)
            restitution = 0f
            setDamping(settings.linearDamping.coerceIn(0f, 1f), settings.angularDamping.coerceIn(0f, 1f))
            setSleepingThresholds(.05f, .05f)
            ccdMotionThreshold = minOf(half.x, half.y, half.z).toFloat().coerceAtLeast(.05f) * .25f
            ccdSweptSphereRadius = ccdMotionThreshold * .5f
            setProtectGravity(true)
            setGravity(Vector3f(0f, -settings.gravity.toFloat(), 0f))
        }

    /** Servo the turret and barrel toward the authoritative aiming angles. */
    private fun driveArticulation(input: DriveFrame) {
        if (anchored) return
        // A changed aim is an input that wakes a sleeping assembly. Constant
        // gravity and a servo holding the same angle must not reset its timer.
        val aimingChanged = !articulationTargetsInitialized ||
            input.turretYaw != lastTurretTarget || input.barrelPitch != lastBarrelTarget
        if (!aimingChanged) return
        articulationTargetsInitialized = true
        if (aimingChanged) {
            if (!body.isActive) body.activate(true)
            turretBody?.let { if (!it.isActive) it.activate(true) }
            barrelBody?.let { if (!it.isActive) it.activate(true) }
            lastTurretTarget = input.turretYaw
            lastBarrelTarget = input.barrelPitch
        }
        turretJoint?.let { joint ->
            val motor = joint.getRotationMotor(1)
            motor.setServoEnabled(true)
            motor.setMotorEnabled(true)
            motor.set(MotorParam.ServoTarget, input.turretYaw)
            motor.set(MotorParam.MaxMotorForce, settings.articulationServoForce.coerceAtLeast(0f))
        }
        barrelJoint?.let { joint ->
            val motor = joint.getRotationMotor(0)
            motor.setServoEnabled(true)
            motor.setMotorEnabled(true)
            motor.set(MotorParam.ServoTarget, input.barrelPitch)
            motor.set(MotorParam.MaxMotorForce, settings.articulationServoForce.coerceAtLeast(0f))
        }
    }

    private var lastTurretTarget = spec.initialTurretYaw
    private var lastBarrelTarget = spec.initialBarrelPitch
    private var articulationTargetsInitialized = false

    /** Per-wheel terrain contact and explicit oleo force. */
    private fun applyWheelSuspension(target: PhysicsRigidBody, space: PhysicsSpace) {
        if (wheels.isEmpty()) return
        val chassisRotation = target.getPhysicsRotation(null)
        val matrix = chassisRotation.toRotationMatrix()
        val up = matrix.mult(Vector3f.UNIT_Y, null).normalize()
        if (up.y < .15f) {
            wheels.forEach { it.suspension = WheelSuspensionState(-settings.suspensionTravelDown) }
            grounded = false
            return
        }
        val chassisPosition = target.getPhysicsLocation(null)
        val velocity = target.getLinearVelocity(null)
        val angular = target.getAngularVelocity(null)
        val supportCount = wheels.count { it.station.role == WheelRole.SUPPORT }
            .coerceAtLeast(1)
        val effectiveMass = mass * 2f / supportCount
        val mask = CollisionGroups.DRIVABLE or CollisionGroups.PHYSICS_BODY

        wheels.forEach { wheel ->
            val station = wheel.station
            val anchor = chassisPosition.add(matrix.mult(station.center.bullet(), null))
            val from = anchor.add(up.mult(settings.suspensionTravelUp))
            val to = anchor.subtract(up.mult(settings.suspensionTravelDown))
            val hit = sweepBody(space, wheel.probe, from, to, chassisRotation, target, mask)
            val previous = wheel.suspension
            var contact = false
            var travel = -settings.suspensionTravelDown
            var normal = previous.normal
            if (hit != null) {
                val candidate = hit.getHitNormalLocal(null).normalize()
                if (candidate.dot(up) >= .2f) {
                    travel = settings.suspensionTravelUp - hit.hitFraction.coerceIn(0f, 1f) *
                        (settings.suspensionTravelUp + settings.suspensionTravelDown)
                    normal = candidate.clone()
                    contact = true
                }
            } else if (previous.grounded && previous.missedSteps < 2) {
                travel = previous.travel
                contact = true
            }
            if (!contact) {
                wheel.suspension = WheelSuspensionState(travel, 0f, false, previous.missedSteps + 1, normal)
                return@forEach
            }
            val relative = anchor.subtract(chassisPosition)
            val anchorVelocity = velocity.add(angular.cross(relative, null))
            val compressionVelocity = -anchorVelocity.dot(up).coerceIn(
                -settings.suspensionCompressionVelocityLimit,
                settings.suspensionCompressionVelocityLimit,
            )
            val solved = PhysicsSuspensionSolver.solve(
                SideSuspensionInput(true, travel, compressionVelocity, normal.dot(up)),
                effectiveMass,
                settings.gravity.toFloat(),
                settings.suspensionTravelUp,
                settings.suspensionTravelDown,
                settings.suspensionFrequency,
                settings.suspensionCompressionDamping,
                settings.suspensionReboundDamping,
                (settings.suspensionMaxForce / supportCount).coerceAtLeast(1f),
            )
            // The solver already caps each wheel at its authored share or twice its static load,
            // whichever is larger; a second cap at the share alone left heavy vehicles unsupported.
            val force = solved.forceN
            wheel.suspension = WheelSuspensionState(travel, force, solved.grounded, 0, normal)
            // The oleo pair is internal, but a tilted pair couples into the
            // rolling contact and steadily pushes the hull whenever the chassis
            // is pitched (the guide stays chassis-local, the force is the world
            // up the solver names). Keep it vertical so a resting vehicle has
            // no way to propel itself.
            if (force > 0f) PhysicsJoints.applyOleoForce(target, wheel.body, WORLD_UP, force, anchor)
        }
        grounded = wheels.any { it.suspension.grounded }
        val left = wheels.filter { it.station.side == WheelSide.LEFT && it.suspension.grounded }
        val right = wheels.filter { it.station.side == WheelSide.RIGHT && it.suspension.grounded }
        if (left.isNotEmpty() && right.isNotEmpty()) {
            val leftTravel = left.map { it.suspension.travel.coerceAtLeast(0f) }.average().toFloat()
            val rightTravel = right.map { it.suspension.travel.coerceAtLeast(0f) }.average().toFloat()
            val stiffness = mass * .5f * (2f * Math.PI.toFloat() * settings.suspensionFrequency.coerceAtLeast(.1f)).let { it * it }
            val (leftCorrection, rightCorrection) = PhysicsSuspensionSolver.antiRoll(
                leftTravel, rightTravel, stiffness, settings.suspensionAntiRoll,
                (settings.suspensionMaxForce * .25f).coerceAtLeast(1f),
            )
            target.applyForce(up.mult(leftCorrection), matrix.mult(Vector3f(
                (spec.side(WheelSide.LEFT)?.anchorX ?: 0.5).toFloat(), 0f, 0f), null))
            target.applyForce(up.mult(rightCorrection), matrix.mult(Vector3f(
                (spec.side(WheelSide.RIGHT)?.anchorX ?: -0.5).toFloat(), 0f, 0f), null))
        }
    }

    /**
     * Steering servo and wheel spin motor. Traction, braking and lateral grip
     * are the wheel bodies' native contact friction, reacting to the spin the
     * motor commands. No explicit tire force may duplicate that native friction,
     * and the spin enters exactly once (native manifold), never twice.
     *
     * Forward demand drives the wheel forward: positive angular velocity about
     * the chassis X axis, because that is what makes the contact patch move
     * backwards against the ground and the friction push the hull forward.
     * The same positive spin is what `updateWheelProjection` exposes to both
     * renderers and matches the authored belt-loop direction.
     */
    private fun applyWheelDrive(input: DriveFrame) {
        wheels.forEach { wheel ->
            val steering = if (wheel.station.steerable) {
                (-input.steering * settings.wheelSteeringAngle.toDouble() * settings.steeringScale)
                    .coerceIn(-settings.wheelSteeringAngle.toDouble(), settings.wheelSteeringAngle.toDouble()).toFloat()
            } else 0f
            wheel.steeringAngle = steering
            val motor = wheel.joint.getRotationMotor(1)
            motor.setServoEnabled(wheel.station.steerable)
            motor.setMotorEnabled(wheel.station.steerable)
            motor.set(MotorParam.ServoTarget, steering)
            motor.set(MotorParam.MaxMotorForce, settings.wheelSteeringForce.coerceAtLeast(0f))

            val demand = when (wheel.station.side) {
                WheelSide.LEFT -> input.leftDrive
                WheelSide.RIGHT -> input.rightDrive
            }.coerceIn(-1.0, 1.0).toFloat()
            val radius = wheel.station.radius.toFloat().coerceAtLeast(.05f)
            val desiredOmega = demand * input.targetSpeed.toFloat() / radius
            val coasting = !input.brake && kotlin.math.abs(demand) < .001f
            if (input.engineActive && !coasting) {
                // Driving and braking: the drive torque dwarfs the rolling losses.
                PhysicsJoints.setRollMotor(wheel.joint, desiredOmega, settings.wheelDriveTorque.coerceAtLeast(0f))
            } else {
                // Coasting or switched off: the motor only resists rolling, up to the tyre loss
                // torque Crr * wheel load * radius (N m). As a solver constraint it stops a wheel
                // and holds it, and never reverses it. Without it a free wheel never rests: the
                // contact point sits a few millimetres off the axle and drives it slowly.
                val load = if (wheel.suspension.grounded) wheel.suspension.force else 0f
                PhysicsJoints.setRollMotor(wheel.joint, 0f, settings.wheelRollingResistance.coerceAtLeast(0f) * load * radius)
            }
            if (input.engineActive) wheel.body.activate(true)
        }
    }

    private fun updateWheelProjection() {
        if (wheels.isEmpty()) return
        wheels.forEach { wheel ->
            val localAngular = wheel.body.getAngularVelocityLocal(null)
            if (localAngular.x.isFinite()) {
                wheel.spin = (wheel.spin + localAngular.x * physics.stepSeconds)
                    .let { ((it + Math.PI.toFloat()) % (Math.PI.toFloat() * 2f) + Math.PI.toFloat() * 2f) % (Math.PI.toFloat() * 2f) - Math.PI.toFloat() }
            }
        }
        val left = wheels.filter { it.station.side == WheelSide.LEFT }
        val right = wheels.filter { it.station.side == WheelSide.RIGHT }
        fun average(values: List<WheelRuntime>, selector: (WheelRuntime) -> Float): Float =
            if (values.isEmpty()) 0f else values.map(selector).average().toFloat()
        renderLeftTravel = average(left) { it.suspension.travel * settings.suspensionVisualScale }
            .coerceIn(-settings.suspensionVisualMaxOffset, settings.suspensionVisualMaxOffset)
        renderRightTravel = average(right) { it.suspension.travel * settings.suspensionVisualScale }
            .coerceIn(-settings.suspensionVisualMaxOffset, settings.suspensionVisualMaxOffset)
    }

    private fun assembly(): List<PhysicsRigidBody> = listOfNotNull(body, turretBody, barrelBody) +
        wheels.map { it.body }

    /** Opt-in, bounded per-substep diagnostics; never read Entity/Level on this worker. */
    private fun trace(reason: String) {
        if (clientSide || diagnosticSamples >= diagnosticSteps || !::body.isInitialized) return
        diagnosticSamples++
        val localVelocity = body.getPhysicsRotation(null).inverse().toRotationMatrix().mult(body.getLinearVelocity(null), null)
        com.atsuishio.superbwarfare.Mod.LOGGER.info(
            "[vehicle-physics] {} stamp={} reason={} waiting={} terrainIssue={} active={} pos={} localV={} rotation={} drive={} forces={} torque={} contacts={}",
            spec.diagnosticName, physics.substepStamp, reason, terrainWaiting, terrainIssue, body.isActive,
            body.getPhysicsLocation(null), localVelocity, body.getPhysicsRotation(null), command,
            body.totalAppliedForce(null), body.totalAppliedTorque(null),
            wheels.joinToString { "wheel=${it.station.index} travel=${it.suspension.travel} force=${it.suspension.force}" })
    }

    fun close() {
        closeAsync()
    }

    /**
     * Physics-thread teardown used by a level shutdown participant.
     *
     * This does not submit work. The level has already stopped accepting tasks,
     * so [closeAsync] would be rejected and must not be treated as success.
     */
    fun closeNow() {
        physics.assertPhysicsThread()
        synchronized(this) {
            disposed = true
            ready = false
            try {
                tracked?.closeNow()
                removeOwnedHullObjects()
                tracked = null
                lastCloseError = null
                val existing = closeFuture.get()
                if (existing == null) closeFuture.set(java.util.concurrent.CompletableFuture.completedFuture(null))
                else if (!existing.isDone) existing.complete(null)
            } catch (error: Throwable) {
                lastCloseError = error.message ?: error::class.java.simpleName
                closeFuture.get()?.let { if (!it.isDone) it.completeExceptionally(error) }
                throw error
            }
        }
    }

    /**
     * Close this hull and everything constrained to it, in dependency order.
     *
     * The running gear constrains to the hull, so its joints, runs, mounts and
     * wheels must be gone before the chassis body is removed. Returning a future
     * lets [VehiclePhysics] keep the entity managed until the native state is
     * actually gone instead of dropping the only reference that could retry.
     */
    fun closeAsync(): java.util.concurrent.CompletableFuture<Void> {
        synchronized(this) {
            closeFuture.get()?.let { existing ->
                if (!existing.isCompletedExceptionally) return existing
            }
            disposed = true
            ready = false
            val result = java.util.concurrent.CompletableFuture<Void>()
            closeFuture.set(result)

            // Keep [tracked] until teardown succeeds so a failed close can retry
            // the same runtime instead of dropping the only rollback owner.
            val runtime = tracked
            val runtimeStage: java.util.concurrent.CompletableFuture<Void> = if (runtime != null) {
                runtime.closeAsync().handle { _, error ->
                    if (error == null || isLevelShutdown(error)) null else throw error
                }.thenCompose {
                    // A close rejected by shutdown removed nothing. The level's
                    // teardown owns those objects, so wait for it instead of
                    // reporting success over live native state.
                    if (runtime.hasResidual && !physics.isAcceptingTasks()) {
                        physics.closeAsync().thenApply<Void> { null }
                    } else {
                        java.util.concurrent.CompletableFuture.completedFuture(null)
                    }
                }
            } else {
                java.util.concurrent.CompletableFuture.completedFuture(null)
            }

            runtimeStage.thenCompose {
                if (!physics.isAcceptingTasks()) {
                    // Same rule for the hull: level teardown is the barrier.
                    physics.closeAsync().thenApply<Void> { null }
                } else {
                    physics.submitTask("vehicle body teardown ${spec.diagnosticName}", PPhase.FRAME_PRE) {
                        removeOwnedHullObjects()
                    }.handle { _, error ->
                        if (error == null || isLevelShutdown(error)) null else throw error
                    }
                }
            }.whenComplete { _, error ->
                if (error != null) {
                    lastCloseError = error.message ?: error::class.java.simpleName
                    result.completeExceptionally(error)
                } else {
                    // A stopping level destroys every registered body itself.
                    tracked = null
                    lastCloseError = null
                    result.complete(null)
                }
            }
            return result
        }
    }

    private fun isLevelShutdown(error: Throwable): Boolean {
        var current: Throwable? = error
        while (current != null) {
            if (current is PhysicsLevelNotRunningException) return true
            current = current.cause
        }
        return false
    }

    /** Physics thread only. Leaves anything that could not be removed for a retry. */
    private fun removeOwnedHullObjects() {
        physics.assertPhysicsThread()
        removeArticulation()
        val failures = ArrayList<Throwable>()
        val remainingWheels = ArrayList<WheelRuntime>()
        for (wheel in wheels.asReversed()) {
            try {
                physics.removeJoint(wheel.joint)
                physics.removeBody(wheel.body)
            } catch (error: Throwable) {
                failures += error
                remainingWheels += wheel
            }
        }
        wheels.clear()
        wheels.addAll(remainingWheels.asReversed())
        barrelJoint?.let { joint ->
            try {
                physics.removeJoint(joint)
                barrelJoint = null
            } catch (error: Throwable) {
                failures += error
            }
        }
        turretJoint?.let { joint ->
            try {
                physics.removeJoint(joint)
                turretJoint = null
            } catch (error: Throwable) {
                failures += error
            }
        }
        barrelBody?.let { body ->
            try {
                physics.removeBody(body)
                barrelBody = null
            } catch (error: Throwable) {
                failures += error
            }
        }
        turretBody?.let { body ->
            try {
                physics.removeBody(body)
                turretBody = null
            } catch (error: Throwable) {
                failures += error
            }
        }
        if (::body.isInitialized) {
            try {
                physics.removeBody(body)
            } catch (error: Throwable) {
                failures += error
            }
        }
        if (failures.isNotEmpty()) {
            val primary = failures.first()
            failures.drop(1).forEach { primary.addSuppressed(it) }
            throw primary
        }
    }

    private fun removeArticulation() {
        if (articulatedTerrain != null) {
            physics.terrainManager.releaseRegion(articulatedRegion)
            articulatedTerrain = null
        }
        articulation?.close()
        articulation = null
    }

    /** Last running-gear close failure, kept for diagnostics. */
    @Volatile var lastCloseError: String? = null
        private set
}
