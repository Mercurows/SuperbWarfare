package com.atsuishio.superbwarfare.physics.perf

import cn.solarmoon.spark_core.physics.NativePhysicsLoader
import cn.solarmoon.spark_core.physics.articulation.ExactBoxShape
import cn.solarmoon.spark_core.physics.articulation.MultiBodyAttachment
import cn.solarmoon.spark_core.physics.articulation.MultiBodyDefinition
import cn.solarmoon.spark_core.physics.articulation.MultiBodyInitialState
import cn.solarmoon.spark_core.physics.articulation.MultiBodyQueries
import cn.solarmoon.spark_core.physics.articulation.MultiBodySteps
import cn.solarmoon.spark_core.physics.articulation.Rotation3d
import cn.solarmoon.spark_core.physics.articulation.Vector3d
import com.atsuishio.superbwarfare.physics.CollisionPart
import com.atsuishio.superbwarfare.physics.bullet
import com.atsuishio.superbwarfare.physics.tracked.AnimatedBeltRuntime
import com.atsuishio.superbwarfare.physics.tracked.CompiledTerrain
import com.atsuishio.superbwarfare.physics.tracked.RampGate
import com.atsuishio.superbwarfare.physics.tracked.TerrainBox
import com.atsuishio.superbwarfare.physics.tracked.TrackedMassProperties
import com.atsuishio.superbwarfare.physics.tracked.TrackedSide
import com.atsuishio.superbwarfare.physics.tracked.TrackedSuspensionSprings
import com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainMeshPlanner
import com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainMeshProxyRuntime
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleCompiler
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleDefinition
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleSpec
import com.atsuishio.superbwarfare.physics.tracked.WheelMountKind
import com.atsuishio.superbwarfare.physics.tracked.belt.BeltLoopSpecs
import com.atsuishio.superbwarfare.physics.tracked.toArticulation
import com.jme3.bullet.MultiBody
import com.jme3.bullet.MultiBodySpace
import com.jme3.bullet.PhysicsSpace
import com.jme3.bullet.SolverMode
import com.jme3.bullet.StepFlag
import com.jme3.bullet.collision.ContactPointFlag
import com.jme3.bullet.collision.ManifoldPoints
import com.jme3.bullet.collision.PhysicsCollisionObject
import com.jme3.bullet.collision.shapes.BoxCollisionShape
import com.jme3.bullet.collision.shapes.CompoundCollisionShape
import com.jme3.bullet.collision.shapes.MeshCollisionShape
import com.jme3.bullet.collision.shapes.infos.IndexedMesh
import com.jme3.bullet.objects.MultiBodyCollider
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Matrix3f
import com.jme3.math.Vector3f
import com.simsilica.mathd.Vec3d
import kotlinx.serialization.json.Json
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.lang.management.ManagementFactory
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

/**
 * 同主机/同输入 60 Hz 多车多体物理微基准（用于 W0 r4-host → W3 r5-host → W4 r6-host → W5 r7-host 严格配对对照）。
 *
 * 每辆车使用 shipped `ztz_99a.json` + `ztz_99a.geo.json` 构建完整 55 吨 16 轮多体树（12 悬挂负重轮 + 4 导向轮 +
 * 24 悬挂/限位 + 2 条履带拉紧行 + 8 条地形波峰行，共 34 条 MultiBodyAttachment/车），车辆间距 16 m 形成独立物理岛。
 */
class MultiVehiclePerfBenchmarkTest {
    companion object {
        private const val BUDGET_MS = 1000.0 / 60.0

        init {
            System.setProperty("spark.physics.articulation.level", "true")
            NativePhysicsLoader.load()
        }
    }

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val threadMx = ManagementFactory.getThreadMXBean().apply {
        if (isThreadCpuTimeSupported && !isThreadCpuTimeEnabled) {
            isThreadCpuTimeEnabled = true
        }
    }

    private fun compile99A(): TrackedVehicleSpec {
        val resources = File("src/main/resources")
        val definition = json.decodeFromString(
            TrackedVehicleDefinition.serializer(),
            File(resources, "data/superbwarfare/sbw/tracked/ztz_99a.json").readText(),
        )
        val model = File(resources, "assets/superbwarfare/models/bedrock/vehicle/ztz_99a.geo.json").readText()
        return TrackedVehicleCompiler.compile("superbwarfare:ztz_99a", definition, model).requireSpec()
    }

    private val osMx = ManagementFactory.getOperatingSystemMXBean() as? com.sun.management.OperatingSystemMXBean
    private val allocThreadMx = threadMx as? com.sun.management.ThreadMXBean
    private val gcBeans = ManagementFactory.getGarbageCollectorMXBeans()

    internal enum class TerrainMode {
        /** 宽大平地 ExactBox（纯独立岛求解与回调/采集基线）。 */
        FLAT_BOX,
        /** 由生产 `TrackedTerrainMeshPlanner` 生成的真实 4×4 m 局部 Mesh 瓦片（验证 P1 几何合并收益）。 */
        PLANNED_LOCAL_MESH,
        /** 集中同区域多车共享同一片规划地形并允许车车碰撞（防仅靠独立岛获得偏乐观成绩）。 */
        CLUSTERED_SHARED_MESH,
    }

    private class TankUnit(
        val tree: MultiBody,
        val query: MultiBodyQueries,
        val wheelLinks: IntArray,
        val sideRoadLinks: Array<IntArray>,
        val wheelColliderIds: Set<Long>,
        val attachments: List<MultiBodyAttachment>,
        val beltRows: List<MultiBodyAttachment>,
        val crestRows: List<MultiBodyAttachment>,
        val spawnZ: Double,
        val activeDriven: Boolean,
    ) {
        fun close() {
            attachments.forEach { it.close() }
            query.close()
        }
    }

