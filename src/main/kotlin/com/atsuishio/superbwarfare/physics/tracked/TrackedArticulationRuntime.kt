package com.atsuishio.superbwarfare.physics.tracked

import cn.solarmoon.spark_core.physics.PhysicsHost
import cn.solarmoon.spark_core.physics.articulation.MaterialSpanShape
import cn.solarmoon.spark_core.physics.articulation.MultiBodyAttachment
import cn.solarmoon.spark_core.physics.articulation.MultiBodyDefinition
import cn.solarmoon.spark_core.physics.articulation.MultiBodyInitialState
import cn.solarmoon.spark_core.physics.articulation.MultiBodyQueries
import cn.solarmoon.spark_core.physics.articulation.Rotation3d
import cn.solarmoon.spark_core.physics.articulation.Vector3d
import cn.solarmoon.spark_core.physics.body.BodyRuntime
import cn.solarmoon.spark_core.physics.body.CollisionGroups
import cn.solarmoon.spark_core.physics.body.name
import cn.solarmoon.spark_core.physics.body.onResolvedContact
import cn.solarmoon.spark_core.physics.body.owner
import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import cn.solarmoon.spark_core.physics.level.SubstepStamp
import cn.solarmoon.spark_core.util.Subscription
import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.physics.ArticulationSpec
import com.atsuishio.superbwarfare.physics.RigidState
import com.atsuishio.superbwarfare.physics.VehiclePhysicsSpec
import com.atsuishio.superbwarfare.physics.joml
import com.atsuishio.superbwarfare.tools.toVec3
import com.jme3.bullet.MultiBody
import com.jme3.bullet.MultiBodySpace
import com.jme3.bullet.collision.shapes.CollisionShape
import com.jme3.bullet.collision.shapes.EmptyShape
import com.jme3.bullet.objects.MultiBodyCollider
import com.jme3.bullet.objects.PhysicsRigidBody
import net.minecraft.world.phys.Vec3
import org.joml.Quaterniond
import org.joml.Quaternionf
import java.lang.reflect.InvocationTargetException
import kotlin.math.atan2
import kotlin.math.roundToInt

/**
 * One vehicle tree and its world-local material and suspension bindings.
 * Creation, solved reads and teardown all belong to the Level's physics thread.
 */
