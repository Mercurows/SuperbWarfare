package com.atsuishio.superbwarfare.physics.tracked.belt

import cn.solarmoon.spark_core.physics.NativePhysicsLoader
import cn.solarmoon.spark_core.physics.articulation.ExactBoxShape
import cn.solarmoon.spark_core.physics.articulation.MultiBodyAttachment
import cn.solarmoon.spark_core.physics.articulation.MultiBodyDefinition
import cn.solarmoon.spark_core.physics.articulation.MultiBodyInitialState
import cn.solarmoon.spark_core.physics.articulation.MultiBodyQueries
import cn.solarmoon.spark_core.physics.articulation.MultiBodySteps
import cn.solarmoon.spark_core.physics.articulation.Rotation3d
import cn.solarmoon.spark_core.physics.articulation.Vector3d
import cn.solarmoon.spark_core.physics.terrain.ExactTerrainBox
import com.atsuishio.superbwarfare.physics.tracked.TurretArticulationController
import com.atsuishio.superbwarfare.physics.tracked.TreeImpulseEvent
import com.atsuishio.superbwarfare.physics.tracked.GunMountAssembly
import com.atsuishio.superbwarfare.data.vehicle.subdata.OBBInfo
import com.atsuishio.superbwarfare.data.vehicle.subdata.TurretInfo
import com.atsuishio.superbwarfare.entity.vehicle.model.VehicleSkeleton
import com.atsuishio.superbwarfare.physics.ArticulationResolver
import com.atsuishio.superbwarfare.physics.ArticulationSource
import com.atsuishio.superbwarfare.physics.ArticulationSpec
import com.atsuishio.superbwarfare.physics.BarrelRecoilSpec
import com.atsuishio.superbwarfare.physics.CollisionPart
import com.atsuishio.superbwarfare.physics.VehicleMassPlan
import com.atsuishio.superbwarfare.physics.VehiclePhysicsSettings
import com.atsuishio.superbwarfare.physics.VehiclePhysicsUnits
import com.atsuishio.superbwarfare.physics.VehiclePoseGuard
import com.atsuishio.superbwarfare.physics.bullet
import com.atsuishio.superbwarfare.physics.compoundBoxShape
import com.atsuishio.superbwarfare.tools.OBB
import com.google.gson.JsonParser
import com.jme3.math.Matrix3f
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.joml.Quaternionf
import com.atsuishio.superbwarfare.physics.tracked.AnimatedBeltRuntime
import com.atsuishio.superbwarfare.physics.tracked.CompiledTerrain
import com.atsuishio.superbwarfare.physics.tracked.CompiledTrackSide
import com.atsuishio.superbwarfare.physics.tracked.CompiledWheel
import com.atsuishio.superbwarfare.physics.tracked.CompiledWheelMount
import com.atsuishio.superbwarfare.physics.tracked.TerrainBox
import com.atsuishio.superbwarfare.physics.tracked.TerrainMeshPlan
import com.atsuishio.superbwarfare.physics.tracked.TrackedContactDrive
import com.atsuishio.superbwarfare.physics.tracked.TrackedLocalTerrainController
import com.atsuishio.superbwarfare.physics.tracked.TrackedMassProperties
import com.atsuishio.superbwarfare.physics.tracked.TrackedSide
import com.atsuishio.superbwarfare.physics.tracked.TrackedSuspensionSprings
import com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainMeshPlanner
import com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainMeshProxyRuntime
import com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainTiles
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleCompiler
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleDefinition
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleSpec
import com.atsuishio.superbwarfare.physics.tracked.WheelMountKind
import com.atsuishio.superbwarfare.physics.tracked.toArticulation
import com.atsuishio.superbwarfare.physics.tracked.toMinecraft
import com.jme3.bullet.MultiBody
import com.jme3.bullet.MultiBodySpace
import com.jme3.bullet.PhysicsSpace
import com.jme3.bullet.SolverMode
import com.jme3.bullet.StepFlag
import com.jme3.bullet.collision.ContactPointFlag
import com.jme3.bullet.collision.ManifoldPoints
import com.jme3.bullet.collision.PersistentManifolds
import com.jme3.bullet.collision.PhysicsCollisionObject
import com.jme3.bullet.collision.shapes.BoxCollisionShape
import com.jme3.bullet.collision.shapes.CompoundCollisionShape
import com.jme3.bullet.collision.shapes.MeshCollisionShape
import com.jme3.bullet.collision.shapes.infos.IndexedMesh
import com.jme3.bullet.objects.MultiBodyCollider
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Vector3f
import com.simsilica.mathd.Vec3d
import kotlinx.serialization.json.Json
import net.minecraft.world.phys.Vec3
import org.joml.Quaterniond
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Stage N5 native 60 Hz verification of the full 55-ton 99A animated-belt +
 * rigid-road-wheel multibody tree against Core's exact double-precision solver.
 *
 * Uses the shipped `ztz_99a.json` and `ztz_99a.geo.json` directly:
 * 1. Mass closure (55,000 kg), static 60 Hz settling, wheel normal impulse sum,
 *    static penetration delta measurement, and 60 Hz step timing report.
 * 2. Ditch wheel-droop catch by belt-length `WeightedRow` (stretch <= 0.3% L0).
 * 3. Single-ridge terrain crest load bearing between wheels 3 & 4 (positive load,
 *    0 mm clipping, bounding wheel load split).
 * 4. Wheel-contact longitudinal drive at 60 Hz.
 */
class AnimatedBeltNativePhysicsTest {
    companion object {
        init {
            System.setProperty("spark.physics.articulation.level", "true")
            NativePhysicsLoader.load()
        }
    }

    private val resources = File("src/main/resources")
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    internal fun compileTracked(vehicleId: String): TrackedVehicleSpec {
        val path = vehicleId.substringAfter(':')
        val definition = json.decodeFromString(
            TrackedVehicleDefinition.serializer(),
            File(resources, "data/superbwarfare/sbw/tracked/$path.json").readText(),
        )
        val model = File(resources, "assets/superbwarfare/models/bedrock/vehicle/$path.geo.json").readText()
        return TrackedVehicleCompiler.compile(vehicleId, definition, model).requireSpec()
    }

    internal fun compile99A(): TrackedVehicleSpec = compileTracked("superbwarfare:ztz_99a")

    internal class WheelInfo(
        val spec: CompiledWheel,
        val mount: CompiledWheelMount,
        val link: Int,
        val restCenter: Vec3,
        val colliderRadius: Double,
        val massKg: Double,
        var collider: MultiBodyCollider? = null,
    )

    internal class SideRig(
        val side: TrackedSide,
        val compiled: CompiledTrackSide,
        val loopSpec: BeltLoopSpec,
        val wheels: List<WheelInfo>,
        val frontGuide: WheelInfo,
        val rearGuide: WheelInfo,
        val roads: List<WheelInfo>,
        val roadLinks: IntArray,
        val anchorOffsetY: Double,
    ) {
        val droops = DoubleArray(roads.size)
        val springs = ArrayList<MultiBodyAttachment>()
        val limits = ArrayList<MultiBodyAttachment>()
        lateinit var softBelt: MultiBodyAttachment
        lateinit var hardBelt: MultiBodyAttachment
        lateinit var group: MultiBodyAttachment
        var path: BeltPathTraction? = null
        var patches: List<BeltSurfaceContact> = emptyList()
        val surfaceProbe = BeltSurfaceContacts()
        var budget = 0.0
        val crestNormals = ArrayList<MultiBodyAttachment>()
        val crestSoftNormals = ArrayList<MultiBodyAttachment>()
        val crestTractions = ArrayList<MultiBodyAttachment>()
        val crestLaterals = ArrayList<MultiBodyAttachment>()
        val crestPoints = arrayOfNulls<Vec3>(4)
        val crestGradients = Array(4) { BeltPoint.ZERO }
        var lastLoop: BeltTautLoop? = null
        var lastSoftImpulse = 0.0
        var lastHardImpulse = 0.0
        var lastCrestImpulses = DoubleArray(4)
    }

    /**
     * Optional gun mount of the rig, built by the production [GunMountAssembly] from the same
     * specs and mass plan the vehicle uses. Without it the rig is unchanged: the whole sprung
     * assembly stays on the hull.
     */
    internal data class GunSetup(
        val turret: ArticulationSpec,
        val barrel: ArticulationSpec,
        /** Null builds a single pitch link, without the cradle and slide. */
        val recoil: BarrelRecoilSpec?,
        val plan: VehicleMassPlan,
        val initialYawRad: Double = 0.0,
        val initialPitchRad: Double = 0.0,
        /** False leaves the gun joints free: no servo, stop or recoil rows. */
        val servo: Boolean = true,
    )