    private data class BenchResult(
        val label: String,
        val vehicleCount: Int,
        val steps: Int,
        val wallMeanMs: Double,
        val wallP50Ms: Double,
        val wallP95Ms: Double,
        val wallP99Ms: Double,
        val wallMaxMs: Double,
        val cpuMeanMs: Double,
        val cpuP95Ms: Double,
        val cpuMaxMs: Double,
        val workerCpuMeanMs: Double,
        val prepareMeanUs: Double,
        val bulletMeanUs: Double,
        val overBudget: Int,
        val maxConsecutiveOver: Int,
        val overBatch3: Int,
        val theoryBacklogPeakMs: Double,
        val theoryBacklogEndMs: Double,
        val avgContactCallbacks: Double,
        val terrainTriangles: Int,
        val allocKbPerStep: Double,
        val gcMsTotal: Long,
        val activeCount: Int,
        val sleepingCount: Int,
        val minDispM: Double,
        val maxDispM: Double,
    ) {
        fun format(): String = String.format(
            Locale.ROOT,
            "[PERF_BENCH] %-24s n=%-3d steps=%d wallMs(mean=%.3f,p50=%.3f,p95=%.3f,p99=%.3f,max=%.3f) " +
                "cpuMs(mean=%.3f,p95=%.3f,max=%.3f) workerCpuMs=%.3f prepareUs=%.1f bulletUs=%.1f " +
                "over=%d/%d maxStreak=%d batch3Over=%d/%d backlogMs(peak=%.2f,end=%.2f) " +
                "cb=%.0f tris=%d allocKB=%.1f gcMs=%d active=%d sleep=%d disp=%.2f..%.2f",
            label, vehicleCount, steps, wallMeanMs, wallP50Ms, wallP95Ms, wallP99Ms, wallMaxMs,
            cpuMeanMs, cpuP95Ms, cpuMaxMs, workerCpuMeanMs, prepareMeanUs, bulletMeanUs,
            overBudget, steps, maxConsecutiveOver, overBatch3, steps / 3,
            theoryBacklogPeakMs, theoryBacklogEndMs, avgContactCallbacks, terrainTriangles,
            allocKbPerStep, gcMsTotal, activeCount, sleepingCount, minDispM, maxDispM,
        )
    }

    private fun readProcessCpuNs(): Long = osMx?.processCpuTime ?: -1L
    private fun readThreadAllocBytes(): Long =
        allocThreadMx?.getThreadAllocatedBytes(Thread.currentThread().id) ?: -1L
    private fun readTotalGcMs(): Long = gcBeans.sumOf { it.collectionTime.coerceAtLeast(0L) }
    private fun benchOpt(prop: String, env: String, default: String = ""): String =
        System.getProperty(prop)?.takeIf { it.isNotBlank() }
            ?: System.getenv(env)?.takeIf { it.isNotBlank() }
            ?: default