internal class TrackedArticulationRuntime(
    private val level: PhysicsLevel,
    private val host: PhysicsHost,
    private val vehicle: VehiclePhysicsSpec,
    private val hullShape: CollisionShape,
    turretShape: CollisionShape?,
    barrelShape: CollisionShape?,
    private val renderRevision: Long,
) : TrackedTreeRuntime {
    override val spec = requireNotNull(vehicle.trackedSpec)
    // The articulated Level uses one fixed step at an integral rate. Recover
    // the double interval from the float accessor before the first stamp exists.
    private val nominalStepSeconds = 1.0 / (1.0 / level.stepSeconds).roundToInt()
    private val anchored = vehicle.anchored
    private val shapes = ArrayList<ArticulationPart>(2)
    private val sides: Map<TrackedSide, TrackedArticulationLayout>
    private val definition: MultiBodyDefinition
    private lateinit var tree: MultiBody
    private val colliders = ArrayList<MultiBodyCollider>()
    private val bindings = ArrayDeque<AutoCloseable>()
    private var space: MultiBodySpace? = null
    private var rebuild: Subscription? = null
    private var queries: MultiBodyQueries? = null
    private var supportStamp: SubstepStamp? = null
    private val driveController = TrackedDriveController.Controller()
    private val contactSurfaces = Array(TrackedSide.entries.size) { ArrayList<AutoCloseable>() }
    private var driveWasPowered = false
    private var contactMotionInstalled = false
    private val materialTravel = DoubleArray(TrackedSide.entries.size)
    private var previousRenderTime: Double? = null
    override lateinit var chassis: MultiBodyCollider
        private set

    /**
     * Installed fold pairs of the current physics space, by span. The crease owner moves their
     * interpolated creases between steps; rendering reads the crease point from them.
     */
    private val foldPairs = HashMap<TrackedArticulationLayout.Span, InstalledFold>()

    private class InstalledFold(
        val side: TrackedSide,
        val pair: MaterialSpanShape.FoldPair,
        val halfHeight: Double,
        val halfWidth: Double,
        var crease: TrackedArticulationLayout.Crease,
    ) {
        val engagement = TrackedFoldEngagement()
        /** The latest decision of [updateCreases] for this interval; read-only evidence. */
        var observation: CreaseObservation? = null
        private var supportStamp: SubstepStamp? = null
        private val witnesses = ArrayList<TrackedCreasePolicy.Support>()

        fun addSupport(stamp: SubstepStamp, witness: TrackedCreasePolicy.Support) {
            if (supportStamp != stamp) {
                supportStamp = stamp
                witnesses.clear()
            }
            witnesses.add(witness)
        }

        fun supportAt(stamp: SubstepStamp?): List<TrackedCreasePolicy.Support> =
            if (supportStamp == stamp) witnesses else emptyList()
    }

    private data class ArticulationPart(val name: String, val link: Int, val shape: CollisionShape)

    private class ContactMotionMethods(type: Class<*>) {
        // The stock dependency supports passive articulation. The opt-in sample bundle
        // adds the two commands, resolved on the first powered request.
        private val set = type.getMethod("setContactMotion", Vector3d::class.java, Double::class.javaPrimitiveType)
        private val clear = type.getMethod("clearContactMotion")

        fun apply(shape: AutoCloseable, velocity: Vector3d?, friction: Double) {
            try {
                if (velocity == null) {
                    clear.invoke(shape)
                } else {
                    set.invoke(shape, velocity, friction)
                }
            } catch (failure: InvocationTargetException) {
                throw failure.targetException
            }
        }
    }

    /** Outcome of one interval's crease decision in [updateCreases]. */
    enum class CreaseOutcome {
        /** The chosen crease equals the installed one; no shape transaction ran. */
        KEPT,

        /** Core installed the chosen crease. */
        INSTALLED,

        /** A supported edge was owned but no representable crease meets it; the installed shape is kept. */
        UNREACHABLE,

        /** Core rejected the chosen crease and restored the installed hulls. */
        REJECTED,
    }

    /**
     * Read-only record of one interval's latest crease decision, written by [updateCreases] on the physics
     * thread (plan K4 evidence for tests and diagnostics; no behaviour reads it). [start], [end] and
     * [director] are the world endpoints (metres) and unit axle of the solved pose the decision used.
     * [startWheelLink] and [endWheelLink] identify the road-wheel joints carrying those endpoints.
     * [installedCreasePoint] is Core's crease point read back after the transaction, at the same pose.
     * [edge], [change], [sequence] and [supported] are the ownership after this decision ([change] is null
     * when no edge selection ran: no witness and no owned edge). [witnessList] are this interval's solved
     * terrain witnesses of the step the decision used. Recorded only while requested
     * ([recordCreaseObservations]), so the normal stepping path does no extra sampling.
     */
    data class CreaseObservation(
        val side: TrackedSide,
        val spanId: String,
        val stamp: SubstepStamp?,
        val startWheelLink: Int,
        val endWheelLink: Int,
        val start: Vec3,
        val end: Vec3,
        val director: Vec3,
        val halfHeight: Double,
        val witnesses: Int,
        val witnessList: List<TrackedCreasePolicy.Support>,
        val change: TrackedFoldEngagement.Change?,
        val edge: TrackedEdgeIdentity?,
        val sequence: Long,
        val supported: Boolean,
        val target: TrackedArticulationLayout.Crease,
        val installedBefore: TrackedArticulationLayout.Crease,
        val installedAfter: TrackedArticulationLayout.Crease,
        val outcome: CreaseOutcome,
        val installedCreasePoint: Vec3,
    )

    /**
     * Read-only state of one road wheel's suspension spring after the latest solved step (plan K4
     * evidence). [impulseNs] is the spring impulse of that step (N*s, Core's signed row impulse) and
     * [storedEnergyJ] its stored elastic energy (J).
     */
    data class SuspensionObservation(
        val side: TrackedSide,
        val wheelIndex: Int,
        val link: Int,
        val impulseNs: Double,
        val storedEnergyJ: Double,
    )

    private class InstalledSuspension(
        val side: TrackedSide,
        val wheelIndex: Int,
        val link: Int,
        val spring: MultiBodyAttachment,
    )

    private val suspensions = ArrayList<InstalledSuspension>()

    /** Whether [updateCreases] records [CreaseObservation]s; off unless a physics-thread observer asks. */
    private var recordingCreases = false

    init {
        level.assertPhysicsThread()
        val links = ArrayList<MultiBodyDefinition.Link>()
        val plan = vehicle.massPlan
        fun appendPart(name: String, part: ArticulationSpec?, shape: CollisionShape?, mass: Float, parent: Int) {
            checkNotNull(part)
            checkNotNull(shape)
            val axis = when (part.axis) {
                0 -> AXLE
                1 -> Vector3d(0.0, 1.0, 0.0)
                2 -> Vector3d(0.0, 0.0, 1.0)
                else -> error("Invalid articulation axis")
            }
            shapes.add(ArticulationPart(name, links.size, shape))
            links.add(MultiBodyDefinition.Link(inertiaOf(shape, mass), MultiBodyDefinition.Joint.REVOLUTE,
                parent, Rotation3d.IDENTITY, axis, part.pivot.toArticulation(), Vector3d.ZERO, true))
        }

        if (plan.turretMassKg > 0f) {
            appendPart("sbw_turret", vehicle.turret, turretShape, plan.turretMassKg, BASE)
        }
        if (plan.barrelMassKg > 0f) {
            appendPart("sbw_barrel", vehicle.barrel, barrelShape, plan.barrelMassKg, shapes.single().link)
        }
        sides = TrackedSide.entries.associateWith { TrackedArticulationLayout.append(spec.side(it), links) }
        definition = MultiBodyDefinition(inertiaOf(hullShape, plan.chassisMassKg), anchored, false, links)
    }

    private fun createColliders() {
        chassis = tree.addBaseCollider(hullShape)
        configure(chassis, "sbw_chassis", CollisionGroups.CHASSIS, CHASSIS_MASK, vehicle.settings.friction)
        for (part in shapes) {
            val collider = tree.getLink(part.link).addCollider(part.shape)
            configure(collider, part.name, CollisionGroups.CHASSIS, CHASSIS_MASK, vehicle.settings.friction)
        }
        for ((side, layout) in sides) {
            val prefix = "sbw_track_${spec.vehicleId}_${side.name.lowercase()}"
            for (wheel in layout.wheels) {
                // Belt loads enter the wheels through the belt points fixed on them.
                val collider = tree.getLink(wheel.circle.link()).addCollider(EmptyShape(false))
                configure(collider, "${prefix}_wheel_${wheel.spec.index}", CollisionGroups.WHEEL, CollisionGroups.NONE, 0f)
            }
            for (span in layout.spans) {
                addCarrier(span, span.firstCarrier, "${prefix}_span_${span.id}_first")
                span.secondCarrier?.let { addCarrier(span, it, "${prefix}_span_${span.id}_second") }
            }
        }
    }

    private fun addCarrier(span: TrackedArticulationLayout.Span, link: Int, name: String) {
        val carrier = tree.getLink(link).addCollider(EmptyShape(false))
        configure(carrier, name, CollisionGroups.TRACK_LINK, CollisionGroups.TERRAIN, spec.drivetrain.friction.toFloat())
        carrier.onResolvedContact { event ->
            val contact = event.snapshot
            if (event.other.collisionGroup and CollisionGroups.TERRAIN == 0 ||
                !(contact.normalImpulse > 0f && contact.normal.y > 0.0)
            ) return@onResolvedContact

            if (contact.normal.y > 0.45) supportStamp = contact.substepStamp
            val fold = foldPairs[span] ?: return@onResolvedContact
            val stamp = contact.substepStamp ?: return@onResolvedContact
            val point = event.otherPoint ?: return@onResolvedContact
            val box = level.terrainManager.installedBoxFor(event.other) ?: return@onResolvedContact
            fold.addSupport(stamp, TrackedCreasePolicy.Support(box, point, contact.normalImpulse.toDouble()))
        }
    }

    private fun configure(collider: MultiBodyCollider, name: String, group: Int, mask: Int, friction: Float) {
        colliders.add(collider)
        collider.name = name
        collider.collisionGroup = group
        collider.setCollideWithGroups(mask)
        collider.friction = friction
        collider.restitution = 0f
    }

    override fun place(center: Vec3, state: RigidState, turretYaw: Float, barrelPitch: Float) {
        level.assertPhysicsThread()
        // Classes first used by the step callbacks load here, in the placement task, not inside a timed step.
        TrackedCreasePolicy.preloadStepClasses()
        val current = level.physicsSpace() as MultiBodySpace
        check(!::tree.isInitialized) { "Initial placement needs a new detached tree" }
        tree = definition.create(vehicle.settings.linearDamping.toDouble(), vehicle.settings.angularDamping.toDouble())
        val rotation = state.rotation
        val coordinates = DoubleArray(tree.countPositionVariables())
        for (part in shapes) {
            coordinates[part.link] = if (part.name == "sbw_turret") turretYaw.toDouble() else barrelPitch.toDouble()
        }
        MultiBodyInitialState.initialize(tree, center.toArticulation(),
            Rotation3d(rotation.x.toDouble(), rotation.y.toDouble(), rotation.z.toDouble(), rotation.w.toDouble()),
            if (anchored) Vector3d.ZERO else state.velocity.toArticulation(),
            if (anchored) Vector3d.ZERO else state.angularVelocity.toArticulation(),
            coordinates, DoubleArray(tree.countDofs()))
        createColliders()
        colliders.forEach { it.owner = host }
        bind(current)
        rebuild = level.addPhysicsSpaceRebuildParticipant(
            beforeDestroy = ::releaseBindings,
            afterRebuild = { bind(it as MultiBodySpace) },
        )
    }

    private fun bind(current: MultiBodySpace) {
        space = current
        current.addMultiBody(tree)
        val query = MultiBodyQueries(current, tree)
        bindings.addLast(query)
        queries = query
        for ((side, layout) in sides) {
            for (wheel in layout.wheels) {
                val row = wheel.mount.springRow ?: continue
                val link = wheel.circle.link()
                val spring = MultiBodyAttachment.suspension(current, tree, link, row.stiffnessNPerM.toDouble(),
                    TrackedSuspensionSprings.jointDamping(row).toDouble(), 0.0, row.maxForceN.toDouble())
                bindings.addLast(spring)
                suspensions.add(InstalledSuspension(side, wheel.spec.index, link, spring))
                val travelImpulseLimit = row.maxForceN * nominalStepSeconds
                bindings.addLast(MultiBodyAttachment.prismaticTravel(current, tree, link, -wheel.mount.limitDownM,
                    wheel.mount.limitUpM, travelImpulseLimit))
            }
            for (span in layout.spans) {
                // Belt ends are FIXED to their wheels, so the material shapes need no capture rows.
                val firstCarrier = tree.getLink(span.firstCarrier).collider
                val secondCarrier = span.secondCarrier
                val crease = span.initialCrease
                val shape = if (secondCarrier == null || crease == null) {
                    val surface = MultiBodyQueries.Surface(span.start, span.end, BASE, AXLE)
                    MaterialSpanShape(current, firstCarrier, surface, layout.halfThickness, layout.halfWidth)
                } else {
                    // The crease has no link: Core interpolates it between the interval ends.
                    MaterialSpanShape.FoldPair.interpolated(current, firstCarrier, tree.getLink(secondCarrier).collider,
                        span.start, span.end, BASE, AXLE, layout.halfThickness, layout.halfWidth,
                        crease.fraction, crease.heightM).also {
                        foldPairs[span] = InstalledFold(side, it, layout.halfThickness, layout.halfWidth, crease)
                    }
                }
                bindings.addLast(shape)
                contactSurfaces[side.ordinal].add(shape)
            }
        }
    }

    override fun baseMotion(): MultiBodyQueries.PointState = checkNotNull(queries).point(BASE_POINT)

    /** Consume the current game-thread command before Core snapshots the step's material contacts. */
    override fun prepareDrive(command: TrackedVehicleRuntime.DriveCommand): Boolean {
        val query = queries ?: return false
        if (anchored) return false
        if (!command.powered && !contactMotionInstalled) {
            driveWasPowered = false
            return true
        }
        val base = query.point(BASE_POINT)
        val forward = query.direction(BASE, FORWARD)
        val axle = query.direction(BASE, AXLE)
        val centerSpeed = base.velocity().dot(forward)
        val axleSpeedPerMeter = base.angularVelocity().cross(axle).dot(forward)
        val leftSpeed = centerSpeed + axleSpeedPerMeter * spec.side(TrackedSide.LEFT).belt.centerPlaneX
        val rightSpeed = centerSpeed + axleSpeedPerMeter * spec.side(TrackedSide.RIGHT).belt.centerPlaneX
        val travelSpeeds = leftSpeed to rightSpeed
        val dt = level.substepStamp?.dtSeconds ?: nominalStepSeconds
        val drivetrain = spec.drivetrain
        if (command.powered && !driveWasPowered) {
            driveController.reset()
            TrackedContactKernel.resolve(driveController, TrackedVehicleRuntime.DriveCommand.COAST,
                drivetrain, dt, travelSpeeds)
        }
        driveWasPowered = command.powered
        val demand = TrackedContactKernel.resolve(driveController, command, drivetrain, dt, travelSpeeds)
        val coast = demand.state == TrackedDriveController.DriveState.COAST
        if (coast && !contactMotionInstalled) return true
        val braking = demand.state == TrackedDriveController.DriveState.BRAKE
        for (side in TrackedSide.entries) {
            val speed = if (side == TrackedSide.LEFT) demand.leftTargetSpeedMps else demand.rightTargetSpeedMps
            val limit = TrackedContactKernel.friction(drivetrain, spec.side(side), vehicle.massKg.toDouble(), braking)
            val velocity = if (coast) null else forward.multiply(speed)
            for (surface in contactSurfaces[side.ordinal]) {
                val methods = if (surface is MaterialSpanShape.FoldPair) pairMotionMethods else spanMotionMethods
                methods.apply(surface, velocity, limit)
            }
        }
        contactMotionInstalled = !coast
        return true
    }

    override fun afterSolve() = updateCreases()

    /**
     * Choose every interval's crease for the next step from the solved state (decision D7). Runs on
     * the physics thread between steps; Core refreshes both hulls of a pair when its crease moves.
     */
    fun updateCreases() {
        level.assertPhysicsThread()
        val query = queries ?: return
        val forward = query.direction(BASE, Vector3d(0.0, 0.0, 1.0))
        val forwardSpeed = query.point(BASE_POINT).velocity().dot(forward)
        val director = query.direction(BASE, AXLE).toMinecraft()
        val stamp = level.substepStamp
        for ((span, fold) in foldPairs) {
            val start = query.point(span.start).position().toMinecraft()
            val end = query.point(span.end).position().toMinecraft()
            val chord = end.subtract(start)
            var next = TrackedCreasePolicy.straight(fold.crease, chord.length(), forwardSpeed)
            val witnesses = fold.supportAt(stamp)
            val installedBefore = fold.crease
            var change: TrackedFoldEngagement.Change? = null
            var unreachable = false
            if (witnesses.isNotEmpty() || fold.engagement.snapshot().edge != null) {
                val section = TrackedFoldGeometry.Section(start, end, director)
                val bounds = TrackedCreasePolicy.searchBounds(section, fold.crease, fold.halfHeight, fold.halfWidth, witnesses)
                val terrain = level.terrainManager.installedBoxes(bounds)
                val forwardAlongInterval = forwardSpeed * chord.dot(forward.toMinecraft()) > 0.0
                val selected = TrackedCreasePolicy.select(
                    section, terrain.boxes, witnesses, fold.engagement, forwardAlongInterval,
                )
                change = selected.change
                val corner = selected.candidate
                if (corner != null && selected.supported) {
                    val target = TrackedCreasePolicy.supportedCrease(
                        section, corner.point.toVec3(), fold.halfHeight, fold.halfWidth,
                    )
                    if (target == null) {
                        Mod.LOGGER.debug("Tracked crease {} at {} cannot reach edge {}, ownership {}, installed {}",
                            span.id, stamp, corner.edgeId, selected.sequence, fold.crease)
                        unreachable = true
                    } else {
                        next = target
                    }
                }
            }
            val outcome = when {
                unreachable -> CreaseOutcome.UNREACHABLE
                next == fold.crease -> CreaseOutcome.KEPT
                else -> try {
                    fold.pair.setCrease(next.fraction, next.heightM)
                    fold.crease = next
                    CreaseOutcome.INSTALLED
                } catch (rejected: MaterialSpanShape.FoldPair.CreaseRejectedException) {
                    Mod.LOGGER.debug("Tracked crease {} at {} rejected target {}, installed {}: {}",
                        span.id, stamp, next, fold.crease, rejected.message)
                    CreaseOutcome.REJECTED
                }
            }
            if (!recordingCreases) continue
            val ownership = fold.engagement.snapshot()
            // Each fold endpoint rides on a carrier fixed directly to its road wheel.
            val links = definition.links()
            fold.observation = CreaseObservation(
                side = fold.side, spanId = span.id, stamp = stamp,
                startWheelLink = links[span.start.link()].parent(),
                endWheelLink = links[span.end.link()].parent(),
                start = start, end = end, director = director,
                halfHeight = fold.halfHeight, witnesses = witnesses.size, witnessList = witnesses.toList(),
                change = change, edge = ownership.edge,
                sequence = ownership.sequence, supported = ownership.supported, target = next,
                installedBefore = installedBefore, installedAfter = fold.crease, outcome = outcome,
                installedCreasePoint = fold.pair.creasePoint().toMinecraft(),
            )
        }
    }

    /**
     * Start or stop recording [CreaseObservation]s from the next [updateCreases]. Physics thread only; stopping
     * drops the records. Evidence for tests and diagnostics (plan K4, exchange 0272).
     */
    fun recordCreaseObservations(enabled: Boolean) {
        level.assertPhysicsThread()
        recordingCreases = enabled
        if (!enabled) {
            foldPairs.values.forEach { it.observation = null }
        }
    }

    /** Latest crease decision of every interval, by side and span id. Physics thread only (plan K4 evidence). */
    fun creaseObservations(): List<CreaseObservation> {
        level.assertPhysicsThread()
        return foldPairs.values.mapNotNull { it.observation }.sortedWith(compareBy({ it.side }, { it.spanId }))
    }

    /** Every suspended road wheel's spring after the latest solved step. Physics thread only (plan K4 evidence). */
    fun suspensionObservations(): List<SuspensionObservation> {
        level.assertPhysicsThread()
        return suspensions.map { installed ->
            SuspensionObservation(installed.side, installed.wheelIndex, installed.link,
                installed.spring.impulses().sum(), installed.spring.storedElasticEnergy())
        }
    }

    override fun rotation() = chassis.getPhysicsRotation(null).joml().normalize()

    override fun isSupported(): Boolean = supportStamp?.let { it == level.substepStamp } == true

    override fun terrainDebugMesh(): TrackedTerrainDebugMesh? = null
    override fun terrainDebugEpoch(): Long = 0L
    override fun terrainInstalledHash(): Long = Long.MIN_VALUE
    override fun terrainRampCount(): Int = 0
    override fun terrainReady(): Boolean = true
    override fun collisionDebugSnapshot(): TrackedCollisionDebug.Snapshot? = null
    override fun debugSupportSummary(): String = "articulated supported=${isSupported()}"

    override fun captureRenderState(
        frame: Long,
        update: Long,
        seconds: Double,
        base: MultiBodyQueries.PointState,
        rotation: Quaternionf,
    ): TrackedRenderState {
        val query = checkNotNull(queries)
        val inverse = Quaterniond(rotation).conjugate()
        fun local(world: Vector3d): Vec3 {
            val relative = world.subtract(base.position())
            val position = org.joml.Vector3d(relative.x(), relative.y(), relative.z())
            inverse.transform(position)
            return Vec3(position.x, position.y, position.z)
        }
        fun pin(point: MultiBodyQueries.Point): Vec3 = local(query.point(point).position())

        val elapsed = previousRenderTime?.let { seconds - it } ?: nominalStepSeconds
        previousRenderTime = seconds
        val forward = query.direction(BASE, Vector3d(0.0, 0.0, 1.0))
        val speed = if (isSupported()) base.velocity().dot(forward) else 0.0
        val rendered = sides.mapValues { (side, layout) ->
            materialTravel[side.ordinal] += speed * elapsed
            val travel = materialTravel[side.ordinal]
            val template = spec.renders[side]
            val compiled = spec.side(side)
            val members = compiled.members.associateBy { it.wheelIndex }
            val wheels = layout.wheels.map { wheel ->
                val source = wheel.spec
                val point = pin(MultiBodyQueries.Point(wheel.circle.link(), Vector3d.ZERO))
                TrackedWheelRenderPose(
                    index = source.index, bone = source.bone, x = point.x, y = point.y, z = point.z,
                    radius = source.radius, outside = members.getValue(source.index).wrap == TrackWrap.OUTSIDE,
                    suspended = source.isSuspended, suspension = point.subtract(source.bindCenter).dot(wheel.mount.axis),
                    spin = (-travel / source.radius) % (2.0 * Math.PI),
                    boneOffsetX = source.renderOffset.x, boneOffsetY = source.renderOffset.y,
                    boneOffsetZ = source.renderOffset.z, halfWidth = source.halfWidth,
                )
            }
            val segments = buildList {
                for (span in layout.spans) {
                    val start = pin(span.start)
                    val end = pin(span.end)
                    val identifier = "material_${span.id}"
                    val installed = foldPairs[span]
                    if (installed == null) {
                        add(renderSegment(identifier, start, end))
                    } else {
                        val fold = local(installed.pair.creasePoint())
                        add(renderSegment("${identifier}_first", start, fold))
                        add(renderSegment("${identifier}_second", fold, end))
                    }
                }
            }
            val count = template?.visibleCount ?: 0
            val pitch = template?.restPitchM ?: 0.0
            val phase = if (count > 0 && pitch > 0.0) {
                val placement = (template?.initialPhase ?: 0.0) + travel / pitch
                ((placement % count) + count) % count
            } else {
                0.0
            }
            TrackedSideRenderState(
                phase = phase, beltSpeed = speed, planeX = compiled.belt.centerPlaneX, visibleCount = count,
                restPitch = pitch, templateBone = template?.linkTemplateBone.orEmpty(),
                thickness = compiled.belt.thicknessM, seatAlong = template?.seatAlongM ?: 0.0,
                seatNormal = template?.seatNormalM ?: 0.0, seatAngle = template?.seatAngleRad ?: 0.0,
                wheels = wheels, hiddenBones = template?.hiddenBones.orEmpty(), segments = segments,
                travelM = travel, widthM = compiled.belt.widthM,
            )
        }
        return TrackedRenderState(
            frame, spec.chassisOriginX, spec.chassisOriginY, spec.chassisOriginZ, spec.renderScale,
            rendered.getValue(TrackedSide.LEFT), rendered.getValue(TrackedSide.RIGHT), update, seconds, renderRevision,
        )
    }

    private fun renderSegment(id: String, start: Vec3, end: Vec3): TrackedBeltRenderSegment {
        val delta = end.subtract(start)
        val pitch = atan2(-delta.y, delta.z)
        // JOML 1.10.5 rotationX puts the half-angle cosine in z and leaves w at zero.
        val rotation = Quaterniond().fromAxisAngleRad(1.0, 0.0, 0.0, pitch)
        val middle = start.add(delta.scale(0.5))
        return TrackedBeltRenderSegment(id, middle.x, middle.y, middle.z, rotation.x, rotation.y, rotation.z,
            rotation.w, delta.length())
    }

    private fun releaseBindings() {
        while (bindings.isNotEmpty()) {
            bindings.last().close()
            bindings.removeLast()
        }
        queries = null
        foldPairs.clear()
        contactSurfaces.forEach { it.clear() }
        contactMotionInstalled = false
        driveWasPowered = false
        // The springs were closed with the bindings above.
        suspensions.clear()
    }

    private fun detach() {
        releaseBindings()
        space?.removeMultiBody(tree)
        space = null
    }

    /** Close world-local constraints before the tree and keep ownership until removal succeeds. */
    override fun close() {
        level.assertPhysicsThread()
        detach()
        rebuild?.dispose()
        rebuild = null
        for (collider in colliders) {
            collider.owner = null
            BodyRuntime.remove(collider)
        }
    }

    companion object {
        private const val BASE = TrackedArticulationLayout.CHASSIS_LINK
        private val AXLE = TrackedArticulationLayout.AXLE
        private val FORWARD = Vector3d(0.0, 0.0, 1.0)
        private val BASE_POINT = MultiBodyQueries.Point(BASE, Vector3d.ZERO)
        private const val CHASSIS_MASK = CollisionGroups.TERRAIN or CollisionGroups.CHASSIS or CollisionGroups.PHYSICS_BODY

        private val spanMotionMethods by lazy { motionMethods(MaterialSpanShape::class.java) }
        private val pairMotionMethods by lazy { motionMethods(MaterialSpanShape.FoldPair::class.java) }

        private fun motionMethods(type: Class<*>): ContactMotionMethods {
            try {
                return ContactMotionMethods(type)
            } catch (failure: NoSuchMethodException) {
                throw IllegalStateException("99A contact drive requires the opt-in Core bundle with material motion support", failure)
            }
        }

        private fun inertiaOf(shape: CollisionShape, massKg: Float): MultiBodyDefinition.Material {
            // Read Bullet's inertia for the authored compound hull in kg·m².
            val inverse = PhysicsRigidBody(shape, massKg).getInverseInertiaLocal(null)
            return MultiBodyDefinition.Material(massKg.toDouble(), Vector3d(1.0 / inverse.x, 1.0 / inverse.y, 1.0 / inverse.z))
        }
    }
}