    internal class Rig(
        val spec: TrackedVehicleSpec,
        val terrainBoxes: List<ExactTerrainBox>,
        val enableBeltRows: Boolean = true,
        val extraRadiusOverrideM: Double? = null,
        var driveSpeedMps: Double = 0.0,
        var steadyDriveSpeedMps: Double = Double.NaN,
        var assistPathTraction: Boolean = true,
        var pathMaxStepDeltaMps: Double = Double.POSITIVE_INFINITY,
        val terrainPlan: TerrainMeshPlan? = null,
        val gun: GunSetup? = null,
        val initialRotation: Rotation3d = Rotation3d.IDENTITY,
        val initialHeightOffsetM: Double = 0.0,
        var gunActive: Boolean = true,
        val allowDynamicBodies: Boolean = false,
        val hullParts: List<CollisionPart>? = null,
    ) : AutoCloseable {
        val config = checkNotNull(spec.animatedBelt)
        val dt = 1.0 / MultiBodySteps.LEVEL_STEP_HZ
        val space: MultiBodySpace
        val tree: MultiBody
        val query: MultiBodyQueries
        val sides: Map<TrackedSide, SideRig>
        val totalMassKg: Double
        val colliderToSide = HashMap<Long, SideRig>()
        val terrainBodies = ArrayList<PhysicsRigidBody>()
        val terrainBodyTiles = HashMap<Long, TrackedTerrainTiles.Tile>()
        private val attachments = ArrayList<AutoCloseable>()
        var gunAssembly: GunMountAssembly? = null
            private set
        var gunMount: TurretArticulationController? = null
            private set
        /** Loads applied at the start of the next step, as the vehicle body's queue does. */
        val queuedRecoils = ArrayList<TreeImpulseEvent.Recoil>()
        var aimYawRad = gun?.initialYawRad ?: 0.0
        var aimPitchRad = gun?.initialPitchRad ?: 0.0
        var aimWorldDir: Vec3? = null
        var stabilizerMode = com.atsuishio.superbwarfare.data.vehicle.subdata.StabilizerType.NONE
        private val stabilizerInput = com.atsuishio.superbwarfare.physics.tracked.TurretStabilizerInput()
        private var overturnedState = false
        private var stepAxle = Vec3.ZERO
        private var stepForward = Vec3.ZERO
        private var stepUp = Vec3(0.0, 1.0, 0.0)
        private var stepBaseVel = Vec3.ZERO
        private var lastStepHadSlopedContact = false

        init {
            require(MultiBodySteps.LEVEL_STEP_HZ == 60) { "Expected 60 Hz Core, was ${MultiBodySteps.LEVEL_STEP_HZ}" }
            space = object : MultiBodySpace(Vector3f(-100f, -100f, -100f), Vector3f(100f, 100f, 100f), PhysicsSpace.BroadphaseType.DBVT) {
                override fun needsCollision(a: PhysicsCollisionObject?, b: PhysicsCollisionObject?): Boolean {
                    if (a == null || b == null) return false
                    if (a.isStatic && b.isStatic) return false
                    if (allowDynamicBodies && !a.isStatic && !b.isStatic) {
                        val treeA = (a as? MultiBodyCollider)?.multiBody
                        val treeB = (b as? MultiBodyCollider)?.multiBody
                        if (treeA != null && treeA === treeB) return false
                        return true
                    }
                    // Wheels collide only with static terrain (no self-collision).
                    return a.isStatic != b.isStatic
                }

                override fun onContactConceived(pointId: Long, manifoldId: Long, a: PhysicsCollisionObject, b: PhysicsCollisionObject): Boolean {
                    applyDrive(pointId, a, b)
                    return true
                }

                override fun onContactProcessed(a: PhysicsCollisionObject, b: PhysicsCollisionObject, pointId: Long) {
                    applyDrive(pointId, a, b)
                }
            }
            space.solverInfo.setMode(
                SolverMode.SIMD or SolverMode.WarmStart or SolverMode.CacheFriendly or
                    SolverMode.CacheDirection or SolverMode.ArticulatedWarmStart or SolverMode.Interleave or
                    SolverMode.Use2Directions,
            )
            space.solverInfo.setNumIterations(20)
            space.setGravity(Vector3f(0f, -9.81f, 0f))

            if (terrainPlan != null) {
                for (tile in terrainPlan.tiles.values) {
                    val count = tile.vertices.size / 3
                    val points = Array(count) { idx ->
                        Vector3f(tile.vertices[idx * 3], tile.vertices[idx * 3 + 1], tile.vertices[idx * 3 + 2])
                    }
                    val shape = MeshCollisionShape(true, IndexedMesh(points, IntArray(count) { it })).apply {
                        margin = TrackedTerrainMeshProxyRuntime.MESH_MARGIN
                    }
                    val body = PhysicsRigidBody(shape, 0f).apply {
                        friction = 0.8f
                        restitution = 0f
                        setPhysicsLocation(
                            Vector3f(
                                tile.key.originX.toFloat(),
                                tile.key.originY.toFloat(),
                                tile.key.originZ.toFloat(),
                            ),
                        )
                    }
                    space.addCollisionObject(body)
                    terrainBodies += body
                    terrainBodyTiles[body.nativeId()] = tile
                }
            } else {
                for (box in terrainBoxes) {
                    val hx = (box.maxX - box.minX) * 0.5
                    val hy = (box.maxY - box.minY) * 0.5
                    val hz = (box.maxZ - box.minZ) * 0.5
                    val body = PhysicsRigidBody(ExactBoxShape(Vector3d(hx, hy, hz)), 0f)
                    body.setPhysicsLocationDp(Vec3d((box.minX + box.maxX) * 0.5, (box.minY + box.maxY) * 0.5, (box.minZ + box.maxZ) * 0.5))
                    body.friction = 0.8f
                    space.addCollisionObject(body)
                    terrainBodies += body
                }
            }

            val effectiveHull = hullParts
                ?: spec.hullBoxes.map { box ->
                    CollisionPart(
                        half = box.halfExtents,
                        center = box.center,
                        rotation = Quaternionf(box.rotation.x, box.rotation.y, box.rotation.z, box.rotation.w),
                    )
                }
            val hullShape = CompoundCollisionShape(effectiveHull.size.coerceAtLeast(1)).apply {
                for (part in effectiveHull) {
                    val child = BoxCollisionShape(part.half.bullet()).apply {
                        margin = 0.001f
                    }
                    val rot = Matrix3f()
                    part.rotation.bullet().toRotationMatrix(rot)
                    addChildShape(child, part.center.bullet(), rot)
                }
            }

            val links = ArrayList<MultiBodyDefinition.Link>()
            var hullBeltKg = 0.0
            var fixedGuideKg = 0.0
            var massSum = 0.0
            val extraR = extraRadiusOverrideM ?: config.wheelContactExtraRadiusM
            val builtSides = LinkedHashMap<TrackedSide, SideRig>()

            var gunTurretShape: CompoundCollisionShape? = null
            var gunBarrelShape: CompoundCollisionShape? = null
            if (gun != null) {
                gunTurretShape = checkNotNull(compoundBoxShape(gun.turret.parts))
                gunBarrelShape = checkNotNull(compoundBoxShape(gun.barrel.parts))
                val assembly = GunMountAssembly(gun.turret, gun.barrel, gun.recoil, spec.turretMechanism, gun.plan)
                assembly.appendLinks(links, -1, gunTurretShape, gunBarrelShape)
                assembly.parts.forEach { massSum += it.massKg }
                massSum += assembly.hullBalanceMassKg
                gunAssembly = assembly
            }

            for (side in TrackedSide.entries) {
                val compiled = spec.side(side)
                val centers = checkNotNull(compiled.envelope).wheelCenters
                val linkCount = spec.renders[side]?.visibleCount ?: 79
                val loopSpec = checkNotNull(BeltLoopSpecs.of(compiled, linkCount, config.restSagM, config.maxSagM, centers))
                val mounts = compiled.mounts.associateBy { it.wheelIndex }
                val guides = compiled.wheels.filter { !it.isSuspended }
                val front = guides.maxBy { it.bindCenter.z }
                val rear = guides.minBy { it.bindCenter.z }
                val roads = compiled.wheels.filter { it.isSuspended }.sortedByDescending { it.bindCenter.z }

                val beltMass = compiled.runMassTotalKg
                val wheelBelt = beltMass * config.wheelBeltMassFraction
                val perRoad = wheelBelt / roads.size
                hullBeltKg += beltMass - wheelBelt

                val ordered = listOf(front) + roads + listOf(rear)
                val wheelInfos = ordered.map { w ->
                    val mount = mounts.getValue(w.index)
                    val restCenter = centers.getValue(w.index)
                    val m = w.massKg + if (w.isSuspended) perRoad else 0.0
                    if (!w.isSuspended) fixedGuideKg += m
                    val radius = w.radius + compiled.belt.thicknessM + if (w.isSuspended) extraR else 0.0
                    val prop = TrackedMassProperties.cylinder(w.bone, m, radius, config.contactHalfWidthM, w.axleDirection)
                    val joint = if (mount.kind == WheelMountKind.PRISMATIC) MultiBodyDefinition.Joint.PRISMATIC else MultiBodyDefinition.Joint.FIXED
                    val linkIndex = links.size
                    links += MultiBodyDefinition.Link(
                        MultiBodyDefinition.Material(prop.massKg, prop.inertiaKgM2.toArticulation()),
                        joint, -1, Rotation3d.IDENTITY, mount.axis.toArticulation(),
                        restCenter.toArticulation(), Vector3d.ZERO, true,
                    )
                    massSum += m
                    WheelInfo(w, mount, linkIndex, restCenter, radius, m)
                }
                val roadInfos = wheelInfos.subList(1, wheelInfos.lastIndex)
                val ref = compiled.wheelReferences.firstOrNull { it.bone == roadInfos.first().spec.bone }
                val anchorOffsetY = if (ref != null) {
                    ref.center.y - ref.wheelPivot.y
                } else {
                    -compiled.belt.runCenterOffset(roadInfos.first().spec.radius)
                }
                builtSides[side] = SideRig(
                    side = side,
                    compiled = compiled,
                    loopSpec = loopSpec,
                    wheels = wheelInfos,
                    frontGuide = wheelInfos.first(),
                    rearGuide = wheelInfos.last(),
                    roads = roadInfos,
                    roadLinks = IntArray(roadInfos.size) { roadInfos[it].link },
                    anchorOffsetY = anchorOffsetY,
                )
            }
            sides = builtSides

            val baseMass = (gun?.plan?.chassisMassKg?.toDouble() ?: spec.sprungAssemblyMassKg) -
                (gunAssembly?.hullBalanceMassKg ?: 0.0) + hullBeltKg
            massSum += baseMass
            totalMassKg = massSum
            val inverse = PhysicsRigidBody(hullShape, baseMass.toFloat()).getInverseInertiaLocal(null)
            val baseMat = MultiBodyDefinition.Material(baseMass, Vector3d(1.0 / inverse.x, 1.0 / inverse.y, 1.0 / inverse.z))
            tree = MultiBodyDefinition(baseMat, false, false, links).create(0.0, 0.0)

            // Spawn chassis just flush with y = 0 so road wheel outer radius sits at y = +0.005 m.
            val sampleWheel = sides.getValue(TrackedSide.LEFT).roads.first()
            val spawnBaseY = -(sampleWheel.restCenter.y - sampleWheel.colliderRadius) + 0.005
            val coordinates = DoubleArray(tree.countPositionVariables())
            gunAssembly?.takeIf { gun?.servo == true }?.let { assembly ->
                val mount = assembly.createController(aimYawRad, aimPitchRad)
                coordinates[assembly.turretLink] = mount.initialYawRad
                coordinates[assembly.pitchLink] = mount.initialPitchRad
                gunMount = mount
            }
            MultiBodyInitialState.initialize(
                tree, Vector3d(0.0, spawnBaseY + initialHeightOffsetM, 0.0), initialRotation,
                Vector3d.ZERO, Vector3d.ZERO,
                coordinates, DoubleArray(tree.countDofs()),
            )
            tree.addBaseCollider(hullShape).apply { friction = 0.6f; restitution = 0f }
            for (s in sides.values) {
                for (w in s.wheels) {
                    val col = tree.getLink(w.link).addCollider(
                        AnimatedBeltRuntime.wheelPrismShape(w.colliderRadius, config.contactHalfWidthM, config.colliderSides),
                    )
                    col.friction = spec.drivetrain.friction.toFloat()
                    col.restitution = 0f
                    w.collider = col
                    colliderToSide[col.nativeId()] = s
                }
            }
            gunAssembly?.parts?.forEach { part ->
                tree.getLink(part.link).addCollider(part.shape).apply {
                    friction = GunMountAssembly.GUN_COLLIDER_FRICTION
                    restitution = GunMountAssembly.GUN_COLLIDER_RESTITUTION
                }
            }
            space.addMultiBody(tree)
            query = MultiBodyQueries(space, tree)
            attachments += query

            val totalCarriedAboveSprings = spec.sprungAssemblyMassKg + hullBeltKg + fixedGuideKg
            val sprungScale = totalCarriedAboveSprings / spec.stationMassTotal
            for (s in sides.values) {
                for (w in s.roads) {
                    val row = checkNotNull(w.mount.springRow)
                    val k = row.stiffnessNPerM.toDouble() * sprungScale
                    val d = TrackedSuspensionSprings.jointDamping(row).toDouble() * sprungScale
                    val fMax = row.maxForceN.toDouble() * sprungScale
                    val spring = MultiBodyAttachment.suspension(space, tree, w.link, k, d, -row.staticSagM.toDouble(), fMax)
                    val limit = MultiBodyAttachment.prismaticLimit(space, tree, w.link, -w.mount.limitDownM, w.mount.limitUpM, fMax * dt)
                    s.springs += spring
                    s.limits += limit
                    attachments += spring
                    attachments += limit
                }
                s.softBelt = MultiBodyAttachment.weightedRow(space, tree).also { attachments += it }
                s.hardBelt = MultiBodyAttachment.weightedRow(space, tree).also { attachments += it }
                s.group = MultiBodyAttachment.weightedRow(space, tree).also { attachments += it }
                s.budget = spec.drivetrain.maxDriveTorqueNm * dt / s.compiled.wheels.single { it.receivesDrive }.radius
                s.group.configureFrictionGroup(s.wheels.map { it.link }.toIntArray(), s.budget, spec.drivetrain.friction, 1.15)
                repeat(4) {
                    s.crestNormals += MultiBodyAttachment.weightedRow(space, tree).also { attachments += it }
                    s.crestSoftNormals += MultiBodyAttachment.weightedRow(space, tree).also { attachments += it }
                    s.crestTractions += MultiBodyAttachment.weightedRow(space, tree).also { attachments += it }
                    s.crestLaterals += MultiBodyAttachment.weightedRow(space, tree).also { attachments += it }
                    s.group.bindFrictionPair(s.crestNormals.last(), s.crestSoftNormals.last(),
                        s.crestTractions.last(), s.crestLaterals.last())
                }
            }
            gunMount?.bind(space, tree, dt)?.let { attachments += it }
        }

        private fun applyDrive(pointId: Long, a: PhysicsCollisionObject, b: PhysicsCollisionObject) {
            val wheelIsA = !a.isStatic
            val terrainBody = if (wheelIsA) b else a
            val surface = terrainPlan?.surface
            val tile = terrainBodyTiles[terrainBody.nativeId()]
            var faceY = 0f
            if (surface != null && tile != null) {
                val triIndex = if (wheelIsA) ManifoldPoints.getIndex1(pointId) else ManifoldPoints.getIndex0(pointId)
                if (triIndex in 0 until tile.triangleCount) {
                    val base = triIndex * 3
                    val faceNormal = Vector3f(tile.normals[base], tile.normals[base + 1], tile.normals[base + 2])
                    if (faceNormal.lengthSquared() > 1.0e-6f) {
                        faceY = faceNormal.y
                        TrackedLocalTerrainController.adjustInternalEdgeContact(faceNormal, surface, pointId, wheelIsA)
                    }
                }
            }
            if (driveSpeedMps == 0.0) return
            val wheelObj = if (wheelIsA) a else b
            if (wheelObj.nativeId() !in colliderToSide) return
            val rawNormal = Vector3f()
            ManifoldPoints.getNormalWorldOnB(pointId, rawNormal)
            if (rawNormal.lengthSquared() < 1e-8f) return
            rawNormal.divideLocal(rawNormal.length())
            val n = if (wheelIsA) Vec3(rawNormal.x.toDouble(), rawNormal.y.toDouble(), rawNormal.z.toDouble())
            else Vec3(-rawNormal.x.toDouble(), -rawNormal.y.toDouble(), -rawNormal.z.toDouble())
            val forward = stepForward
            val axle = stepAxle
            val supported = TrackedContactDrive.hasSupport(n.y, faceY)
            if (supported && n.y < 0.96) lastStepHadSlopedContact = true
            val climbBite = TrackedContactDrive.hasClimbBite(n.y, faceY)
            val preferred = TrackedContactDrive.beltDirection(n, axle, forward)
            if (preferred == null || (!supported && !climbBite)) {
                ManifoldPoints.setCombinedFriction(pointId, if (supported) spec.drivetrain.friction.toFloat() else 0.12f)
                return
            }
            val frame = TrackedContactDrive.contactFrame(n, preferred) ?: return
            val fullMu = spec.drivetrain.friction
            val effectiveTarget: Double
            val effectiveMu: Double
            if (supported) {
                effectiveTarget = driveSpeedMps
                effectiveMu = fullMu
            } else {
                val targetSign = if (driveSpeedMps > 0.0) 1.0 else -1.0
                if (preferred.y * targetSign <= 0.05) {
                    ManifoldPoints.setCombinedFriction(pointId, 0.12f)
                    return
                }
                effectiveTarget = driveSpeedMps.coerceIn(-2.5, 2.5)
                effectiveMu = min(fullMu, 0.65)
            }
            ManifoldPoints.setCombinedFriction(pointId, effectiveMu.toFloat())
            TrackedContactDrive.setFrictionFrame(pointId, frame)
            val sign = if (wheelIsA) 1.0 else -1.0
            val desired = preferred.scale(effectiveTarget * sign)
            ManifoldPoints.setContactMotion1(pointId, desired.dot(frame.dir1).toFloat())
            ManifoldPoints.setContactMotion2(pointId, desired.dot(frame.dir2).toFloat())
            ManifoldPoints.setFlags(pointId, ManifoldPoints.getFlags(pointId) or ContactPointFlag.LATERAL_FRICTION)
        }

        fun step(): Long {
            val start = System.nanoTime()
            val kin = query.kinematics()
            val up = kin.direction(-1, Vector3d(0.0, 1.0, 0.0))
            stepForward = kin.direction(-1, Vector3d(0.0, 0.0, 1.0)).toMinecraft()
            stepAxle = kin.direction(-1, Vector3d(1.0, 0.0, 0.0)).toMinecraft()
            stepUp = up.toMinecraft()
            overturnedState = VehiclePoseGuard.nextOverturned(overturnedState, up.y())
            gunMount?.let { mount ->
                // Same order as the vehicle body: loads first, then rows from the new velocities.
                queuedRecoils.forEach { mount.applyRecoil(space, tree, query, it) }
                queuedRecoils.clear()
                val basePt = kin.point(-1, Vector3d.ZERO)
                val baseQuatJme = tree.baseCollider.getPhysicsRotation(null)
                val baseQuat = org.joml.Quaternionf(baseQuatJme.x, baseQuatJme.y, baseQuatJme.z, baseQuatJme.w).normalize()
                stabilizerInput.set(
                    stabilizerMode = stabilizerMode,
                    worldAimDir = aimWorldDir,
                    hullRotation = baseQuat,
                    hullOmegaWorldX = basePt.angularVelocity().x(),
                    hullOmegaWorldY = basePt.angularVelocity().y(),
                    hullOmegaWorldZ = basePt.angularVelocity().z(),
                )
                mount.prepare(
                    query.jointPositions(),
                    query.jointVelocities(),
                    aimYawRad,
                    aimPitchRad,
                    dt,
                    active = gunActive,
                    overturned = overturnedState,
                    stabilizer = stabilizerInput,
                )
            }
            val base = kin.point(-1, Vector3d.ZERO)
            val basePos = base.position().toMinecraft()
            stepBaseVel = base.velocity().toMinecraft()
            val q = tree.baseCollider.getPhysicsRotation(null)
            val rotD = Quaterniond(q.x.toDouble(), q.y.toDouble(), q.z.toDouble(), q.w.toDouble()).normalize()
            val maxCrestImpulse = spec.massKg * 9.81 * 4.0 * dt
            val scratch = org.joml.Vector3d()

            val surfaceForAhead = terrainPlan?.surface
            val aheadRiseForDrive = surfaceForAhead?.aheadTerrainRise(
                basePos.x, basePos.y - 0.85, basePos.z, stepForward.x, stepForward.z,
            ) ?: 0.0
            val travelDirSign = if (driveSpeedMps < -1.0e-3) -1.0 else 1.0
            val nearbyGrade = surfaceForAhead?.hasNearbyGradeChange(
                basePos.x, basePos.y - 0.85, basePos.z,
                stepForward.x * travelDirSign, stepForward.z * travelDirSign,
            ) == true
            val rigSlopeEngaged = aheadRiseForDrive > 0.08 || nearbyGrade || lastStepHadSlopedContact || abs(stepForward.y) > 0.14
            lastStepHadSlopedContact = false
            val measuredCenter = stepBaseVel.dot(stepForward)
            val baseAng = base.angularVelocity()
            // Approximate lower-run wheel-bottom forward speed including pitch rate (-ω_pitch * r_y).
            val pitchRate = baseAng.x() * stepAxle.x + baseAng.y() * stepAxle.y + baseAng.z() * stepAxle.z
            val wheelBottomDepthM = 0.85
            val measuredFullCenter = measuredCenter - pitchRate * wheelBottomDepthM
            for (s in sides.values) {
                s.group.setPassiveFrictionFrame(if (driveSpeedMps == 0.0) stepAxle.toArticulation() else Vector3d.ZERO,
                    TrackedContactDrive.MIN_SUPPORT_NORMAL_Y, 0.12)
                val steadyForDrive = if (steadyDriveSpeedMps.isFinite()) steadyDriveSpeedMps else driveSpeedMps
                val driveSign = if (!overturnedState && driveSpeedMps != 0.0) {
                    TrackedContactDrive.driveGroupDirection(
                        com.atsuishio.superbwarfare.physics.tracked.TrackedDriveController.DriveState.DRIVE,
                        driveSpeedMps,
                        steadyForDrive,
                        measuredCenter,
                        slopeEngaged = rigSlopeEngaged,
                        measuredFullSpeedMps = measuredFullCenter,
                    )
                } else {
                    0
                }
                s.group.setDriveDirection(driveSign, TrackedContactDrive.ACTIVE_DRIVE_ROLLING_RATIO)
                for (i in s.roads.indices) {
                    val w = s.roads[i]
                    val wp = kin.position(w.link)
                    val qCoord = wp.subtract(base.position()).dot(up) - w.restCenter.y
                    s.droops[i] = -qCoord
                }
                val bare = BeltLoopSolver.taut(s.loopSpec, s.droops, BeltObstacles.NONE)
                val surface = terrainPlan?.surface
                val probe = if (surface != null) {
                    BeltTerrainProbe.probeSurface(
                        s.loopSpec, s.droops, basePos, rotD,
                        s.compiled.belt.centerPlaneX, config.contactHalfWidthM,
                        s.compiled.belt.halfThicknessM, config.crestContactMarginM,
                        surface, bareLoop = bare,
                    )
                } else {
                    BeltTerrainProbe.probeBoxes(
                        s.loopSpec, s.droops, basePos, rotD,
                        s.compiled.belt.centerPlaneX, config.contactHalfWidthM,
                        s.compiled.belt.halfThicknessM, config.crestContactMarginM,
                        terrainBoxes, bareLoop = bare,
                    )
                }
                val loop = if (probe === BeltProbeResult.EMPTY) bare else BeltLoopSolver.taut(s.loopSpec, s.droops, probe.obstacles)
                s.lastLoop = loop
                s.path = if (enableBeltRows && !overturnedState && driveSpeedMps != 0.0 && assistPathTraction) {
                    BeltPathTraction(s.wheels.size, driveSpeedMps, s.budget, spec.drivetrain.friction, 1.15,
                        stepAxle, stepForward, pathMaxStepDeltaMps)
                } else null
                s.patches = if (s.path != null && surface != null) {
                    val belt = s.compiled.belt
                    val bounds = BeltTerrainProbe.searchBounds(s.loopSpec, s.droops, basePos, rotD,
                        belt.centerPlaneX, config.contactHalfWidthM, belt.halfThicknessM)
                    s.surfaceProbe.collect(surface, bounds, loop, basePos, stepAxle, up.toMinecraft(), stepForward,
                        belt.centerPlaneX, config.contactHalfWidthM, belt.halfThicknessM, config.crestContactMarginM)
                } else emptyList()

                if (enableBeltRows && !overturnedState) {
                    val grad = loop.droopGradient
                    val maxGrad = grad.maxOfOrNull { abs(it) } ?: 0.0
                    if (maxGrad > 1e-9 && loop.slack < 0.05) {
                        s.softBelt.updateJointRow(
                            s.roadLinks, grad, loop.slack,
                            config.stretchStiffnessNPerM, config.dampingNsPerM,
                            0.0, config.maxTensionN * dt, 0.0,
                        )
                    } else s.softBelt.deactivateRow()
                    if (maxGrad > 1e-9 && loop.slack + config.hardStretchM < 0.05) {
                        s.hardBelt.updateJointRow(
                            s.roadLinks, grad, loop.slack + config.hardStretchM,
                            0.0, 0.0, 0.0, config.maxTensionN * 2.0 * dt, 0.0,
                        )
                    } else s.hardBelt.deactivateRow()

                    val crestVerts = loop.vertices.filter { it.kind == BeltVertexKind.CREST }
                    val maxBow = min(s.loopSpec.anchorWrapRadius * 0.5, 0.25)
                    var slot = 0
                    for (crest in loop.crests.sortedByDescending { it.depth }) {
                        if (slot >= s.crestNormals.size) break
                        val sp = loop.spans[crest.span]
                        val along = (sp.end - sp.start).unitOrNull() ?: continue
                        val ny = -along.z
                        val nz = along.y
                        val v = crestVerts.firstOrNull { it.index == crest.span && it.point == crest.point }
                        val g = v?.gradient
                        val gradAlongNormal = if (g != null) g.y * ny + g.z * nz else 0.0
                        scratch.set(0.0, ny, nz); rotD.transform(scratch)
                        val nWorld = Vector3d(scratch.x, scratch.y, scratch.z)
                        val denom = max(gradAlongNormal, 0.25)
                        val bowGap = maxBow - crest.depth
                        val softGap = loop.slack / denom
                        val hardStopGap = min((loop.slack + config.hardStretchM) / denom, bowGap)
                        val useSoft = softGap < 0.05
                        val useHard = hardStopGap < 0.05
                        if (!useSoft && !useHard) continue

                        scratch.set(s.compiled.belt.centerPlaneX, crest.point.y, crest.point.z); rotD.transform(scratch)
                        val wx = basePos.x + scratch.x; val wy = basePos.y + scratch.y; val wz = basePos.z + scratch.z
                        val (lA, lB) = when {
                            crest.span <= 0 -> s.frontGuide.link to s.roads.first().link
                            crest.span >= s.roads.size -> s.roads.last().link to s.rearGuide.link
                            else -> s.roads[crest.span - 1].link to s.roads[crest.span].link
                        }
                        val t = crest.station.coerceIn(0.0, 1.0)
                        val idx = slot++
                        val linkArr = intArrayOf(lA, lB)
                        val ptArr = doubleArrayOf(wx, wy, wz, wx, wy, wz)
                        val wArr = doubleArrayOf(1.0 - t, t)
                        if (useHard) {
                            s.crestNormals[idx].updatePointRow(linkArr, ptArr, wArr, nWorld, hardStopGap, 0.0, 0.0, 0.0, maxCrestImpulse, 0.0)
                        } else s.crestNormals[idx].deactivateRow()
                        if (useSoft) {
                            s.crestSoftNormals[idx].updatePointRow(
                                linkArr, ptArr, wArr, nWorld, softGap,
                                config.stretchStiffnessNPerM * denom * denom,
                                config.dampingNsPerM * denom * denom,
                                0.0, max(config.maxTensionN * denom * dt, maxCrestImpulse), 0.0,
                            )
                        } else s.crestSoftNormals[idx].deactivateRow()
                        val support = AnimatedBeltRuntime.CrestSlot(s.crestNormals[idx], s.crestSoftNormals[idx],
                            s.crestTractions[idx], s.crestLaterals[idx])
                        support.normal = nWorld.toMinecraft()
                        support.updateFriction(linkArr, ptArr, wArr, stepAxle, stepForward, s.budget, maxCrestImpulse, driveSpeedMps)
                        s.crestPoints[idx] = probe.worldPointOf(crest)
                        s.crestGradients[idx] = g ?: BeltPoint.ZERO
                    }
                    while (slot < s.crestNormals.size) {
                        s.crestNormals[slot].deactivateRow()
                        s.crestSoftNormals[slot].deactivateRow()
                        s.crestTractions[slot].deactivateRow()
                        s.crestLaterals[slot].deactivateRow()
                        s.crestPoints[slot] = null
                        slot++
                    }
                } else {
                    s.softBelt.deactivateRow()
                    s.hardBelt.deactivateRow()
                    s.crestNormals.forEach { it.deactivateRow() }
                    s.crestSoftNormals.forEach { it.deactivateRow() }
                    s.crestTractions.forEach { it.deactivateRow() }
                    s.crestLaterals.forEach { it.deactivateRow() }
                    s.crestPoints.fill(null)
                }
            }

            val flags = StepFlag.contactConceived or StepFlag.contactProcessed
            MultiBodySteps.stepLevel(space, flags)
            if (sides.values.any { it.path != null }) applyPathTraction()
            val elapsed = System.nanoTime() - start

            for (s in sides.values) {
                s.lastSoftImpulse = s.softBelt.impulses().firstOrNull() ?: 0.0
                s.lastHardImpulse = s.hardBelt.impulses().firstOrNull() ?: 0.0
                for (i in s.crestNormals.indices) {
                    val hard = (s.crestNormals[i].impulses().firstOrNull() ?: 0.0).coerceAtLeast(0.0)
                    val soft = (s.crestSoftNormals[i].impulses().firstOrNull() ?: 0.0).coerceAtLeast(0.0)
                    s.lastCrestImpulses[i] = hard + soft
                }
            }
            return elapsed
        }

        private fun applyPathTraction() {
            for (id in space.listManifoldIds()) {
                val a = PersistentManifolds.getBodyAId(id)
                val b = PersistentManifolds.getBodyBId(id)
                val wheelIsA = a in colliderToSide
                val wheel = if (wheelIsA) a else b
                val side = colliderToSide[wheel] ?: continue
                val path = side.path ?: continue
                if (terrainBodies.none { it.nativeId() == if (wheelIsA) b else a }) continue
                val index = side.wheels.indexOfFirst { it.collider?.nativeId() == wheel }
                val sign = if (wheelIsA) 1.0 else -1.0
                for (point in PersistentManifolds.listPointIds(id)) {
                    val normal = Vector3f()
                    ManifoldPoints.getNormalWorldOnB(point, normal)
                    path.recordWheel(index, ManifoldPoints.getAppliedImpulse(point).toDouble(),
                        ManifoldPoints.getAppliedImpulseLateral1(point) * sign,
                        ManifoldPoints.getAppliedImpulseLateral2(point) * sign,
                        TrackedContactDrive.hasSupport(normal.y * sign, 0f))
                }
            }
            val base = query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO))
            fun request(side: TrackedSide): BeltPathTraction.Request? {
                val s = sides.getValue(side)
                val path = s.path ?: return null
                path.includeSurfaces(s.patches)
                for (i in s.crestNormals.indices) {
                    val point = s.crestPoints[i] ?: continue
                    val load = s.crestNormals[i].impulses().first() + s.crestSoftNormals[i].impulses().first()
                    path.includeCrest(point, s.crestGradients[i], load,
                        s.crestTractions[i].impulses().first(), s.crestLaterals[i].impulses().first())
                }
                return path.request(query, base)
            }
            BeltPathTraction.apply(space, tree, query, request(TrackedSide.LEFT), request(TrackedSide.RIGHT))
        }

        /** Sum normal impulse across all wheel-terrain contact manifolds from the latest step. */
        fun totalWheelNormalImpulseNs(): Double {
            var sum = 0.0
            for (m in space.listManifoldIds()) {
                val a = PersistentManifolds.getBodyAId(m)
                val b = PersistentManifolds.getBodyBId(m)
                if (!colliderToSide.containsKey(a) && !colliderToSide.containsKey(b)) continue
                for (pt in PersistentManifolds.listPointIds(m)) {
                    sum += ManifoldPoints.getAppliedImpulse(pt).toDouble()
                }
            }
            return sum
        }

        override fun close() {
            attachments.asReversed().forEach { it.close() }
            space.removeMultiBody(tree)
            terrainBodies.forEach { space.removeCollisionObject(it) }
            space.destroy()
        }
    }

    @Test
    fun pathTractionSharesSolvedGripAndDriveBudget() {
        Rig(compile99A(), emptyList()).use { rig ->
            val base = rig.query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO))
            val axle = Vec3(1.0, 0.0, 0.0)
            val forward = Vec3(0.0, 0.0, 1.0)
            val point = base.position().toMinecraft()
            val patch = BeltSurfaceContact(0, 0.5, point, Vec3(0.0, 1.0, 0.0), 0.0, 1.0)
            fun path(target: Double, budget: Double = 100.0) =
                BeltPathTraction(3, target, budget, 2.0, 1.0, axle, forward)

            val airborne = path(1.0)
            airborne.includeSurfaces(listOf(patch))
            assertTrue(airborne.request(rig.query, base) == null)

            for (sign in listOf(1.0, -1.0)) {
                val loaded = path(sign)
                // A 10 N·s load with 6 N·s lateral leaves 16 longitudinal.
                // Both spans and the overlapping patches share the remaining 12.
                loaded.recordWheel(1, 10.0, 4.0 * sign, 6.0, true)
                loaded.includeSurfaces(listOf(patch, patch, patch.copy(span = 1)))
                val request = requireNotNull(loaded.request(rig.query, base))
                assertEquals(12.0 * sign, request.impulse, 1e-8)
                val atTarget = MultiBodyQueries.PointState(base.position(), forward.scale(sign).toArticulation(),
                    Vector3d.ZERO, base.mass(), base.localInertia())
                assertTrue(loaded.request(rig.query, atTarget) == null)

                val limited = path(sign, budget = 8.0)
                limited.recordWheel(0, 10.0, -3.0 * sign, 0.0, true)
                limited.includeCrest(point, BeltPoint(1.0, 0.0), 10.0, 4.0 * sign, 0.0)
                assertEquals(sign, requireNotNull(limited.request(rig.query, base)).impulse, 1e-8)
            }

            val saturated = path(1.0)
            saturated.recordWheel(0, 10.0, 0.0, 10.0, true)
            saturated.includeSurfaces(listOf(patch))
            saturated.includeCrest(point, BeltPoint(1.0, 0.0), 10.0, 20.0, 0.0)
            assertTrue(saturated.request(rig.query, base) == null)
        }
    }

    @Test
    fun pathTractionPushesUphillInForwardAndReverse() {
        val spec = compile99A()
        val axle = Vec3(1.0, 0.0, 0.0)
        val forward = Vec3(0.0, 0.0, 1.0)
        val basePoint = MultiBodyQueries.Point(-1, Vector3d.ZERO)

        for (grade in listOf(0.5, 1.0, 2.0)) {
            for (direction in listOf(1.0, -1.0)) {
                Rig(spec, emptyList()).use { rig ->
                    val base = rig.query.point(basePoint)
                    val angle = kotlin.math.atan(grade)
                    val rise = kotlin.math.sin(angle)
                    val run = kotlin.math.cos(angle)
                    val normal = Vec3(0.0, run, -direction * rise)
                    val uphill = Vec3(0.0, rise, direction * run)
                    val requests = ArrayList<BeltPathTraction.Request>(2)

                    for (side in TrackedSide.entries) {
                        val layout = rig.sides.getValue(side)
                        val contact = base.position().toMinecraft().add(
                            layout.compiled.belt.centerPlaneX,
                            -run,
                            0.0,
                        )
                        val target = direction * 0.1
                        val path = BeltPathTraction(
                            wheelCount = layout.wheels.size,
                            targetMps = target,
                            budgetNs = layout.budget,
                            friction = spec.drivetrain.friction,
                            lateralFriction = 1.15,
                            axle = axle,
                            forward = forward,
                        )
                        val wheelSupportNs = spec.massKg * 9.81 * run / 240.0
                        path.recordWheel(2, wheelSupportNs, 0.0, 0.0, supported = true)
                        path.recordWheel(3, wheelSupportNs, 0.0, 0.0, supported = true)
                        path.includeSurfaces(
                            listOf(BeltSurfaceContact(2, 0.5, contact, normal, 0.0, 1.0)),
                        )
                        requests += requireNotNull(path.request(rig.query, base))
                    }

                    BeltPathTraction.apply(rig.space, rig.tree, rig.query, requests[0], requests[1])
                    val result = rig.query.point(basePoint)
                    val uphillVelocity = result.velocity().dot(uphill.toArticulation())

                    assertTrue(
                        uphillVelocity > 0.0,
                        "grade=$grade direction=$direction must receive an uphill impulse, got $uphillVelocity",
                    )
                    assertTrue(requests.all { it.path.appliedNs * direction > 0.0 })
                }
            }
        }
    }

    @Test
    fun pathTractionOnBothSidesStopsAtTheSameTargetSpeed() {
        Rig(compile99A(), emptyList()).use { rig ->
            val origin = MultiBodyQueries.Point(-1, Vector3d.ZERO)
            val base = rig.query.point(origin)
            val target = 0.001
            fun request(side: TrackedSide): BeltPathTraction.Request {
                val x = rig.sides.getValue(side).compiled.belt.centerPlaneX
                val contact = base.position().toMinecraft().add(x, -1.0, 0.0)
                val path = BeltPathTraction(2, target, 1000.0, 1.0, 1.0,
                    Vec3(1.0, 0.0, 0.0), Vec3(0.0, 0.0, 1.0))
                path.recordWheel(0, 1000.0, 0.0, 0.0, true)
                path.includeSurfaces(listOf(BeltSurfaceContact(0, 0.5, contact, Vec3(0.0, 1.0, 0.0), 0.0, 1.0)))
                return requireNotNull(path.request(rig.query, base))
            }
            val left = request(TrackedSide.LEFT)
            val right = request(TrackedSide.RIGHT)
            BeltPathTraction.apply(rig.space, rig.tree, rig.query, left, right)
            val result = rig.query.point(origin)
            for (request in listOf(left, right)) {
                val arm = request.point.toArticulation().subtract(result.position())
                val velocity = result.velocity().add(result.angularVelocity().cross(arm))
                assertEquals(target, velocity.z(), 1e-8)
                assertTrue(request.path.appliedNs > 0.0)
            }
        }
    }

    @Test
    fun pathTractionIgnoresPitchAngularVelocityParasiticSlipWhilePreservingYaw() {
        Rig(compile99A(), emptyList()).use { rig ->
            val origin = MultiBodyQueries.Point(-1, Vector3d.ZERO)
            val base = rig.query.point(origin)
            val axle = Vec3(1.0, 0.0, 0.0)
            val forward = Vec3(0.0, 0.0, 1.0)
            val contact = base.position().toMinecraft().add(1.5, -1.0, 0.0)
            val patch = BeltSurfaceContact(0, 0.5, contact, Vec3(0.0, 1.0, 0.0), 0.0, 1.0)

            fun buildPath(target: Double): BeltPathTraction =
                BeltPathTraction(2, target, 100_000.0, 2.0, 1.0, axle, forward).apply {
                    recordWheel(0, 50_000.0, 0.0, 0.0, true)
                    includeSurfaces(listOf(patch))
                }

            // 1. 离坡点头（ω_x = +1.5 rad/s）时车体已达目标速度 13.0 m/s：不得因轮底 -ω_x·h 负偏制造虚假暴走加速。
            val noseDown = MultiBodyQueries.PointState(
                base.position(), Vector3d(0.0, 0.0, 13.0), Vector3d(1.5, 0.0, 0.0), base.mass(), base.localInertia(),
            )
            assertTrue(
                buildPath(13.0).request(rig.query, noseDown) == null,
                "nose-down pitch rate must not fabricate positive slip when hull is already at target speed",
            )

            // 2. 撞坡抬头（ω_x = -1.5 rad/s）时车体 2.0 m/s 低于目标 2.5 m/s：不得因轮底 +|ω_x|·h 正偏误判超速而断电。
            val noseUp = MultiBodyQueries.PointState(
                base.position(), Vector3d(0.0, 0.0, 2.0), Vector3d(-1.5, 0.0, 0.0), base.mass(), base.localInertia(),
            )
            val climbReq = requireNotNull(buildPath(2.5).request(rig.query, noseUp)) {
                "nose-up pitch rate must not cut off uphill path traction"
            }
            assertEquals(0.5, climbReq.slip, 1e-9)
            assertTrue(climbReq.impulse > 0.0)

            // 3. 原地转向偏航角速度（右转 ω_y = -1.0 rad/s）在左侧轨 x=+1.5 m 产生 ω×r = (0,0,+1.5) 前向差速，必须完整保留。
            val yawing = MultiBodyQueries.PointState(
                base.position(), Vector3d.ZERO, Vector3d(0.0, -1.0, 0.0), base.mass(), base.localInertia(),
            )
            val yawPath = buildPath(3.5)
            val yawReq = requireNotNull(yawPath.request(rig.query, yawing))
            assertEquals(1.5, yawPath.speedMps, 1e-9)
            assertEquals(2.0, yawReq.slip, 1e-9)
        }
    }

    @Test
    fun meshAndBeltSupportOneWeightAtRest() {
        val spec = compile99A()
        val plan = TrackedTerrainMeshPlanner.build(listOf(TerrainBox(-8.0, -1.0, -8.0, 8.0, 0.0, 8.0)),
            CompiledTerrain(true, 2.0, 3.0, 12, 4, 4), 0.0, 0.0, 0.0, 1L)
        Rig(spec, emptyList(), terrainPlan = plan).use { rig ->
            repeat(120) { rig.step() }
            val wheels = rig.totalWheelNormalImpulseNs()
            println("[mesh-static] wheels=${wheels / rig.dt} N")
            assertTrue(rig.sides.values.all { it.path == null && it.lastCrestImpulses.all { load -> load == 0.0 } })
            assertEquals(spec.massKg * 9.81, wheels / rig.dt, spec.massKg * 9.81 * 0.01)
        }
    }

    @Test
    fun static60HzSettlingClosesMassMeasuresPenetrationAndMeetsBudget() {
        val spec = compile99A()
        val floor = ExactTerrainBox(-40.0, -2.0, -40.0, 40.0, 0.0, 40.0)
        Rig(spec, listOf(floor)).use { rig ->
            assertEquals(55_000.0, rig.totalMassKg, 1.0e-6, "Total 99A tree mass must equal 55,000 kg")
            val timesUs = DoubleArray(300)
            val clock = java.lang.management.ManagementFactory.getThreadMXBean()
            val cpuSupported = clock.isCurrentThreadCpuTimeSupported && clock.isThreadCpuTimeEnabled
            var steadyCpuNanos = 0L
            for (step in 0 until 300) {
                val cpuStart = if (cpuSupported && step >= 60) clock.currentThreadCpuTime else 0L
                timesUs[step] = rig.step() / 1000.0
                if (cpuSupported && step >= 60) steadyCpuNanos += clock.currentThreadCpuTime - cpuStart
            }
            val steadyTimes = timesUs.copyOfRange(60, 300).sortedArray()
            val meanUs = steadyTimes.average()
            val p95Us = steadyTimes[(steadyTimes.size * 0.95).toInt()]
            val maxUs = steadyTimes.last()

            val normalForceN = rig.totalWheelNormalImpulseNs() / rig.dt
            val expectedWeightN = 55_000.0 * 9.81
            val left = rig.sides.getValue(TrackedSide.LEFT)
            val right = rig.sides.getValue(TrackedSide.RIGHT)
            val base = rig.query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO))
            // Lowest outer belt surface below road wheels in world Y:
            val halfT = left.compiled.belt.halfThicknessM
            var minBeltOuterY = Double.POSITIVE_INFINITY
            for (s in listOf(left, right)) {
                for (w in s.roads) {
                    val wy = rig.query.point(MultiBodyQueries.Point(w.link, Vector3d.ZERO)).position().y()
                    val beltOuterY = wy + s.anchorOffsetY - halfT
                    if (beltOuterY < minBeltOuterY) minBeltOuterY = beltOuterY
                }
            }
            val staticPenetrationMm = (0.0 - minBeltOuterY) * 1000.0
            val maxAbsDroopMm = (left.droops.maxOf { abs(it) }).coerceAtLeast(right.droops.maxOf { abs(it) }) * 1000.0
            val visual = checkNotNull(BeltVisualBuilder.build(checkNotNull(left.lastLoop)))
            val maxUpperSagMm = visual.sags.maxOrNull()!! * 1000.0

            println(
                "[r1-n5-static] mass=${rig.totalMassKg}kg normalForce=${"%.1f".format(normalForceN)}N " +
                    "expected=${"%.1f".format(expectedWeightN)}N err=${"%.3f".format((normalForceN - expectedWeightN) / expectedWeightN * 100)}% " +
                    "baseY=${"%.5f".format(base.position().y())}m baseVy=${"%.6f".format(base.velocity().y())}m/s " +
                    "maxAbsDroop=${"%.2f".format(maxAbsDroopMm)}mm staticPenetration=${"%.3f".format(staticPenetrationMm)}mm " +
                    "upperSag=${"%.2f".format(maxUpperSagMm)}mm leftDroops=${left.droops.joinToString { "%.4f".format(it) }} " +
                    "stepMean=${"%.1f".format(meanUs)}us p95=${"%.1f".format(p95Us)}us max=${"%.1f".format(maxUs)}us " +
                    "cpuMeanUs=${if (cpuSupported) steadyCpuNanos / 1000.0 / steadyTimes.size else null} " +
                    "over=${steadyTimes.count { it > rig.dt * 1e6 }}/${steadyTimes.size} budget=16667us",
            )
            assertEquals(expectedWeightN, normalForceN, expectedWeightN * 0.01, "Total wheel normal force must equal 55 t weight ±1%")
            assertTrue(abs(base.velocity().y()) < 0.01, "Chassis must settle at rest, vy=${base.velocity().y()}")
            assertTrue(abs(staticPenetrationMm) < 5.0, "Static belt-to-ground gap/penetration must be tiny: ${staticPenetrationMm} mm")
            assertTrue(meanUs < 8000.0, "60 Hz step mean must stay well below 16.67 ms budget, got ${meanUs} us")
        }
    }

    @Test
    fun ditchUnderMiddleAndFrontWheelsIsCaughtByBeltLengthConstraint() {
        val spec = compile99A()
        val left = spec.side(TrackedSide.LEFT)
        val roads = left.wheels.filter { it.isSuspended }.sortedByDescending { it.bindCenter.z }
        val centers = checkNotNull(left.envelope).wheelCenters
        val w1z = centers.getValue(roads[0].index).z
        val w3z = centers.getValue(roads[2].index).z

        // Case 1: 1.10 m ditch directly beneath middle road wheel 3.
        val midDitchFloor = listOf(
            ExactTerrainBox(-40.0, -2.0, w3z + 0.55, 40.0, 0.0, 40.0),
            ExactTerrainBox(-40.0, -2.0, -40.0, 40.0, 0.0, w3z - 0.55),
        )
        var midDroopBelt = 0.0
        var midStretch = 0.0
        var midSoftImpulse = 0.0
        var beltLengthM = 0.0
        Rig(spec, midDitchFloor, enableBeltRows = true).use { rig ->
            repeat(240) { rig.step() }
            val side = rig.sides.getValue(TrackedSide.LEFT)
            midDroopBelt = side.droops[2]
            val loop = checkNotNull(side.lastLoop)
            beltLengthM = side.loopSpec.beltLength
            midStretch = (loop.length - beltLengthM).coerceAtLeast(0.0)
            midSoftImpulse = side.lastSoftImpulse
        }
        var midDroopFree = 0.0
        Rig(spec, midDitchFloor, enableBeltRows = false).use { rig ->
            repeat(240) { rig.step() }
            midDroopFree = rig.sides.getValue(TrackedSide.LEFT).droops[2]
        }

        // Case 2: front road wheel overhanging a ledge (incline angle gives large dL/ds_0 ~ 0.45).
        val frontLedgeFloor = listOf(
            ExactTerrainBox(-40.0, -2.0, -40.0, 40.0, 0.0, w1z - 0.65),
        )
        var frontDroopBelt = 0.0
        var frontStretch = 0.0
        var frontSoftImpulse = 0.0
        Rig(spec, frontLedgeFloor, enableBeltRows = true).use { rig ->
            repeat(240) { rig.step() }
            val side = rig.sides.getValue(TrackedSide.LEFT)
            frontDroopBelt = side.droops[0]
            val loop = checkNotNull(side.lastLoop)
            frontStretch = (loop.length - side.loopSpec.beltLength).coerceAtLeast(0.0)
            frontSoftImpulse = side.lastSoftImpulse
        }
        var frontDroopFree = 0.0
        Rig(spec, frontLedgeFloor, enableBeltRows = false).use { rig ->
            repeat(240) { rig.step() }
            frontDroopFree = rig.sides.getValue(TrackedSide.LEFT).droops[0]
        }

        println(
            "[r1-n5-ditch] mid: belt=${"%.4f".format(midDroopBelt)}m free=${"%.4f".format(midDroopFree)}m " +
                "stretch=${"%.4f".format(midStretch)}m (${"%.3f".format(midStretch / beltLengthM * 100)}% L0) J=${"%.1f".format(midSoftImpulse)}Ns | " +
                "front: belt=${"%.4f".format(frontDroopBelt)}m free=${"%.4f".format(frontDroopFree)}m " +
                "stretch=${"%.4f".format(frontStretch)}m (${"%.3f".format(frontStretch / beltLengthM * 100)}% L0) J=${"%.1f".format(frontSoftImpulse)}Ns",
        )
        assertTrue(midDroopBelt > 0.02 && midDroopBelt < midDroopFree - 0.005, "Middle wheel droop must be caught by belt: $midDroopBelt vs $midDroopFree")
        assertTrue(midSoftImpulse > 0.0, "Middle ditch must produce positive belt tension impulse")
        assertTrue(midStretch <= beltLengthM * 0.003, "Middle ditch stretch must stay <= 0.3% L0")
        assertTrue(frontDroopFree > frontDroopBelt + 0.05, "Front wheel ledge overhang must be strongly caught by belt: $frontDroopBelt vs $frontDroopFree")
        assertTrue(frontSoftImpulse > 0.0, "Front ledge must produce positive belt tension impulse")
        assertTrue(frontStretch <= beltLengthM * 0.003, "Front ledge stretch must stay <= 0.3% L0")
    }

    @Test
    fun ridgeBetweenWheelsBearsLoadWithoutClippingBelt() {
        val spec = compile99A()
        val left = spec.side(TrackedSide.LEFT)
        val roads = left.wheels.filter { it.isSuspended }.sortedByDescending { it.bindCenter.z }
        val centers = checkNotNull(left.envelope).wheelCenters
        val w2z = centers.getValue(roads[1].index).z
        val w3z = centers.getValue(roads[2].index).z
        val w4z = centers.getValue(roads[3].index).z
        val w5z = centers.getValue(roads[4].index).z

        // Two narrow ridges midway between W2-W3 and W4-W5 (symmetrically straddling COM) with NO floor under the wheels:
        // proves terrain crest WeightedRows alone carry the full 55-ton vehicle weight with zero clipping!
        val frontRidgeZ = 0.5 * (w2z + w3z)
        val rearRidgeZ = 0.5 * (w4z + w5z)
        val ridgeTopY = 0.0
        val ridges = listOf(
            ExactTerrainBox(-6.0, -2.0, frontRidgeZ - 0.06, 6.0, ridgeTopY, frontRidgeZ + 0.06),
            ExactTerrainBox(-6.0, -2.0, rearRidgeZ - 0.06, 6.0, ridgeTopY, rearRidgeZ + 0.06),
        )
        Rig(spec, ridges, enableBeltRows = true).use { rig ->
            for (step in 1..240) {
                rig.step()
                if (step in listOf(30, 60, 120, 180, 240)) {
                    val sL = rig.sides.getValue(TrackedSide.LEFT)
                    val loopL = checkNotNull(sL.lastLoop)
                    val bp = rig.query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO)).position()
                    val bv = rig.query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO)).velocity()
                    println(
                        "[r1-n5-ridge-trace] step=$step pos=(${"%.3f".format(bp.x())},${"%.3f".format(bp.y())},${"%.3f".format(bp.z())}) " +
                            "vy=${"%.4f".format(bv.y())} vz=${"%.4f".format(bv.z())} " +
                            "crests=${loopL.crests.map { "s${it.span}@t=${"%.2f".format(it.station)}:d=${"%.3f".format(it.depth)}" }} " +
                            "crestF=${"%.0f".format(sL.lastCrestImpulses.sum() / rig.dt)}N " +
                            "wheelF=${"%.0f".format(rig.totalWheelNormalImpulseNs() / rig.dt)}N " +
                            "droops=${sL.droops.joinToString { "%.3f".format(it) }} slack=${"%.4f".format(loopL.slack)}",
                    )
                }
            }
            val sL = rig.sides.getValue(TrackedSide.LEFT)
            val sR = rig.sides.getValue(TrackedSide.RIGHT)
            val loopL = checkNotNull(sL.lastLoop)
            val crestForceL = sL.lastCrestImpulses.sum() / rig.dt
            val crestForceR = sR.lastCrestImpulses.sum() / rig.dt
            val totalCrestForce = crestForceL + crestForceR
            val totalWheelForce = rig.totalWheelNormalImpulseNs() / rig.dt
            val base = rig.query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO))
            val visual = checkNotNull(BeltVisualBuilder.build(loopL))

            // Verify zero clipping of the visual belt below the ridge tops at exact ridge Z coordinates.
            val q = rig.tree.baseCollider.getPhysicsRotation(null)
            val rotD = Quaterniond(q.x.toDouble(), q.y.toDouble(), q.z.toDouble(), q.w.toDouble()).normalize()
            val basePos = base.position().toMinecraft()
            val halfT = sL.compiled.belt.halfThicknessM
            val scratch = org.joml.Vector3d()
            var worstPenetrationMm = Double.NEGATIVE_INFINITY
            for (targetZ in listOf(frontRidgeZ, rearRidgeZ)) {
                var bestS = 0.0
                var bestDz = Double.POSITIVE_INFINITY
                for (i in 0 until 2000) {
                    val s = visual.path.length * i / 2000.0
                    val sample = visual.path.at(s)
                    if (sample.y >= sL.roads[2].restCenter.y) continue
                    scratch.set(sL.compiled.belt.centerPlaneX, sample.y, sample.z)
                    rotD.transform(scratch)
                    val dz = abs(basePos.z + scratch.z - targetZ)
                    if (dz < bestDz) {
                        bestDz = dz
                        bestS = s
                    }
                }
                val sample = visual.path.at(bestS)
                scratch.set(sL.compiled.belt.centerPlaneX, sample.y, sample.z)
                rotD.transform(scratch)
                val outerY = basePos.y + scratch.y - halfT
                val penMm = (ridgeTopY - outerY) * 1000.0
                if (penMm > worstPenetrationMm) worstPenetrationMm = penMm
            }
            val expectedWeightN = 55_000.0 * 9.81
            println(
                "[r1-n5-ridge] crestsL=${loopL.crests.size} crestForceL=${"%.1f".format(crestForceL)}N " +
                    "crestForceR=${"%.1f".format(crestForceR)}N totalCrest=${"%.1f".format(totalCrestForce)}N " +
                    "wheelForce=${"%.1f".format(totalWheelForce)}N totalSupport=${"%.1f".format(totalCrestForce + totalWheelForce)}N " +
                    "expected=${"%.1f".format(expectedWeightN)}N baseY=${"%.4f".format(basePos.y)}m " +
                    "baseVy=${"%.5f".format(base.velocity().y())}m/s worstPen=${"%.3f".format(worstPenetrationMm)}mm " +
                    "slack=${"%.4f".format(loopL.slack)}m",
            )
            assertTrue(loopL.crests.size >= 2, "Both ridges must produce active belt crests, got ${loopL.crests.size}")
            assertTrue(totalCrestForce > expectedWeightN * 0.90, "Terrain crest rows must carry >= 90% of 55t weight when wheels hang free: $totalCrestForce N")
            assertEquals(expectedWeightN, totalCrestForce + totalWheelForce, expectedWeightN * 0.02, "Total support must balance 55t weight ±2%")
            assertTrue(basePos.y > 0.7 && abs(base.velocity().y()) < 0.02, "Tank must settle stably on top of the ridges: y=${basePos.y} vy=${base.velocity().y()}")
            assertTrue(worstPenetrationMm <= 1.0, "Belt outer surface must not clip the ridges: ${worstPenetrationMm} mm")
        }
    }

    @Test
    fun rigidWheelContactDriveAcceleratesFull55TonTankAt60Hz() {
        val spec = compile99A()
        val floor = ExactTerrainBox(-40.0, -2.0, -40.0, 40.0, 0.0, 40.0)
        Rig(spec, listOf(floor), driveSpeedMps = 4.0).use { rig ->
            repeat(90) { rig.step() }
            val vz = rig.query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO)).velocity().z()
            println("[r1-n5-drive] 55t 99A after 1.5s at target=4.0m/s: vz=${"%.4f".format(vz)}m/s")
            assertTrue(vz > 2.5, "Full 55t 99A must accelerate forward via rigid wheel contactMotion: vz=$vz")
            assertTrue(vz < 4.5, "Speed must stay bounded near target 4.0 m/s: vz=$vz")
        }
    }

    @Test
    fun highSpeedDrivingOverTessellatedFlatMeshHasZeroPhantomCrestsAndSmoothWheels() {
        val spec = compile99A()
        val policy = CompiledTerrain(
            rampsEnabled = true, maxClimbM = 1.0, stepM = 3.0,
            windowRadiusBlocks = 12, verticalAboveBlocks = 3, verticalBelowBlocks = 4,
        )
        // Build a flat stone runway (top y = 0.0) using the exact planner + tile mesh.
        val boxes = ArrayList<TerrainBox>()
        for (x in -4..4) {
            for (z in -6..75) {
                boxes += TerrainBox(x.toDouble(), -1.0, z.toDouble(), x + 1.0, 0.0, z + 1.0)
            }
        }
        val plan = TrackedTerrainMeshPlanner.build(boxes, policy, -4.0, -1.0, -6.0, 99L)
        Rig(spec, emptyList(), enableBeltRows = true, driveSpeedMps = 0.0, steadyDriveSpeedMps = 15.6, assistPathTraction = false, terrainPlan = plan).use { rig ->
            var maxCrests = 0
            var maxDroopStepDeltaMm = 0.0
            var maxAbsVy = 0.0
            var maxAbsDroopMm = 0.0
            var prevDroopsL: DoubleArray? = null
            var prevDroopsR: DoubleArray? = null
            val accel = spec.drivetrain.accelMps2 ?: 3.5
            for (step in 1..300) {
                // Ramp up at authored drivetrain accel (3.5 m/s^2) to 15.6 m/s instead of a 2.35g unthrottled step wheelie.
                rig.driveSpeedMps = min(15.6, step * accel * rig.dt)
                rig.step()
                val sL = rig.sides.getValue(TrackedSide.LEFT)
                val sR = rig.sides.getValue(TrackedSide.RIGHT)
                val cL = sL.lastLoop?.crests?.size ?: 0
                val cR = sR.lastLoop?.crests?.size ?: 0
                if (cL > maxCrests) maxCrests = cL
                if (cR > maxCrests) maxCrests = cR
                if (step >= 60) {
                    val base = rig.query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO))
                    maxAbsVy = max(maxAbsVy, abs(base.velocity().y()))
                    for (i in sL.droops.indices) {
                        maxAbsDroopMm = max(maxAbsDroopMm, abs(sL.droops[i]) * 1000.0)
                        maxAbsDroopMm = max(maxAbsDroopMm, abs(sR.droops[i]) * 1000.0)
                        prevDroopsL?.let { maxDroopStepDeltaMm = max(maxDroopStepDeltaMm, abs(sL.droops[i] - it[i]) * 1000.0) }
                        prevDroopsR?.let { maxDroopStepDeltaMm = max(maxDroopStepDeltaMm, abs(sR.droops[i] - it[i]) * 1000.0) }
                    }
                }
                prevDroopsL = sL.droops.copyOf()
                prevDroopsR = sR.droops.copyOf()
            }
            val end = rig.query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO))
            val vz = end.velocity().z()
            val travelZ = end.position().z()
            println(
                "[r1-n5-flat-mesh-15mps] travelZ=${"%.2f".format(travelZ)}m vz=${"%.2f".format(vz)}m/s " +
                    "maxCrests=$maxCrests maxAbsDroop=${"%.2f".format(maxAbsDroopMm)}mm " +
                    "maxDroopStepDelta=${"%.2f".format(maxDroopStepDeltaMm)}mm maxAbsVy=${"%.4f".format(maxAbsVy)}m/s",
            )
            assertEquals(0, maxCrests, "Tessellated 1x1m flat mesh must emit 0 phantom crests at 15.6 m/s")
            assertTrue(vz > 10.0, "99A must accelerate to high speed over tessellated mesh: vz=$vz")
            assertTrue(maxDroopStepDeltaMm < 10.0, "Wheels must roll smoothly across 1x1m flat mesh seams: maxDroopStepDelta=${maxDroopStepDeltaMm}mm")
        }
    }

    internal data class UpstreamTrackedRigData(
        val gun: GunSetup,
        val hullParts: List<CollisionPart>,
    )

    /**
     * 按与生产 [com.atsuishio.superbwarfare.physics.VehiclePhysics] 一致的规则，
     * 从上游 `sbw/vehicles/<path>.json` 和 `.geo.json` 骨架解析真实上游车身 OBB（排除轮子/炮塔/炮管）与多炮塔关节。
     */
    internal fun loadUpstreamTrackedRig(path: String, spec: TrackedVehicleSpec): UpstreamTrackedRigData {
        val vehObj = json.parseToJsonElement(
            File(resources, "data/superbwarfare/sbw/vehicles/$path.json").readText(),
        ).jsonObject
        val geoObj = JsonParser.parseString(
            File(resources, "assets/superbwarfare/models/bedrock/vehicle/$path.geo.json").readText(),
        ).asJsonObject
        val skeleton = VehicleSkeleton(geoObj, null)
        val obb = json.decodeFromJsonElement(ListSerializer(OBBInfo.serializer()), vehObj.getValue("OBB"))
        val turrets = vehObj["Turrets"]?.let {
            json.decodeFromJsonElement(ListSerializer(TurretInfo.serializer()), it)
        }.orEmpty()
        val mainDef = turrets.firstOrNull { it.id.equals("main", ignoreCase = true) }
            ?: turrets.firstOrNull { it.parent.isBlank() }
            ?: error("$path missing main TurretInfo")

        fun bindPivotData(bone: String): Vec3? {
            if (bone.isBlank()) return null
            val p = skeleton.bindPivot(bone) ?: return null
            return Vec3(-p.x, p.y, -p.z)
        }

        val turretPos = checkNotNull(bindPivotData(mainDef.yawBone)) { "$path missing yawBone ${mainDef.yawBone}" }
        val barrelPos = bindPivotData(mainDef.pitchBone)?.subtract(turretPos) ?: Vec3.ZERO

        val settings = VehiclePhysicsSettings()
        val collision = obb.first { it.part == OBB.Part.COLLISION }
        val chassisCenter = collision.position.add(settings.centerOfMassOffset)
        val (turretSpec, barrelSpec) = ArticulationResolver.resolve(
            ArticulationSource(
                turretPos = turretPos,
                barrelPos = barrelPos,
                obb = obb,
                yawRangeDeg = mainDef.turretYawRange,
                pitchRangeDeg = mainDef.barrelPitchRange,
                traverseDegPerTick = mainDef.turnSpeed,
                mainTurretId = mainDef.id,
                yawBone = mainDef.yawBone,
                pitchBone = mainDef.pitchBone,
                boneCubes = { bone -> skeleton.bindCubes(bone) },
                isUnderBone = { bone, ancestor -> skeleton.isDescendantOf(bone, listOf(ancestor)) },
            ),
            chassisCenter,
            spec.turretMechanism,
        )
        val plan = VehicleMassPlan.tracked(
            totalMassKg = VehiclePhysicsUnits.massKg(vehObj.getValue("Mass").jsonPrimitive.content.toFloat()),
            spec = spec,
            settings = settings,
            anchored = false,
            turret = turretSpec,
            barrel = barrelSpec,
        )
        assertTrue(plan.valid, "$path mass plan invalid: ${plan.problems}")

        // 构造与生产 VehiclePhysics.resolveCollisionParts 一致的上游车体 OBB（跳过轮子与炮塔/炮管）
        val turretBones = turrets.flatMap { listOfNotNull(it.yawBone, it.pitchBone) }.filter { it.isNotBlank() }
        val hullParts = ArrayList<CollisionPart>()
        for (info in obb) {
            if (info.part == OBB.Part.COLLISION) continue
            val transform = info.transform?.lowercase() ?: "default"
            val bone = info.bone
            val isTurretBox = info.part == OBB.Part.TURRET ||
                !info.turretId.isNullOrBlank() ||
                transform.startsWith("turret") ||
                transform.startsWith("barrel") ||
                transform.contains("weapon") ||
                (bone != null && turretBones.isNotEmpty() && skeleton.isDescendantOf(bone, turretBones))
            if (isTurretBox || info.part == OBB.Part.WHEEL_LEFT || info.part == OBB.Part.WHEEL_RIGHT) continue
            if (bone != null) {
                val cubes = skeleton.bindCubes(bone).orEmpty()
                for (cube in cubes) {
                    val rot = Quaternionf(
                        cube.rotation.x.toFloat(), cube.rotation.y.toFloat(),
                        cube.rotation.z.toFloat(), cube.rotation.w.toFloat(),
                    ).takeIf { it.isFinite && it.lengthSquared() > 1e-6f }?.normalize() ?: Quaternionf()
                    hullParts += CollisionPart(
                        half = Vec3(cube.halfExtents.x, cube.halfExtents.y, cube.halfExtents.z),
                        center = Vec3(cube.center.x, cube.center.y, cube.center.z).subtract(chassisCenter),
                        rotation = rot,
                    )
                }
                continue
            }
            if (info.size.x > 0.001 && info.size.y > 0.001 && info.size.z > 0.001) {
                hullParts += CollisionPart(
                    half = info.size,
                    center = info.position.subtract(chassisCenter),
                    rotation = Quaternionf()
                        .rotateY(Math.toRadians(info.customRotate.y).toFloat())
                        .rotateX(Math.toRadians(info.customRotate.x).toFloat())
                        .rotateZ(Math.toRadians(info.customRotate.z).toFloat()),
                )
            }
        }
        assertTrue(hullParts.isNotEmpty(), "$path upstream hull OBBs must not be empty")

        val gun = GunSetup(
            turret = checkNotNull(turretSpec) { "$path missing turretSpec" },
            barrel = checkNotNull(barrelSpec) { "$path missing barrelSpec" },
            recoil = ArticulationResolver.barrelRecoil(spec),
            plan = plan,
        )
        return UpstreamTrackedRigData(gun = gun, hullParts = hullParts)
    }

    @Test
    fun everyTrackedVehicleCompilesClosesMassAndSettlesOnAnimatedBeltAt60Hz() {
        val trackedIds = listOf(
            "superbwarfare:ztz_99a" to true,
            "superbwarfare:bmp_2" to true,
            "superbwarfare:bradley" to true,
            "superbwarfare:m_1a_2" to true,
            "superbwarfare:plz_05" to true,
            "superbwarfare:prism_tank" to false,
            "superbwarfare:t_90a" to true,
            "superbwarfare:yx_100" to true,
        )
        val floor = ExactTerrainBox(-40.0, -2.0, -40.0, 40.0, 0.0, 40.0)
        for ((id, expectRecoil) in trackedIds) {
            val loaded = com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleDefinitions.load(id)
            assertTrue(
                loaded is com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleDefinitions.Result.Loaded,
                "$id failed TrackedVehicleDefinitions.load: $loaded",
            )
            val spec = (loaded as com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleDefinitions.Result.Loaded).spec
            assertTrue(spec.animatedBelt != null, "$id must define Track.AnimatedBelt")
            assertEquals(expectRecoil, spec.barrelRecoil != null, "$id BarrelRecoil presence mismatch")
            assertTrue(
                com.atsuishio.superbwarfare.physics.VehiclePhysicsAllowlist.modelOf(id) ==
                    com.atsuishio.superbwarfare.physics.VehiclePhysicsAllowlist.Model.TRACK_RUN,
                "$id must be registered as TRACK_RUN in GroundVehicleAllowlist",
            )

            // 使用真实上游车身 OBB（含 bmp_2 骨骼多 cube 倾斜装甲）与真实多炮塔骨骼装配 60 Hz 物理树
            val path = id.substringAfter(':')
            val rigData = loadUpstreamTrackedRig(path, spec)
            assertEquals(
                null,
                com.atsuishio.superbwarfare.physics.TrackedPhysicsAdmission.rejectReason(spec, rigData.gun.plan),
                "$id must pass TrackedPhysicsAdmission",
            )

            Rig(spec, listOf(floor), gun = rigData.gun, hullParts = rigData.hullParts).use { rig ->
                assertEquals(spec.massKg, rig.totalMassKg, 0.5, "$id total tree mass closure failed")
                repeat(180) { rig.step() }
                val base = rig.query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO))
                val totalNormalN = rig.totalWheelNormalImpulseNs() / rig.dt
                val expectedWeightN = spec.massKg * 9.81
                var minOuterY = Double.POSITIVE_INFINITY
                for (s in rig.sides.values) {
                    val halfT = s.compiled.belt.halfThicknessM
                    for (w in s.roads) {
                        val pos = rig.query.point(MultiBodyQueries.Point(w.link, Vector3d.ZERO)).position()
                        val outerY = pos.y() + s.anchorOffsetY - halfT
                        if (outerY < minOuterY) minOuterY = outerY
                    }
                }
                val penMm = -minOuterY * 1000.0
                println(
                    "[all-tracked-n5] $id hullBoxes=${rigData.hullParts.size} mass=${spec.massKg}kg roads=${spec.side(TrackedSide.LEFT).wheels.count { it.isSuspended }}/side " +
                        "force=${"%.1f".format(totalNormalN)}N expected=${"%.1f".format(expectedWeightN)}N " +
                        "vy=${"%.5f".format(base.velocity().y())}m/s pen=${"%.3f".format(penMm)}mm",
                )
                assertEquals(expectedWeightN, totalNormalN, expectedWeightN * 0.02, "$id wheel normal load must equal weight ±2%")
                assertTrue(abs(base.velocity().y()) < 0.02, "$id must settle vertically at 60 Hz: vy=${base.velocity().y()}")
                assertTrue(abs(penMm) <= 2.5, "$id static outer belt penetration must stay <= 2.5 mm: ${penMm} mm")
            }
        }
    }
}