    private fun runScenario(
        label: String,
        vehicleCount: Int,
        warmupSteps: Int,
        measureSteps: Int,
        driveSpeedMps: Double,
        canSleep: Boolean,
        extraStaticBodies: Int = 200,
        useBatchKinematics: Boolean = false,
        useSleepGate: Boolean = false,
        terrainMode: TerrainMode = TerrainMode.FLAT_BOX,
        mixedActiveRatio: Double = 1.0,
    ): BenchResult {
        val spec = compile99A()
        val config = checkNotNull(spec.animatedBelt)
        val wheelColliders = HashSet<Long>()
        val colliderDriveSpeed = HashMap<Long, Double>()
        val colliderToVehicle = HashMap<Long, Int>()
        val targetSpeedRef = doubleArrayOf(0.0)
        var stepCallbackCount = 0L
        val allowVehicleVehicle = terrainMode == TerrainMode.CLUSTERED_SHARED_MESH

        val space = object : MultiBodySpace(
            Vector3f(-600f, -100f, -600f),
            Vector3f(600f, 100f, 600f),
            PhysicsSpace.BroadphaseType.DBVT,
        ) {
            override fun needsCollision(a: PhysicsCollisionObject?, b: PhysicsCollisionObject?): Boolean {
                if (a == null || b == null) return false
                if (a.isStatic && b.isStatic) return false
                if (!allowVehicleVehicle) return a.isStatic != b.isStatic
                if (a.isStatic != b.isStatic) return true
                val va = colliderToVehicle[a.nativeId()]
                val vb = colliderToVehicle[b.nativeId()]
                return va == null || vb == null || va != vb
            }

            override fun onContactConceived(
                pointId: Long,
                manifoldId: Long,
                a: PhysicsCollisionObject,
                b: PhysicsCollisionObject,
            ): Boolean {
                applyWheelDrive(pointId, a, b)
                return true
            }

            override fun onContactProcessed(a: PhysicsCollisionObject, b: PhysicsCollisionObject, pointId: Long) {
                applyWheelDrive(pointId, a, b)
            }

            private fun applyWheelDrive(pointId: Long, a: PhysicsCollisionObject, b: PhysicsCollisionObject) {
                stepCallbackCount++
                val idA = a.nativeId()
                val idB = b.nativeId()
                val isA = idA in wheelColliders
                val isB = idB in wheelColliders
                if (!isA && !isB) return
                val wheelId = if (isA) idA else idB
                val speed = if (targetSpeedRef[0] == 0.0) 0.0 else (colliderDriveSpeed[wheelId] ?: targetSpeedRef[0])
                if (abs(speed) < 1e-4) return
                val flags = ManifoldPoints.getFlags(pointId)
                ManifoldPoints.setFlags(pointId, flags or ContactPointFlag.LATERAL_FRICTION)
                ManifoldPoints.setLateralFrictionDir1(pointId, Vector3f(0f, 0f, 1f))
                ManifoldPoints.setLateralFrictionDir2(pointId, Vector3f(1f, 0f, 0f))
                ManifoldPoints.setContactMotion1(pointId, (if (isA) speed else -speed).toFloat())
                ManifoldPoints.setContactMotion2(pointId, 0f)
                ManifoldPoints.setCombinedFriction(pointId, 1.0f)
            }
        }
        val units = ArrayList<TankUnit>(vehicleCount)
        var terrainTriangles = 0
        try {
            space.solverInfo.setMode(
                SolverMode.SIMD or SolverMode.WarmStart or SolverMode.CacheFriendly or
                    SolverMode.CacheDirection or SolverMode.ArticulatedWarmStart or SolverMode.Interleave or
                    SolverMode.Use2Directions,
            )
            space.solverInfo.setNumIterations(20)
            space.setGravity(Vector3f(0f, -9.81f, 0f))

            val cols = if (terrainMode == TerrainMode.CLUSTERED_SHARED_MESH) 8 else 12
            val spacingX = if (terrainMode == TerrainMode.CLUSTERED_SHARED_MESH) 6.5 else 16.0
            val spacingZ = if (terrainMode == TerrainMode.CLUSTERED_SHARED_MESH) 11.5 else 20.0
            val originXOffset = -0.5 * (cols - 1) * spacingX
            val rows = (vehicleCount + cols - 1) / cols
            val originZOffset = -0.5 * (rows - 1) * spacingZ

            when (terrainMode) {
                TerrainMode.FLAT_BOX -> {
                    val ground = PhysicsRigidBody(ExactBoxShape(Vector3d(500.0, 2.0, 500.0)), 0f).apply {
                        setPhysicsLocationDp(Vec3d(0.0, -2.0, 0.0))
                        friction = 0.9f
                    }
                    space.addCollisionObject(ground)
                    terrainTriangles = 12
                    for (i in 0 until extraStaticBodies) {
                        val gx = -240.0 + (i % 20) * 24.0
                        val gz = -240.0 + (i / 20) * 24.0
                        val tile = PhysicsRigidBody(ExactBoxShape(Vector3d(4.0, 0.5, 4.0)), 0f).apply {
                            setPhysicsLocationDp(Vec3d(gx, -5.0, gz))
                            friction = 0.8f
                        }
                        space.addCollisionObject(tile)
                    }
                }
                TerrainMode.PLANNED_LOCAL_MESH, TerrainMode.CLUSTERED_SHARED_MESH -> {
                    // 使用生产 TrackedTerrainMeshPlanner 构造真实 4×4 m 瓦片并复用到每辆车/整片场地，
                    // 直接量化平地精确矩形合并在 1..128 辆车下的真实碰撞/回调/求解收益。
                    val tileBoxes = ArrayList<TerrainBox>(144)
                    for (bx in -6 until 6) {
                        for (bz in -6 until 6) {
                            tileBoxes += TerrainBox(bx.toDouble(), -1.0, bz.toDouble(), bx + 1.0, 0.0, bz + 1.0)
                        }
                    }
                    val plan = TrackedTerrainMeshPlanner.build(
                        tileBoxes,
                        spec.terrain,
                        -6.0, -1.0, -6.0,
                        101L,
                        rampGate = RampGate.WORLD,
                    )
                    // 选取中心完整 4×4 m 顶面瓦片（key 0,0,0）作为标准平地瓦片模板
                    val centerTile = plan.tiles.values.first { it.key.x == 0 && it.key.y == 0 && it.key.z == 0 }
                    val vCount = centerTile.vertices.size / 3
                    val triPerTile = vCount / 3
                    val pts = Array(vCount) { i ->
                        Vector3f(
                            centerTile.vertices[i * 3],
                            centerTile.vertices[i * 3 + 1],
                            centerTile.vertices[i * 3 + 2],
                        )
                    }
                    val sharedTileShape = MeshCollisionShape(true, IndexedMesh(pts, IntArray(vCount) { it })).apply {
                        margin = TrackedTerrainMeshProxyRuntime.MESH_MARGIN
                    }
                    // 覆盖所有车辆起点及行驶轨迹（Z 向额外预留 +60 m）的真实 4×4 m 瓦片网格
                    val minTileX = kotlin.math.floor((originXOffset - 8.0) / 4.0).toInt()
                    val maxTileX = kotlin.math.ceil((-originXOffset + 8.0) / 4.0).toInt()
                    val minTileZ = kotlin.math.floor((originZOffset - 8.0) / 4.0).toInt()
                    val maxTileZ = kotlin.math.ceil((-originZOffset + 64.0) / 4.0).toInt()
                    for (tx in minTileX..maxTileX) {
                        for (tz in minTileZ..maxTileZ) {
                            val body = PhysicsRigidBody(sharedTileShape, 0f).apply {
                                setPhysicsLocationDp(Vec3d(tx * 4.0, 0.0, tz * 4.0))
                                friction = 0.9f
                                restitution = 0f
                            }
                            space.addCollisionObject(body)
                            terrainTriangles += triPerTile
                        }
                    }
                }
            }

            val hullParts = spec.hullBoxes.map { box ->
                CollisionPart(
                    half = box.halfExtents,
                    center = box.center,
                    rotation = org.joml.Quaternionf(box.rotation.x, box.rotation.y, box.rotation.z, box.rotation.w),
                )
            }
            val activeLimit = kotlin.math.round(vehicleCount * mixedActiveRatio.coerceIn(0.0, 1.0)).toInt()

            for (vIdx in 0 until vehicleCount) {
                val xOffset = originXOffset + (vIdx % cols) * spacingX
                val zOffset = originZOffset + (vIdx / cols) * spacingZ
                val isActiveDriven = driveSpeedMps != 0.0 && vIdx < activeLimit
                val unitCanSleep = canSleep || !isActiveDriven

                val hullShape = CompoundCollisionShape(hullParts.size).apply {
                    for (part in hullParts) {
                        val child = BoxCollisionShape(part.half.bullet()).apply { margin = 0.001f }
                        val rot = Matrix3f()
                        part.rotation.bullet().toRotationMatrix(rot)
                        addChildShape(child, part.center.bullet(), rot)
                    }
                }

                val links = ArrayList<MultiBodyDefinition.Link>()
                val sideRoadLists = ArrayList<IntArray>(2)
                val allWheelLinks = ArrayList<Int>(16)
                val wheelRadii = ArrayList<Double>(16)
                var hullBeltKg = 0.0
                var fixedGuideKg = 0.0
                val roadMounts = ArrayList<com.atsuishio.superbwarfare.physics.tracked.CompiledWheelMount>(12)
                var sampleWheelRestY = -0.8
                var sampleWheelRadius = 0.35

                for (side in TrackedSide.entries) {
                    val compiled = spec.side(side)
                    val centers = checkNotNull(compiled.envelope).wheelCenters
                    val mounts = compiled.mounts.associateBy { it.wheelIndex }
                    val guides = compiled.wheels.filter { !it.isSuspended }
                    val front = guides.maxBy { it.bindCenter.z }
                    val rear = guides.minBy { it.bindCenter.z }
                    val roads = compiled.wheels.filter { it.isSuspended }.sortedByDescending { it.bindCenter.z }
                    val beltMass = compiled.runMassTotalKg
                    val wheelBelt = beltMass * config.wheelBeltMassFraction
                    val perRoad = wheelBelt / roads.size
                    hullBeltKg += beltMass - wheelBelt

                    val sideRoads = IntArray(roads.size)
                    var roadPos = 0
                    val ordered = listOf(front) + roads + listOf(rear)
                    for (w in ordered) {
                        val mount = mounts.getValue(w.index)
                        val restCenter = centers.getValue(w.index)
                        val m = w.massKg + if (w.isSuspended) perRoad else 0.0
                        if (!w.isSuspended) fixedGuideKg += m
                        val radius = w.radius + compiled.belt.thicknessM + if (w.isSuspended) config.wheelContactExtraRadiusM else 0.0
                        val prop = TrackedMassProperties.cylinder(w.bone, m, radius, config.contactHalfWidthM, w.axleDirection)
                        val joint = if (mount.kind == WheelMountKind.PRISMATIC) MultiBodyDefinition.Joint.PRISMATIC else MultiBodyDefinition.Joint.FIXED
                        val linkIdx = links.size
                        links += MultiBodyDefinition.Link(
                            MultiBodyDefinition.Material(prop.massKg, prop.inertiaKgM2.toArticulation()),
                            joint, -1, Rotation3d.IDENTITY, mount.axis.toArticulation(),
                            restCenter.toArticulation(), Vector3d.ZERO, true,
                        )
                        allWheelLinks += linkIdx
                        wheelRadii += radius
                        if (w.isSuspended) {
                            if (roadMounts.isEmpty()) {
                                sampleWheelRestY = restCenter.y
                                sampleWheelRadius = radius
                            }
                            sideRoads[roadPos++] = linkIdx
                            roadMounts += mount
                        }
                    }
                    sideRoadLists += sideRoads
                }
                val baseMass = spec.sprungAssemblyMassKg + hullBeltKg
                val inverse = PhysicsRigidBody(hullShape, baseMass.toFloat()).getInverseInertiaLocal(null)
                val baseMat = MultiBodyDefinition.Material(baseMass, Vector3d(1.0 / inverse.x, 1.0 / inverse.y, 1.0 / inverse.z))
                val tree = MultiBodyDefinition(baseMat, false, unitCanSleep, links).create(0.02, 0.04)
                val spawnBaseY = -(sampleWheelRestY - sampleWheelRadius) + 0.005
                MultiBodyInitialState.initialize(
                    tree,
                    Vector3d(xOffset, spawnBaseY, zOffset),
                    Rotation3d.IDENTITY,
                    Vector3d.ZERO,
                    Vector3d.ZERO,
                    DoubleArray(tree.countPositionVariables()),
                    DoubleArray(tree.countDofs()),
                )
                val baseCol = tree.addBaseCollider(hullShape).apply { friction = 0.6f; restitution = 0f }
                colliderToVehicle[baseCol.nativeId()] = vIdx

                val unitColliderIds = HashSet<Long>()
                for (i in allWheelLinks.indices) {
                    val linkIdx = allWheelLinks[i]
                    val r = wheelRadii[i]
                    val wheelShape = AnimatedBeltRuntime.wheelPrismShape(r, config.contactHalfWidthM, config.colliderSides)
                    val col = tree.getLink(linkIdx).addCollider(wheelShape)
                    col.friction = spec.drivetrain.friction.toFloat()
                    col.restitution = 0f
                    val cid = col.nativeId()
                    unitColliderIds += cid
                    wheelColliders += cid
                    colliderToVehicle[cid] = vIdx
                    colliderDriveSpeed[cid] = if (isActiveDriven) driveSpeedMps else 0.0
                }
                space.addMultiBody(tree)
                val query = MultiBodyQueries(space, tree)

                val attachments = ArrayList<MultiBodyAttachment>()
                val beltRows = ArrayList<MultiBodyAttachment>()
                val crestRows = ArrayList<MultiBodyAttachment>()
                val totalCarriedAboveSprings = spec.sprungAssemblyMassKg + hullBeltKg + fixedGuideKg
                val sprungScale = totalCarriedAboveSprings / spec.stationMassTotal
                val dt = 1.0 / MultiBodySteps.LEVEL_STEP_HZ

                var idx = 0
                for (sideRoads in sideRoadLists) {
                    for (linkIdx in sideRoads) {
                        val mount = roadMounts[idx++]
                        val row = checkNotNull(mount.springRow)
                        val k = row.stiffnessNPerM.toDouble() * sprungScale
                        val d = TrackedSuspensionSprings.jointDamping(row).toDouble() * sprungScale
                        val fMax = row.maxForceN.toDouble() * sprungScale
                        attachments += MultiBodyAttachment.suspension(space, tree, linkIdx, k, d, -row.staticSagM.toDouble(), fMax)
                        attachments += MultiBodyAttachment.prismaticLimit(space, tree, linkIdx, -mount.limitDownM, mount.limitUpM, fMax * dt)
                    }
                    val soft = MultiBodyAttachment.weightedRow(space, tree)
                    attachments += soft
                    beltRows += soft
                    repeat(4) {
                        val cr = MultiBodyAttachment.weightedRow(space, tree)
                        attachments += cr
                        crestRows += cr
                    }
                }
                units += TankUnit(
                    tree = tree,
                    query = query,
                    wheelLinks = allWheelLinks.toIntArray(),
                    sideRoadLinks = sideRoadLists.toTypedArray(),
                    wheelColliderIds = unitColliderIds,
                    attachments = attachments,
                    beltRows = beltRows,
                    crestRows = crestRows,
                    spawnZ = zOffset,
                    activeDriven = isActiveDriven,
                )
            }

            val flags = StepFlag.contactProcessed or StepFlag.contactConceived
            val wallSamples = DoubleArray(measureSteps)
            val cpuSamples = DoubleArray(measureSteps)
            val workerCpuSamples = DoubleArray(measureSteps)
            val callbackSamples = LongArray(measureSteps)
            var prepareSumNs = 0L
            var bulletSumNs = 0L
            var overBudget = 0
            var curStreak = 0
            var maxStreak = 0
            var overBatch3 = 0
            var batch3AccumMs = 0.0
            var theoryBacklogMs = 0.0
            var theoryBacklogPeakMs = 0.0
            val weights6 = DoubleArray(6) { 1.0 / 6.0 }

            var allocStartBytes = -1L
            var gcStartMs = 0L
            val totalSteps = warmupSteps + measureSteps
            for (step in 0 until totalSteps) {
                targetSpeedRef[0] = if (step >= warmupSteps / 2) driveSpeedMps else 0.0
                if (step == warmupSteps) {
                    allocStartBytes = readThreadAllocBytes()
                    gcStartMs = readTotalGcMs()
                }
                stepCallbackCount = 0L
                val wallStart = System.nanoTime()
                val cpuStart = threadMx.currentThreadCpuTime
                val procCpuStart = readProcessCpuNs()

                // 模拟生产 AnimatedBeltRuntime.prepareStep 的核心负载：每车查询基座+16轮运动学 + 更新加权行
                for (u in units) {
                    if (useSleepGate && (!u.activeDriven || abs(targetSpeedRef[0]) < 1.0e-4) && u.query.isSleeping()) {
                        continue
                    }
                    if (useBatchKinematics) {
                        val kin = u.query.kinematics()
                        kin.point(-1, Vector3d.ZERO)
                        for (wl in u.wheelLinks) {
                            kin.position(wl)
                        }
                        kin.jointPositions()
                        kin.jointVelocities()
                    } else {
                        u.query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO))
                        for (wl in u.wheelLinks) {
                            u.query.point(MultiBodyQueries.Point(wl, Vector3d.ZERO))
                        }
                        u.query.jointPositions()
                        u.query.jointVelocities()
                    }
                    for (s in 0 until 2) {
                        u.beltRows[s].updateJointRow(
                            u.sideRoadLinks[s], weights6, 0.0, 2.0e5, 8.0e3, -1.0e5, 0.0, 0.0,
                        )
                    }
                    for (cr in u.crestRows) {
                        cr.deactivateRow()
                    }
                }
                val afterPrepare = System.nanoTime()
                MultiBodySteps.stepLevel(space, flags)
                val wallEnd = System.nanoTime()
                val cpuEnd = threadMx.currentThreadCpuTime
                val procCpuEnd = readProcessCpuNs()

                if (step >= warmupSteps) {
                    val mIdx = step - warmupSteps
                    val wallMs = (wallEnd - wallStart) / 1_000_000.0
                    val cpuMs = (cpuEnd - cpuStart) / 1_000_000.0
                    val procMs = if (procCpuStart >= 0L && procCpuEnd >= procCpuStart) {
                        (procCpuEnd - procCpuStart) / 1_000_000.0
                    } else {
                        cpuMs
                    }
                    val workerMs = max(0.0, procMs - cpuMs)
                    wallSamples[mIdx] = wallMs
                    cpuSamples[mIdx] = cpuMs
                    workerCpuSamples[mIdx] = workerMs
                    callbackSamples[mIdx] = stepCallbackCount
                    prepareSumNs += (afterPrepare - wallStart)
                    bulletSumNs += (wallEnd - afterPrepare)
                    if (wallMs > BUDGET_MS) {
                        overBudget++
                        curStreak++
                        if (curStreak > maxStreak) maxStreak = curStreak
                    } else {
                        curStreak = 0
                    }
                    batch3AccumMs += wallMs
                    if ((mIdx + 1) % 3 == 0) {
                        if (batch3AccumMs > BUDGET_MS * 3.0) overBatch3++
                        batch3AccumMs = 0.0
                    }
                    theoryBacklogMs = max(0.0, theoryBacklogMs + wallMs - BUDGET_MS)
                    if (theoryBacklogMs > theoryBacklogPeakMs) theoryBacklogPeakMs = theoryBacklogMs
                }
            }
            val allocEndBytes = readThreadAllocBytes()
            val gcMsTotal = (readTotalGcMs() - gcStartMs).coerceAtLeast(0L)
            val allocKbPerStep = if (allocStartBytes >= 0L && allocEndBytes >= allocStartBytes) {
                (allocEndBytes - allocStartBytes) / 1024.0 / measureSteps.toDouble()
            } else {
                0.0
            }

