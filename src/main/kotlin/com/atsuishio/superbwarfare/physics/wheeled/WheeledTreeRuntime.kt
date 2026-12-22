package com.atsuishio.superbwarfare.physics.wheeled

import cn.solarmoon.spark_core.physics.PhysicsHost
import cn.solarmoon.spark_core.physics.articulation.MultiBodyAttachment
import cn.solarmoon.spark_core.physics.articulation.MultiBodyDefinition
import cn.solarmoon.spark_core.physics.articulation.MultiBodyInitialState
import cn.solarmoon.spark_core.physics.articulation.MultiBodyQueries
import com.atsuishio.superbwarfare.physics.ground.WheelTerrainRecovery
import com.atsuishio.superbwarfare.physics.tracked.WheelPath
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
import cn.solarmoon.spark_core.util.Subscription
import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelSide
import com.atsuishio.superbwarfare.physics.DeckMotion
import com.atsuishio.superbwarfare.physics.DriveFrame
import com.atsuishio.superbwarfare.physics.GroundDynamicsControl
import com.atsuishio.superbwarfare.physics.RigidState
import com.atsuishio.superbwarfare.physics.VehiclePhysicsRenderState
import com.atsuishio.superbwarfare.physics.VehiclePhysicsSpec
import com.atsuishio.superbwarfare.physics.VehiclePoseGuard
import com.atsuishio.superbwarfare.physics.VehicleTreeRuntime
import com.atsuishio.superbwarfare.physics.WheelRenderState
import com.atsuishio.superbwarfare.physics.WheelStationSpec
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
import com.atsuishio.superbwarfare.physics.joml
import com.atsuishio.superbwarfare.physics.water.AmphibiousWaterController
import com.atsuishio.superbwarfare.physics.water.AmphibiousWaterInput
import com.atsuishio.superbwarfare.physics.tracked.AnimatedBeltRuntime
import com.atsuishio.superbwarfare.physics.tracked.GunMountAssembly
import com.atsuishio.superbwarfare.physics.tracked.GunMountState
import com.atsuishio.superbwarfare.physics.tracked.ServoGains
import com.atsuishio.superbwarfare.physics.tracked.TrackedCollisionDebug
import com.atsuishio.superbwarfare.physics.tracked.TrackedDebugInspectable
import com.atsuishio.superbwarfare.physics.tracked.TrackedLocalTerrainController
import com.atsuishio.superbwarfare.physics.tracked.TrackedMassProperties
import com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainCollision
import com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainDebugMesh
import com.atsuishio.superbwarfare.physics.tracked.TreeImpulseEvent
import com.atsuishio.superbwarfare.physics.tracked.TreeImpulses
import com.atsuishio.superbwarfare.physics.tracked.TurretArticulationController
import com.atsuishio.superbwarfare.physics.tracked.linkMaterial
import com.atsuishio.superbwarfare.physics.tracked.toArticulation
import com.atsuishio.superbwarfare.physics.tracked.toMinecraft
import com.jme3.bullet.MultiBody
import com.jme3.bullet.MultiBodySpace
import com.jme3.bullet.collision.ManifoldPoints
import com.jme3.bullet.collision.PhysicsCollisionObject
import com.jme3.bullet.collision.shapes.CollisionShape
import com.jme3.bullet.collision.shapes.HullCollisionShape
import com.jme3.bullet.objects.MultiBodyCollider
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import java.util.Queue
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import com.atsuishio.superbwarfare.data.vehicle.subdata.StabilizerType
import com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainDebugService
import com.atsuishio.superbwarfare.physics.tracked.TurretStabilizerInput
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.hypot

/**
 * A wheeled vehicle as one Core multibody tree, built the way the 99A is built.
 *
 * Per wheel the chain is `hull -> prismatic suspension link [-> revolute steering link]`.
 * The suspension link slides along the hull's up axis on a Core spring with travel
 * limits. A steered wheel hangs one revolute joint below it, servoed to its Ackermann
 * angle. Wheels do not spin physically: each is a prism resting on a flat facet, as on
 * the 99A. Visual rotation combines rolling contact and driveline slip.
 *
 * Tyre forces are two velocity rows per loaded wheel at its contact, bounded by the
 * ground reaction of the previous step: along the heading (drive, brake or rolling
 * resistance) and across it (cornering). Bullet's own contact friction is off for the
 * wheels, so a wheel contact carries only the normal load.
 *
 * Ground is the vehicle's private local terrain mesh with planar ramps
 * ([TrackedLocalTerrainController]), the same ground the 99A drives on.
 *
 * Creation, stepping, queries and teardown belong to the Level's physics thread.
 */
