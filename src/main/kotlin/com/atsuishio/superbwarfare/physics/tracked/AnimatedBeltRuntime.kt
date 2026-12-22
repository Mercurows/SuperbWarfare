package com.atsuishio.superbwarfare.physics.tracked

import java.util.Queue
import cn.solarmoon.spark_core.physics.PhysicsHost
import cn.solarmoon.spark_core.physics.articulation.MultiBodyAttachment
import cn.solarmoon.spark_core.physics.articulation.MultiBodyDefinition
import cn.solarmoon.spark_core.physics.articulation.MultiBodyInitialState
import cn.solarmoon.spark_core.physics.articulation.MultiBodyQueries
import com.atsuishio.superbwarfare.physics.ground.WheelTerrainRecovery
import cn.solarmoon.spark_core.physics.articulation.Rotation3d
import cn.solarmoon.spark_core.physics.articulation.Vector3d
import cn.solarmoon.spark_core.physics.body.BodyRuntime
import cn.solarmoon.spark_core.physics.body.CollisionGroups
import cn.solarmoon.spark_core.physics.body.PhysicsBodyEvent
import cn.solarmoon.spark_core.physics.body.collideWithOwnerGroups
import cn.solarmoon.spark_core.physics.body.name
import cn.solarmoon.spark_core.physics.body.onBodyEvent
import cn.solarmoon.spark_core.physics.body.onCollideProcessed
import cn.solarmoon.spark_core.physics.body.onResolvedContact
import cn.solarmoon.spark_core.physics.body.owner
import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import cn.solarmoon.spark_core.physics.level.SubstepStamp
import cn.solarmoon.spark_core.util.Subscription
import com.atsuishio.superbwarfare.physics.CollisionPart
import com.atsuishio.superbwarfare.physics.DeckMotion
import com.atsuishio.superbwarfare.physics.DriveFrame
import com.atsuishio.superbwarfare.physics.GroundDynamicsControl
import com.atsuishio.superbwarfare.physics.RigidState
import com.atsuishio.superbwarfare.physics.VehiclePhysicsRenderState
import com.atsuishio.superbwarfare.physics.VehiclePhysicsSpec
import com.atsuishio.superbwarfare.physics.VehiclePoseGuard
import com.atsuishio.superbwarfare.physics.ground.CornerSuspensionDefaults
import com.atsuishio.superbwarfare.physics.ground.GroundContactMotion
import com.atsuishio.superbwarfare.physics.ground.GroundSuspensionResolver
import com.atsuishio.superbwarfare.physics.ground.GroundTransmission
import com.atsuishio.superbwarfare.physics.ground.GroundTransmissionInput
import com.atsuishio.superbwarfare.physics.ground.GroundTransmissionOutput
import com.atsuishio.superbwarfare.physics.ground.RunningGearSpin
import com.atsuishio.superbwarfare.physics.ground.WallClimb
import com.atsuishio.superbwarfare.physics.ground.shaftSpeed
import com.atsuishio.superbwarfare.physics.ground.GroundTransmissionResolver
import com.atsuishio.superbwarfare.physics.ground.ResolvedCornerSuspension
import com.atsuishio.superbwarfare.physics.joml
import com.atsuishio.superbwarfare.physics.water.AmphibiousWaterController
import com.atsuishio.superbwarfare.physics.water.AmphibiousWaterInput
import com.atsuishio.superbwarfare.physics.tracked.belt.BeltPathTraction
import com.atsuishio.superbwarfare.physics.tracked.belt.BeltPoint
import com.atsuishio.superbwarfare.physics.tracked.belt.BeltLoopSolver
import com.atsuishio.superbwarfare.physics.tracked.belt.BeltLoopSpec
import com.atsuishio.superbwarfare.physics.tracked.belt.BeltLoopSpecs
import com.atsuishio.superbwarfare.physics.tracked.belt.BeltObstacles
import com.atsuishio.superbwarfare.physics.tracked.belt.BeltProbeResult
import com.atsuishio.superbwarfare.physics.tracked.belt.BeltTautLoop
import com.atsuishio.superbwarfare.physics.tracked.belt.BeltSurfaceContacts
import com.atsuishio.superbwarfare.physics.tracked.belt.BeltSurfaceContact
import com.atsuishio.superbwarfare.physics.tracked.belt.BeltTerrainProbe
import com.atsuishio.superbwarfare.physics.tracked.belt.BeltVertexKind
import com.atsuishio.superbwarfare.physics.tracked.belt.CompiledAnimatedBelt
import com.jme3.bullet.MultiBody
import com.jme3.bullet.MultiBodySpace
import com.jme3.bullet.collision.ContactPointFlag
import com.jme3.bullet.collision.ManifoldPoints
import com.jme3.bullet.collision.PersistentManifolds
import com.jme3.bullet.collision.PhysicsCollisionObject
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.bullet.collision.shapes.CollisionShape
import com.jme3.bullet.collision.shapes.HullCollisionShape
import com.jme3.bullet.objects.MultiBodyCollider
import com.jme3.math.Quaternion
import com.jme3.math.Vector3f
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.joml.Quaterniond
import org.joml.Quaternionf
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import com.atsuishio.superbwarfare.data.vehicle.subdata.StabilizerType
import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelSide

/**
 * Animated-belt + rigid-road-wheel articulated runtime (plan R1, 2026-11-30).
 *
 * The hull, turret, barrel, guide wheels and sprung road wheels live in one Core
 * Featherstone multibody tree stepping at 60 Hz (`MultiBodySteps.LEVEL_STEP_HZ`).
 * No physical track plates or fold creases exist:
 * - Each road wheel collides directly with Core's exact merged terrain at an
 *   enlarged radius `R + belt thickness + WheelContactExtraRadiusM`, so the outer
 *   belt surface sits flush with the ground at rest.
 * - Suspension springs carry the recalibrated sprung mass (including the hull's
 *   belt-mass share and fixed guide wheels) at the authored 1.8 Hz natural
 *   frequency with `restPosition = -staticSagM`, so `q = 0` is flat-ground equilibrium.
 * - Per-side Core `WeightedRow` constraints couple belt length across the prismatic
 *   road wheels (soft tension + hard upper stop; zero slack force) and transfer
 *   terrain-crest normal loads onto the bounding wheel links.
 * - The wheel contacts use the side's sprocket budget first. After the solve,
 *   the grounded animation path can spend the remaining grip once on the hull.
 *
 * Creation, stepping, queries and teardown all belong to the Level's physics thread.
 */