            // 逐车校验真实物理位置、高度、有效推进位移与休眠状态，杜绝驶出地形形成虚假提速
            var sleepingCount = 0
            var minDisp = Double.POSITIVE_INFINITY
            var maxDisp = Double.NEGATIVE_INFINITY
            for ((i, u) in units.withIndex()) {
                val p = u.query.kinematics().position(-1)
                assertTrue(p.x().isFinite() && p.y().isFinite() && p.z().isFinite(), "$label 车 $i 非有限位姿: $p")
                assertTrue(p.y() in 0.4..1.9, "$label 车 $i 高度异常（疑似脱出地形）: y=${p.y()}, z=${p.z()}")
                if (u.query.isSleeping()) sleepingCount++
                val disp = p.z() - u.spawnZ
                if (u.activeDriven) {
                    assertTrue(disp > 1.0, "$label 活动车 $i 未产生有效前进位移: disp=$disp")
                    minDisp = kotlin.math.min(minDisp, disp)
                    maxDisp = max(maxDisp, disp)
                }
            }
            if (!minDisp.isFinite()) {
                minDisp = 0.0
                maxDisp = 0.0
            }

            benchOpt("sbw.fleet.csvDir", "SBW_FLEET_CSV_DIR").takeIf { it.isNotBlank() }?.let { dirPath ->
                val outDir = File(dirPath).apply { mkdirs() }
                File(outDir, "$label.csv").bufferedWriter().use { w ->
                    w.write("step,wallMs,mainCpuMs,workerCpuMs,contactCallbacks\n")
                    for (i in wallSamples.indices) {
                        w.write("$i,${wallSamples[i]},${cpuSamples[i]},${workerCpuSamples[i]},${callbackSamples[i]}\n")
                    }
                }
            }