internal class WheeledTreeRuntime(
    private val level: PhysicsLevel,
    private val host: PhysicsHost,
    private val vehicle: VehiclePhysicsSpec,
    private val hullShape: CollisionShape,
    turretShape: CollisionShape?,
    barrelShape: CollisionShape?,
    private val localTerrain: TrackedLocalTerrainController,
) : VehicleTreeRuntime, TrackedDebugInspectable {

    private val settings = vehicle.settings
    private val nominalStepSeconds = level.stepSeconds.toDouble()
    private val gravity = settings.gravity

    private class Wheel(
        val station: WheelStationSpec,
        val point: WheelPlanPoint,
        /** Prismatic link carrying the spring; the knuckle of a steered wheel. */
        val suspensionLink: Int,
        /** Revolute link of a steered wheel, else the suspension link itself. */
        val wheelLink: Int,
        val steered: Boolean,
        val massKg: Double,
        val driven: Boolean,
    ) {
        val rotation = RunningGearSpin()
        var roadSpeed = 0.0
        var staticLoadN = 0.0
        var stiffnessNPerM = 0.0
        var dampingNsPerM = 0.0
        var extraReboundDampingNsPerM = 0.0
        var maxForceN = 0.0
        var limitUpM = 0.0
        var limitDownM = 0.0
        var restPositionM = 0.0
        var rigidSuspension = false
        var steerGains: ServoGains? = null
        var steerRow: MultiBodyAttachment? = null
        var driveRow: MultiBodyAttachment? = null
        var lateralRow: MultiBodyAttachment? = null
        var casterFloorRow: MultiBodyAttachment? = null
        var casterBuried = false
        var spring: MultiBodyAttachment? = null
        var damperRow: MultiBodyAttachment? = null
        var steerTargetRad = 0.0
        var spinRad = 0.0
        var surfaceSpeedMps = 0.0
        var targetSurfaceSpeedMps = Double.NaN

        /** Contact solved by the step in progress (support normal.y >= 0.40). */
        val pending = ContactSum()
        /** Contact of the last finished step; the tyre rows are bounded by it. */
        val contact = ContactSum()
        var driveImpulseNs = 0.0
    }

    /** Mechanical anti-roll coupling between the left and right wheels of one axle. */
    private class AntiRollPair(
        val left: Wheel,
        val right: Wheel,
        val row: MultiBodyAttachment,
        val stiffness: Double,
        val damping: Double,
        val maxImpulse: Double,
    )

    /** Accumulate surface twists at a common nearby origin, so a spinning deck can be
     * evaluated at either the tyre row or chassis centre. Static contacts count in the divisor. */
    internal class ContactSum {
        var impulseNs = 0.0
        var deckImpulseNs = 0.0
        var normalX = 0.0
        var normalY = 0.0
        var normalZ = 0.0
        var origin: Vec3? = null
        var velocitySum = Vec3.ZERO
        var omegaSum = Vec3.ZERO

        fun add(normal: Vec3, impulse: Double, point: Vec3, deck: DeckMotion?) {
            impulseNs += impulse
            normalX += normal.x * impulse
            normalY += normal.y * impulse
            normalZ += normal.z * impulse
            if (deck != null) {
                deckImpulseNs += impulse
                val reference = origin ?: point.also { origin = it }
                velocitySum = velocitySum.add(deck.velocityAt(reference).scale(impulse))
                omegaSum = omegaSum.add(deck.omega.scale(impulse))
            }
        }

        fun take(other: ContactSum) {
            deckImpulseNs = other.deckImpulseNs
            impulseNs = other.impulseNs
            normalX = other.normalX
            normalY = other.normalY
            normalZ = other.normalZ
            origin = other.origin
            velocitySum = other.velocitySum
            omegaSum = other.omegaSum
            other.clear()
        }

        fun clear() {
            deckImpulseNs = 0.0
            impulseNs = 0.0
            normalX = 0.0
            normalY = 0.0
            normalZ = 0.0
            origin = null
            velocitySum = Vec3.ZERO
            omegaSum = Vec3.ZERO
        }

        fun normal(): Vec3? {
            if (impulseNs <= 0.0) return null
            val sum = Vec3(normalX, normalY, normalZ)
            return if (sum.lengthSqr() > 1.0e-12) sum.normalize() else null
        }

        fun weightedVelocity(point: Vec3): Vec3 {
            val reference = origin ?: return Vec3.ZERO
            return velocitySum.add(omegaSum.cross(point.subtract(reference)))
        }
    }

    /** Read-only physics-thread observation of one wheel for verification tests. */
    data class WheelObservation(
        val side: WheelSide,
        val index: Int,
        val steered: Boolean,
        val travelM: Double,
        val steerRad: Double,
        val groundImpulseNs: Double,
        val staticLoadN: Double,
        val driveImpulseNs: Double,
        val surfaceSpeedMps: Double,
        val targetSurfaceSpeedMps: Double?,
    )

    data class Observation(
        val totalTreeMassKg: Double,
        val leadSteerRad: Double,
        val wheels: List<WheelObservation>,
    )

    private val gunAssembly: GunMountAssembly?
    private var gunMount: TurretArticulationController? = null
    private var aimYawRad = 0.0
    private var aimPitchRad = 0.0
    private var aimActive = true
    private var aimWorldDir: Vec3? = null
    private var aimStabilizer = StabilizerType.NONE
    private val stabilizerInput = TurretStabilizerInput()
    private var overturned = false

    private val definition: MultiBodyDefinition
    private val baseInertia: Vector3d
    private val wheels: List<Wheel>
    private val steering: SteeringGeometry
    private val totalTreeMassKg: Double
    private val maxSteerRad = settings.wheelSteeringAngle.toDouble() * settings.steeringScale
    private val rolloverLateralAccelMps2: Double
    private val transmission: GroundTransmission
    @Volatile internal var lastTransmission: GroundTransmissionOutput
        private set
    @Volatile internal var contactMotion = GroundContactMotion.REST
        private set
    @Volatile internal var groundSlip = 0f
        private set
    private var waterSpin: Double? = null
    private var driveRoadSpeed = 0.0
    private val wallClimb = WallClimb()
    private var rollingSum = 0.0
    private var slipSum = 0.0
    private var contactCount = 0
    private var antiRollPairs: List<AntiRollPair> = emptyList()
    private var leadSteerRad = 0.0
    private var supported = false
    internal val chair = if (vehicle.wheelChair) WheelChairControl() else null
    private val amphibious: AmphibiousWaterController? = vehicle.amphibiousSpec?.let { AmphibiousWaterController(it) }
    private val currentAmphibiousInput = AmphibiousWaterInput()
    private var hasAmphibiousInput = false
    @Volatile internal var captureCollisionForDiagnostics = false
    @Volatile private var collisionDebug: TrackedCollisionDebug.Snapshot? = null
    private val collisionDebugEpoch = AtomicLong()

    private lateinit var tree: MultiBody
    private val colliders = ArrayList<MultiBodyCollider>()
    private val bindings = ArrayDeque<AutoCloseable>()
    private var space: MultiBodySpace? = null
    private var rebuild: Subscription? = null
    private var queries: MultiBodyQueries? = null

    override lateinit var chassis: MultiBodyCollider
        private set

    init {
        level.assertPhysicsThread()
        require(!vehicle.anchored) { "An anchored vehicle has no running gear to simulate" }
        val plan = vehicle.massPlan
        val links = ArrayList<MultiBodyDefinition.Link>()

        gunAssembly = if (plan.turretMassKg > 0f) {
            val assembly = GunMountAssembly(
                checkNotNull(vehicle.turret), vehicle.barrel, vehicle.barrelRecoil, null, plan,
            )
            assembly.appendLinks(links, BASE, checkNotNull(turretShape), barrelShape)
            assembly
        } else {
            null
        }
        val sprungLinkCount = links.size

        val stations = vehicle.wheelStations
        val points = stations.map { WheelPlanPoint(it.center.x, it.center.z) }
        steering = requireNotNull(SteeringGeometry.of(points)) {
            "${vehicle.diagnosticName} needs wheels on at least two axles"
        }
        val wheelMassKg = plan.wheelMassKg.toDouble() / stations.size
        require(wheelMassKg > 0.0) { "${vehicle.diagnosticName} has no mass reserved for its wheels" }

        wheels = stations.mapIndexed { ordinal, station ->
            val steered = ordinal in steering.steered
            val carrierMassKg = if (steered) wheelMassKg * KNUCKLE_MASS_SHARE else wheelMassKg
            val suspensionLink = links.size
            links.add(
                wheelLink(
                    station, carrierMassKg, MultiBodyDefinition.Joint.PRISMATIC, BASE, station.center,
                ),
            )
            val rollingLink = if (steered) {
                links.add(
                    wheelLink(
                        station, wheelMassKg - carrierMassKg, MultiBodyDefinition.Joint.REVOLUTE,
                        suspensionLink, Vec3.ZERO,
                    ),
                )
                suspensionLink + 1
            } else {
                suspensionLink
            }
            val front = points[ordinal].z >= 0.5 * (steering.frontZ + steering.pivotZ)
            Wheel(station, points[ordinal], suspensionLink, rollingLink, steered, wheelMassKg,
                settings.wheelDrive.drives(front, station.driven))
        }

        val baseMassKg = plan.chassisMassKg.toDouble() - (gunAssembly?.hullBalanceMassKg ?: 0.0)
        val baseMaterial = linkMaterial(hullShape, baseMassKg.toFloat())
        baseInertia = baseMaterial.inertia()
        definition = MultiBodyDefinition(baseMaterial, false, true, links)
        totalTreeMassKg = baseMassKg + links.sumOf { it.material().mass() }

        val minHalfTrack = stations.minOf { abs(it.center.x) }.coerceAtLeast(0.2)
        val cgHeight = stations.map { -(it.center.y - it.contactRadius) }.average().coerceAtLeast(0.2)
        rolloverLateralAccelMps2 = gravity * (minHalfTrack / cgHeight) * ROLLOVER_SAFETY_SHARE

        assignStaticLoads(links.subList(0, sprungLinkCount), baseMassKg)

        val txSpec = vehicle.transmissionSpec ?: GroundTransmissionResolver.resolve(
            config = settings.transmission,
            vehicleMassKg = totalTreeMassKg,
            driveWheelRadiusM = wheels.filter { it.driven }.ifEmpty { wheels }.map { it.station.contactRadius }.average(),
            isTracked = false,
            isElectricDefault = vehicle.rigidSuspension,
            defaultMaxForwardSpeedMps = 22.0,
            defaultMaxReverseSpeedMps = 8.5,
            defaultRollingResistance = settings.wheelRollingResistance.toDouble(),
            defaultMaxBrakeDecelMps2 = settings.wheelBrakeDeceleration.toDouble(),
            gravity = gravity,
        )
        transmission = GroundTransmission(txSpec)
        lastTransmission = transmission.step(
            GroundTransmissionInput(0.0, 0.0, brake = false, powered = false, 0.0, 0.0, 1.0, nominalStepSeconds),
        )
    }

    private fun wheelLink(
        station: WheelStationSpec,
        massKg: Double,
        joint: MultiBodyDefinition.Joint,
        parent: Int,
        pivot: Vec3,
    ): MultiBodyDefinition.Link {
        val mass = TrackedMassProperties.cylinder(
            "wheel_${station.side}_${station.index}", massKg, station.contactRadius, station.halfWidth,
            Vec3(1.0, 0.0, 0.0),
        )
        return MultiBodyDefinition.Link(
            MultiBodyDefinition.Material(mass.massKg, mass.inertiaKgM2.toArticulation()),
            joint,
            parent,
            Rotation3d.IDENTITY,
            // Both joints turn or slide about the hull's up axis.
            Vector3d(0.0, 1.0, 0.0),
            pivot.toArticulation(),
            Vector3d.ZERO,
            true,
        )
    }

    /**
     * Shares the sprung weight between the wheels from where its centre of mass
     * actually is. [sprungLinks] are the links carried by the springs, which come
     * first in the tree and all have identity rotations at the bind pose.
     */
    private fun assignStaticLoads(sprungLinks: List<MultiBodyDefinition.Link>, baseMassKg: Double) {
        val positions = ArrayList<Vec3>(sprungLinks.size)
        var massKg = baseMassKg
        var momentX = 0.0
        var momentZ = 0.0
        for (link in sprungLinks) {
            val parent = if (link.parent() < 0) Vec3.ZERO else positions[link.parent()]
            val position = parent.add(link.parentOffset().toMinecraft()).add(link.childOffset().toMinecraft())
            positions.add(position)
            val linkMass = link.material().mass()
            massKg += linkMass
            momentX += position.x * linkMass
            momentZ += position.z * linkMass
        }
        val loads = staticWheelLoads(wheels.map { it.point }, massKg * gravity, momentX / massKg, momentZ / massKg)
        for ((ordinal, wheel) in wheels.withIndex()) wheel.staticLoadN = loads[ordinal]
    }

    override fun place(center: Vec3, state: RigidState, turretYaw: Float, barrelPitch: Float) {
        level.assertPhysicsThread()
        val current = level.physicsSpace() as MultiBodySpace
        check(!::tree.isInitialized) { "Initial placement needs a new detached tree" }
        tree = definition.create(settings.linearDamping.toDouble(), settings.angularDamping.toDouble())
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
        colliders.forEach { it.owner = host }
        bind(current)
        rebuild = level.addPhysicsSpaceRebuildParticipant(
            beforeDestroy = ::releaseBindings,
            afterRebuild = { bind(it as MultiBodySpace) },
        )
    }

    private fun createColliders() {
        val bodyMask = TrackedTerrainCollision.TERRAIN_MESH or CollisionGroups.CHASSIS or CollisionGroups.PHYSICS_BODY
        chassis = tree.addBaseCollider(hullShape)
        configure(chassis, "sbw_chassis", CollisionGroups.CHASSIS, bodyMask or CollisionGroups.WHEEL, settings.friction)
        DeckMotion.attachHull(chassis)
        smoothTerrainSeams(chassis)
        gunAssembly?.let { assembly ->
            for (part in assembly.parts) {
                val collider = tree.getLink(part.link).addCollider(part.shape)
                configure(
                    collider, part.name, CollisionGroups.CHASSIS, bodyMask,
                    GunMountAssembly.GUN_COLLIDER_FRICTION, GunMountAssembly.GUN_COLLIDER_RESTITUTION,
                )
            }
        }
        for (wheel in wheels) {
            val station = wheel.station
            val shape = crownedWheelShape(station.contactRadius, station.halfWidth, COLLIDER_SIDES)
            val collider = tree.getLink(wheel.wheelLink).addCollider(shape)
            configure(
                collider,
                "sbw_wheel_${station.side.name.lowercase()}_${station.index}",
                CollisionGroups.WHEEL,
                TrackedTerrainCollision.TERRAIN_MESH or CollisionGroups.CHASSIS,
                0f,
            )
            collider.onBodyEvent<PhysicsBodyEvent.ConceivedContact> { event ->
                prepareWheelContact(wheel, event.other, event.selfPoint.nativePointId(), event.selfPoint.objectIndex == 0)
            }
            collider.onResolvedContact { event -> recordWheelContact(wheel, event) }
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
        collider.collideWithOwnerGroups = TrackedTerrainCollision.TERRAIN_MESH
        collider.friction = friction
        collider.restitution = restitution
    }

    /** Removes false tilted normals on internal mesh seams and keeps upright hull belly skid-plate friction low on ramp toes. */
    private fun smoothTerrainSeams(collider: MultiBodyCollider) {
        chair?.let { control ->
            collider.onResolvedContact { event ->
                val contact = event.snapshot
                if (contact.normalImpulse > 0 && contact.normal.y >= SUPPORT_NORMAL_Y) control.hullContact = true
            }
        }
        collider.onBodyEvent<PhysicsBodyEvent.ConceivedContact> { event ->
            prepareHullTerrainContact(event.other, event.selfPoint.nativePointId(), event.selfPoint.objectIndex == 0)
        }
    }

    private fun prepareHullTerrainContact(other: PhysicsCollisionObject, pointId: Long, selfIsA: Boolean) {
        if (other.collisionGroup and TrackedTerrainCollision.TERRAIN_MESH == 0) return
        localTerrain.adjustInternalEdgeContact(other, pointId, selfIsA)
        if (!overturned) {
            ManifoldPoints.setCombinedFriction(pointId, HULL_TERRAIN_FRICTION)
        }
    }

    private fun adjustSeam(other: PhysicsCollisionObject, pointId: Long, selfIsA: Boolean) {
        if (other.collisionGroup and TrackedTerrainCollision.TERRAIN_MESH == 0) return
        localTerrain.adjustInternalEdgeContact(other, pointId, selfIsA)
    }

    private fun prepareWheelContact(wheel: Wheel, other: PhysicsCollisionObject, pointId: Long, wheelIsA: Boolean) {
        if (wheel.casterBuried && other.collisionGroup and TrackedTerrainCollision.TERRAIN_MESH != 0) {
            val normal = com.jme3.math.Vector3f()
            val faceY = localTerrain.adjustInternalEdgeAndReadNormal(other, pointId, wheelIsA, normal)
            val sign = if (wheelIsA) 1f else -1f
            // Back-face contacts on a penetrated floor otherwise pin the caster below it.
            // Leave walls and ceilings alone; the floor row handles separation speed.
            if (faceY >= SUPPORT_NORMAL_Y && normal.y * sign < -SUPPORT_NORMAL_Y) {
                ManifoldPoints.setNormalWorldOnB(pointId, normal.set(0f, sign, 0f))
                ManifoldPoints.setDistance1(pointId, 0f)
            }
        } else adjustSeam(other, pointId, wheelIsA)
        // The tyre rows carry every tangential force; the contact itself only supports.
        ManifoldPoints.setCombinedFriction(pointId, 0f)
    }

    private fun recordWheelContact(wheel: Wheel, event: PhysicsBodyEvent.ResolvedContact) {
        localTerrain.traceBlockingContact(event)
        val contact = event.snapshot
        val impulse = contact.normalImpulse.toDouble()
        if (!impulse.isFinite() || impulse <= 0.0) return
        if (contact.normal.y >= WALL_CONTACT_MAX_NORMAL_Y) {
            val deck = if (event.other.collisionGroup and TrackedTerrainCollision.TERRAIN_MESH != 0) null
                else DeckMotion.sample(event.other) ?: return
            wheel.pending.add(contact.normal, impulse, contact.point, deck)
        } else if (wheel.driven && event.other.collisionGroup and TrackedTerrainCollision.TERRAIN_MESH != 0) {
            wallClimb.record(contact.point, contact.normal, impulse, wheel.rotation.speed)
        }
    }

    private fun bind(current: MultiBodySpace) {
        space = current
        current.addMultiBody(tree)
        val query = MultiBodyQueries(current, tree)
        bindings.addLast(query)
        queries = query

        val omega = 2.0 * PI * settings.wheelSuspensionFrequency.coerceIn(0.5f, 5f)
        val minWheelRadius = wheels.minOf { it.station.contactRadius }
        val maxSafeTravel = (minWheelRadius * 0.72).coerceAtLeast(0.06)
        // 为冲坡折角冲击保留充足的压缩吸收行程（至少 0.26 m，受安全车轮半径比例约束），
        // 避免轮子在 0.18 m 处就撞死硬限位产生 15-20 倍静载的刚性踢飞冲击。
        val defaultLimitUpM = min(max(settings.suspensionTravelUp.toDouble(), MIN_SAFE_COMPRESS_TRAVEL_M), maxSafeTravel)
        val defaultLimitDownM = min(settings.suspensionTravelDown.toDouble(), maxSafeTravel)
        val defaultSagM = min(gravity / (omega * omega), defaultLimitDownM * 0.55)
        val maxZ = wheels.maxOf { it.point.z }
        val minZ = wheels.minOf { it.point.z }
        val inertiaY = DoubleArray(wheels.size)

        for ((ordinal, wheel) in wheels.withIndex()) {
            val defaultStiffness = wheel.staticLoadN / defaultSagM
            val cornerMassKg = wheel.staticLoadN / gravity
            val defaultDamping = 2.0 * settings.wheelSuspensionDampingRatio * sqrt(defaultStiffness * cornerMassKg)
            val defaultMaxForce = max(settings.suspensionMaxForce.toDouble(), wheel.staticLoadN * MAX_LOAD_MULTIPLE)
            val wheelMaxSafeTravel = (wheel.station.contactRadius * 0.78).coerceAtLeast(0.06)
            val isFront = wheel.point.z >= maxZ - 0.15
            val isRear = wheel.point.z <= minZ + 0.15
            val inlineOverride = wheel.station.suspensionOverride?.let {
                listOf(it.copy(target = null, side = null, index = null, indices = null))
            } ?: emptyList()
            val resolved = GroundSuspensionResolver.resolveCorner(
                vehicleRigid = vehicle.rigidSuspension || wheel.station.rigidSuspension,
                defaults = CornerSuspensionDefaults(
                    stiffnessNPerM = defaultStiffness,
                    compressionDampingNsPerM = defaultDamping,
                    reboundDampingNsPerM = defaultDamping,
                    limitUpM = defaultLimitUpM,
                    limitDownM = defaultLimitDownM,
                    staticSagM = defaultSagM,
                    maxForceN = defaultMaxForce,
                ),
                overrides = settings.suspensionParts + inlineOverride,
                partName = wheel.station.name,
                wheelSide = wheel.station.side,
                wheelIndex = wheel.station.index,
                isFront = isFront,
                isRear = isRear,
                staticLoadN = wheel.staticLoadN,
                gravity = gravity,
                maxSafeTravelM = wheelMaxSafeTravel,
                partLabel = "${vehicle.diagnosticName}/${wheel.station.name ?: "${wheel.station.side.name.lowercase()}_${wheel.station.index}"}",
            )

            wheel.rigidSuspension = resolved.rigid
            wheel.stiffnessNPerM = resolved.stiffnessNPerM
            wheel.dampingNsPerM = resolved.baseDampingNsPerM
            wheel.extraReboundDampingNsPerM = if (resolved.rigid) {
                0.0
            } else {
                max(
                    resolved.extraReboundDampingNsPerM,
                    2.0 * EXTRA_REBOUND_DAMPING_RATIO * sqrt(resolved.stiffnessNPerM * cornerMassKg),
                )
            }
            wheel.maxForceN = resolved.maxForceN
            wheel.limitUpM = resolved.limitUpM
            wheel.limitDownM = resolved.limitDownM
            wheel.restPositionM = resolved.restPositionM

            val spring = MultiBodyAttachment.suspension(
                current, tree, wheel.suspensionLink,
                resolved.stiffnessNPerM, resolved.baseDampingNsPerM, resolved.restPositionM, resolved.maxForceN,
            )
            bindings.addLast(spring)
            wheel.spring = spring
            wheel.damperRow = if (resolved.rigid) {
                null
            } else {
                MultiBodyAttachment.weightedRow(current, tree).also { bindings.addLast(it) }
            }
            bindings.addLast(
                MultiBodyAttachment.prismaticLimit(
                    current, tree, wheel.suspensionLink,
                    -resolved.limitDownM, resolved.limitUpM, resolved.maxForceN * nominalStepSeconds,
                ),
            )

            if (wheel.steered) {
                inertiaY[ordinal] = TrackedMassProperties.cylinder(
                    "steer", wheel.massKg * (1.0 - KNUCKLE_MASS_SHARE), wheel.station.contactRadius,
                    wheel.station.halfWidth, Vec3(1.0, 0.0, 0.0),
                ).inertiaKgM2.y
                val gains = ServoGains.of(inertiaY[ordinal], STEER_BANDWIDTH_HZ, 1.0)
                wheel.steerGains = gains
                val stopRad = max(
                    abs(steering.wheelAngle(wheel.point, maxSteerRad)),
                    abs(steering.wheelAngle(wheel.point, -maxSteerRad)),
                ) + STEER_STOP_MARGIN_RAD
                bindings.addLast(
                    MultiBodyAttachment.jointLimit(
                        current, tree, wheel.wheelLink, -stopRad, stopRad,
                        steerForceLimitN(wheel) * nominalStepSeconds * 2.0,
                    ),
                )
                wheel.steerRow = MultiBodyAttachment.weightedRow(current, tree).also { bindings.addLast(it) }
            }

            wheel.driveRow = MultiBodyAttachment.weightedRow(current, tree).also { bindings.addLast(it) }
            wheel.lateralRow = MultiBodyAttachment.weightedRow(current, tree).also { bindings.addLast(it) }
            if (chair != null && isFront) {
                wheel.casterFloorRow = MultiBodyAttachment.weightedRow(current, tree).also { bindings.addLast(it) }
            }
        }
        val antiRollShare = (settings.suspensionAntiRoll.toDouble() * ANTI_ROLL_STIFFNESS_FACTOR).coerceIn(0.0, 0.5)
        val builtAntiRoll = ArrayList<AntiRollPair>()
        if (antiRollShare > 0.0) {
            val leftWheels = wheels.filter { it.station.side == WheelSide.LEFT }
            val rightWheels = wheels.filter { it.station.side == WheelSide.RIGHT }
            for (left in leftWheels) {
                if (left.rigidSuspension) continue
                val right = rightWheels.minByOrNull { abs(it.point.z - left.point.z) } ?: continue
                if (right.rigidSuspension) continue
                if (abs(right.point.z - left.point.z) > ANTI_ROLL_AXLE_TOLERANCE_M) continue
                val kMean = 0.5 * (left.stiffnessNPerM + right.stiffnessNPerM)
                val cMean = 0.5 * (left.dampingNsPerM + right.dampingNsPerM)
                val loadMean = 0.5 * (left.staticLoadN + right.staticLoadN)
                val row = MultiBodyAttachment.weightedRow(current, tree).also { bindings.addLast(it) }
                builtAntiRoll += AntiRollPair(
                    left, right, row,
                    kMean * antiRollShare,
                    cMean * antiRollShare,
                    loadMean * ANTI_ROLL_MAX_LOAD_MULTIPLE * nominalStepSeconds,
                )
            }
        }
        antiRollPairs = builtAntiRoll
        gunMount?.bind(current, tree, nominalStepSeconds)?.forEach { bindings.addLast(it) }
    }

    override val consumesImpulses: Boolean get() = queries != null

    private var wakeRequested = true
    private var lastTerrainHashForWake = Long.MIN_VALUE
    private val terrainRecovery = WheelTerrainRecovery()
    private var lastWakeAimYaw = Double.NaN
    private var lastWakeAimPitch = Double.NaN
    private var lastWakeAimActive = false
    private var lastStepSlept = false
    private var cachedSleepingRenderState: VehiclePhysicsRenderState? = null
    private var cachedSleepPosX = Double.NaN
    private var cachedSleepPosY = Double.NaN
    private var cachedSleepPosZ = Double.NaN
    private var cachedSleepQx = Float.NaN
    private var cachedSleepQy = Float.NaN
    private var cachedSleepQz = Float.NaN
    private var cachedSleepQw = Float.NaN
    private var airborneSeconds = 0.0
    private var externalImpulseCooldownS = 0.0

    override fun applyImpulses(source: Queue<TreeImpulseEvent>) {
        val query = queries ?: return
        val current = space ?: return
        val jump = chair?.takeJump() ?: 0.0
        if (jump > 0.0) source.add(TreeImpulseEvent.External(Vec3(0.0, totalTreeMassKg * jump, 0.0), null))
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

    override fun prepare(input: DriveFrame): Boolean {
        val query = queries ?: return false
        val dt = level.substepStamp?.dtSeconds ?: nominalStepSeconds
        val terrainHashNow = localTerrain.terrainInstalledHash()
        val terrainChanged = terrainHashNow != lastTerrainHashForWake
        if (terrainChanged) {
            lastTerrainHashForWake = terrainHashNow
            wakeRequested = true
        }
        val waterInput = input.amphibiousInput
        if (waterInput != null && amphibious != null) {
            currentAmphibiousInput.setFrom(waterInput)
            hasAmphibiousInput = true
        } else {
            currentAmphibiousInput.clear()
            hasAmphibiousInput = false
        }
        val waterWantsActive = amphibious != null &&
            (amphibious.inWater || (hasAmphibiousInput && currentAmphibiousInput.hasWater))
        val onDeck = wheels.any { it.contact.origin != null }
        val wantsActive = wakeRequested || waterWantsActive || input.engineActive || input.awake ||
            abs(input.centerDrive) > 1.0e-3 || abs(input.steering) > 1.0e-3 ||
            overturned || !supported || onDeck
        if (query.isSleeping()) {
            if (!wantsActive) {
                lastStepSlept = true
                wallClimb.clear()
                return true
            }
            query.wakeUp()
        }
        lastStepSlept = false
        wakeRequested = false
        cachedSleepingRenderState = null
        tree.clearForcesAndTorques()
        var kin = query.kinematics()
        if (terrainChanged) {
            val change = terrainRecovery.replace(localTerrain.installedSurface())
            if (change != null && kin.direction(BASE, UP).y() > 0.7) {
                for (wheel in wheels) {
                    change.wheel(kin, wheel.wheelLink, wheel.station.contactRadius, wheel.station.halfWidth)
                }
                if (change.lift > 0.0) {
                    change.apply(tree, colliders)
                    wallClimb.clear()
                    kin = query.kinematics()
                }
            }
        }
        localTerrain.wheelPaths = wheels.map { wheel ->
            WheelPath.from(kin, wheel.wheelLink, wheel.station.contactRadius, wheel.station.halfWidth)
        }
        val base = kin.point(BASE, Vector3d.ZERO)
        val up = kin.direction(BASE, UP)
        val velocity = base.velocity()
        // The transmission, parking brake and steering see motion relative to the
        // support. Keep inertial rates for the gun stabilizer and water controller.
        var baseVel = velocity.toMinecraft()
        var groundOmega = base.angularVelocity().toMinecraft()
        if (onDeck) {
            val center = base.position().toMinecraft()
            var load = 0.0
            var linear = Vec3.ZERO
            var angular = Vec3.ZERO
            for (wheel in wheels) {
                val contact = wheel.contact
                load += contact.impulseNs
                if (contact.origin == null) continue
                linear = linear.add(contact.weightedVelocity(center))
                angular = angular.add(contact.omegaSum)
            }
            baseVel = baseVel.subtract(linear.scale(1.0 / load))
            groundOmega = groundOmega.subtract(angular.scale(1.0 / load))
        }
        val groundSpeed = hypot(baseVel.x, baseVel.z)
        overturned = VehiclePoseGuard.nextOverturned(overturned, up.y())
        // Run before the overturned guard disables tyre and suspension rows.
        if (chair != null) {
            prepareCasterFloors(chair, kin, dt)
            val rollInput = if (input.engineActive) input.chairRoll else 0.0
            tree.addBaseTorque(chair.balanceTorque(rollInput, kin.direction(BASE, AXLE).toMinecraft(),
                up.y(), kin.direction(BASE, FORWARD).toMinecraft(), groundOmega,
                baseInertia.x(), baseInertia.z()))
        }

        val positions = kin.jointPositions()
        val velocities = kin.jointVelocities()
        gunMount?.let { mount ->
            val hullOmega = base.angularVelocity()
            stabilizerInput.set(
                stabilizerMode = aimStabilizer,
                worldAimDir = aimWorldDir,
                hullRotation = rotation(),
                hullOmegaWorldX = hullOmega.x(),
                hullOmegaWorldY = hullOmega.y(),
                hullOmegaWorldZ = hullOmega.z(),
                mountPitchRad = gunAssembly?.mountPitchRad ?: 0.0,
                mountRollRad = gunAssembly?.mountRollRad ?: 0.0,
            )
            mount.prepare(
                positions, velocities, aimYawRad, aimPitchRad, dt,
                active = aimActive, overturned = overturned,
                stabilizer = stabilizerInput,
                directInput = input.directTurretInput,
            )
        }
        waterSpin = null
        if (overturned) {
            wallClimb.clear()
            for (pair in antiRollPairs) pair.row.deactivateRow()
            for (wheel in wheels) {
                wheel.targetSurfaceSpeedMps = Double.NaN
                wheel.damperRow?.deactivateRow()
                wheel.steerRow?.deactivateRow()
                wheel.driveRow?.deactivateRow()
                wheel.lateralRow?.deactivateRow()
            }
            if (amphibious != null && hasAmphibiousInput && currentAmphibiousInput.hasWater) {
                val basePos = base.position()
                amphibious.step(
                    input = currentAmphibiousInput,
                    basePosX = basePos.x(),
                    basePosY = basePos.y(),
                    basePosZ = basePos.z(),
                    rotation = rotation(),
                    velWorldX = velocity.x(),
                    velWorldY = velocity.y(),
                    velWorldZ = velocity.z(),
                    angVelWorldX = base.angularVelocity().x(),
                    angVelWorldY = base.angularVelocity().y(),
                    angVelWorldZ = base.angularVelocity().z(),
                    totalMassKg = totalTreeMassKg,
                    gravity = gravity,
                    inertiaX = baseInertia.x(),
                    inertiaY = baseInertia.y(),
                    inertiaZ = baseInertia.z(),
                    throttleInput = 0.0,
                    steerInput = 0.0,
                    powered = false,
                    groundSupported = false,
                    overturned = true,
                    dt = dt,
                ).let { w ->
                    if (w.inWater) {
                        chassis.activate(true)
                        if (w.forceWorld.lengthSquared() > 0f) tree.addBaseForce(w.forceWorld)
                        if (w.torqueWorld.lengthSquared() > 0f) tree.addBaseTorque(w.torqueWorld)
                    }
                }
            }
            return true
        }
        externalImpulseCooldownS = (externalImpulseCooldownS - dt).coerceAtLeast(0.0)
        val frontThresholdZ = 0.5 * (steering.frontZ + steering.pivotZ)
        var frontGrounded = false
        var rearGrounded = false
        var frontOnSlope = false
        var rearOnSlope = false
        var onSlope = false
        for (wheel in wheels) {
            wheel.damperRow?.let { row ->
                GroundDynamicsControl.updateAsymmetricSuspensionRow(
                    row = row,
                    link = wheel.suspensionLink,
                    q = positions[wheel.suspensionLink],
                    qd = velocities[wheel.suspensionLink],
                    limitUpM = wheel.limitUpM,
                    stiffnessNPerM = wheel.stiffnessNPerM,
                    extraReboundDampingNsPerM = wheel.extraReboundDampingNsPerM,
                    maxForceN = wheel.maxForceN,
                    dt = dt,
                    horizSpeedMps = groundSpeed,
                )
            }
            val n = wheel.contact.normal()
            if (n != null && n.y >= SUPPORT_NORMAL_Y) {
                val isFront = wheel.point.z >= frontThresholdZ
                if (isFront) frontGrounded = true else rearGrounded = true
                if (n.y < 0.96) {
                    onSlope = true
                    if (isFront) frontOnSlope = true else rearOnSlope = true
                }
            }
        }
        if (frontGrounded || rearGrounded) airborneSeconds = 0.0 else airborneSeconds += dt

        val forward = kin.direction(BASE, FORWARD).toMinecraft()
        val baseForwardSpeed = baseVel.dot(forward)
        // 仅在正向高速冲坡且产生显著向上抛射时才卸载后轮爬坡滑移，避免连续缓坡/1 格宽平台与低速/倒车被误断动力。
        val crestingUnload = input.centerDrive > COAST_THROTTLE &&
            baseForwardSpeed > 8.0 &&
            !frontGrounded && rearGrounded &&
            baseVel.y > max(2.2, baseForwardSpeed * 0.28)

        var totalEffectiveDriveLoadNs = 0.0
        var drivenCount = 0
        var drivenGrounded = 0
        var groundedWheels = 0
        var slopeSinSum = 0.0
        var maxWheelSlopeSin = -1.0
        var minWheelSlopeSin = 1.0
        for (wheel in wheels) {
            if (wheel.driven) drivenCount++
            val n = wheel.contact.normal()
            if (n != null && n.y >= SUPPORT_NORMAL_Y) {
                groundedWheels++
                val wSlope = (-n.dot(forward)).coerceIn(-0.85, 0.85)
                slopeSinSum += wSlope
                if (wSlope > maxWheelSlopeSin) maxWheelSlopeSin = wSlope
                if (wSlope < minWheelSlopeSin) minWheelSlopeSin = wSlope
                val staticImp = wheel.staticLoadN * dt
                val eff = if (staticImp > 0.0) {
                    min(wheel.contact.impulseNs, staticImp * MAX_EFFECTIVE_DRIVE_LOAD_MULTIPLE)
                } else {
                    wheel.contact.impulseNs
                }
                if (wheel.driven) {
                    drivenGrounded++
                    totalEffectiveDriveLoadNs += eff
                }
            }
        }
        val hullPitchSin = forward.y.coerceIn(-0.85, 0.85)
        val meanSlopeSin = if (groundedWheels > 0) slopeSinSum / groundedWheels else hullPitchSin
        // 前轴刚压入缓坡或连续坡跨平台过渡时，防止尚未上坡的平地轴把整车坡度均值稀释 50%~75% 导致变速箱欠供牵引力；
        // 越顶卸载（crestingUnload）时立即清零，严防离坡抛射。
        val forwardSlopeSin = when {
            crestingUnload -> 0.0
            groundedWheels > 0 && input.centerDrive > COAST_THROTTLE ->
                maxOf(meanSlopeSin, maxWheelSlopeSin * 0.85, hullPitchSin * 0.90)
            groundedWheels > 0 && input.centerDrive < -COAST_THROTTLE ->
                minOf(meanSlopeSin, minWheelSlopeSin * 0.85, hullPitchSin * 0.90)
            else -> meanSlopeSin
        }
        val tx = transmission.step(
            GroundTransmissionInput(
                throttle = input.centerDrive,
                steer = input.steering,
                brake = input.brake,
                powered = input.engineActive,
                forwardSpeedMps = baseForwardSpeed,
                forwardSlopeSin = forwardSlopeSin,
                groundedFraction = drivenGrounded.toDouble() / drivenCount.coerceAtLeast(1),
                dt = dt,
            ),
        )
        lastTransmission = tx
        driveRoadSpeed = baseForwardSpeed
        val axle = up.toMinecraft().cross(forward)
        val climb = wallClimb.step(base.position().toMinecraft(), forward, groundOmega.dot(axle), baseForwardSpeed,
            input.centerDrive, tx, totalTreeMassKg * gravity, dt, groundedWheels > 0, floating = amphibious?.floating == true)

        val yawRate = groundOmega.dot(up.toMinecraft())
        val gazeRate = if (chair != null && (input.engineActive || input.manualChair) && !input.brake) {
            // Apply yaw directly to the chassis so losing tyre contact doesn't cut steering.
            val rate = chair.gazeYawRate(input.steering, groundSpeed, groundedWheels == 0)
            val error = rate - yawRate
            val torque = (error * 14.0).coerceIn(-32.0, 32.0) * baseInertia.y()
            tree.addBaseTorque(com.jme3.math.Vector3f((up.x() * torque).toFloat(),
                (up.y() * torque).toFloat(), (up.z() * torque).toFloat()))
            rate
        } else 0.0
        val reversing = if (abs(baseForwardSpeed) > 0.5) baseForwardSpeed < 0.0 else input.centerDrive < 0.0
        prepareSteering(input, positions, groundSpeed, dt, tx, if (reversing) -gazeRate else gazeRate)
        prepareAntiRoll(positions)
        val deckIdle = onDeck && !input.manualChair && abs(input.centerDrive) < COAST_THROTTLE
        val parkedRest = (((!input.engineActive || deckIdle) && gazeRate == 0.0) || input.brake) &&
            groundSpeed < PARKED_LOCK_SPEED_MPS
        val pivotRate = if (abs(input.centerDrive) < COAST_THROTTLE && groundSpeed < 0.6) gazeRate else 0.0
        rollingSum = 0.0
        slipSum = 0.0
        contactCount = 0
        for (wheel in wheels) {
            val isFront = wheel.point.z >= frontThresholdZ
            prepareTyre(
                kin, base, up, forward, wheel, input, dt, parkedRest, pivotRate,
                baseVel, yawRate,
                baseForwardSpeed, onSlope, crestingUnload, totalEffectiveDriveLoadNs,
                isFrontWheel = isFront, frontOnSlope = frontOnSlope, rearOnSlope = rearOnSlope,
                maxWheelSlopeSin = maxWheelSlopeSin, minWheelSlopeSin = minWheelSlopeSin,
                tx = tx,
            )
        }
        val rotNow = rotation()
        // 两栖轮式载具（如 LAV-150 / LAV-25 / LAV-AD / 轮椅）60 Hz 五点分布式阿基米德浮力与水上行进
        val waterOut = if (amphibious != null) {
            val basePos = base.position()
            amphibious.step(
                input = if (hasAmphibiousInput) currentAmphibiousInput else null,
                basePosX = basePos.x(),
                basePosY = basePos.y(),
                basePosZ = basePos.z(),
                rotation = rotNow,
                velWorldX = velocity.x(),
                velWorldY = velocity.y(),
                velWorldZ = velocity.z(),
                angVelWorldX = base.angularVelocity().x(),
                angVelWorldY = base.angularVelocity().y(),
                angVelWorldZ = base.angularVelocity().z(),
                totalMassKg = totalTreeMassKg,
                gravity = gravity,
                inertiaX = baseInertia.x(),
                inertiaY = baseInertia.y(),
                inertiaZ = baseInertia.z(),
                throttleInput = input.centerDrive,
                steerInput = input.steering,
                powered = input.engineActive && !input.brake,
                shoreForceN = wallClimb.shoreForceN,
                groundSupported = frontGrounded || rearGrounded,
                overturned = overturned,
                dt = dt,
            ).also { w ->
                if (w.inWater) {
                    chassis.activate(true)
                    if (w.forceWorld.lengthSquared() > 0f) tree.addBaseForce(w.forceWorld)
                    if (w.torqueWorld.lengthSquared() > 0f) tree.addBaseTorque(w.torqueWorld)
                    // 深水航行时车轮随前进速度或水上驱动缓慢转动，保持视觉一致
                    if (!frontGrounded && !rearGrounded) {
                        val waterWheelSpeed = if (input.engineActive && !input.brake && abs(input.centerDrive) > COAST_THROTTLE) {
                            baseForwardSpeed * 0.7 + input.centerDrive * amphibious.spec.maxForwardSpeedMps * 0.45
                        } else {
                            baseForwardSpeed * 0.4
                        }
                        waterSpin = waterWheelSpeed
                    }
                }
            }
        } else {
            null
        }

        val divisor = contactCount.coerceAtLeast(1)
        contactMotion = GroundContactMotion(
            rollingSum / divisor, slipSum / divisor, input.brake || tx.reversingBrake, waterOut?.wetRatio ?: 0.0,
        )
        if (climb != 0.0 && (groundedWheels > 0 || waterOut?.floating == true)) {
            tree.addBaseTorque(com.jme3.math.Vector3f((axle.x * climb).toFloat(),
                (axle.y * climb).toFloat(), (axle.z * climb).toFloat()))
        }
        if (waterOut?.inWater != true) {
            val basePosNow = base.position()
            val aheadRise = localTerrain.installedSurface()?.aheadTerrainRise(
                basePosNow.x(), basePosNow.y() - 0.85, basePosNow.z(), forward.x, forward.z,
            ) ?: 0.0
            GroundDynamicsControl.computeCrestDamping(
                massKg = totalTreeMassKg,
                gravity = gravity,
                baseInertiaX = baseInertia.x(),
                rotation = rotNow,
                velWorldX = baseVel.x,
                velWorldY = baseVel.y,
                velWorldZ = baseVel.z,
                angVelWorldX = groundOmega.x,
                angVelWorldY = groundOmega.y,
                angVelWorldZ = groundOmega.z,
                airborneSeconds = airborneSeconds,
                frontGrounded = frontGrounded,
                rearGrounded = rearGrounded,
                onSlope = onSlope,
                overturned = overturned,
                externalImpulseCooldownS = externalImpulseCooldownS,
                aheadTerrainRise = aheadRise,
            )?.let { wrench ->
                if (!wrench.isZero) {
                    if (wrench.forceWorld.lengthSquared() > 0f) tree.addBaseForce(wrench.forceWorld)
                    if (wrench.torqueWorld.lengthSquared() > 0f) tree.addBaseTorque(wrench.torqueWorld)
                }
            }
        }
        return true
    }

    private fun prepareCasterFloors(control: WheelChairControl, kin: MultiBodyQueries.TreeKinematics, dt: Double) {
        val surface = localTerrain.installedSurface()
        for (wheel in wheels) {
            val row = wheel.casterFloorRow ?: continue
            val hub = kin.point(wheel.wheelLink, Vector3d.ZERO)
            val center = hub.position().toMinecraft()
            val velocity = hub.velocity().toMinecraft()
            val target = surface?.let {
                control.casterFloorSpeed(it, center, velocity, kin.direction(wheel.wheelLink, AXLE).y(),
                    wheel.station.contactRadius, wheel.station.halfWidth, dt)
            }
            wheel.casterBuried = target != null && target > 0.0
            if (target == null) {
                row.deactivateRow()
                continue
            }
            val maxImpulse = totalTreeMassKg * (max(0.0, -velocity.y) + gravity * dt + 1.2)
            row.updatePointRow(intArrayOf(wheel.wheelLink), doubleArrayOf(center.x, center.y, center.z),
                UNIT_WEIGHT, UP, 0.0, 0.0, 0.0, 0.0, maxImpulse, target)
        }
    }

    private fun prepareAntiRoll(positions: DoubleArray) {
        for (pair in antiRollPairs) {
            val diff = positions[pair.left.suspensionLink] - positions[pair.right.suspensionLink]
            pair.row.updateJointRow(
                intArrayOf(pair.left.suspensionLink, pair.right.suspensionLink),
                ANTI_ROLL_WEIGHTS,
                diff,
                pair.stiffness,
                pair.damping,
                -pair.maxImpulse,
                pair.maxImpulse,
                0.0,
            )
        }
    }

    private fun prepareSteering(
        input: DriveFrame,
        positions: DoubleArray,
        groundSpeed: Double,
        dt: Double,
        tx: GroundTransmissionOutput,
        casterYawRate: Double,
    ) {
        // 结合变速箱转向敏捷度与防侧翻安全边界，低速灵活转弯、高速稳健防甩尾。
        val grip = settings.wheelLateralFriction.toDouble().coerceAtLeast(0.0) * gravity
        val corneringAccel = min(grip * settings.wheelCorneringGripShare, rolloverLateralAccelMps2)
        val speedAuthority = (steeringAuthority(groundSpeed) * tx.steerAgilityScale).coerceIn(0.18, 1.0)
        val lock = min(
            maxSteerRad * speedAuthority,
            corneringSteerLimit(groundSpeed, steering.baseM, corneringAccel),
        )
        // A positive steering command is a right turn; a positive angle turns left.
        val goal = if (chair != null) {
            // Aim the casters along the desired arc instead of applying the car's
            // rollover limit a second time to the wheelchair's speed-scaled yaw.
            val angle = kotlin.math.atan2(casterYawRate * steering.baseM, groundSpeed.coerceAtLeast(2.5))
            angle.coerceIn(-maxSteerRad, maxSteerRad)
        } else -input.steering.coerceIn(-1.0, 1.0) * lock
        val steerTimeS = transmission.spec.steeringResponseSeconds.coerceAtLeast(0.08)
        val rate = (maxSteerRad / steerTimeS) * tx.steerAgilityScale
        leadSteerRad += (goal - leadSteerRad).coerceIn(-rate * dt, rate * dt)

        for (wheel in wheels) {
            val row = wheel.steerRow ?: continue
            val gains = wheel.steerGains ?: continue
            val target = steering.wheelAngle(wheel.point, leadSteerRad)
            val targetRate = (target - wheel.steerTargetRad) / dt
            wheel.steerTargetRad = target
            val limit = steerForceLimitN(wheel) * dt
            row.updateJointRow(
                intArrayOf(wheel.wheelLink), UNIT_WEIGHT, positions[wheel.wheelLink] - target,
                gains.stiffness, gains.damping, -limit, limit, targetRate,
            )
        }
    }

    private fun steerForceLimitN(wheel: Wheel): Double =
        max(settings.wheelSteeringForce.toDouble().coerceAtLeast(0.0), wheel.staticLoadN * wheel.station.contactRadius * 4.0)

    /** Sets the drive and cornering rows of one wheel from the ground it stood on last step. */
    private fun prepareTyre(
        kin: MultiBodyQueries.TreeKinematics,
        base: MultiBodyQueries.PointState,
        up: Vector3d,
        hullForward: Vec3,
        wheel: Wheel,
        input: DriveFrame,
        dt: Double,
        parkedRest: Boolean,
        pivotRate: Double,
        baseVel: Vec3,
        yawRate: Double,
        baseForwardSpeed: Double,
        onSlope: Boolean,
        crestingUnload: Boolean,
        totalEffectiveDriveLoadNs: Double,
        isFrontWheel: Boolean,
        frontOnSlope: Boolean,
        rearOnSlope: Boolean,
        maxWheelSlopeSin: Double,
        minWheelSlopeSin: Double,
        tx: GroundTransmissionOutput,
    ) {
        val driveRow = wheel.driveRow ?: return
        val lateralRow = wheel.lateralRow ?: return
        wheel.targetSurfaceSpeedMps = Double.NaN
        val normal = wheel.contact.normal()
        val heading = kin.direction(wheel.wheelLink, FORWARD).toMinecraft()
        val throttle = tx.effectiveThrottle.coerceIn(-1.0, 1.0)
        val directionalMaxSpeed = tx.directionalMaxSpeedMps
        val demand = throttle * directionalMaxSpeed * steering.speedFactor(wheel.point, leadSteerRad)
        val radius = wheel.station.contactRadius

        val along = normal?.let { heading.subtract(it.scale(heading.dot(it))) }
        if (normal == null || along == null || along.lengthSqr() < 1.0e-6) {
            driveRow.deactivateRow()
            lateralRow.deactivateRow()
            return
        }
        val tangent = along.normalize()
        val across = normal.cross(tangent).normalize()

        // The contact lies one radius from the wheel centre, against the ground normal.
        val offset = normal.scale(-radius)
        val local = Vector3d(
            offset.dot(kin.direction(wheel.wheelLink, AXLE).toMinecraft()),
            offset.dot(kin.direction(wheel.wheelLink, UP).toMinecraft()),
            offset.dot(heading),
        )
        val contactState = kin.point(wheel.wheelLink, local)
        val at = contactState.position()
        val surface = if (wheel.contact.origin == null) Vec3.ZERO else
            wheel.contact.weightedVelocity(at.toMinecraft()).scale(1.0 / wheel.contact.impulseNs)
        val contactVelocity = contactState.velocity().toMinecraft().subtract(surface)
        val contactSpeed = contactVelocity.dot(tangent)
        if (wheel.contact.impulseNs > 0.0) {
            rollingSum += abs(contactSpeed)
            slipSum += abs(contactVelocity.dot(across))
            contactCount++
        }
        // 主动驱动质心参考速仅保留质心速度 + 绕车身 up 轴的偏航转弯差速，剥离俯仰角速度污染。
        val upMc = up.toMinecraft()
        val rWorld = at.subtract(base.position()).toMinecraft()
        val yawTangentialVel = upMc.cross(rWorld).scale(yawRate)
        val chassisTangentSpeed = baseVel.add(yawTangentialVel).dot(tangent)
        wheel.roadSpeed = contactSpeed

        val rawLoad = wheel.contact.impulseNs
        val staticImpulse = wheel.staticLoadN * dt
        val load = if (staticImpulse > 0.0) min(rawLoad, staticImpulse * MAX_EFFECTIVE_DRIVE_LOAD_MULTIPLE) else rawLoad
        val latLoad = if (staticImpulse > 0.0) min(rawLoad, staticImpulse * MAX_EFFECTIVE_LAT_LOAD_MULTIPLE) else rawLoad
        val deckShare = wheel.contact.deckImpulseNs / rawLoad
        val tyreMu = DeckMotion.grip(settings.wheelTyreFriction.toDouble().coerceAtLeast(0.0), deckShare)
        val tyreImpulse = tyreMu * load
        val wheelShare = if (wheel.driven && totalEffectiveDriveLoadNs > 1.0e-6) {
            (load / totalEffectiveDriveLoadNs).coerceIn(0.0, 1.0)
        } else {
            0.0
        }
        val brakeTorqueImpulse = max(
            settings.wheelDriveTorque.toDouble().coerceAtLeast(0.0) / radius * dt,
            wheel.staticLoadN * tyreMu * MAX_EFFECTIVE_DRIVE_LOAD_MULTIPLE * dt,
        )
        // 驱动方向轮边最大冲量直接由通用变速箱当前挡位输出总牵引力按载荷占比分配
        val driveTorqueImpulse = (tx.maxDriveForceN * wheelShare * dt).coerceAtLeast(0.0)
        val accel = tx.availableAccelMps2.coerceAtLeast(if (onSlope) 1.6 else 1.2)
        val brake = tx.brakeDecelMps2
        val cornerMass = if (gravity > 0.0) (load / dt) / gravity else 0.0
        val sharedMass = if (wheel.driven && totalEffectiveDriveLoadNs > 1.0e-6) {
            totalTreeMassKg * (load / totalEffectiveDriveLoadNs)
        } else {
            cornerMass
        }
        val target: Double
        val lowerBound: Double
        val upperBound: Double
        val driveCompliant: Boolean
        val rollingBound = transmission.spec.rollingResistance * load
        val coastBrakeBound = rollingBound + tx.engineBrakeForceN * wheelShare * dt
        // Project the desired rotation onto both tyre axes. The caster side rows
        // must follow the turn rather than resisting it as sideways slip.
        val pivotVelocity = if (pivotRate != 0.0) upMc.cross(rWorld).scale(pivotRate) else null
        when {
            pivotVelocity != null && wheel.driven -> {
                target = pivotVelocity.dot(tangent)
                lowerBound = -tyreImpulse
                upperBound = tyreImpulse
                driveCompliant = true
            }
            // A single hand stroke should roll out, not immediately engage the engine-off brake.
            input.manualChair && !input.brake && !parkedRest -> {
                target = 0.0
                val bound = min(tyreImpulse, rollingBound + cornerMass * 1.5 * dt)
                lowerBound = -bound
                upperBound = bound
                driveCompliant = false
            }
            // 熄火、制动或变速箱换向先减速：施加行车制动
            parkedRest || !input.engineActive || input.brake || tx.reversingBrake -> {
                target = if (parkedRest && deckShare > 0.0) 0.0 else slewSurfaceSpeed(contactSpeed, 0.0, accel, brake, dt)
                val bound = min(tyreImpulse, brakeTorqueImpulse)
                lowerBound = -bound
                upperBound = bound
                driveCompliant = !parkedRest
            }
            // 松油滑行：滚动阻力 + 变速箱当前挡位温和发动机制动
            !wheel.driven || abs(throttle) < COAST_THROTTLE -> {
                target = 0.0
                val bound = min(tyreImpulse, coastBrakeBound)
                lowerBound = -bound
                upperBound = bound
                driveCompliant = false
            }
            else -> {
                val bound = min(tyreImpulse, driveTorqueImpulse)
                val cmd = computeActiveWheeledDriveRow(
                    contactSpeed = contactSpeed,
                    chassisSpeed = chassisTangentSpeed,
                    baseForwardSpeed = baseForwardSpeed,
                    demand = demand,
                    tangentY = tangent.y,
                    hullForwardY = hullForward.y,
                    normalY = normal.y,
                    gravity = gravity,
                    accel = accel,
                    brake = brake,
                    dt = dt,
                    cornerMassKg = cornerMass,
                    sharedMassKg = sharedMass,
                    boundNs = bound,
                    rollingBoundNs = rollingBound,
                    staticImpulseNs = staticImpulse,
                    onSlope = onSlope,
                    crestingUnload = crestingUnload,
                    trailingAxle = if (demand >= 0.0) !isFrontWheel else isFrontWheel,
                    leadGroundedOnSlope = if (demand >= 0.0) frontOnSlope else rearOnSlope,
                    trailingGroundedOnSlope = if (demand >= 0.0) rearOnSlope else frontOnSlope,
                    leadSlopeSin = if (demand >= 0.0) {
                        maxWheelSlopeSin.coerceAtLeast(0.0)
                    } else {
                        (-minWheelSlopeSin).coerceAtLeast(0.0)
                    },
                )
                target = cmd.targetSpeedMps
                lowerBound = cmd.lowerBoundNs
                upperBound = cmd.upperBoundNs
                driveCompliant = true
            }
        }

        wheel.targetSurfaceSpeedMps = target
        // Solver rows are world-space, including the rigid parked rows. Restore
        // the local deck velocity only here, not in the tyre speed or spin.
        val driveTarget = target + surface.dot(tangent)
        val lateralTarget = surface.dot(across)
        // Apply tyre forces at the ground contact on the suspension knuckle (zero scrub-radius
        // torque steer) along the steered wheel's true heading and lateral axes.
        val links = intArrayOf(wheel.suspensionLink)
        val point = doubleArrayOf(at.x(), at.y(), at.z())
        if (driveCompliant && tyreImpulse > 0.0 && cornerMass > 0.0) {
            // Implicit load-proportional tire slip compliance: prevents multi-wheel rigid PGS
            // tug-of-war from saturating individual wheels and starving their lateral friction.
            val slipDamping = (cornerMass / dt) * DRIVE_SLIP_COMPLIANCE_GAIN
            driveRow.updatePointRow(
                links, point, UNIT_WEIGHT, tangent.toArticulation(),
                0.0, IMPLICIT_DAMPING_EPSILON_STIFFNESS, slipDamping, lowerBound, upperBound, driveTarget,
            )
        } else {
            driveRow.updatePointRow(
                links, point, UNIT_WEIGHT, tangent.toArticulation(),
                0.0, 0.0, 0.0, lowerBound, upperBound, driveTarget,
            )
        }

        // Friction ellipse with traction-control reserve so drive load never collapses lateral
        // cornering grip to zero; rear axles run higher cornering stiffness for natural understeer.
        val used = if (tyreImpulse > 0.0) min(abs(wheel.driveImpulseNs) / tyreImpulse, MAX_DRIVE_FRICTION_SHARE) else 0.0
        val cornering = DeckMotion.grip(settings.wheelLateralFriction.toDouble().coerceAtLeast(0.0), deckShare) * latLoad *
            sqrt(1.0 - used * used)
        val latCornerMass = if (gravity > 0.0) (latLoad / dt) / gravity else 0.0
        if (!parkedRest && cornering > 0.0 && latCornerMass > 0.0) {
            val latGain = if (wheel.steered) FRONT_LATERAL_COMPLIANCE_GAIN else REAR_LATERAL_COMPLIANCE_GAIN
            val latDamping = (latCornerMass / dt) * latGain
            lateralRow.updatePointRow(
                links, point, UNIT_WEIGHT, across.toArticulation(),
                0.0, IMPLICIT_DAMPING_EPSILON_STIFFNESS, latDamping, -cornering, cornering,
                lateralTarget + (pivotVelocity?.dot(across) ?: 0.0),
            )
        } else {
            lateralRow.updatePointRow(
                links, point, UNIT_WEIGHT, across.toArticulation(),
                0.0, 0.0, 0.0, -cornering, cornering, lateralTarget,
            )
        }
    }

    override fun afterSolve() {
        level.assertPhysicsThread()
        if (lastStepSlept && queries?.isSleeping() == true && supported) {
            // 休眠帧仍可能收到持久化流形广播；丢弃 pending 防止唤醒瞬间累加出多倍虚假轮荷。
            for (wheel in wheels) wheel.pending.clear()
            return
        }
        var onGround = false
        for (wheel in wheels) {
            wheel.driveImpulseNs = if (wheel.contact.impulseNs > 0.0) {
                wheel.driveRow?.impulses()?.firstOrNull() ?: 0.0
            } else {
                0.0
            }
            wheel.contact.take(wheel.pending)
            val normal = wheel.contact.normal()
            if (normal != null && normal.y > SUPPORT_NORMAL_Y) onGround = true
        }
        chair?.afterSolve(onGround)
        supported = onGround || (amphibious?.floating == true)
    }

    override fun wakeUp() {
        queries?.wakeUp()
        chassis.activate(true)
    }

    override fun baseMotion(): MultiBodyQueries.PointState = checkNotNull(queries).point(BASE_POINT)

    override fun rotation(): Quaternionf = chassis.getPhysicsRotation(null).joml().normalize()

    override fun isSupported(): Boolean = supported

    override fun captureRunningGear(
        frame: Long,
        update: Long,
        seconds: Double,
        base: MultiBodyQueries.PointState,
        rotation: Quaternionf,
    ): VehiclePhysicsRenderState {
        val query = checkNotNull(queries)
        val captureDebug = captureCollisionForDiagnostics ||
            TrackedTerrainDebugService.watchingAnyone()
        val basePos = base.position()
        val v = base.velocity()
        val w = base.angularVelocity()
        val sleepCanReuse = lastStepSlept && query.isSleeping() && !wakeRequested &&
            !captureDebug && supported &&
            v.dot(v) < 1.0e-8 && w.dot(w) < 1.0e-8 &&
            wheels.all { abs(it.surfaceSpeedMps) < 1.0e-5 }
        if (sleepCanReuse) {
            val cached = cachedSleepingRenderState
            if (cached != null &&
                abs(cachedSleepPosX - basePos.x()) < 1.0e-6 &&
                abs(cachedSleepPosY - basePos.y()) < 1.0e-6 &&
                abs(cachedSleepPosZ - basePos.z()) < 1.0e-6 &&
                abs(cachedSleepQx - rotation.x) < 1.0e-5f &&
                abs(cachedSleepQy - rotation.y) < 1.0e-5f &&
                abs(cachedSleepQz - rotation.z) < 1.0e-5f &&
                abs(cachedSleepQw - rotation.w) < 1.0e-5f
            ) {
                if (collisionDebug != null) collisionDebug = null
                return cached
            }
        } else {
            cachedSleepingRenderState = null
        }

        val positions = query.jointPositions()
        val dt = level.substepStamp?.dtSeconds ?: nominalStepSeconds
        val tx = lastTransmission
        val shaft = if (overturned || lastStepSlept) 0.0 else tx.shaftSpeed(transmission.spec.driveWheelRadiusM)
        var slip = 0f
        val states = wheels.map { wheel ->
            val grounded = wheel.contact.impulseNs > 0.0
            val water = waterSpin?.takeUnless { grounded }
            wheel.surfaceSpeedMps = wheel.rotation.step(
                water ?: if (lastStepSlept) 0.0 else wheel.roadSpeed, grounded || water != null,
                if (wheel.driven && water == null) shaft else 0.0, abs(tx.effectiveThrottle), contactMotion.braking, dt,
                differentialSpeed = driveRoadSpeed,
            )
            slip = max(slip, wheel.rotation.slipGain)
            wheel.spinRad = wrapSpin(wheel.spinRad + wheel.surfaceSpeedMps / wheel.station.contactRadius * dt)
            WheelRenderState(
                index = wheel.station.index,
                side = wheel.station.side,
                suspensionTravel = positions[wheel.suspensionLink].toFloat(),
                steeringAngle = if (wheel.steered) positions[wheel.wheelLink].toFloat() else 0f,
                spin = wheel.spinRad.toFloat(),
                grounded = grounded,
                steerable = wheel.steered,
            )
        }
        groundSlip = slip
        fun sideTravel(side: WheelSide): Float {
            val travels = states.filter { it.side == side }.map { it.suspensionTravel }
            if (travels.isEmpty()) return 0f
            val limit = settings.suspensionVisualMaxOffset
            return (travels.average().toFloat() * settings.suspensionVisualScale).coerceIn(-limit, limit)
        }
        if (captureDebug) {
            collisionDebug = TrackedCollisionDebug.captureTreeSnapshot(
                epoch = collisionDebugEpoch.incrementAndGet(),
                update = update,
                vehicle = vehicle,
                tree = tree,
                base = base,
                rotation = rotation,
                gunAssembly = gunAssembly,
            ) { out, basePosF, baseRot ->
                for (wheel in wheels) {
                    val collider = tree.getLink(wheel.wheelLink).collider ?: continue
                    TrackedCollisionDebug.appendLinkCylinder(
                        out = out,
                        linkLocation = collider.getPhysicsLocation(null),
                        linkRotation = collider.getPhysicsRotation(null),
                        halfWidth = wheel.station.halfWidth.toFloat(),
                        radius = wheel.station.contactRadius.toFloat(),
                        baseLocation = basePosF,
                        baseRotation = baseRot,
                    )
                }
            }
        } else if (collisionDebug != null) {
            collisionDebug = null
        }
        val result = VehiclePhysicsRenderState(
            wheels = states,
            leftTravel = sideTravel(WheelSide.LEFT),
            rightTravel = sideTravel(WheelSide.RIGHT),
            gear = lastTransmission.gear,
            engineRpm = lastTransmission.engineRpm.toFloat(),
        )
        if (sleepCanReuse) {
            cachedSleepingRenderState = result
            cachedSleepPosX = basePos.x()
            cachedSleepPosY = basePos.y()
            cachedSleepPosZ = basePos.z()
            cachedSleepQx = rotation.x
            cachedSleepQy = rotation.y
            cachedSleepQz = rotation.z
            cachedSleepQw = rotation.w
        } else {
            cachedSleepingRenderState = null
        }
        return result
    }

    private fun wrapSpin(angle: Double): Double {
        val turn = 2.0 * PI
        return ((angle + PI) % turn + turn) % turn - PI
    }

    /** Read-only physics-thread observation for verification tests. */
    fun observe(): Observation {
        level.assertPhysicsThread()
        val positions = checkNotNull(queries).jointPositions()
        return Observation(
            totalTreeMassKg = totalTreeMassKg,
            leadSteerRad = leadSteerRad,
            wheels = wheels.map { wheel ->
                WheelObservation(
                    side = wheel.station.side,
                    index = wheel.station.index,
                    steered = wheel.steered,
                    travelM = positions[wheel.suspensionLink],
                    steerRad = if (wheel.steered) positions[wheel.wheelLink] else 0.0,
                    groundImpulseNs = wheel.contact.impulseNs,
                    staticLoadN = wheel.staticLoadN,
                    driveImpulseNs = wheel.driveImpulseNs,
                    surfaceSpeedMps = wheel.surfaceSpeedMps,
                    targetSurfaceSpeedMps = wheel.targetSurfaceSpeedMps.takeIf(Double::isFinite),
                )
            },
        )
    }

    override fun terrainDebugMesh(): TrackedTerrainDebugMesh? = localTerrain.terrainDebugMesh()
    override fun terrainDebugEpoch(): Long = localTerrain.terrainDebugEpoch()
    override fun terrainInstalledHash(): Long = localTerrain.terrainInstalledHash()
    override fun terrainRampCount(): Int = localTerrain.terrainRampCount()
    override fun terrainReady(): Boolean = localTerrain.terrainReady()
    override fun collisionDebugSnapshot(): TrackedCollisionDebug.Snapshot? = collisionDebug
    override fun debugSupportSummary(): String = "wheels=${wheels.count { it.contact.impulseNs > 0.0 }}/${wheels.size}"

    private fun releaseBindings() {
        while (bindings.isNotEmpty()) {
            bindings.last().close()
            bindings.removeLast()
        }
        gunMount?.unbind()
        queries = null
        supported = false
        chair?.reset()
        antiRollPairs = emptyList()
        for (wheel in wheels) {
            wheel.spring = null
            wheel.damperRow = null
            wheel.steerRow = null
            wheel.driveRow = null
            wheel.lateralRow = null
            wheel.pending.clear()
            wheel.contact.clear()
            wheel.driveImpulseNs = 0.0
        }
    }

    override fun close() {
        level.assertPhysicsThread()
        releaseBindings()
        space?.removeMultiBody(tree)
        space = null
        rebuild?.dispose()
        rebuild = null
        localTerrain.closeNow()
        for (collider in colliders) {
            collider.owner = null
            BodyRuntime.remove(collider)
        }
    }

    internal companion object {
        const val BASE = TreeImpulses.BASE_LINK
        val AXLE = Vector3d(1.0, 0.0, 0.0)
        val UP = Vector3d(0.0, 1.0, 0.0)
        val FORWARD = Vector3d(0.0, 0.0, 1.0)
        val BASE_POINT = MultiBodyQueries.Point(BASE, Vector3d.ZERO)
        val UNIT_WEIGHT = doubleArrayOf(1.0)
        val ANTI_ROLL_WEIGHTS = doubleArrayOf(1.0, -1.0)

        /** Facets of the wheel prism; one rests flat on level ground. */
        const val COLLIDER_SIDES = 24
        const val WHEEL_COLLIDER_MARGIN = 0.001f
        /** Share of a steered wheel's mass that stays on the non-turning knuckle. */
        const val KNUCKLE_MASS_SHARE = 0.3
        /** A spring and its stop must carry at least this multiple of the static load. */
        const val MAX_LOAD_MULTIPLE = 3.0
        const val STEER_BANDWIDTH_HZ = 6.0
        const val STEER_STOP_MARGIN_RAD = 0.05
        /** Throttle below this is a released pedal. */
        const val COAST_THROTTLE = 0.001
        /** Ground normals steeper than about 63 degrees do not count as support. */
        const val SUPPORT_NORMAL_Y = 0.45
        /** Fraction of the static rollover threshold allowed by speed-limited steering (leaves dynamic roll margin). */
        const val ROLLOVER_SAFETY_SHARE = 0.70
        /** Converts authored suspensionAntiRoll (default 0.65) into axle coupling stiffness share (~0.45). */
        const val ANTI_ROLL_STIFFNESS_FACTOR = 0.70
        const val ANTI_ROLL_AXLE_TOLERANCE_M = 0.15
        const val ANTI_ROLL_MAX_LOAD_MULTIPLE = 1.5
        /** Below this speed, parked/braked wheels use rigid zero-slip hold rows. */
        const val PARKED_LOCK_SPEED_MPS = 0.25
        /** Tiny positive stiffness activates WeightedRow's implicit CFM viscous-damping path with gap=0. */
        const val IMPLICIT_DAMPING_EPSILON_STIFFNESS = 1.0e-6
        const val DRIVE_SLIP_COMPLIANCE_GAIN = 8.0
        const val FRONT_LATERAL_COMPLIANCE_GAIN = 5.0
        const val REAR_LATERAL_COMPLIANCE_GAIN = 10.0
        /** Maximum longitudinal friction share counted against the lateral ellipse (keeps cornering grip reserve). */
        const val MAX_DRIVE_FRICTION_SHARE = 0.72
        /** Normal Y below which a wheel contact is treated as a steep vertical wall rather than drivable ground. */
        const val WALL_CONTACT_MAX_NORMAL_Y = 0.40
        /** Low belly skid-plate friction while upright so steep 45-degree ramp toes do not snag front bumpers. */
        const val HULL_TERRAIN_FRICTION = 0.08f
        /** 轮式悬架在安全半径比例内保底预留的压缩吸能行程（m），避免冲坡立刻撞死硬止点。 */
        const val MIN_SAFE_COMPRESS_TRAVEL_M = 0.30
        /** 回弹期叠加的附加阻尼比（消除坡顶弹簧跳板效应且不锁死连续起伏）。 */
        const val EXTRA_REBOUND_DAMPING_RATIO = 0.75
        /** 驱动轮胎动态有效载荷封顶（静载倍数）：允许半数车轴跨折角悬空时着地轮承载完整车重，仍过滤 15–20 倍瞬态撞击尖峰。 */
        const val MAX_EFFECTIVE_DRIVE_LOAD_MULTIPLE = 2.6
        /** 侧向轮胎动态有效载荷封顶（静载倍数）。 */
        const val MAX_EFFECTIVE_LAT_LOAD_MULTIPLE = 2.6

        /**
         * Build an X-axis rounded-crown wheel hull whose centreline (`x = 0`) flat bottom facet
         * sits at exact outer radius [outerRadiusM] (including [WHEEL_COLLIDER_MARGIN]), while
         * tapering smoothly toward the tyre shoulders (`±halfWidthM`).
         *
         * Unlike a flat-ended prism with sharp 90-degree shoulders, a crowned profile shifts the
         * contact patch continuously under micro-roll instead of jumping by `±halfWidthM`, which
         * eliminates discrete-step bang-bang roll limit cycles when resting on level ground.
         */
        internal fun crownedWheelShape(outerRadiusM: Double, halfWidthM: Double, sides: Int): HullCollisionShape {
            val margin = WHEEL_COLLIDER_MARGIN.toDouble()
            val apothem = (outerRadiusM - margin).coerceAtLeast(0.01)
            val centerVertexR = apothem / cos(PI / sides)
            val innerHalfW = (halfWidthM - margin).coerceAtLeast(0.01)
            val crownDropMid = min(innerHalfW * 0.08, outerRadiusM * 0.04)
            val crownDropEdge = min(innerHalfW * 0.25, outerRadiusM * 0.12)
            val rings = arrayOf(
                doubleArrayOf(-innerHalfW, (centerVertexR - crownDropEdge).coerceAtLeast(0.01)),
                doubleArrayOf(-innerHalfW * 0.5, (centerVertexR - crownDropMid).coerceAtLeast(0.01)),
                doubleArrayOf(0.0, centerVertexR),
                doubleArrayOf(innerHalfW * 0.5, (centerVertexR - crownDropMid).coerceAtLeast(0.01)),
                doubleArrayOf(innerHalfW, (centerVertexR - crownDropEdge).coerceAtLeast(0.01)),
            )
            val coords = FloatArray(sides * rings.size * 3)
            var cursor = 0
            for (k in 0 until sides) {
                val angle = (k + 0.5) * (2.0 * PI / sides)
                val cy = -cos(angle)
                val sz = sin(angle)
                for (ring in rings) {
                    coords[cursor++] = ring[0].toFloat()
                    coords[cursor++] = (cy * ring[1]).toFloat()
                    coords[cursor++] = (sz * ring[1]).toFloat()
                }
            }
            return HullCollisionShape(*coords).apply { this.margin = WHEEL_COLLIDER_MARGIN }
        }
    }
}