internal class AnimatedBeltRuntime(
    private val level: PhysicsLevel,
    private val host: PhysicsHost,
    private val vehicle: VehiclePhysicsSpec,
    private val hullShape: CollisionShape,
    turretShape: CollisionShape?,
    barrelShape: CollisionShape?,
    private val renderRevision: Long,
    internal val localTerrain: TrackedLocalTerrainController? = null,
) : TrackedTreeRuntime {
    override val spec: TrackedVehicleSpec = requireNotNull(vehicle.trackedSpec)
    private val terrainCollisionGroup: Int = if (localTerrain != null) {
        TrackedTerrainCollision.TERRAIN_MESH
    } else {
        CollisionGroups.TERRAIN
    }
    private val ownerTerrainMask: Int = if (localTerrain != null) {
        TrackedTerrainCollision.TERRAIN_MESH
    } else {
        CollisionGroups.NONE
    }
    private val chassisMask: Int = terrainCollisionGroup or CollisionGroups.CHASSIS or CollisionGroups.PHYSICS_BODY
    private val config: CompiledAnimatedBelt = requireNotNull(spec.animatedBelt) {
        "AnimatedBeltRuntime requires a compiled Track.AnimatedBelt block"
    }
    private val nominalStepSeconds = 1.0 / (1.0 / level.stepSeconds).roundToInt().coerceAtLeast(1)
    private val anchored = vehicle.anchored
    private val shapes = ArrayList<ArticulationPart>(3)
    private val gunAssembly: GunMountAssembly?
    private var gunMount: TurretArticulationController? = null
    private var aimYawRad = 0.0
    private var aimPitchRad = 0.0
    private var aimActive = true
    private var aimWorldDir: Vec3? = null
    private var aimStabilizer = StabilizerType.NONE
    private val stabilizerInput = TurretStabilizerInput()
    private var overturned = false
    private var baseInertia = Vector3d.ZERO
    private val sides: Map<TrackedSide, SideLayout>
    private val definition: MultiBodyDefinition
    private val totalTreeMassKg: Double
    private val hullBeltTotalKg: Double
    private val fixedGuideMassTotalKg: Double

    private lateinit var tree: MultiBody
    private val colliders = ArrayList<MultiBodyCollider>()
    private val bindings = ArrayDeque<AutoCloseable>()
    private var space: MultiBodySpace? = null
    private var rebuild: Subscription? = null
    private var queries: MultiBodyQueries? = null
    private var supportStamp: SubstepStamp? = null
    private var prevSupportNormalImpulseNs = 0.0
    private var lastResolvedStamp: SubstepStamp? = null

    private val driveController = TrackedDriveController.Controller()
    private val serviceBrake = TrackedServiceBrake()
    @Volatile internal var contactMotion = GroundContactMotion.REST
        private set
    private val transmission: GroundTransmission
    @Volatile internal var lastTransmission: GroundTransmissionOutput
        private set
    private val amphibious: AmphibiousWaterController? = vehicle.amphibiousSpec?.let { AmphibiousWaterController(it) }
    private val currentAmphibiousInput = AmphibiousWaterInput()
    private var hasAmphibiousInput = false
    private var driveWasPowered = false
    private var passiveWheels = false
    private var currentDemand = TrackedDriveController.Demand.COAST
    private var stepForward = Vec3(0.0, 0.0, 1.0)
    private var stepAxle = Vec3(1.0, 0.0, 0.0)
    private var stepUp = Vec3(0.0, 1.0, 0.0)
    private var stepBaseVel = Vec3.ZERO
    private var stepBasePos = Vec3.ZERO
    // Resolved contacts from the previous solve. Static support contributes load but zero motion.
    private var deckLoad = 0.0
    private var deckVelocitySum = Vec3.ZERO
    private var deckOmegaSum = Vec3.ZERO
    private var stepCrestingUnload = false

    private val beltTravel = DoubleArray(TrackedSide.entries.size)
    private val lastBeltSpeed = DoubleArray(TrackedSide.entries.size)
    private val beltSpin = Array(TrackedSide.entries.size) { RunningGearSpin() }
    private val wallClimb = WallClimb()
    @Volatile internal var groundSlip = 0f
        private set
    private var previousRenderTime: Double? = null
    private var lastPrepareNanos = 0L
    private var lastProbeNanos = 0L
    private var wakeRequested = true
    private var lastTerrainHashForWake = Long.MIN_VALUE
    private val terrainRecovery = WheelTerrainRecovery()
    private var lastWakeAimYaw = Double.NaN
    private var lastWakeAimPitch = Double.NaN
    private var lastWakeAimActive = false
    private var lastStepSlept = false
    private var cachedSleepingRenderState: TrackedRenderState? = null
    private var airborneSeconds = 0.0
    private var externalImpulseCooldownS = 0.0
    private var stepHadSlopedContact = false
    private val contactNormalScratch = Vector3f()
    private val wheelLayoutsByColliderId = HashMap<Long, SideLayout>(32)

    /** Diagnostics-only toggle; tests may force collision-shape snapshots without a viewer player. */
    @Volatile internal var captureCollisionForDiagnostics = false
    @Volatile private var collisionDebug: TrackedCollisionDebug.Snapshot? = null
    private val collisionDebugEpoch = AtomicLong(0L)
    @Volatile private var lastSupportSummary: String = "wheels=0 crests=0"

    override lateinit var chassis: MultiBodyCollider
        private set

    private data class ArticulationPart(
        val name: String,
        val link: Int,
        val shape: CollisionShape,
        val parts: List<CollisionPart>,
    )

    private data class WheelLink(
        val spec: CompiledWheel,
        val mount: CompiledWheelMount,
        val link: Int,
        val restCenter: Vec3,
        val colliderRadius: Double,
        val colliderHalfWidth: Double,
        val massKg: Double,
        val roadOrdinal: Int,
    )

    internal class CrestSlot(
        val normalRow: MultiBodyAttachment,
        val softNormalRow: MultiBodyAttachment,
        val tractionRow: MultiBodyAttachment,
        val lateralRow: MultiBodyAttachment,
    ) {
        var active = false
        var edge: TrackedEdgeIdentity? = null
        var worldPoint: Vec3? = null
        var span = -1
        var station = 0.0
        var depth = 0.0
        var normal = Vec3.ZERO
        var tangent: Vec3? = null
            private set
        var gradient = BeltPoint.ZERO
        var lastNormalImpulse = 0.0

        fun updateFriction(links: IntArray, points: DoubleArray, weights: DoubleArray, axle: Vec3,
                           forward: Vec3, budget: Double, maxImpulse: Double, target: Double) {
            val tangent = TrackedContactDrive.beltDirection(normal, axle, forward)
            this.tangent = tangent
            if (tangent == null || !TrackedContactDrive.hasSupport(normal.y, 0f)) {
                tractionRow.deactivateRow()
                lateralRow.deactivateRow()
                return
            }
            // Core projects both rows against this sweep's solved load and the shared side budget.
            tractionRow.updatePointRow(links, points, weights, tangent.toArticulation(),
                0.0, 0.0, 0.0, -budget, budget, target)
            lateralRow.updatePointRow(links, points, weights, normal.cross(tangent).normalize().toArticulation(),
                0.0, 0.0, 0.0, -maxImpulse, maxImpulse, 0.0)
        }
        fun continues(nextSpan: Int, nextEdge: TrackedEdgeIdentity?, nextPoint: Vec3): Boolean =
            span == nextSpan && if (nextEdge != null) edge?.continues(nextEdge) == true
            else edge == null && nextPoint == worldPoint
    }

    private class SideLayout(
        val side: TrackedSide,
        val compiled: CompiledTrackSide,
        val loopSpec: BeltLoopSpec,
        val wheels: List<WheelLink>,
        val frontGuide: WheelLink,
        val rearGuide: WheelLink,
        val roads: List<WheelLink>,
        val roadLinks: IntArray,
        val anchorOffsetY: List<Double>,
        val anchorOffsetZ: List<Double>,
        val supportYZ: List<Double>,
    ) {
        val droops = DoubleArray(roads.size)
        val cachedBareDroops = DoubleArray(roads.size) { Double.NaN }
        var cachedBareLoop: BeltTautLoop? = null

        fun resolveBareLoop(): BeltTautLoop {
            val existing = cachedBareLoop
            if (existing != null) {
                var clean = true
                for (i in droops.indices) {
                    if (abs(droops[i] - cachedBareDroops[i]) > 1.5e-4) {
                        clean = false
                        break
                    }
                }
                if (clean) return existing
            }
            val solved = BeltLoopSolver.taut(loopSpec, droops, BeltObstacles.NONE)
            System.arraycopy(droops, 0, cachedBareDroops, 0, droops.size)
            cachedBareLoop = solved
            return solved
        }
        val wheelNormalImpulses = DoubleArray(wheels.size)
        val wheelSupportImpulses = DoubleArray(wheels.size)
        val wheelNormalStamps = arrayOfNulls<SubstepStamp>(wheels.size)
        val wheelContactCounts = IntArray(wheels.size)
        val supportMotion = TrackedContactDrive.SupportMotion()
        var tangentLoad = 0.0
        var deckFullSum = 0.0
        var deckYawSum = 0.0

        fun beginSupport(origin: Vec3) {
            supportMotion.begin(origin)
            tangentLoad = 0.0
            deckFullSum = 0.0
            deckYawSum = 0.0
        }

        val springs = ArrayList<MultiBodyAttachment>(roads.size)
        val resolvedSuspensions = ArrayList<ResolvedCornerSuspension>(roads.size)
        val damperRows = ArrayList<MultiBodyAttachment?>(roads.size)
        var softBeltRow: MultiBodyAttachment? = null
        var hardBeltRow: MultiBodyAttachment? = null
        val wheelLinks = wheels.map { it.link }.toIntArray()
        val driveRadius = compiled.wheels.single { it.receivesDrive }.radius
        val surfaceProbe = BeltSurfaceContacts()
        val crestSlots = ArrayList<CrestSlot>()
        lateinit var group: MultiBodyAttachment
        var budget = 0.0
        var wheelTraction = 0.0
        var crestTraction = 0.0
        var path: BeltPathTraction? = null
        var patches: List<BeltSurfaceContact> = emptyList()
        var lastLoop: BeltTautLoop? = null
        var lastSubmittedBeltLoop: BeltTautLoop? = null
        var softBeltActive: Boolean = false
        var hardBeltActive: Boolean = false
        val damperActive = BooleanArray(roads.size)
        var lastWorldCrests: List<Vec3> = emptyList()
        var lastSoftBeltImpulseNs = 0.0
        var lastHardBeltImpulseNs = 0.0
    }

    /** Read-only physics-thread snapshot for verification tests and diagnostics. */
    data class SideObservation(
        val side: TrackedSide,
        val droops: DoubleArray,
        val wheelNormalImpulsesNs: DoubleArray,
        val springImpulsesNs: DoubleArray,
        val beltLengthM: Double,
        val tautLengthM: Double,
        val slackM: Double,
        val softBeltImpulseNs: Double,
        val hardBeltImpulseNs: Double,
        val activeCrestCount: Int,
        val crestNormalImpulsesNs: DoubleArray,
        val crestDepthsM: DoubleArray,
        val crestStations: DoubleArray,
        val crestSpans: IntArray,
        val targetSpeedMps: Double,
        val tangentSpeedMps: Double,
        val wheelTractionNs: Double,
        val crestTractionNs: Double,
        val pathTractionNs: Double,
        val pathSpeedMps: Double,
        val torqueBudgetNs: Double,
    )

    data class Observation(
        val totalTreeMassKg: Double,
        val stepSeconds: Double,
        val basePosition: Vec3,
        val baseVelocity: Vec3,
        val supported: Boolean,
        val prepareNanos: Long,
        val probeNanos: Long,
        val left: SideObservation,
        val right: SideObservation,
    )

    init {
        level.assertPhysicsThread()
        val links = ArrayList<MultiBodyDefinition.Link>()
        val plan = vehicle.massPlan
        var massSum = 0.0

        gunAssembly = if (plan.turretMassKg > 0f) {
            val assembly = GunMountAssembly(
                checkNotNull(vehicle.turret), vehicle.barrel, vehicle.barrelRecoil, spec.turretMechanism, plan,
            )
            assembly.appendLinks(links, BASE, checkNotNull(turretShape), barrelShape)
            for (part in assembly.parts) {
                shapes.add(ArticulationPart(part.name, part.link, part.shape, part.parts))
                massSum += part.massKg
            }
            massSum += assembly.hullBalanceMassKg
            assembly
        } else {
            null
        }

        var hullBeltShare = 0.0
        var fixedGuideMass = 0.0
        val builtSides = LinkedHashMap<TrackedSide, SideLayout>(TrackedSide.entries.size)
        for (side in TrackedSide.entries) {
            val compiled = spec.side(side)
            val linkCount = spec.renders[side]?.visibleCount?.takeIf { it > 0 } ?: DEFAULT_LINK_COUNT
            val restCenters = compiled.envelope?.wheelCenters ?: compiled.wheels.associate { it.index to it.bindCenter }
            val loopSpec = requireNotNull(
                BeltLoopSpecs.of(compiled, linkCount, config.restSagM, config.maxSagM, restCenters),
            ) { "Cannot build BeltLoopSpec for ${spec.vehicleId} $side" }

            val mounts = compiled.mounts.associateBy { it.wheelIndex }
            val references = compiled.wheelReferences.associateBy { it.bone }
            val guides = compiled.wheels.filter { !it.isSuspended }
            require(guides.size == 2) { "Animated belt requires 2 guides on $side, was ${guides.size}" }
            val frontSpec = guides.maxBy { it.bindCenter.z }
            val rearSpec = guides.minBy { it.bindCenter.z }
            val roadSpecs = compiled.wheels.filter { it.isSuspended }.sortedByDescending { it.bindCenter.z }
            require(roadSpecs.size >= 2) { "Animated belt requires at least 2 road wheels on $side" }

            // Mass closure: split each side's belt mass between its road wheels and the hull.
            val beltMassKg = compiled.runMassTotalKg
            val wheelBeltMassKg = beltMassKg * config.wheelBeltMassFraction
            val perRoadExtraKg = wheelBeltMassKg / roadSpecs.size
            hullBeltShare += beltMassKg - wheelBeltMassKg

            val orderedSpecs = buildList(roadSpecs.size + 2) {
                add(frontSpec)
                addAll(roadSpecs)
                add(rearSpec)
            }
            val wheelLinks = ArrayList<WheelLink>(orderedSpecs.size)
            for (wheel in orderedSpecs) {
                val mount = mounts.getValue(wheel.index)
                val restCenter = restCenters.getValue(wheel.index)
                val isRoad = wheel.isSuspended
                val roadOrdinal = if (isRoad) roadSpecs.indexOf(wheel) else -1
                val linkMassKg = wheel.massKg + if (isRoad) perRoadExtraKg else 0.0
                if (!isRoad) fixedGuideMass += linkMassKg
                val colliderRadius = wheel.radius + compiled.belt.thicknessM +
                    if (isRoad) config.wheelContactExtraRadiusM else 0.0
                val colliderHalfWidth = config.contactHalfWidthM
                val massProp = TrackedMassProperties.cylinder(
                    wheel.bone, linkMassKg, colliderRadius, colliderHalfWidth, wheel.axleDirection,
                )
                val joint = when (mount.kind) {
                    WheelMountKind.FIXED -> MultiBodyDefinition.Joint.FIXED
                    WheelMountKind.PRISMATIC -> MultiBodyDefinition.Joint.PRISMATIC
                }
                val linkIndex = links.size
                links.add(
                    MultiBodyDefinition.Link(
                        MultiBodyDefinition.Material(massProp.massKg, massProp.inertiaKgM2.toArticulation()),
                        joint,
                        BASE,
                        Rotation3d.IDENTITY,
                        mount.axis.toArticulation(),
                        restCenter.toArticulation(),
                        Vector3d.ZERO,
                        true,
                    ),
                )
                massSum += linkMassKg
                wheelLinks += WheelLink(
                    spec = wheel,
                    mount = mount,
                    link = linkIndex,
                    restCenter = restCenter,
                    colliderRadius = colliderRadius,
                    colliderHalfWidth = colliderHalfWidth,
                    massKg = linkMassKg,
                    roadOrdinal = roadOrdinal,
                )
            }
            val roads = wheelLinks.subList(1, wheelLinks.lastIndex)
            val anchorOffsetY = ArrayList<Double>(roads.size)
            val anchorOffsetZ = ArrayList<Double>(roads.size)
            for (road in roads) {
                val ref = references[road.spec.bone]
                if (ref != null) {
                    anchorOffsetY += ref.center.y - ref.wheelPivot.y
                    anchorOffsetZ += ref.center.z - ref.wheelPivot.z
                } else {
                    require(references.isEmpty()) {
                        "Road wheel ${road.spec.bone} lacks reference cube datum"
                    }
                    anchorOffsetY += -compiled.belt.runCenterOffset(road.spec.radius)
                    anchorOffsetZ += 0.0
                }
            }
            val supportYZ = ArrayList<Double>(loopSpec.supports.size * 2)
            for (support in loopSpec.supports) {
                supportYZ += support.y
                supportYZ += support.z
            }
            builtSides[side] = SideLayout(
                side = side,
                compiled = compiled,
                loopSpec = loopSpec,
                wheels = wheelLinks,
                frontGuide = wheelLinks.first(),
                rearGuide = wheelLinks.last(),
                roads = roads,
                roadLinks = IntArray(roads.size) { roads[it].link },
                anchorOffsetY = anchorOffsetY,
                anchorOffsetZ = anchorOffsetZ,
                supportYZ = supportYZ,
            )
        }

        hullBeltTotalKg = hullBeltShare
        fixedGuideMassTotalKg = fixedGuideMass
        sides = builtSides
        val baseMassKg = (plan.chassisMassKg.toDouble() - (gunAssembly?.hullBalanceMassKg ?: 0.0)) + hullBeltTotalKg
        massSum += baseMassKg
        totalTreeMassKg = massSum
        val baseMaterial = linkMaterial(hullShape, baseMassKg.toFloat())
        baseInertia = baseMaterial.inertia()
        definition = MultiBodyDefinition(baseMaterial, anchored, true, links)

        val driveWheelRadiusM = sides.values.map { it.driveRadius }.average().coerceAtLeast(0.18)
        val txSpec = vehicle.transmissionSpec ?: GroundTransmissionResolver.resolve(
            config = vehicle.settings.transmission,
            vehicleMassKg = totalTreeMassKg,
            driveWheelRadiusM = driveWheelRadiusM,
            isTracked = true,
            isElectricDefault = false,
            defaultMaxForwardSpeedMps = spec.drivetrain.maxSpeedMps,
            defaultMaxReverseSpeedMps = (spec.drivetrain.maxSpeedMps * 0.70).coerceAtLeast(6.0),
            defaultSteeringResponseSeconds = spec.drivetrain.steerTimeSeconds,
            defaultPivotSpeedMps = spec.drivetrain.pivotSpeedMps,
            defaultRollingResistance = spec.drivetrain.rollingResistance,
            defaultMaxBrakeDecelMps2 = spec.drivetrain.brakeMps2 ?: 7.5,
            gravity = GRAVITY,
        )
        transmission = GroundTransmission(txSpec)
        lastTransmission = transmission.step(
            GroundTransmissionInput(0.0, 0.0, brake = false, powered = false, 0.0, 0.0, 1.0, nominalStepSeconds),
        )
    }

    override fun place(center: Vec3, state: RigidState, turretYaw: Float, barrelPitch: Float) {
        level.assertPhysicsThread()
        val current = level.physicsSpace() as MultiBodySpace
        check(!::tree.isInitialized) { "Initial placement needs a new detached tree" }
        tree = definition.create(vehicle.settings.linearDamping.toDouble(), vehicle.settings.angularDamping.toDouble())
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
            if (anchored) Vector3d.ZERO else state.velocity.toArticulation(),
            if (anchored) Vector3d.ZERO else state.angularVelocity.toArticulation(),
            coordinates,
            DoubleArray(tree.countDofs()),
        )
        createColliders()
        colliders.forEach { it.owner = host }
        bind(current)
        rebuild = level.addPhysicsSpaceRebuildParticipant(
            beforeDestroy = ::releaseBindings,
            afterRebuild = { bind(it as MultiBodySpace) },
        )
    }

    private fun createColliders() {
        wheelLayoutsByColliderId.clear()
        chassis = tree.addBaseCollider(hullShape)
        configure(chassis, "sbw_chassis", CollisionGroups.CHASSIS, chassisMask or CollisionGroups.WHEEL, vehicle.settings.friction)
        DeckMotion.attachHull(chassis)
        chassis.onBodyEvent<PhysicsBodyEvent.ConceivedContact> { event ->
            if (event.other.collisionGroup and terrainCollisionGroup != 0) {
                val pointId = event.selfPoint.nativePointId()
                localTerrain?.adjustInternalEdgeContact(event.other, pointId, event.selfPoint.objectIndex == 0)
                if (!overturned) ManifoldPoints.setCombinedFriction(pointId, HULL_TERRAIN_FRICTION)
            }
        }
        for (part in shapes) {
            val collider = tree.getLink(part.link).addCollider(part.shape)
            configure(
                collider, part.name, CollisionGroups.CHASSIS, chassisMask,
                GunMountAssembly.GUN_COLLIDER_FRICTION, GunMountAssembly.GUN_COLLIDER_RESTITUTION,
            )
        }
        val wheelFriction = spec.drivetrain.friction.toFloat()
        for ((side, layout) in sides) {
            val prefix = "sbw_anim_${spec.vehicleId}_${side.name.lowercase()}"
            for ((wheelOrdinal, wheel) in layout.wheels.withIndex()) {
                val shape = wheelPrismShape(wheel.colliderRadius, wheel.colliderHalfWidth, config.colliderSides)
                val collider = tree.getLink(wheel.link).addCollider(shape)
                configure(
                    collider,
                    "${prefix}_wheel_${wheel.spec.index}",
                    CollisionGroups.WHEEL,
                    terrainCollisionGroup or CollisionGroups.CHASSIS,
                    wheelFriction,
                )
                wheelLayoutsByColliderId[collider.nativeId()] = layout
                collider.onBodyEvent<PhysicsBodyEvent.ConceivedContact> { event ->
                    applyWheelContact(layout, event.other, event.selfPoint.nativePointId(), event.selfPoint.objectIndex == 0)
                }
                collider.onResolvedContact { event ->
                    recordWheelContact(layout, wheelOrdinal, event)
                }
            }
        }
    }

    private fun configure(
        collider: MultiBodyCollider,
        name: String,
        group: Int,
        mask: Int,
        friction: Float,
        restitution: Float = 0f,
    ) {
        colliders.add(collider)
        collider.name = name
        collider.collisionGroup = group
        collider.setCollideWithGroups(mask)
        collider.collideWithOwnerGroups = ownerTerrainMask
        collider.friction = friction
        collider.restitution = restitution
    }

    private fun bind(current: MultiBodySpace) {
        space = current
        current.addMultiBody(tree)
        val query = MultiBodyQueries(current, tree)
        bindings.addLast(query)
        queries = query

        // Keep natural frequency at 1.8 Hz and static sag exact at q = 0 (restCenter)
        // for the full mass carried above the 12 prismatic springs.
        val totalCarriedAboveSprings = spec.sprungAssemblyMassKg + hullBeltTotalKg + fixedGuideMassTotalKg
        val compiledStationMass = spec.stationMassTotal
        val sprungScale = if (compiledStationMass > 0.0) totalCarriedAboveSprings / compiledStationMass else 1.0

        for (layout in sides.values) {
            layout.springs.clear()
            layout.resolvedSuspensions.clear()
            layout.damperRows.clear()
            val wheelSide = if (layout.side == TrackedSide.LEFT) WheelSide.LEFT else WheelSide.RIGHT
            for (wheel in layout.roads) {
                val row = requireNotNull(wheel.mount.springRow) {
                    "Sprung road wheel ${wheel.spec.bone} lacks a SuspensionRowSpec"
                }
                val isFrontRoad = wheel.roadOrdinal == 0
                val isRearRoad = wheel.roadOrdinal == layout.roads.lastIndex
                val baseStiffness = row.stiffnessNPerM.toDouble() * sprungScale
                val baseCompDamping = row.compressionDampingNsPerM.toDouble() * sprungScale
                val baseRebDamping = row.reboundDampingNsPerM.toDouble() * sprungScale
                val baseMaxForce = row.maxForceN.toDouble() * sprungScale
                val baseStaticSag = row.staticSagM.toDouble()
                val staticLoadN = (baseStiffness * baseStaticSag).coerceAtLeast(100.0)
                val defaults = CornerSuspensionDefaults(
                    stiffnessNPerM = baseStiffness,
                    compressionDampingNsPerM = baseCompDamping,
                    reboundDampingNsPerM = baseRebDamping,
                    limitUpM = wheel.mount.limitUpM,
                    limitDownM = wheel.mount.limitDownM,
                    staticSagM = baseStaticSag,
                    maxForceN = baseMaxForce,
                )
                val hasMatchedRule = vehicle.settings.suspensionParts.any {
                    it.matches(wheel.spec.bone, wheelSide, wheel.roadOrdinal, isFrontRoad, isRearRoad)
                }
                val resolved = GroundSuspensionResolver.resolveCorner(
                    vehicleRigid = vehicle.rigidSuspension,
                    defaults = defaults,
                    overrides = vehicle.settings.suspensionParts,
                    partName = wheel.spec.bone,
                    wheelSide = wheelSide,
                    wheelIndex = wheel.roadOrdinal,
                    isFront = isFrontRoad,
                    isRear = isRearRoad,
                    staticLoadN = staticLoadN,
                    gravity = GRAVITY,
                    maxSafeTravelM = max(wheel.mount.limitUpM, wheel.mount.limitDownM).coerceAtLeast(0.35),
                    partLabel = "${spec.vehicleId}/${wheel.spec.bone}",
                )
                layout.resolvedSuspensions.add(resolved)

                val applyResolved = resolved.rigid || hasMatchedRule
                val stiffness = if (applyResolved) resolved.stiffnessNPerM else baseStiffness
                val damping = if (applyResolved) resolved.baseDampingNsPerM else TrackedSuspensionSprings.jointDamping(row).toDouble() * sprungScale
                val maxForce = if (applyResolved) resolved.maxForceN else baseMaxForce
                // Wheel links are placed at restCenter = bindCenter + staticSagM, so
                // unloaded spring equilibrium sits at q = -staticSagM.
                val restPosition = if (applyResolved) resolved.restPositionM else -baseStaticSag
                val limitDown = if (applyResolved) resolved.limitDownM else wheel.mount.limitDownM
                val limitUp = if (applyResolved) resolved.limitUpM else wheel.mount.limitUpM
                val spring = MultiBodyAttachment.suspension(
                    current, tree, wheel.link, stiffness, damping, restPosition, maxForce,
                )
                bindings.addLast(spring)
                layout.springs.add(spring)

                val limit = MultiBodyAttachment.prismaticLimit(
                    current, tree, wheel.link,
                    -limitDown, limitUp,
                    maxForce * nominalStepSeconds,
                )
                bindings.addLast(limit)

                val damperRow = if (applyResolved && !resolved.rigid && resolved.extraReboundDampingNsPerM > 1.0) {
                    MultiBodyAttachment.weightedRow(current, tree).also { bindings.addLast(it) }
                } else {
                    null
                }
                layout.damperRows.add(damperRow)
            }

            val softRow = MultiBodyAttachment.weightedRow(current, tree)
            val hardRow = MultiBodyAttachment.weightedRow(current, tree)
            bindings.addLast(softRow)
            bindings.addLast(hardRow)
            layout.softBeltRow = softRow
            layout.hardBeltRow = hardRow

            layout.group = MultiBodyAttachment.weightedRow(current, tree).also { bindings.addLast(it) }
            layout.group.configureFrictionGroup(layout.wheelLinks, 0.0, spec.drivetrain.friction, LATERAL_GROUSER_FRICTION)
        }
        gunMount?.bind(current, tree, nominalStepSeconds)?.forEach { bindings.addLast(it) }
    }

    override val consumesImpulses: Boolean get() = queries != null

    override fun applyImpulses(source: Queue<TreeImpulseEvent>) {
        val query = queries ?: return
        val current = space ?: return
        if (source.isNotEmpty()) {
            for (event in source) {
                if (event is TreeImpulseEvent.External && event.impulse.length() > totalTreeMassKg * 1.2) {
                    externalImpulseCooldownS = 1.0
                }
            }
            wakeRequested = true
            query.wakeUp()
        }
        TreeImpulses.applyQueued(source, current, tree, query, gunMount, baseInertia, rotation())
    }

    override fun aimGuns(
        turretYawRad: Double,
        barrelPitchRad: Double,
        active: Boolean,
        worldAimDir: Vec3?,
        stabilizerType: StabilizerType,
    ) {
        val worldDirChanged = active && worldAimDir != null &&
            (aimWorldDir == null || aimWorldDir!!.distanceToSqr(worldAimDir) > 1.0e-7)
        if (active != lastWakeAimActive || worldDirChanged ||
            (active && (!lastWakeAimYaw.isFinite() || abs(turretYawRad - lastWakeAimYaw) > 1.0e-4 ||
                !lastWakeAimPitch.isFinite() || abs(barrelPitchRad - lastWakeAimPitch) > 1.0e-4))
        ) {
            wakeRequested = true
            lastWakeAimYaw = turretYawRad
            lastWakeAimPitch = barrelPitchRad
            lastWakeAimActive = active
        }
        aimYawRad = turretYawRad
        aimPitchRad = barrelPitchRad
        aimActive = active
        aimWorldDir = worldAimDir
        aimStabilizer = stabilizerType
    }

    override val hasRecoilSlide: Boolean get() = (gunAssembly?.recoilLink ?: -1) >= 0

    override fun gunMountState(): GunMountState? {
        val mount = gunMount ?: return null
        val query = queries ?: return null
        return mount.state(query.jointPositions(), query.jointVelocities())
    }

    private var directTurretInput = false

    override fun prepare(input: DriveFrame): Boolean {
        directTurretInput = input.directTurretInput
        val waterInput = input.amphibiousInput
        if (waterInput != null && amphibious != null) {
            currentAmphibiousInput.setFrom(waterInput)
            hasAmphibiousInput = true
        } else {
            currentAmphibiousInput.clear()
            hasAmphibiousInput = false
        }
        return prepareDrive(input.tracked)
    }

    override fun prepareDrive(command: TrackedDriveCommand): Boolean {
        val query = queries ?: return false
        val startNanos = System.nanoTime()
        val dt = level.substepStamp?.dtSeconds ?: nominalStepSeconds

        // Event-driven sleep gate: skip kinematics, terrain crest probe, and row rewrites
        // while Bullet holds this tree asleep and no drive/turret/terrain/impulse wake occurs.
        val terrainHashNow = localTerrain?.terrainInstalledHash() ?: Long.MIN_VALUE
        val terrainChanged = terrainHashNow != lastTerrainHashForWake
        if (terrainChanged) {
            lastTerrainHashForWake = terrainHashNow
            wakeRequested = true
        }
        val waterWantsActive = amphibious != null &&
            (amphibious.inWater || (hasAmphibiousInput && currentAmphibiousInput.hasWater))
        val wantsActive = wakeRequested || waterWantsActive || command.powered ||
            abs(command.throttle) > 1.0e-3f || abs(command.steer) > 1.0e-3f ||
            overturned || deckLoad > 0.0 || !isSupported()
        if (query.isSleeping()) {
            if (!wantsActive) {
                lastStepSlept = true
                wallClimb.clear()
                lastProbeNanos = 0L
                lastPrepareNanos = System.nanoTime() - startNanos
                return true
            }
            query.wakeUp()
        }
        lastStepSlept = false
        wakeRequested = false
        cachedSleepingRenderState = null
        tree.clearForcesAndTorques()

        // Single-JNI read-only tree kinematics snapshot replaces ~20 per-step JNI calls.
        var kin = query.kinematics()
        if (terrainChanged && !anchored) {
            val change = terrainRecovery.replace(localTerrain?.installedSurface())
            if (change != null && kin.direction(BASE, UP).y() > 0.7) {
                for (layout in sides.values) for (wheel in layout.wheels) {
                    change.wheel(kin, wheel.link, wheel.colliderRadius, wheel.colliderHalfWidth)
                }
                if (change.lift > 0.0) {
                    change.apply(tree, colliders)
                    wallClimb.clear()
                    kin = query.kinematics()
                }
            }
        }
        localTerrain?.wheelPaths = buildList {
            for (layout in sides.values) for (wheel in layout.wheels) {
                add(WheelPath.from(kin, wheel.link, wheel.colliderRadius, wheel.colliderHalfWidth))
            }
        }
        val base = kin.point(BASE, Vector3d.ZERO)
        val basePos = base.position().toMinecraft()
        val rotF = rotation()
        val rotD = Quaterniond(rotF)
        val forward = kin.direction(BASE, FORWARD)
        val axle = kin.direction(BASE, AXLE)
        val up = kin.direction(BASE, UP)
        val forwardMc = forward.toMinecraft()
        val axleMc = axle.toMinecraft()
        val upMc = up.toMinecraft()
        stepForward = forwardMc
        stepAxle = axleMc
        stepUp = upMc
        stepBasePos = basePos
        val onDeck = deckLoad > 0.0 && prevSupportNormalImpulseNs > 0.0
        val velocity = relativeVelocity(base)
        val omega = relativeOmega(base)
        stepBaseVel = velocity.toMinecraft()
        overturned = VehiclePoseGuard.nextOverturned(overturned, up.y())
        externalImpulseCooldownS = (externalImpulseCooldownS - dt).coerceAtLeast(0.0)

        val prevStamp = lastResolvedStamp
        var frontGrounded = false
        var rearGrounded = false
        var groundedWheels = 0
        var totalWheels = 0
        for (layout in sides.values) {
            val midOrdinal = layout.wheels.size / 2
            totalWheels += layout.wheels.size
            for (i in layout.wheels.indices) {
                if (prevStamp != null && layout.wheelNormalStamps[i] == prevStamp && layout.wheelSupportImpulses[i] > 0.0) {
                    groundedWheels++
                    if (i < midOrdinal) frontGrounded = true else rearGrounded = true
                }
            }
        }
        val groundedFraction = if (totalWheels > 0) groundedWheels.toDouble() / totalWheels else 0.0
        if (frontGrounded || rearGrounded) airborneSeconds = 0.0 else airborneSeconds += dt

        val leftSide = sides.getValue(TrackedSide.LEFT)
        val rightSide = sides.getValue(TrackedSide.RIGHT)
        val rawRise = leftSide.supportMotion.combinedRise(rightSide.supportMotion)
        val centerSpeed = velocity.dot(forward)
        val surface = localTerrain?.installedSurface()
        val aheadRise = surface?.aheadTerrainRise(
            basePos.x, basePos.y - 0.85, basePos.z, forwardMc.x, forwardMc.z,
        ) ?: 0.0
        val crestingUnload = GroundDynamicsControl.shouldCrestUnload(
            throttle = command.throttle.toDouble(),
            centerSpeedMps = centerSpeed,
            velWorldY = velocity.y(),
            frontGrounded = frontGrounded,
            rearGrounded = rearGrounded,
            supportRise = rawRise,
            aheadTerrainRise = aheadRise,
        )
        stepCrestingUnload = crestingUnload

        var leftMeasuredSpeed = centerSpeed
        var rightMeasuredSpeed = centerSpeed
        var leftFullSpeed = centerSpeed
        var rightFullSpeed = centerSpeed
        var effectiveDrivetrain = spec.drivetrain
        if (!anchored && !overturned) {
            val axleSpeedPerMeter = omega.cross(axle).dot(forward)
            // 传入 upAxis 剥离冲坡抬头/落地低头的俯仰角速度寄生项（保留偏航差速），
            // 避免 SupportMotion 谎报 +6 m/s 或在平地着陆制造超调驱动目标；
            // 同时记录完整轮底测速 leftFullSpeed/rightFullSpeed，用于着陆回弹时防平地双边误急刹。
            leftMeasuredSpeed = sideTravelSpeed(leftSide, base, centerSpeed, axleSpeedPerMeter, upAxis = up)
            rightMeasuredSpeed = sideTravelSpeed(rightSide, base, centerSpeed, axleSpeedPerMeter, upAxis = up)
            leftFullSpeed = sideTravelSpeed(leftSide, base, centerSpeed, axleSpeedPerMeter, upAxis = null)
            rightFullSpeed = sideTravelSpeed(rightSide, base, centerSpeed, axleSpeedPerMeter, upAxis = null)
            val pitchRateRadPerS = omega.dot(axle)
            val travelSpeeds = TrackedContactDrive.conservativeDriveSpeed(
                command.throttle, leftMeasuredSpeed, leftFullSpeed, pitchRateRadPerS,
            ) to TrackedContactDrive.conservativeDriveSpeed(
                command.throttle, rightMeasuredSpeed, rightFullSpeed, pitchRateRadPerS,
            )
            if (command.powered && !driveWasPowered) {
                driveController.reset()
                transmission.reset()
                TrackedContactKernel.resolve(
                    driveController, TrackedDriveCommand.COAST, spec.drivetrain, dt, travelSpeeds,
                )
            }
            driveWasPowered = command.powered
            val groundedAny = frontGrounded || rearGrounded
            val hullPitchSin = if (groundedAny) forward.y().coerceIn(-0.85, 0.85) else 0.0
            val effectiveSlopeSin = when {
                crestingUnload -> 0.0
                command.throttle > 0.02f -> {
                    // 前导轮刚触及缓坡脚（rawRise > 0.015 或本步有斜面接触）时提前结合前方坡面与车身仰角，消除后 5 对平地轮对入坡坡度的稀释滞后
                    val leadTouch = if ((rawRise > 0.015 || stepHadSlopedContact) && aheadRise > rawRise) {
                        min(aheadRise * 0.90, rawRise + 0.35)
                    } else {
                        0.0
                    }
                    maxOf(rawRise, leadTouch, hullPitchSin * 0.88)
                }
                command.throttle < -0.02f -> min(rawRise, hullPitchSin * 0.88)
                else -> rawRise
            }
            val tx = transmission.step(
                GroundTransmissionInput(
                    throttle = command.throttle.toDouble(),
                    steer = command.steer.toDouble(),
                    brake = command.brake,
                    powered = command.powered,
                    forwardSpeedMps = centerSpeed,
                    forwardSlopeSin = effectiveSlopeSin,
                    groundedFraction = groundedFraction,
                    dt = dt,
                ),
            )
            lastTransmission = tx
            val effectiveCommand = if (tx.reversingBrake) {
                command.copy(throttle = 0f, brake = true)
            } else {
                command
            }
            val pivotSteer = command.powered && abs(command.throttle) < 0.15f && abs(command.steer) > 0.10f
            val baseMaxDriveTorque = spec.drivetrain.maxDriveTorqueNm
            val sideTorqueShare = if (abs(effectiveSlopeSin) > 0.04) 0.68 else 0.55
            val sideTorqueFromTx = tx.maxWheelTorqueNm * sideTorqueShare
            val dynamicSideDriveTorque = if (pivotSteer) {
                max(sideTorqueFromTx, baseMaxDriveTorque * 0.65)
            } else {
                max(sideTorqueFromTx, baseMaxDriveTorque * 0.30)
            }
            val slopeAccelFloor = if (abs(effectiveSlopeSin) > 0.05) min(spec.drivetrain.accelMps2 ?: 4.5, 3.4) else 1.35
            val effectiveAccel = if (abs(effectiveCommand.throttle) > 0.02f && !effectiveCommand.brake) {
                max(tx.availableAccelMps2, slopeAccelFloor)
            } else {
                spec.drivetrain.accelMps2 ?: max(tx.availableAccelMps2, 3.5)
            }
            val effectivePivot = (transmission.spec.pivotSpeedMps * tx.steerAgilityScale)
                .coerceIn(1.5, max(tx.directionalMaxSpeedMps * 0.65, 2.0))
            effectiveDrivetrain = spec.drivetrain.copy(
                maxDriveTorqueNm = dynamicSideDriveTorque,
                maxSpeedMps = tx.directionalMaxSpeedMps.coerceAtLeast(1.2),
                accelMps2 = effectiveAccel,
                brakeMps2 = tx.brakeDecelMps2,
                pivotSpeedMps = effectivePivot,
                steerTimeSeconds = transmission.spec.steeringResponseSeconds,
            )
            currentDemand = TrackedContactKernel.resolve(
                driveController, effectiveCommand, effectiveDrivetrain, dt, travelSpeeds,
                supportRise = effectiveSlopeSin,
                hullSpeedMps = centerSpeed,
                unilateralDrive = true,
            )
        } else {
            driveWasPowered = false
            transmission.reset()
            lastTransmission = transmission.step(
                GroundTransmissionInput(0.0, 0.0, brake = false, powered = false, 0.0, 0.0, groundedFraction, dt),
            )
            currentDemand = TrackedDriveController.Demand.COAST
        }

        val driving = !overturned && !anchored && currentDemand.state == TrackedDriveController.DriveState.DRIVE
        val climb = wallClimb.step(basePos, forwardMc, omega.dot(axle), centerSpeed, command.throttle.toDouble(),
            lastTransmission, totalTreeMassKg * GRAVITY, dt, supported = driving && groundedWheels > 0,
            floating = driving && amphibious?.floating == true)

        gunMount?.let { mount ->
            val hullOmega = base.angularVelocity()
            stabilizerInput.set(
                stabilizerMode = aimStabilizer,
                worldAimDir = aimWorldDir,
                hullRotation = rotF,
                hullOmegaWorldX = hullOmega.x(),
                hullOmegaWorldY = hullOmega.y(),
                hullOmegaWorldZ = hullOmega.z(),
                mountPitchRad = gunAssembly?.mountPitchRad ?: 0.0,
                mountRollRad = gunAssembly?.mountRollRad ?: 0.0,
            )
            mount.prepare(
                kin.jointPositions(),
                kin.jointVelocities(),
                aimYawRad,
                aimPitchRad,
                dt,
                active = aimActive,
                overturned = overturned,
                stabilizer = stabilizerInput,
                directInput = directTurretInput,
            )
        }

        // 两栖履带载具（如 BMP-2 / Bradley）60 Hz 五点分布式阿基米德浮力与水上行进
        val waterOut = if (!anchored && amphibious != null) {
            amphibious.step(
                input = if (hasAmphibiousInput) currentAmphibiousInput else null,
                basePosX = basePos.x,
                basePosY = basePos.y,
                basePosZ = basePos.z,
                rotation = rotF,
                velWorldX = base.velocity().x(),
                velWorldY = base.velocity().y(),
                velWorldZ = base.velocity().z(),
                angVelWorldX = base.angularVelocity().x(),
                angVelWorldY = base.angularVelocity().y(),
                angVelWorldZ = base.angularVelocity().z(),
                totalMassKg = totalTreeMassKg,
                gravity = GRAVITY,
                inertiaX = baseInertia.x(),
                inertiaY = baseInertia.y(),
                inertiaZ = baseInertia.z(),
                throttleInput = command.throttle.toDouble(),
                steerInput = command.steer.toDouble(),
                powered = command.powered && !command.brake,
                shoreForceN = wallClimb.shoreForceN,
                groundSupported = frontGrounded || rearGrounded,
                overturned = overturned,
                dt = dt,
            ).also { w ->
                if (w.inWater) {
                    chassis.activate(true)
                    if (w.forceWorld.lengthSquared() > 0f) tree.addBaseForce(w.forceWorld)
                    if (w.torqueWorld.lengthSquared() > 0f) tree.addBaseTorque(w.torqueWorld)
                }
            }
        } else {
            null
        }

        if (climb != 0.0 && (groundedWheels > 0 || waterOut?.floating == true)) {
            tree.addBaseTorque(Vector3f((axleMc.x * climb).toFloat(),
                (axleMc.y * climb).toFloat(), (axleMc.z * climb).toFloat()))
        }
        // 高速越顶过渡期被动姿态与垂向抛射抑制（不注入前向推力，静置/平地/水中为零）
        if (!anchored && waterOut?.inWater != true) {
            GroundDynamicsControl.computeCrestDamping(
                massKg = totalTreeMassKg,
                gravity = GRAVITY,
                baseInertiaX = baseInertia.x(),
                rotation = rotF,
                velWorldX = velocity.x(),
                velWorldY = velocity.y(),
                velWorldZ = velocity.z(),
                angVelWorldX = omega.x(),
                angVelWorldY = omega.y(),
                angVelWorldZ = omega.z(),
                airborneSeconds = airborneSeconds,
                frontGrounded = frontGrounded,
                rearGrounded = rearGrounded,
                onSlope = abs(rawRise) > 0.10,
                overturned = overturned,
                externalImpulseCooldownS = externalImpulseCooldownS,
                aheadTerrainRise = aheadRise,
                supportSlopeRise = rawRise,
            )?.let { wrench ->
                if (!wrench.isZero) {
                    if (wrench.forceWorld.lengthSquared() > 0f) tree.addBaseForce(wrench.forceWorld)
                    if (wrench.torqueWorld.lengthSquared() > 0f) tree.addBaseTorque(wrench.torqueWorld)
                }
            }
        }

        // 滑行发动机制动阻力（非水中、着地、松油门时温和减速，避免履带像冰面无阻力滑行）
        if (!anchored && !overturned && waterOut?.inWater != true &&
            currentDemand.state == TrackedDriveController.DriveState.COAST &&
            (frontGrounded || rearGrounded) && abs(centerSpeed) > 0.25 && lastTransmission.engineBrakeForceN > 1.0
        ) {
            val dragForce = min(
                lastTransmission.engineBrakeForceN * groundedFraction.coerceIn(0.35, 1.0),
                totalTreeMassKg * abs(centerSpeed) / max(dt, 1.0e-3) * 0.25,
            )
            val dragSign = if (centerSpeed > 0.0) -1.0 else 1.0
            tree.addBaseForce(
                Vector3f(
                    (forward.x() * dragForce * dragSign).toFloat(),
                    (forward.y() * dragForce * dragSign).toFloat(),
                    (forward.z() * dragForce * dragSign).toFloat(),
                ),
            )
        }

        // Bullet contact targets are already relative to the other body. Hold zero slip
        // on the deck with a finite brake budget, not a second copy of its world velocity.
        val coasting = !anchored && !overturned && currentDemand.state == TrackedDriveController.DriveState.COAST
        passiveWheels = coasting && !onDeck
        val braking = currentDemand.state == TrackedDriveController.DriveState.BRAKE || (coasting && onDeck)
        val pivot = !braking && command.powered && abs(command.throttle) < 0.15f && abs(command.steer) > 0.10f
        val lateralMu = if (pivot) PIVOT_LATERAL_GROUSER_FRICTION else LATERAL_GROUSER_FRICTION
        val beltMps = (abs(leftMeasuredSpeed) + abs(rightMeasuredSpeed)) * 0.5
        val lateralMps = abs(velocity.dot(axle))
        contactMotion = GroundContactMotion(beltMps, lateralMps, braking, waterOut?.wetRatio ?: 0.0)
        val brakeImpulse = serviceBrake.step(braking, max(beltMps, lateralMps), dt, spec.massKg, lastTransmission.brakeDecelMps2)
        val maxCrestImpulse = spec.massKg * GRAVITY * CREST_FORCE_MULTIPLIER * dt
        val jointPositions = kin.jointPositions()
        val jointVelocities = kin.jointVelocities()
        val horizSpeedMps = kotlin.math.hypot(velocity.x(), velocity.z())
        var probeAccumNanos = 0L
        val travelDirSign = if (command.throttle < -1.0e-3f) -1.0 else 1.0
        val nearbyGrade = surface?.hasNearbyGradeChange(
            basePos.x, basePos.y - 0.85, basePos.z,
            forward.x() * travelDirSign, forward.z() * travelDirSign,
        ) == true
        val slopeEngaged = abs(rawRise) > 0.04 || aheadRise > 0.08 || nearbyGrade || stepHadSlopedContact || abs(forward.y()) > 0.14
        stepHadSlopedContact = false
        resetDeckLoad()

        for (layout in sides.values) {
            // The controller has consumed the preceding solve. Only this step's
            // loaded contacts may contribute to its successor.
            layout.beginSupport(basePos)
            layout.wheelTraction = 0.0
            layout.budget = if (braking) {
                min(brakeImpulse, spec.drivetrain.maxBrakeTorqueNm * dt / layout.driveRadius)
            } else effectiveDrivetrain.maxDriveTorqueNm * dt / layout.driveRadius
            layout.group.configureFrictionGroup(layout.wheelLinks, layout.budget, spec.drivetrain.friction, lateralMu)
            layout.group.setPassiveFrictionFrame(if (passiveWheels) axle else Vector3d.ZERO,
                TrackedContactDrive.MIN_SUPPORT_NORMAL_Y, WALL_SLIDE_FRICTION.toDouble())
            val sideTarget = if (layout.side == TrackedSide.LEFT) currentDemand.leftTargetSpeedMps else currentDemand.rightTargetSpeedMps
            val sideSteady = if (layout.side == TrackedSide.LEFT) currentDemand.leftSteadySpeedMps else currentDemand.rightSteadySpeedMps
            val sideMeasured = if (layout.side == TrackedSide.LEFT) leftMeasuredSpeed else rightMeasuredSpeed
            val sideFull = if (layout.side == TrackedSide.LEFT) leftFullSpeed else rightFullSpeed
            val driveSign = if (!anchored && !overturned && command.powered && !command.brake && !lastTransmission.reversingBrake) {
                TrackedContactDrive.driveGroupDirection(
                    currentDemand.state, sideTarget, sideSteady, sideMeasured,
                    slopeEngaged = slopeEngaged,
                    measuredFullSpeedMps = sideFull,
                    oppositeTargetSpeedMps = if (layout.side == TrackedSide.LEFT) {
                        currentDemand.rightTargetSpeedMps
                    } else {
                        currentDemand.leftTargetSpeedMps
                    },
                )
            } else {
                0
            }
            layout.group.setDriveDirection(driveSign, TrackedContactDrive.ACTIVE_DRIVE_ROLLING_RATIO)
            // Read live prismatic droops (positive downward from restCenter).
            val bp = base.position()
            for (i in layout.roads.indices) {
                val road = layout.roads[i]
                val worldPos = kin.position(road.link)
                val q = (worldPos.x() - bp.x()) * up.x() +
                    (worldPos.y() - bp.y()) * up.y() +
                    (worldPos.z() - bp.z()) * up.z() - road.restCenter.y
                layout.droops[i] = -q
                val damperRow = layout.damperRows.getOrNull(i)
                val resolvedSusp = layout.resolvedSuspensions.getOrNull(i)
                if (damperRow != null && resolvedSusp != null && !resolvedSusp.rigid && resolvedSusp.extraReboundDampingNsPerM > 1.0) {
                    val qJoint = if (road.link < jointPositions.size) jointPositions[road.link] else q
                    val qdJoint = if (road.link < jointVelocities.size) jointVelocities[road.link] else 0.0
                    val bumpStart = resolvedSusp.limitUpM * GroundDynamicsControl.BUMP_STOP_START_FRACTION
                    val wouldActivate = horizSpeedMps > GroundDynamicsControl.REBOUND_MIN_HORIZ_SPEED_MPS &&
                        ((resolvedSusp.limitUpM > 0.02 && qJoint > bumpStart && qdJoint > 0.35) ||
                            qdJoint < -GroundDynamicsControl.REBOUND_DEADBAND_MPS)
                    if (!wouldActivate && !layout.damperActive[i]) {
                        // Damper row already inactive and neither in bump zone nor rebounding: skip JNI deactivateRow
                    } else {
                        layout.damperActive[i] = GroundDynamicsControl.updateAsymmetricSuspensionRow(
                            row = damperRow,
                            link = road.link,
                            q = qJoint,
                            qd = qdJoint,
                            limitUpM = resolvedSusp.limitUpM,
                            stiffnessNPerM = resolvedSusp.stiffnessNPerM,
                            extraReboundDampingNsPerM = resolvedSusp.extraReboundDampingNsPerM,
                            maxForceN = resolvedSusp.maxForceN,
                            dt = dt,
                            horizSpeedMps = horizSpeedMps,
                        )
                    }
                }
            }

            val bare = layout.resolveBareLoop()
            val probeStart = System.nanoTime()
            val planeX = layout.compiled.belt.centerPlaneX
            val halfThickness = layout.compiled.belt.halfThicknessM
            val uniformFlatSurface = localTerrain != null && surface?.isUniformFlat == true
            val bounds = if (uniformFlatSurface) {
                AABB(basePos.x - 1.0, basePos.y - 3.5, basePos.z - 1.0, basePos.x + 1.0, basePos.y + 2.5, basePos.z + 1.0)
            } else {
                BeltTerrainProbe.searchBounds(
                    layout.loopSpec, layout.droops, basePos, rotD,
                    planeX, config.contactHalfWidthM, halfThickness,
                )
            }
            val probe = if (localTerrain != null) {
                if (uniformFlatSurface || surface == null) {
                    BeltProbeResult.EMPTY
                } else {
                    BeltTerrainProbe.probeSurface(
                        layout.loopSpec, layout.droops, basePos, rotD,
                        planeX, config.contactHalfWidthM, halfThickness,
                        config.crestContactMarginM, surface, bounds = bounds, bareLoop = bare,
                    )
                }
            } else {
                val boxes = level.terrainManager.installedBoxes(bounds).boxes
                BeltTerrainProbe.probeBoxes(
                    layout.loopSpec, layout.droops, basePos, rotD,
                    planeX, config.contactHalfWidthM, halfThickness,
                    config.crestContactMarginM, boxes, bareLoop = bare,
                )
            }

            val loop = if (probe === BeltProbeResult.EMPTY) bare else BeltLoopSolver.taut(
                layout.loopSpec, layout.droops, probe.obstacles,
            )
            layout.lastLoop = loop
            layout.lastWorldCrests = if (loop.crests.isEmpty()) emptyList() else loop.crests.mapNotNull {
                probe.worldPointOf(it)
            }

            val target = if (layout.side == TrackedSide.LEFT) currentDemand.leftTargetSpeedMps else currentDemand.rightTargetSpeedMps
            val assisting = currentDemand.state == TrackedDriveController.DriveState.DRIVE && target != 0.0 &&
                command.powered && (command.throttle != 0f || command.steer != 0f) && !crestingUnload
            // 纯平地高速（>10 m/s）着陆抬头时，防止 SupportMotion 接触测速偏高经 BeltPathTraction 放大为幽灵加速；
            // 所有斜坡（abs(rawRise) > 0.06）及连续缓坡的 1 格宽平台（aheadRise > 0.06 || nearbyGrade）均保持完整路径牵引不限幅。
            val flatHighSpeedLanding = abs(rawRise) <= 0.06 && aheadRise <= 0.06 && !nearbyGrade && abs(centerSpeed) > 10.0
            val pathTarget = if (flatHighSpeedLanding) {
                val flatStepCap = (effectiveDrivetrain.accelMps2 ?: spec.drivetrain.accelMps2 ?: 3.5) * dt
                val hullSideSpeed = centerSpeed + (omega.cross(axle).dot(forward)) * layout.compiled.belt.centerPlaneX
                target.coerceIn(hullSideSpeed - flatStepCap, hullSideSpeed + flatStepCap)
            } else {
                target
            }
            layout.path = if (assisting) {
                BeltPathTraction(layout.wheels.size, pathTarget, layout.budget,
                    spec.drivetrain.friction, lateralMu, axleMc, forwardMc)
            } else null
            layout.patches = if (surface != null && assisting) {
                layout.surfaceProbe.collect(surface, bounds, loop, basePos, axleMc, up.toMinecraft(), forwardMc,
                    planeX, config.contactHalfWidthM, halfThickness, config.crestContactMarginM)
            } else emptyList()
            probeAccumNanos += System.nanoTime() - probeStart
            updateBeltLengthRows(layout, loop, dt)
            updateCrestRows(layout, loop, probe, rotD, dt, maxCrestImpulse, target)
        }

        // 单车/少车场景（活跃流形 < 64，走单线程窄相而非 SparkCollisionDispatcherMt 全点回放）下，
        // 直接在此同步本车持久接触点速度目标，彻底取代昂贵的 onCollideProcessed -> snapshotContact JNI 回调。
        space?.let { activeSpace ->
            val smallManifolds = singleThreadActiveManifolds(activeSpace, level.substepStamp)
            if (smallManifolds != null && wheelLayoutsByColliderId.isNotEmpty()) {
                for (m in smallManifolds) {
                    val idA = PersistentManifolds.getBodyAId(m)
                    val idB = PersistentManifolds.getBodyBId(m)
                    val layoutA = wheelLayoutsByColliderId[idA]
                    val layoutB = if (layoutA == null) wheelLayoutsByColliderId[idB] else null
                    val wheelLayout = layoutA ?: layoutB ?: continue
                    val wheelIsA = layoutA != null
                    val other = PhysicsCollisionObject.findInstance(if (wheelIsA) idB else idA) ?: continue
                    for (pt in PersistentManifolds.listPointIds(m)) {
                        applyWheelContact(wheelLayout, other, pt, wheelIsA)
                    }
                }
            }
        }

        lastProbeNanos = probeAccumNanos
        lastPrepareNanos = System.nanoTime() - startNanos
        return true
    }

    private fun updateBeltLengthRows(layout: SideLayout, loop: BeltTautLoop, dt: Double) {
        val softRow = layout.softBeltRow ?: return
        val hardRow = layout.hardBeltRow ?: return
        if (anchored || overturned) {
            if (layout.softBeltActive) {
                softRow.deactivateRow()
                layout.softBeltActive = false
            }
            if (layout.hardBeltActive) {
                hardRow.deactivateRow()
                layout.hardBeltActive = false
            }
            layout.lastSubmittedBeltLoop = null
            return
        }
        if (loop === layout.lastSubmittedBeltLoop) {
            return
        }
        layout.lastSubmittedBeltLoop = loop
        val grad = loop.droopGradient
        var maxAbsGrad = 0.0
        for (value in grad) {
            val a = abs(value)
            if (a > maxAbsGrad) maxAbsGrad = a
        }
        if (maxAbsGrad <= GRADIENT_EPSILON) {
            if (layout.softBeltActive) {
                softRow.deactivateRow()
                layout.softBeltActive = false
            }
            if (layout.hardBeltActive) {
                hardRow.deactivateRow()
                layout.hardBeltActive = false
            }
            return
        }
        val softGap = loop.slack
        val hardGap = loop.slack + config.hardStretchM
        if (softGap < BELT_LOOKAHEAD_M) {
            softRow.updateJointRow(
                layout.roadLinks, grad, softGap,
                config.stretchStiffnessNPerM, config.dampingNsPerM,
                0.0, config.maxTensionN * dt, 0.0,
            )
            layout.softBeltActive = true
        } else if (layout.softBeltActive) {
            softRow.deactivateRow()
            layout.softBeltActive = false
        }
        if (hardGap < BELT_LOOKAHEAD_M) {
            hardRow.updateJointRow(
                layout.roadLinks, grad, hardGap,
                0.0, 0.0,
                0.0, config.maxTensionN * 2.0 * dt, 0.0,
            )
            layout.hardBeltActive = true
        } else if (layout.hardBeltActive) {
            hardRow.deactivateRow()
            layout.hardBeltActive = false
        }
    }

    private fun updateCrestRows(
        layout: SideLayout,
        loop: BeltTautLoop,
        probe: BeltProbeResult,
        rotD: Quaterniond,
        dt: Double,
        maxCrestImpulse: Double,
        target: Double,
    ) {
        val slots = layout.crestSlots
        if (anchored || overturned || loop.crests.isEmpty()) {
            for (slot in slots) deactivateSlot(slot)
            return
        }
        val required = min(MAX_CREST_ROWS, loop.crests.size)
        while (slots.size < required) {
            fun row() = MultiBodyAttachment.weightedRow(checkNotNull(space), tree).also { bindings.addLast(it) }
            val slot = CrestSlot(row(), row(), row(), row())
            layout.group.bindFrictionPair(slot.normalRow, slot.softNormalRow, slot.tractionRow, slot.lateralRow)
            slots.add(slot)
        }
        val maxBowM = min(layout.loopSpec.anchorWrapRadius * 0.5, MAX_CREST_BOW_M)
        val crestVertices = loop.vertices.filter { it.kind == BeltVertexKind.CREST }
        val sortedCrests = loop.crests.sortedByDescending { it.depth }
        val scratch = org.joml.Vector3d()
        var slotIndex = 0
        for (crest in sortedCrests) {
            if (slotIndex >= MAX_CREST_ROWS) break
            val spanObj = loop.spans[crest.span]
            val along = (spanObj.end - spanObj.start).unitOrNull() ?: continue
            // Use the span's inward normal (vertical on the flat lower run, perpendicular
            // inward on inclines) so flat-topped ridge corners cannot inject horizontal push.
            val normalLocalY = -along.z
            val normalLocalZ = along.y
            val vertex = crestVertices.firstOrNull { it.index == crest.span && it.point == crest.point }
            val grad = vertex?.gradient
            val gradAlongNormal = if (grad != null) grad.y * normalLocalY + grad.z * normalLocalZ else 0.0
            scratch.set(0.0, normalLocalY, normalLocalZ)
            rotD.transform(scratch)
            val nWorld = Vec3(scratch.x, scratch.y, scratch.z)

            // Keep soft belt tension and the rigid hard stop as two simultaneous continuous
            // rows (no bang-bang relay switching at hardStretchM):
            // - While belt has slack and crest bow is shallow, both stay inactive (free drape).
            // - Past L0, softNormalRow provides smooth elastic resistance.
            // - Approaching L0 + hardStretchM or maxBowM, normalRow continuously locks support.
            val denom = max(gradAlongNormal, MIN_CREST_GRADIENT_DENOM)
            val bowGap = maxBowM - crest.depth
            val softNormalGap = loop.slack / denom
            val hardStopGap = min((loop.slack + config.hardStretchM) / denom, bowGap)
            val useSoft = softNormalGap < BELT_LOOKAHEAD_M
            val useHard = hardStopGap < BELT_LOOKAHEAD_M
            if (!useSoft && !useHard) continue

            val source = probe.pointOf(crest) ?: continue
            val worldPoint = source.worldPoint
            val wx = worldPoint.x
            val wy = worldPoint.y
            val wz = worldPoint.z

            val (linkA, linkB) = boundingLinks(layout, crest.span)
            val station = crest.station.coerceIn(0.0, 1.0)
            val links = intArrayOf(linkA, linkB)
            val points = doubleArrayOf(wx, wy, wz, wx, wy, wz)
            val weights = doubleArrayOf(1.0 - station, station)
            val nArticulation = nWorld.toArticulation()

            val edge = source.edge
            val slot = slots[slotIndex++]
            if (slot.active && !slot.continues(crest.span, edge, worldPoint)) deactivateSlot(slot)
            slot.gradient = grad ?: BeltPoint.ZERO
            slot.edge = edge
            slot.worldPoint = worldPoint
            slot.active = true
            slot.span = crest.span
            slot.station = station
            slot.depth = crest.depth
            slot.normal = nWorld
            if (useHard) {
                slot.normalRow.updatePointRow(
                    links, points, weights, nArticulation,
                    hardStopGap, 0.0, 0.0,
                    0.0, maxCrestImpulse, 0.0,
                )
            } else {
                slot.normalRow.deactivateRow()
            }
            if (useSoft) {
                slot.softNormalRow.updatePointRow(
                    links, points, weights, nArticulation,
                    softNormalGap,
                    config.stretchStiffnessNPerM * denom * denom,
                    config.dampingNsPerM * denom * denom,
                    0.0, max(config.maxTensionN * denom * dt, maxCrestImpulse), 0.0,
                )
            } else {
                slot.softNormalRow.deactivateRow()
            }
            // A real convex ridge can carry the entire chassis with every wheel clear.
            slot.updateFriction(links, points, weights, stepAxle, stepForward, layout.budget, maxCrestImpulse, target)
        }
        while (slotIndex < slots.size) {
            deactivateSlot(slots[slotIndex++])
        }
    }

    private fun deactivateSlot(slot: CrestSlot) {
        if (slot.active) {
            slot.normalRow.deactivateRow()
            slot.softNormalRow.deactivateRow()
            slot.tractionRow.deactivateRow()
            slot.lateralRow.deactivateRow()
            slot.active = false
            slot.edge = null
            slot.worldPoint = null
            slot.span = -1
            slot.station = 0.0
            slot.depth = 0.0
            slot.normal = Vec3.ZERO
            slot.lastNormalImpulse = 0.0
        }
    }

    private fun boundingLinks(layout: SideLayout, span: Int): Pair<Int, Int> {
        val roads = layout.roads
        return when {
            span <= 0 -> layout.frontGuide.link to roads.first().link
            span >= roads.size -> roads.last().link to layout.rearGuide.link
            else -> roads[span - 1].link to roads[span].link
        }
    }

    private fun applyWheelContact(
        layout: SideLayout,
        other: PhysicsCollisionObject,
        pointId: Long,
        wheelIsA: Boolean,
    ) {
        val terrain = other.collisionGroup and terrainCollisionGroup != 0
        if (!terrain && !DeckMotion.isHull(other)) return
        val rawNormal = contactNormalScratch
        val lt = if (terrain) localTerrain else null
        val faceY = if (lt != null) {
            lt.adjustInternalEdgeAndReadNormal(other, pointId, wheelIsA, if (passiveWheels) null else rawNormal)
        } else {
            if (!passiveWheels || !terrain) {
                ManifoldPoints.getNormalWorldOnB(pointId, rawNormal)
                val len = rawNormal.length()
                if (len > 1.0e-6f) rawNormal.divideLocal(len) else rawNormal.zero()
            }
            0f
        }
        if (passiveWheels && terrain) return
        if (rawNormal.lengthSquared() < 1.0e-8f) {
            clearContactMotion(pointId)
            return
        }
        val nSupport = if (wheelIsA) {
            Vec3(rawNormal.x.toDouble(), rawNormal.y.toDouble(), rawNormal.z.toDouble())
        } else {
            Vec3(-rawNormal.x.toDouble(), -rawNormal.y.toDouble(), -rawNormal.z.toDouble())
        }
        val demand = currentDemand
        val preferred = TrackedContactDrive.beltDirection(nSupport, stepAxle, stepForward)
        val supported = TrackedContactDrive.hasSupport(nSupport.y, faceY)
        if (supported && nSupport.y < 0.96) stepHadSlopedContact = true
        val climbBite = TrackedContactDrive.hasClimbBite(nSupport.y, faceY)
        if (anchored || overturned || preferred == null || (!supported && !climbBite)) {
            clearContactMotion(pointId)
            val passiveFriction = if (supported) spec.drivetrain.friction.toFloat() else WALL_SLIDE_FRICTION
            ManifoldPoints.setCombinedFriction(pointId, passiveFriction)
            return
        }
        val braking = demand.state == TrackedDriveController.DriveState.BRAKE
        val rawTarget = if (braking || demand.state == TrackedDriveController.DriveState.COAST) 0.0 else if (layout.side == TrackedSide.LEFT) {
            demand.leftTargetSpeedMps
        } else {
            demand.rightTargetSpeedMps
        }
        if (!rawTarget.isFinite()) {
            clearContactMotion(pointId)
            ManifoldPoints.setCombinedFriction(pointId, if (supported) spec.drivetrain.friction.toFloat() else WALL_SLIDE_FRICTION)
            return
        }
        val fullMu = spec.drivetrain.friction
        val effectiveTarget: Double
        val effectiveMu: Double
        if (supported) {
            // Core ContactFriction.setDriveDirection(±1, rollingRatio) 已解除主动驱动时的双边反向手刹；
            // 当主动爬坡且前轮压入斜坡折角（悬架沿 stepUp 向上压缩使真实无滑移沿坡速度 v_z/cos(θ) 高于车身质心命令速度）时，
            // 通过 driveContactTarget 补偿纯几何压缩投影增量，消除坡脚与连续缓坡重载前轮“假超速哑火”，平地与越顶严格退化为 rawTarget。
            val steadyLimit = if (layout.side == TrackedSide.LEFT) demand.leftSteadySpeedMps else demand.rightSteadySpeedMps
            effectiveTarget = if (!braking && demand.state == TrackedDriveController.DriveState.DRIVE &&
                !stepCrestingUnload && nSupport.y < 0.995
            ) {
                TrackedContactDrive.driveContactTarget(
                    commandedTargetMps = rawTarget,
                    steadyLimitMps = steadyLimit,
                    baseVel = stepBaseVel,
                    normal = nSupport,
                    tangent = preferred,
                    upAxis = stepUp,
                )
            } else {
                rawTarget
            }
            effectiveMu = if (terrain) fullMu else DeckMotion.grip(fullMu, 1.0)
        } else {
            // Steep lip / block edge: grant bounded upward grouser bite only when commanding
            // uphill; otherwise stay low-friction so pit walls never snag the wheel downward.
            val targetSign = when {
                rawTarget > 1.0e-4 -> 1.0
                rawTarget < -1.0e-4 -> -1.0
                else -> 0.0
            }
            if (braking || targetSign == 0.0 || preferred.y * targetSign <= 0.05) {
                clearContactMotion(pointId)
                ManifoldPoints.setCombinedFriction(pointId, WALL_SLIDE_FRICTION)
                return
            }
            effectiveTarget = rawTarget.coerceIn(-CLIMB_BITE_MAX_SPEED_MPS, CLIMB_BITE_MAX_SPEED_MPS)
            effectiveMu = min(fullMu, CLIMB_BITE_FRICTION)
        }
        val frame = TrackedContactDrive.contactFrame(nSupport, preferred)
        if (frame == null) {
            clearContactMotion(pointId)
            return
        }
        ManifoldPoints.setCombinedFriction(pointId, effectiveMu.toFloat())
        val currentFlags = ManifoldPoints.getFlags(pointId)
        val frameUnchanged = TrackedContactDrive.setFrictionFrame(pointId, frame, currentFlags)
        // Verified in Core WeightedRowTest: sign = +1 when wheel is bodyA, -1 when wheel is bodyB.
        val sign = if (wheelIsA) 1.0 else -1.0
        val dx = preferred.x * effectiveTarget * sign
        val dy = preferred.y * effectiveTarget * sign
        val dz = preferred.z * effectiveTarget * sign
        val motion1 = (dx * frame.dir1.x + dy * frame.dir1.y + dz * frame.dir1.z).toFloat()
        val motion2 = (dx * frame.dir2.x + dy * frame.dir2.y + dz * frame.dir2.z).toFloat()
        ManifoldPoints.setContactMotion1(pointId, motion1)
        if (!frameUnchanged || abs(motion2) > 1.0e-5f) {
            ManifoldPoints.setContactMotion2(pointId, motion2)
        }
        if (currentFlags and ContactPointFlag.LATERAL_FRICTION == 0) {
            ManifoldPoints.setFlags(pointId, currentFlags or ContactPointFlag.LATERAL_FRICTION)
        }
    }

    private fun clearContactMotion(pointId: Long) {
        ManifoldPoints.setContactMotion1(pointId, 0f)
        ManifoldPoints.setContactMotion2(pointId, 0f)
        ManifoldPoints.setFlags(pointId, ManifoldPoints.getFlags(pointId) and ContactPointFlag.LATERAL_FRICTION.inv())
    }

    private fun recordWheelContact(
        layout: SideLayout,
        wheelOrdinal: Int,
        event: PhysicsBodyEvent.ResolvedContact,
    ) {
        val terrain = event.other.collisionGroup and terrainCollisionGroup != 0
        val deck = if (terrain) null else DeckMotion.sample(event.other) ?: return
        if (terrain) localTerrain?.traceBlockingContact(event)
        val contact = event.snapshot
        val impulse = contact.normalImpulse.toDouble()
        if (!impulse.isFinite() || impulse <= 0.0) return
        val stamp = contact.substepStamp
        val supportsGround = TrackedContactDrive.hasSupport(contact.normal.y, 0f)
        if (terrain && !supportsGround) {
            wallClimb.record(contact.point, contact.normal, impulse, beltSpin[layout.side.ordinal].speed)
        }
        if (supportsGround) supportStamp = stamp
        if (supportsGround && deck != null) {
            deckLoad += impulse
            deckVelocitySum = deckVelocitySum.add(deck.velocityAt(stepBasePos).scale(impulse))
            deckOmegaSum = deckOmegaSum.add(deck.omega.scale(impulse))
        }
        val tangent = TrackedContactDrive.beltDirection(contact.normal, stepAxle, stepForward)
        if (tangent != null) {
            if (supportsGround) {
                layout.supportMotion.record(contact.point, tangent, impulse)
                layout.tangentLoad += impulse
                if (deck != null) {
                    // Match SupportMotion's full and yaw-only channels at this wheel,
                    // including when just one track has crossed onto the moving body.
                    val full = deck.velocityAt(contact.point).dot(tangent)
                    val tilt = deck.omega.subtract(stepUp.scale(deck.omega.dot(stepUp)))
                    val tiltSpeed = tilt.cross(contact.point.subtract(stepBasePos)).dot(tangent)
                    layout.deckFullSum += full * impulse
                    layout.deckYawSum += (full - tiltSpeed) * impulse
                }
            }
            val traction = TrackedContactKernel.traction(contact.impulse, contact.normal, tangent)
            layout.wheelTraction += traction
            layout.path?.recordWheel(wheelOrdinal, impulse, traction,
                contact.impulse.dot(contact.normal.cross(tangent)), terrain && supportsGround && event.other.isStatic)
        }
        if (layout.wheelNormalStamps[wheelOrdinal] != stamp) {
            layout.wheelNormalStamps[wheelOrdinal] = stamp
            layout.wheelNormalImpulses[wheelOrdinal] = 0.0
            layout.wheelSupportImpulses[wheelOrdinal] = 0.0
            layout.wheelContactCounts[wheelOrdinal] = 0
        }
        layout.wheelNormalImpulses[wheelOrdinal] += impulse
        if (supportsGround) {
            layout.wheelSupportImpulses[wheelOrdinal] += impulse
        }
        layout.wheelContactCounts[wheelOrdinal] += 1
    }

    private fun resetDeckLoad() {
        deckLoad = 0.0
        deckVelocitySum = Vec3.ZERO
        deckOmegaSum = Vec3.ZERO
    }

    private fun relativeVelocity(base: MultiBodyQueries.PointState): Vector3d =
        if (deckLoad > 0.0 && prevSupportNormalImpulseNs > 0.0)
            base.velocity().subtract(deckVelocitySum.scale(1.0 / prevSupportNormalImpulseNs).toArticulation())
        else base.velocity()

    private fun relativeOmega(base: MultiBodyQueries.PointState): Vector3d =
        if (deckLoad > 0.0 && prevSupportNormalImpulseNs > 0.0)
            base.angularVelocity().subtract(deckOmegaSum.scale(1.0 / prevSupportNormalImpulseNs).toArticulation())
        else base.angularVelocity()

    private fun sideTravelSpeed(
        layout: SideLayout,
        base: MultiBodyQueries.PointState,
        centerSpeed: Double,
        axleSpeedPerMeter: Double,
        upAxis: Vector3d? = null,
    ): Double {
        val freeSpeed = centerSpeed + axleSpeedPerMeter * layout.compiled.belt.centerPlaneX
        val speed = layout.supportMotion.speedMps(base.velocity(), base.angularVelocity(), freeSpeed, upAxis)
        if (layout.tangentLoad <= 0.0) return speed
        return speed - (if (upAxis == null) layout.deckFullSum else layout.deckYawSum) / layout.tangentLoad
    }

    override fun afterSolve() {
        level.assertPhysicsThread()
        val stamp = level.substepStamp
        val previousStamp = lastResolvedStamp
        lastResolvedStamp = stamp
        if (lastStepSlept && queries?.isSleeping() == true && prevSupportNormalImpulseNs > 0.0) {
            // Preserve settled static support telemetry while Bullet skips contact solving for sleeping islands.
            supportStamp = stamp
            for (layout in sides.values) {
                for (i in layout.wheels.indices) {
                    if (layout.wheelNormalStamps[i] == previousStamp && layout.wheelNormalImpulses[i] > 0.0) {
                        layout.wheelNormalStamps[i] = stamp
                    }
                }
            }
            return
        }
        var wheelContacts = 0
        var activeCrests = 0
        var totalSupportNormalNs = 0.0
        for (layout in sides.values) {
            layout.crestTraction = 0.0
            layout.lastSoftBeltImpulseNs = layout.softBeltRow?.impulses()?.firstOrNull() ?: 0.0
            layout.lastHardBeltImpulseNs = layout.hardBeltRow?.impulses()?.firstOrNull() ?: 0.0
            for (i in layout.wheels.indices) {
                if (layout.wheelNormalStamps[i] == stamp) {
                    wheelContacts += layout.wheelContactCounts[i]
                    totalSupportNormalNs += layout.wheelSupportImpulses[i]
                }
            }
            for (slot in layout.crestSlots) {
                if (slot.active) {
                    val hardImpulse = (slot.normalRow.impulses().firstOrNull() ?: 0.0).coerceAtLeast(0.0)
                    val softImpulse = (slot.softNormalRow.impulses().firstOrNull() ?: 0.0).coerceAtLeast(0.0)
                    val normalImpulse = hardImpulse + softImpulse
                    slot.lastNormalImpulse = normalImpulse
                    if (normalImpulse > 0.0 && TrackedContactDrive.hasSupport(slot.normal.y, 0f)) {
                        activeCrests++
                        val traction = slot.tractionRow.impulses().first()
                        layout.crestTraction += traction
                        val point = checkNotNull(slot.worldPoint)
                        layout.path?.includeCrest(point, slot.gradient, normalImpulse,
                            traction, slot.lateralRow.impulses().first())
                        supportStamp = stamp
                        slot.tangent?.let {
                            layout.supportMotion.record(point, it, normalImpulse)
                            layout.tangentLoad += normalImpulse
                        }
                        totalSupportNormalNs += normalImpulse
                    }
                } else {
                    slot.lastNormalImpulse = 0.0
                }
            }
        }
        // Resolved wheel callbacks and crest loads now belong to the same native step.
        if (totalSupportNormalNs > 0.0 && sides.values.any { it.path != null }) {
            val query = checkNotNull(queries)
            val base = query.point(BASE_POINT)
            fun request(side: TrackedSide): BeltPathTraction.Request? {
                val layout = sides.getValue(side)
                val path = layout.path ?: return null
                path.includeSurfaces(layout.patches)
                return path.request(query, base)
            }
            BeltPathTraction.apply(checkNotNull(space), tree, query, request(TrackedSide.LEFT), request(TrackedSide.RIGHT))
        }
        prevSupportNormalImpulseNs = totalSupportNormalNs
        lastSupportSummary = "wheels=$wheelContacts crests=$activeCrests"
    }

    override fun wakeUp() {
        queries?.wakeUp()
        chassis.activate(true)
    }

    override fun baseMotion(): MultiBodyQueries.PointState = checkNotNull(queries).point(BASE_POINT)

    override fun rotation(): Quaternionf = chassis.getPhysicsRotation(null).joml().normalize()

    override fun isSupported(): Boolean =
        supportStamp?.let { it == level.substepStamp } == true || (amphibious?.floating == true)

    /** Read-only physics-thread observation of forces, impulses, droops, belt length and timing. */
    fun observe(): Observation {
        level.assertPhysicsThread()
        val stamp = level.substepStamp
        val base = baseMotion()
        fun sideObs(side: TrackedSide): SideObservation {
            val layout = sides.getValue(side)
            val wheelImpulses = DoubleArray(layout.wheels.size) { index ->
                if (layout.wheelNormalStamps[index] == stamp) layout.wheelNormalImpulses[index] else 0.0
            }
            val springImpulses = DoubleArray(layout.springs.size) { index ->
                layout.springs[index].impulses().sum()
            }
            val activeSlots = layout.crestSlots.filter { it.active }
            val loop = layout.lastLoop
            return SideObservation(
                side = side,
                droops = layout.droops.copyOf(),
                wheelNormalImpulsesNs = wheelImpulses,
                springImpulsesNs = springImpulses,
                beltLengthM = layout.loopSpec.beltLength,
                tautLengthM = loop?.length ?: layout.loopSpec.restTautLength,
                slackM = loop?.slack ?: layout.loopSpec.restSlack,
                softBeltImpulseNs = layout.lastSoftBeltImpulseNs,
                hardBeltImpulseNs = layout.lastHardBeltImpulseNs,
                tangentSpeedMps = sideTravelSpeed(layout, base,
                    relativeVelocity(base).dot(stepForward.toArticulation()),
                    relativeOmega(base).cross(stepAxle.toArticulation()).dot(stepForward.toArticulation())),
                wheelTractionNs = layout.wheelTraction,
                crestTractionNs = layout.crestTraction,
                pathTractionNs = layout.path?.appliedNs ?: 0.0,
                pathSpeedMps = layout.path?.speedMps ?: 0.0,
                torqueBudgetNs = layout.budget,
                activeCrestCount = activeSlots.size,
                crestNormalImpulsesNs = DoubleArray(activeSlots.size) { activeSlots[it].lastNormalImpulse },
                crestDepthsM = DoubleArray(activeSlots.size) { activeSlots[it].depth },
                crestStations = DoubleArray(activeSlots.size) { activeSlots[it].station },
                crestSpans = IntArray(activeSlots.size) { activeSlots[it].span },
                targetSpeedMps = if (side == TrackedSide.LEFT) currentDemand.leftTargetSpeedMps else currentDemand.rightTargetSpeedMps,
            )
        }
        return Observation(
            totalTreeMassKg = totalTreeMassKg,
            stepSeconds = stamp?.dtSeconds ?: nominalStepSeconds,
            basePosition = base.position().toMinecraft(),
            baseVelocity = base.velocity().toMinecraft(),
            supported = isSupported(),
            prepareNanos = lastPrepareNanos,
            probeNanos = lastProbeNanos,
            left = sideObs(TrackedSide.LEFT),
            right = sideObs(TrackedSide.RIGHT),
        )
    }

    override fun captureRunningGear(
        frame: Long,
        update: Long,
        seconds: Double,
        base: MultiBodyQueries.PointState,
        rotation: Quaternionf,
    ): VehiclePhysicsRenderState {
        val render = captureRenderState(frame, update, seconds, base, rotation)
        return VehiclePhysicsRenderState(
            wheels = render.wheelStates(),
            tracked = render,
            gear = lastTransmission.gear,
            engineRpm = lastTransmission.engineRpm.toFloat(),
        )
    }

    internal fun currentGear(): Int = lastTransmission.gear
    internal fun engineRpm(): Double = lastTransmission.engineRpm
    internal fun resolvedSuspension(side: TrackedSide, roadOrdinal: Int): ResolvedCornerSuspension? =
        sides[side]?.resolvedSuspensions?.getOrNull(roadOrdinal)

    override fun captureRenderState(
        frame: Long,
        update: Long,
        seconds: Double,
        base: MultiBodyQueries.PointState,
        rotation: Quaternionf,
    ): TrackedRenderState {
        val query = checkNotNull(queries)
        val basePos = base.position()
        val captureDebug = captureCollisionForDiagnostics || TrackedTerrainDebugService.watchingAnyone()
        val v = base.velocity()
        val w = base.angularVelocity()
        val sleepCanReuse = lastStepSlept && query.isSleeping() && !wakeRequested &&
            !captureDebug &&
            currentDemand.state != TrackedDriveController.DriveState.DRIVE &&
            abs(lastBeltSpeed[0]) < 1.0e-5 && abs(lastBeltSpeed[1]) < 1.0e-5 &&
            v.dot(v) < 1.0e-8 && w.dot(w) < 1.0e-8
        if (sleepCanReuse) {
            val cached = cachedSleepingRenderState
            val anim = cached?.left?.animated
            if (cached != null && cached.revision == renderRevision && cached.collision == null && anim != null &&
                abs(anim.chassisWorldX - basePos.x()) < 1.0e-6 &&
                abs(anim.chassisWorldY - basePos.y()) < 1.0e-6 &&
                abs(anim.chassisWorldZ - basePos.z()) < 1.0e-6 &&
                abs(anim.chassisQx - rotation.x) < 1.0e-5 &&
                abs(anim.chassisQy - rotation.y) < 1.0e-5 &&
                abs(anim.chassisQz - rotation.z) < 1.0e-5 &&
                abs(anim.chassisQw - rotation.w) < 1.0e-5
            ) {
                previousRenderTime = seconds
                return cached.copy(frame = frame, update = update, simulationSeconds = seconds)
            }
        } else {
            cachedSleepingRenderState = null
        }

        val kin = query.kinematics()
        val inverse = Quaterniond(rotation).conjugate()
        fun local(world: Vector3d): Vec3 {
            val relative = world.subtract(basePos)
            val position = org.joml.Vector3d(relative.x(), relative.y(), relative.z())
            inverse.transform(position)
            return Vec3(position.x, position.y, position.z)
        }

        val elapsed = previousRenderTime?.let { seconds - it } ?: nominalStepSeconds
        previousRenderTime = seconds
        val forward = kin.direction(BASE, FORWARD)
        val axle = kin.direction(BASE, AXLE)
        val supported = isSupported()
        val demand = currentDemand
        val tx = lastTransmission
        val shaft = abs(tx.shaftSpeed(transmission.spec.driveWheelRadiusM))
        val peak = max(abs(demand.leftSteadySpeedMps), abs(demand.rightSteadySpeedMps))
        val pivot = demand.leftSteadySpeedMps * demand.rightSteadySpeedMps < 0.0 && abs(tx.effectiveThrottle) < 0.15
        var slip = 0f
        val centerSpeed = relativeVelocity(base).dot(forward)
        val axleSpeedPerMeter = relativeOmega(base).cross(axle).dot(forward)

        val rendered = sides.mapValues { (side, layout) ->
            val compiled = layout.compiled
            val road = sideTravelSpeed(layout, base, centerSpeed, axleSpeedPerMeter)
            val target = if (side == TrackedSide.LEFT) demand.leftSteadySpeedMps else demand.rightSteadySpeedMps
            val drive = when {
                demand.state != TrackedDriveController.DriveState.DRIVE || peak < 0.01 -> 0.0
                pivot -> target // Neutral steering drives the belts in opposite directions.
                else -> shaft * (target / peak)
            }
            val spin = beltSpin[side.ordinal]
            val sideSpeed = spin.step(road, supported && layout.tangentLoad > 0.0, drive,
                if (pivot) 1.0 else abs(tx.effectiveThrottle), demand.state == TrackedDriveController.DriveState.BRAKE,
                elapsed.coerceIn(0.0, 0.1))
            slip = max(slip, spin.slipGain)
            lastBeltSpeed[side.ordinal] = sideSpeed
            beltTravel[side.ordinal] += sideSpeed * elapsed
            val travel = beltTravel[side.ordinal]
            val template = spec.renders[side]
            val members = compiled.members.associateBy { it.wheelIndex }
            val wheels = layout.wheels.map { wheel ->
                val source = wheel.spec
                val point = local(kin.position(wheel.link))
                TrackedWheelRenderPose(
                    index = source.index,
                    bone = source.bone,
                    x = point.x,
                    y = point.y,
                    z = point.z,
                    radius = source.radius,
                    outside = members.getValue(source.index).wrap == TrackWrap.OUTSIDE,
                    suspended = source.isSuspended,
                    suspension = point.subtract(source.bindCenter).dot(wheel.mount.axis),
                    spin = (-travel / source.radius) % (2.0 * PI),
                    boneOffsetX = source.renderOffset.x,
                    boneOffsetY = source.renderOffset.y,
                    boneOffsetZ = source.renderOffset.z,
                    halfWidth = wheel.colliderHalfWidth,
                )
            }
            val count = template?.visibleCount?.takeIf { it > 0 } ?: layout.loopSpec.linkCount
            val pitch = layout.loopSpec.pitch
            val phase = if (count > 0 && pitch > 0.0) {
                val placement = (template?.initialPhase ?: 0.0) + travel / pitch
                ((placement % count) + count) % count
            } else {
                0.0
            }
            val worldCrestXYZ = ArrayList<Double>(layout.lastWorldCrests.size * 3)
            for (crest in layout.lastWorldCrests) {
                worldCrestXYZ += crest.x
                worldCrestXYZ += crest.y
                worldCrestXYZ += crest.z
            }
            val animated = AnimatedBeltRenderData(
                beltLengthM = layout.loopSpec.beltLength,
                restSagM = config.restSagM,
                maxSagM = config.maxSagM,
                crestContactMarginM = config.crestContactMarginM,
                anchorOffsetY = layout.anchorOffsetY,
                anchorOffsetZ = layout.anchorOffsetZ,
                supportYZ = layout.supportYZ,
                chassisWorldX = basePos.x(),
                chassisWorldY = basePos.y(),
                chassisWorldZ = basePos.z(),
                chassisQx = rotation.x.toDouble(),
                chassisQy = rotation.y.toDouble(),
                chassisQz = rotation.z.toDouble(),
                chassisQw = rotation.w.toDouble(),
                worldCrestXYZ = worldCrestXYZ,
            )
            TrackedSideRenderState(
                phase = phase,
                beltSpeed = sideSpeed,
                planeX = compiled.belt.centerPlaneX,
                visibleCount = count,
                restPitch = pitch,
                templateBone = template?.linkTemplateBone.orEmpty(),
                thickness = compiled.belt.thicknessM,
                seatAlong = template?.seatAlongM ?: 0.0,
                seatNormal = template?.seatNormalM ?: 0.0,
                seatAngle = template?.seatAngleRad ?: 0.0,
                wheels = wheels,
                hiddenBones = template?.hiddenBones.orEmpty(),
                travelM = travel,
                widthM = compiled.belt.widthM,
                animated = animated,
            )
        }

        val collision = if (captureDebug) {
            publishCollisionDebug(update, base, rotation)
        } else {
            null
        }

        val result = TrackedRenderState(
            frame = frame,
            originX = spec.chassisOriginX,
            originY = spec.chassisOriginY,
            originZ = spec.chassisOriginZ,
            renderScale = spec.renderScale,
            left = rendered.getValue(TrackedSide.LEFT),
            right = rendered.getValue(TrackedSide.RIGHT),
            update = update,
            simulationSeconds = seconds,
            revision = renderRevision,
            collision = collision,
        )
        groundSlip = slip
        cachedSleepingRenderState = if (sleepCanReuse && abs(lastBeltSpeed[0]) < 1.0e-5 && abs(lastBeltSpeed[1]) < 1.0e-5) {
            result
        } else {
            null
        }
        return result
    }

    /**
     * Physics thread: pack every real Bullet collision shape installed on this
     * multibody tree (hull boxes, return supports, turret/barrel boxes, rigid
     * wheel prisms and taut belt spans) into chassis-local wireframe edges for
     * `/sbwtest bt show`.
     */
    private fun publishCollisionDebug(
        update: Long,
        base: MultiBodyQueries.PointState,
        rotation: Quaternionf,
    ): TrackedCollisionDebug.Snapshot {
        val query = checkNotNull(queries)
        val segments = ArrayList<Float>(512)
        val basePos = base.position()
        val basePosF = Vector3f(basePos.x().toFloat(), basePos.y().toFloat(), basePos.z().toFloat())
        val baseRotJme = Quaternion(rotation.x, rotation.y, rotation.z, rotation.w)
        val inverseD = Quaterniond(rotation).conjugate()
        val scratch = org.joml.Vector3d()

        fun toLocalD(world: Vector3d): Vector3f {
            scratch.set(world.x() - basePos.x(), world.y() - basePos.y(), world.z() - basePos.z())
            inverseD.transform(scratch)
            return Vector3f(scratch.x.toFloat(), scratch.y.toFloat(), scratch.z.toFloat())
        }

        // 1. Hull OBBs (yellow, exact match to VehicleBody.createHullShape).
        val hullParts = if (vehicle.collisionParts.isNotEmpty()) {
            vehicle.collisionParts
        } else {
            listOf(CollisionPart(vehicle.half, vehicle.settings.centerOfMassOffset.scale(-1.0)))
        }
        for (bind in hullParts) {
            val part = bind.appliedPose ?: bind
            if (part.half.lengthSqr() == 0.0) continue
            TrackedCollisionDebug.appendBox(
                segments,
                Vector3f(part.center.x.toFloat(), part.center.y.toFloat(), part.center.z.toFloat()),
                Quaternion(part.rotation.x, part.rotation.y, part.rotation.z, part.rotation.w),
                Vector3f(part.half.x.toFloat(), part.half.y.toFloat(), part.half.z.toFloat()),
                TrackedCollisionDebug.KIND_HULL,
            )
        }

        // 2. Articulated turret and barrel OBBs (blue).
        for (art in shapes) {
            val collider = tree.getLink(art.link).collider ?: continue
            TrackedCollisionDebug.appendLinkBoxes(
                segments,
                collider.getPhysicsLocation(null),
                collider.getPhysicsRotation(null),
                art.parts,
                basePosF,
                baseRotJme,
                TrackedCollisionDebug.KIND_ARTICULATION,
            )
        }

        // 3. Rigid wheel collision prisms at exact outer radius R + t and contact half-width (white).
        // Animated belt has zero physical track plates in Bullet, so no KIND_RUN plate boxes are drawn.
        val identityRot = Quaternion()
        val debugKin = query.kinematics()
        for (layout in sides.values) {
            for (wheel in layout.wheels) {
                val center = toLocalD(debugKin.position(wheel.link))
                TrackedCollisionDebug.appendCylinder(
                    segments,
                    center,
                    identityRot,
                    wheel.colliderHalfWidth.toFloat(),
                    wheel.colliderRadius.toFloat(),
                    TrackedCollisionDebug.KIND_WHEEL,
                    segments = 12,
                )
            }
        }

        val frameOrigin = vehicle.localCenter.add(0.0, vehicle.pivot, 0.0)
        val truncated = segments.size / TrackedCollisionDebug.FLOATS_PER_SEGMENT >= TrackedCollisionDebug.MAX_SEGMENTS
        return TrackedCollisionDebug.Snapshot(
            epoch = collisionDebugEpoch.incrementAndGet(),
            segments = FloatArray(segments.size) { segments[it] },
            truncated = truncated,
            originX = frameOrigin.x.toFloat(),
            originY = frameOrigin.y.toFloat(),
            originZ = frameOrigin.z.toFloat(),
            update = update,
        ).also { collisionDebug = it }
    }

    override fun terrainDebugMesh(): TrackedTerrainDebugMesh? = localTerrain?.terrainDebugMesh()
    override fun terrainDebugEpoch(): Long = localTerrain?.terrainDebugEpoch() ?: 0L
    override fun terrainInstalledHash(): Long = localTerrain?.terrainInstalledHash() ?: Long.MIN_VALUE
    override fun terrainRampCount(): Int = localTerrain?.terrainRampCount() ?: 0
    override fun terrainReady(): Boolean = localTerrain?.terrainReady() ?: true
    override fun collisionDebugSnapshot(): TrackedCollisionDebug.Snapshot? = collisionDebug
    override fun debugSupportSummary(): String = lastSupportSummary

    private fun releaseBindings() {
        while (bindings.isNotEmpty()) {
            bindings.last().close()
            bindings.removeLast()
        }
        gunMount?.unbind()
        queries = null
        prevSupportNormalImpulseNs = 0.0
        resetDeckLoad()
        driveWasPowered = false
        transmission.reset()
        currentDemand = TrackedDriveController.Demand.COAST
        for (layout in sides.values) {
            layout.springs.clear()
            layout.resolvedSuspensions.clear()
            layout.damperRows.clear()
            layout.softBeltRow = null
            layout.hardBeltRow = null
            layout.crestSlots.clear()
            layout.beginSupport(Vec3.ZERO)
            layout.path = null
            layout.patches = emptyList()
            layout.lastLoop = null
            layout.lastWorldCrests = emptyList()
            layout.lastSoftBeltImpulseNs = 0.0
            layout.lastHardBeltImpulseNs = 0.0
        }
    }

    private fun detach() {
        releaseBindings()
        space?.removeMultiBody(tree)
        space = null
    }

    override fun close() {
        level.assertPhysicsThread()
        detach()
        rebuild?.dispose()
        rebuild = null
        localTerrain?.closeNow()
        for (collider in colliders) {
            collider.owner = null
            BodyRuntime.remove(collider)
        }
    }

    companion object {
        private const val BASE = TrackedArticulationLayout.CHASSIS_LINK
        private val AXLE = TrackedArticulationLayout.AXLE
        private val UP = Vector3d(0.0, 1.0, 0.0)
        private val FORWARD = Vector3d(0.0, 0.0, 1.0)
        private val BASE_POINT = MultiBodyQueries.Point(BASE, Vector3d.ZERO)
        private const val COLLIDER_MARGIN = 0.001f
        /** Low belly skid-plate friction while upright so hull noses/bellies glide over pit lips. */
        private const val HULL_TERRAIN_FRICTION = 0.05f
        /** Low friction on non-climbable vertical pit walls so wheels never snag downward against them. */
        private const val WALL_SLIDE_FRICTION = 0.12f
        /** Bounded friction and speed cap for steep-lip grouser bite (between 2:1 ramp and 75.5°). */
        private const val CLIMB_BITE_FRICTION = 0.65
        private const val CLIMB_BITE_MAX_SPEED_MPS = 2.5
        private const val MAX_CREST_ROWS = 4
        private const val BELT_LOOKAHEAD_M = 0.05
        private const val GRADIENT_EPSILON = 1.0e-9
        private const val MIN_CREST_GRADIENT_DENOM = 0.25
        private const val MAX_CREST_BOW_M = 0.25
        private const val CREST_FORCE_MULTIPLIER = 4.0
        /** Track grouser lateral bite coefficient bounded by real total ground normal support. */
        private const val LATERAL_GROUSER_FRICTION = 1.15
        /** Relaxed lateral bite during zero-throttle in-place pivot turns for pit extraction. */
        private const val PIVOT_LATERAL_GROUSER_FRICTION = 0.30
        private const val GRAVITY = 9.81
        private const val DEFAULT_LINK_COUNT = 79
        private const val MT_NARROWPHASE_PAIR_THRESHOLD = 64
        private var cachedManifoldSpaceId: Long = 0L
        private var cachedManifoldStamp: SubstepStamp? = null
        private var cachedSingleThreadManifolds: LongArray? = null

        private fun isDynamicActive(body: PhysicsCollisionObject): Boolean =
            !body.isStatic && (body !is PhysicsRigidBody || !body.isKinematic) && body.isActive

        private fun singleThreadActiveManifolds(space: MultiBodySpace, stamp: SubstepStamp?): LongArray? {
            val spaceId = space.nativeId()
            if (stamp != null && cachedManifoldSpaceId == spaceId && cachedManifoldStamp == stamp) {
                return cachedSingleThreadManifolds
            }
            val all = space.listManifoldIds()
            var activeCount = 0
            val small = ArrayList<Long>(MT_NARROWPHASE_PAIR_THRESHOLD)
            for (m in all) {
                val a = PhysicsCollisionObject.findInstance(PersistentManifolds.getBodyAId(m)) ?: continue
                val b = PhysicsCollisionObject.findInstance(PersistentManifolds.getBodyBId(m)) ?: continue
                if (isDynamicActive(a) || isDynamicActive(b)) {
                    activeCount++
                    if (activeCount >= MT_NARROWPHASE_PAIR_THRESHOLD) {
                        cachedManifoldSpaceId = spaceId
                        cachedManifoldStamp = stamp
                        cachedSingleThreadManifolds = null
                        return null
                    }
                    small.add(m)
                }
            }
            val result = LongArray(small.size) { small[it] }
            cachedManifoldSpaceId = spaceId
            cachedManifoldStamp = stamp
            cachedSingleThreadManifolds = result
            return result
        }

        private data class WheelPrismKey(val radiusUm: Long, val halfWidthUm: Long, val sides: Int)
        private val WHEEL_PRISM_CACHE = java.util.concurrent.ConcurrentHashMap<WheelPrismKey, HullCollisionShape>(32)

        /**
         * Build or reuse an immutable X-axis convex prism whose flat bottom facet sits at exact outer
         * radius [outerRadiusM] (after Bullet's [COLLIDER_MARGIN] is added back).
         * Sharing identical read-only `btConvexHullShape` instances across fleets keeps GJK vertices hot in L1 cache.
         */
        internal fun wheelPrismShape(outerRadiusM: Double, halfWidthM: Double, sides: Int): HullCollisionShape {
            val key = WheelPrismKey(
                kotlin.math.round(outerRadiusM * 1_000_000.0).toLong(),
                kotlin.math.round(halfWidthM * 1_000_000.0).toLong(),
                sides,
            )
            return WHEEL_PRISM_CACHE.computeIfAbsent(key) {
                val margin = COLLIDER_MARGIN.toDouble()
                val apothem = (outerRadiusM - margin).coerceAtLeast(0.01)
                val vertexRadius = apothem / cos(PI / sides)
                val innerHalfWidth = (halfWidthM - margin).coerceAtLeast(0.01)
                val coords = FloatArray(sides * 2 * 3)
                var cursor = 0
                for (k in 0 until sides) {
                    val angle = (k + 0.5) * (2.0 * PI / sides)
                    val y = (-cos(angle) * vertexRadius).toFloat()
                    val z = (sin(angle) * vertexRadius).toFloat()
                    coords[cursor++] = (-innerHalfWidth).toFloat()
                    coords[cursor++] = y
                    coords[cursor++] = z
                    coords[cursor++] = innerHalfWidth.toFloat()
                    coords[cursor++] = y
                    coords[cursor++] = z
                }
                HullCollisionShape(*coords).apply { this.margin = COLLIDER_MARGIN }
            }
        }
    }
}