            val sortedWall = wallSamples.copyOf().also { it.sort() }
            val sortedCpu = cpuSamples.copyOf().also { it.sort() }
            fun pct(arr: DoubleArray, q: Double): Double = arr[((arr.size - 1) * q).toInt().coerceIn(0, arr.lastIndex)]
            return BenchResult(
                label = label,
                vehicleCount = vehicleCount,
                steps = measureSteps,
                wallMeanMs = wallSamples.average(),
                wallP50Ms = pct(sortedWall, 0.50),
                wallP95Ms = pct(sortedWall, 0.95),
                wallP99Ms = pct(sortedWall, 0.99),
                wallMaxMs = sortedWall.last(),
                cpuMeanMs = cpuSamples.average(),
                cpuP95Ms = pct(sortedCpu, 0.95),
                cpuMaxMs = sortedCpu.last(),
                workerCpuMeanMs = workerCpuSamples.average(),
                prepareMeanUs = (prepareSumNs / measureSteps.toDouble()) / 1_000.0,
                bulletMeanUs = (bulletSumNs / measureSteps.toDouble()) / 1_000.0,
                overBudget = overBudget,
                maxConsecutiveOver = maxStreak,
                overBatch3 = overBatch3,
                theoryBacklogPeakMs = theoryBacklogPeakMs,
                theoryBacklogEndMs = theoryBacklogMs,
                avgContactCallbacks = callbackSamples.average(),
                terrainTriangles = terrainTriangles,
                allocKbPerStep = allocKbPerStep,
                gcMsTotal = gcMsTotal,
                activeCount = vehicleCount - sleepingCount,
                sleepingCount = sleepingCount,
                minDispM = minDisp,
                maxDispM = maxDisp,
            )
        } finally {
            units.forEach { it.close() }
            space.destroy()
        }
    }

    @Test
    fun benchmarkMultiTank60HzScaling() {
        val results = listOf(
            runScenario("1_tank_active", vehicleCount = 1, warmupSteps = 120, measureSteps = 300, driveSpeedMps = 8.0, canSleep = false),
            runScenario("4_tanks_active", vehicleCount = 4, warmupSteps = 120, measureSteps = 240, driveSpeedMps = 8.0, canSleep = false),
            runScenario("8_tanks_active", vehicleCount = 8, warmupSteps = 90, measureSteps = 180, driveSpeedMps = 8.0, canSleep = false),
            runScenario("8_tanks_parked", vehicleCount = 8, warmupSteps = 180, measureSteps = 180, driveSpeedMps = 0.0, canSleep = true),
            runScenario("1_tank_batch", vehicleCount = 1, warmupSteps = 120, measureSteps = 300, driveSpeedMps = 8.0, canSleep = false, useBatchKinematics = true),
            runScenario("4_tanks_batch", vehicleCount = 4, warmupSteps = 120, measureSteps = 240, driveSpeedMps = 8.0, canSleep = false, useBatchKinematics = true),
            runScenario("8_tanks_batch", vehicleCount = 8, warmupSteps = 90, measureSteps = 180, driveSpeedMps = 8.0, canSleep = false, useBatchKinematics = true),
            runScenario("16_tanks_batch", vehicleCount = 16, warmupSteps = 60, measureSteps = 120, driveSpeedMps = 8.0, canSleep = false, useBatchKinematics = true),
            runScenario("8_tanks_park_bat", vehicleCount = 8, warmupSteps = 180, measureSteps = 180, driveSpeedMps = 0.0, canSleep = true, useBatchKinematics = true),
            runScenario("8_tanks_sleep_gt", vehicleCount = 8, warmupSteps = 180, measureSteps = 180, driveSpeedMps = 0.0, canSleep = true, useBatchKinematics = true, useSleepGate = true),
        )
        println("=== MULTI-TANK 60 Hz PERF BENCHMARK (budget=16.667 ms, SPARK_PHYSICS_THREADS=${System.getenv("SPARK_PHYSICS_THREADS") ?: "auto"}) ===")
        for (r in results) {
            println(r.format())
        }
        assertTrue(results.all { it.wallMeanMs.isFinite() && it.wallMeanMs > 0.0 })
    }

    /**
     * 百车及 128 车可控 60 Hz 扩展基准（P0 固化入口，默认轻量校验，传 `-Dsbw.fleet.full=true` 跑完整矩阵）。
     *
     * 覆盖：
     * - 平地独立岛（`FLAT_BOX`）：1/16/64/100/128；
     * - 生产规划器 4×4 m 局部 Mesh（`PLANNED_LOCAL_MESH`）：16/64/100/128；
     * - 集中共享地形含车车碰撞（`CLUSTERED_SHARED_MESH`）：16/32；
     * - 混合休眠（50% 活动 + 50% 休眠）与 100 车全休眠。
     */
    @Test
    fun benchmarkFleet100And128ScalingAndMeshContract() {
        val full = benchOpt("sbw.fleet.full", "SBW_FLEET_FULL", "false").toBoolean()
        val customMode = benchOpt("sbw.fleet.mode", "SBW_FLEET_MODE").trim()
        val scalesProp = benchOpt("sbw.fleet.scales", "SBW_FLEET_SCALES").trim()
        val customScales = scalesProp.split(",").mapNotNull { it.trim().toIntOrNull() }.filter { it > 0 }

        val results = ArrayList<BenchResult>()
        if (customScales.isNotEmpty()) {
            val mode = when (customMode.lowercase(Locale.ROOT)) {
                "mesh" -> TerrainMode.PLANNED_LOCAL_MESH
                "cluster" -> TerrainMode.CLUSTERED_SHARED_MESH
                else -> TerrainMode.FLAT_BOX
            }
            for (n in customScales) {
                results += runScenario(
                    label = "${customMode.ifEmpty { "flat" }}_active_$n",
                    vehicleCount = n, warmupSteps = 90, measureSteps = 180,
                    driveSpeedMps = 8.0, canSleep = false, useBatchKinematics = true,
                    terrainMode = mode,
                )
            }
            if (benchOpt("sbw.fleet.includeSleep", "SBW_FLEET_INCLUDE_SLEEP", "false").toBoolean()) {
                val nSleep = customScales.last()
                results += runScenario(
                    label = "${customMode.ifEmpty { "flat" }}_mixed_$nSleep",
                    vehicleCount = nSleep, warmupSteps = 210, measureSteps = 180,
                    driveSpeedMps = 8.0, canSleep = true, useBatchKinematics = true, useSleepGate = true,
                    terrainMode = mode, mixedActiveRatio = 0.5,
                )
                results += runScenario(
                    label = "${customMode.ifEmpty { "flat" }}_sleep_$nSleep",
                    vehicleCount = nSleep, warmupSteps = 240, measureSteps = 180,
                    driveSpeedMps = 0.0, canSleep = true, useBatchKinematics = true, useSleepGate = true,
                    terrainMode = mode,
                )
            }
        } else if (full) {
            for (n in listOf(1, 16, 32, 64, 100, 128)) {
                results += runScenario(
                    label = "mesh_active_$n",
                    vehicleCount = n, warmupSteps = 90, measureSteps = 180,
                    driveSpeedMps = 8.0, canSleep = false, useBatchKinematics = true,
                    terrainMode = TerrainMode.PLANNED_LOCAL_MESH,
                )
            }
            results += runScenario(
                label = "flat_active_100",
                vehicleCount = 100, warmupSteps = 90, measureSteps = 180,
                driveSpeedMps = 8.0, canSleep = false, useBatchKinematics = true,
                terrainMode = TerrainMode.FLAT_BOX,
            )
            results += runScenario(
                label = "mesh_mixed_100",
                vehicleCount = 100, warmupSteps = 210, measureSteps = 180,
                driveSpeedMps = 8.0, canSleep = true, useBatchKinematics = true, useSleepGate = true,
                terrainMode = TerrainMode.PLANNED_LOCAL_MESH, mixedActiveRatio = 0.5,
            )
            results += runScenario(
                label = "mesh_sleep_100",
                vehicleCount = 100, warmupSteps = 240, measureSteps = 180,
                driveSpeedMps = 0.0, canSleep = true, useBatchKinematics = true, useSleepGate = true,
                terrainMode = TerrainMode.PLANNED_LOCAL_MESH,
            )
            results += runScenario(
                label = "cluster_active_32",
                vehicleCount = 32, warmupSteps = 90, measureSteps = 180,
                driveSpeedMps = 8.0, canSleep = false, useBatchKinematics = true,
                terrainMode = TerrainMode.CLUSTERED_SHARED_MESH,
            )
        } else {
            // 日常单元测试快速合同校验：验证 16 车真实规划 Mesh、集中共享地形及混合休眠正确运动且无越界
            results += runScenario(
                label = "mesh_active_16",
                vehicleCount = 16, warmupSteps = 45, measureSteps = 60,
                driveSpeedMps = 8.0, canSleep = false, useBatchKinematics = true,
                terrainMode = TerrainMode.PLANNED_LOCAL_MESH,
            )
            results += runScenario(
                label = "cluster_active_8",
                vehicleCount = 8, warmupSteps = 45, measureSteps = 60,
                driveSpeedMps = 8.0, canSleep = false, useBatchKinematics = true,
                terrainMode = TerrainMode.CLUSTERED_SHARED_MESH,
            )
            results += runScenario(
                label = "mesh_sleep_8",
                vehicleCount = 8, warmupSteps = 180, measureSteps = 60,
                driveSpeedMps = 0.0, canSleep = true, useBatchKinematics = true, useSleepGate = true,
                terrainMode = TerrainMode.PLANNED_LOCAL_MESH,
            )
        }
        println("=== FLEET 60 Hz BENCHMARK (budget=16.667 ms, SPARK_PHYSICS_THREADS=${System.getenv("SPARK_PHYSICS_THREADS") ?: "auto"}) ===")
        for (r in results) {
            println(r.format())
        }
        assertTrue(results.all { it.wallMeanMs.isFinite() && it.wallMeanMs > 0.0 })
    }

    @Test
    fun independentIslandsParallelSolveProducesConsistentFiniteMotion() {
        val spec = compile99A()
        val config = checkNotNull(spec.animatedBelt)
        val wheelColliders = HashSet<Long>()
        val targetSpeed = 6.0
        val space = object : MultiBodySpace(
            Vector3f(-500f, -100f, -500f),
            Vector3f(500f, 100f, 500f),
            PhysicsSpace.BroadphaseType.DBVT,
        ) {
            override fun needsCollision(a: PhysicsCollisionObject?, b: PhysicsCollisionObject?): Boolean {
                if (a == null || b == null) return false
                if (a.isStatic && b.isStatic) return false
                return a.isStatic != b.isStatic
            }

            override fun onContactConceived(
                pointId: Long,
                manifoldId: Long,
                a: PhysicsCollisionObject,
                b: PhysicsCollisionObject,
            ): Boolean {
                applyDrive(pointId, a, b)
                return true
            }

            override fun onContactProcessed(a: PhysicsCollisionObject, b: PhysicsCollisionObject, pointId: Long) {
                applyDrive(pointId, a, b)
            }

            private fun applyDrive(pointId: Long, a: PhysicsCollisionObject, b: PhysicsCollisionObject) {
                val isA = a.nativeId() in wheelColliders
                val isB = b.nativeId() in wheelColliders
                if (!isA && !isB) return
                val flags = ManifoldPoints.getFlags(pointId)
                ManifoldPoints.setFlags(pointId, flags or ContactPointFlag.LATERAL_FRICTION)
                ManifoldPoints.setLateralFrictionDir1(pointId, Vector3f(0f, 0f, 1f))
                ManifoldPoints.setLateralFrictionDir2(pointId, Vector3f(1f, 0f, 0f))
                ManifoldPoints.setContactMotion1(pointId, (if (isA) targetSpeed else -targetSpeed).toFloat())
                ManifoldPoints.setContactMotion2(pointId, 0f)
                ManifoldPoints.setCombinedFriction(pointId, 1.0f)
            }
        }
        val queries = ArrayList<MultiBodyQueries>()
        val attachments = ArrayList<MultiBodyAttachment>()
        val initialZ = DoubleArray(8)
        try {
            space.solverInfo.setMode(
                SolverMode.SIMD or SolverMode.WarmStart or SolverMode.CacheFriendly or
                    SolverMode.CacheDirection or SolverMode.ArticulatedWarmStart or SolverMode.Interleave or
                    SolverMode.Use2Directions,
            )
            space.solverInfo.setNumIterations(20)
            space.setGravity(Vector3f(0f, -9.81f, 0f))
            val ground = PhysicsRigidBody(ExactBoxShape(Vector3d(400.0, 2.0, 400.0)), 0f).apply {
                setPhysicsLocationDp(Vec3d(0.0, -2.0, 0.0))
                friction = 0.9f
            }
            space.addCollisionObject(ground)

            val hullParts = spec.hullBoxes.map { box ->
                CollisionPart(
                    half = box.halfExtents,
                    center = box.center,
                    rotation = org.joml.Quaternionf(box.rotation.x, box.rotation.y, box.rotation.z, box.rotation.w),
                )
            }
            val dt = 1.0 / MultiBodySteps.LEVEL_STEP_HZ
            for (vIdx in 0 until 8) {
                val xOffset = (vIdx % 4) * 20.0 - 30.0
                val zOffset = (vIdx / 4) * 24.0 - 12.0
                initialZ[vIdx] = zOffset
                val hullShape = CompoundCollisionShape(hullParts.size).apply {
                    for (part in hullParts) {
                        val child = BoxCollisionShape(part.half.bullet()).apply { margin = 0.001f }
                        val rot = Matrix3f()
                        part.rotation.bullet().toRotationMatrix(rot)
                        addChildShape(child, part.center.bullet(), rot)
                    }
                }
                val links = ArrayList<MultiBodyDefinition.Link>()
                val roadLinks = ArrayList<Int>()
                val roadMounts = ArrayList<com.atsuishio.superbwarfare.physics.tracked.CompiledWheelMount>()
                val wheelRadii = ArrayList<Double>()
                var hullBeltKg = 0.0
                var fixedGuideKg = 0.0
                var sampleWheelRestY = -0.8
                var sampleWheelRadius = 0.35
                for (side in TrackedSide.entries) {
                    val compiled = spec.side(side)
                    val centers = checkNotNull(compiled.envelope).wheelCenters
                    val mounts = compiled.mounts.associateBy { it.wheelIndex }
                    val guides = compiled.wheels.filter { !it.isSuspended }
                    val front = guides.maxBy { it.bindCenter.z }
                    val rear = guides.minBy { it.bindCenter.z }
                    val roads = compiled.wheels.filter { it.isSuspended }.sortedByDescending { it.bindCenter.z }
                    val beltMass = compiled.runMassTotalKg
                    val wheelBelt = beltMass * config.wheelBeltMassFraction
                    val perRoad = wheelBelt / roads.size
                    hullBeltKg += beltMass - wheelBelt
                    for (w in listOf(front) + roads + listOf(rear)) {
                        val mount = mounts.getValue(w.index)
                        val restCenter = centers.getValue(w.index)
                        val m = w.massKg + if (w.isSuspended) perRoad else 0.0
                        if (!w.isSuspended) fixedGuideKg += m
                        val radius = w.radius + compiled.belt.thicknessM + if (w.isSuspended) config.wheelContactExtraRadiusM else 0.0
                        val prop = TrackedMassProperties.cylinder(w.bone, m, radius, config.contactHalfWidthM, w.axleDirection)
                        val joint = if (mount.kind == WheelMountKind.PRISMATIC) MultiBodyDefinition.Joint.PRISMATIC else MultiBodyDefinition.Joint.FIXED
                        val linkIdx = links.size
                        links += MultiBodyDefinition.Link(
                            MultiBodyDefinition.Material(prop.massKg, prop.inertiaKgM2.toArticulation()),
                            joint, -1, Rotation3d.IDENTITY, mount.axis.toArticulation(),
                            restCenter.toArticulation(), Vector3d.ZERO, true,
                        )
                        wheelRadii += radius
                        if (w.isSuspended) {
                            if (roadMounts.isEmpty()) {
                                sampleWheelRestY = restCenter.y
                                sampleWheelRadius = radius
                            }
                            roadLinks += linkIdx
                            roadMounts += mount
                        }
                    }
                }
                val baseMass = spec.sprungAssemblyMassKg + hullBeltKg
                val inverse = PhysicsRigidBody(hullShape, baseMass.toFloat()).getInverseInertiaLocal(null)
                val baseMat = MultiBodyDefinition.Material(baseMass, Vector3d(1.0 / inverse.x, 1.0 / inverse.y, 1.0 / inverse.z))
                val tree = MultiBodyDefinition(baseMat, false, false, links).create(0.02, 0.04)
                val spawnBaseY = -(sampleWheelRestY - sampleWheelRadius) + 0.005
                MultiBodyInitialState.initialize(
                    tree, Vector3d(xOffset, spawnBaseY, zOffset), Rotation3d.IDENTITY,
                    Vector3d.ZERO, Vector3d.ZERO, DoubleArray(tree.countPositionVariables()), DoubleArray(tree.countDofs()),
                )
                tree.addBaseCollider(hullShape).apply { friction = 0.6f; restitution = 0f }
                for (i in links.indices) {
                    val col = tree.getLink(i).addCollider(AnimatedBeltRuntime.wheelPrismShape(wheelRadii[i], config.contactHalfWidthM, config.colliderSides))
                    col.friction = spec.drivetrain.friction.toFloat()
                    col.restitution = 0f
                    wheelColliders += col.nativeId()
                }
                space.addMultiBody(tree)
                queries += MultiBodyQueries(space, tree)
                val sprungScale = (spec.sprungAssemblyMassKg + hullBeltKg + fixedGuideKg) / spec.stationMassTotal
                for (i in roadLinks.indices) {
                    val mount = roadMounts[i]
                    val row = checkNotNull(mount.springRow)
                    val k = row.stiffnessNPerM.toDouble() * sprungScale
                    val d = TrackedSuspensionSprings.jointDamping(row).toDouble() * sprungScale
                    val fMax = row.maxForceN.toDouble() * sprungScale
                    attachments += MultiBodyAttachment.suspension(space, tree, roadLinks[i], k, d, -row.staticSagM.toDouble(), fMax)
                    attachments += MultiBodyAttachment.prismaticLimit(space, tree, roadLinks[i], -mount.limitDownM, mount.limitUpM, fMax * dt)
                }
            }

            val flags = StepFlag.contactProcessed or StepFlag.contactConceived
            repeat(120) {
                MultiBodySteps.stepLevel(space, flags)
            }

            val displacements = DoubleArray(8) { i ->
                val p = queries[i].kinematics().position(-1)
                assertTrue(p.x().isFinite() && p.y().isFinite() && p.z().isFinite(), "车辆 $i 位姿出现非有限值: $p")
                assertTrue(p.y() in 0.4..1.8, "车辆 $i 高度异常: y=${p.y()}")
                p.z() - initialZ[i]
            }
            val minDisp = displacements.min()
            val maxDisp = displacements.max()
            assertTrue(minDisp > 5.0, "8 辆并发坦克应稳健前进 >5m，实测 minDisp=$minDisp, all=${displacements.contentToString()}")
            assertTrue(
                maxDisp - minDisp < 0.05,
                "8 个相同独立岛在多线程求解下必须高度一致（无数据竞争串扰），实测 spread=${maxDisp - minDisp}, all=${displacements.contentToString()}",
            )
        } finally {
            attachments.forEach { it.close() }
            queries.forEach { it.close() }
            space.destroy()
        }
    }

    @Test
    fun parkedMultiBodyEntersNativeSleepAndWakesImmediatelyOnImpulse() {
        val spec = compile99A()
        val config = checkNotNull(spec.animatedBelt)
        val space = MultiBodySpace(Vector3f(-100f, -100f, -100f), Vector3f(100f, 100f, 100f), PhysicsSpace.BroadphaseType.DBVT)
        try {
            space.solverInfo.setNumIterations(20)
            space.setGravity(Vector3f(0f, -9.81f, 0f))
            val ground = PhysicsRigidBody(ExactBoxShape(Vector3d(100.0, 2.0, 100.0)), 0f).apply {
                setPhysicsLocationDp(Vec3d(0.0, -2.0, 0.0))
                friction = 0.9f
            }
            space.addCollisionObject(ground)
            val box = BoxCollisionShape(Vector3f(1.6f, 0.6f, 3.2f))
            val inv = PhysicsRigidBody(box, 55_000f).getInverseInertiaLocal(null)
            val mat = MultiBodyDefinition.Material(55_000.0, Vector3d(1.0 / inv.x, 1.0 / inv.y, 1.0 / inv.z))
            val tree = MultiBodyDefinition(mat, false, true, emptyList()).create(0.02, 0.04)
            MultiBodyInitialState.initialize(tree, Vector3d(0.0, 0.61, 0.0), Rotation3d.IDENTITY, Vector3d.ZERO, Vector3d.ZERO, DoubleArray(0), DoubleArray(0))
            tree.addBaseCollider(box).apply { friction = 0.9f; restitution = 0f }
            space.addMultiBody(tree)
            MultiBodyQueries(space, tree).use { q ->
                val flags = StepFlag.contactProcessed or StepFlag.contactConceived
                var sleptAt = -1
                for (step in 1..240) {
                    MultiBodySteps.stepLevel(space, flags)
                    if (q.isSleeping()) {
                        sleptAt = step
                        break
                    }
                }
                assertTrue(sleptAt > 0, "静止放置的多体应在 4 秒内进入原生休眠，实际 sleptAt=$sleptAt")
                assertTrue(q.isSleeping())

                // 施加外部冲量或调用 wakeUp() 后必须立即唤醒并移动
                val zBefore = q.kinematics().position(-1).z()
                MultiBodyAttachment.applyPointImpulse(space, tree, -1, Vector3d(0.0, 0.0, 220_000.0), q.kinematics().position(-1))
                assertTrue(!q.isSleeping(), "施加外部冲量后必须立刻唤醒")
                repeat(30) { MultiBodySteps.stepLevel(space, flags) }
                val zAfter = q.kinematics().position(-1).z()
                assertTrue(zAfter - zBefore > 0.3, "唤醒后必须产生真实前进位移，delta=${zAfter - zBefore}")
            }
            space.removeMultiBody(tree)
        } finally {
            space.destroy()
        }
    }
}
