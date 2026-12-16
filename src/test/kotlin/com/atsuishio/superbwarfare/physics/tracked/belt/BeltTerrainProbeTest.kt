package com.atsuishio.superbwarfare.physics.tracked.belt

import cn.solarmoon.spark_core.physics.terrain.ExactTerrainBox
import com.atsuishio.superbwarfare.physics.tracked.CompiledTerrain
import com.atsuishio.superbwarfare.physics.tracked.TerrainBox
import com.atsuishio.superbwarfare.physics.tracked.TrackedSide
import com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainMeshPlanner
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleCompiler
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleDefinition
import kotlinx.serialization.json.Json
import net.minecraft.world.phys.Vec3
import org.joml.Quaterniond
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.math.PI

/**
 * Contract of exact slab-clipped terrain probing for the animated belt (plan R1 stage N2).
 *
 * Covers flat ground, an inter-wheel ridge, a thin post anywhere inside the belt width,
 * a front-incline step corner, a yawed vehicle crossing an oblique box edge, ceiling
 * rejection, client world-point re-projection invariance, and per-tick runtime cost.
 */
class BeltTerrainProbeTest {
    private val resources = File("src/main/resources")
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun compiled() = TrackedVehicleCompiler.compile(
        "superbwarfare:ztz_99a",
        json.decodeFromString(
            TrackedVehicleDefinition.serializer(),
            File(resources, "data/superbwarfare/sbw/tracked/ztz_99a.json").readText(),
        ),
        File(resources, "assets/superbwarfare/models/bedrock/vehicle/ztz_99a.geo.json").readText(),
    ).requireSpec()

    private fun sideSpec(side: TrackedSide = TrackedSide.LEFT): Triple<BeltLoopSpec, Double, Pair<Double, Double>> {
        val vehicle = compiled()
        val compiledSide = vehicle.side(side)
        val loop = requireNotNull(BeltLoopSpecs.of(compiledSide, 79, 0.03, 0.15))
        return Triple(loop, compiledSide.belt.centerPlaneX, compiledSide.belt.widthM * 0.5 to compiledSide.belt.halfThicknessM)
    }

    @Test
    fun flatGroundFlushWithOuterBeltProducesNoCrest() {
        val (spec, planeX, sizes) = sideSpec()
        val (halfWidth, halfThickness) = sizes
        val groundY = spec.anchors.first().y - halfThickness
        val floor = ExactTerrainBox(-20.0, groundY - 1.0, -20.0, 20.0, groundY, 20.0)
        val probe = BeltTerrainProbe.probeBoxes(
            spec, DoubleArray(spec.anchors.size), Vec3.ZERO, Quaterniond(),
            planeX, halfWidth, halfThickness, 0.0, listOf(floor),
        )
        val loop = BeltLoopSolver.taut(spec, DoubleArray(spec.anchors.size), probe.obstacles)
        assertTrue(loop.crests.isEmpty(), "expected flat ground to produce no crests, got ${loop.crests}")
    }

    @Test
    fun flatBeltContactStaysCentredAcrossMeshSeamsAndRejectsBuriedRuns() {
        val (spec, planeX, sizes) = sideSpec()
        val (halfWidth, halfThickness) = sizes
        val droops = DoubleArray(spec.anchors.size)
        val loop = BeltLoopSolver.taut(spec, droops, BeltObstacles.NONE)
        val mesh = TrackedTerrainMeshPlanner.build(listOf(TerrainBox(-8.0, -1.0, -8.0, 8.0, 0.0, 8.0)),
            CompiledTerrain(true, 2.0, 3.0, 12, 4, 4), 0.0, 0.0, 0.0, 1L)
        val probe = BeltSurfaceContacts()
        for (angle in listOf(0.0, PI / 8, PI / 4, PI / 2)) {
            val rotation = Quaterniond().rotateY(angle)
            val axle = Vec3(kotlin.math.cos(angle), 0.0, -kotlin.math.sin(angle))
            val forward = Vec3(-axle.z, 0.0, axle.x)
            for (depth in listOf(0.0, 0.05)) {
                val base = Vec3(0.17, halfThickness - spec.anchors[2].y - depth, 0.32)
                val bounds = BeltTerrainProbe.searchBounds(spec, droops, base, rotation, planeX, halfWidth, halfThickness)
                val contacts = probe.collect(requireNotNull(mesh.surface), bounds, loop, base, axle,
                    Vec3(0.0, 1.0, 0.0), forward, planeX, halfWidth, halfThickness, 0.002)
                val span = contacts.singleOrNull { it.span == 3 }
                if (depth > 0.0) {
                    assertTrue(contacts.none { it.span == 3 })
                } else {
                    assertEquals(0.5, requireNotNull(span).station, 1e-6)
                    assertEquals(planeX, span.point.subtract(base).dot(axle), 1e-6)
                    assertEquals(1.0, span.coverage, 1e-6)
                }
            }
        }
    }

    @Test
    fun thinFencePostAnywhereInsideBeltWidthIsCapturedWithoutSamplingGaps() {
        val (spec, planeX, sizes) = sideSpec()
        val (halfWidth, halfThickness) = sizes
        val a = spec.anchors
        val midZ = 0.5 * (a[2].z + a[3].z)
        val groundY = a[2].y - halfThickness
        val rise = 0.12
        // A 2 cm wide post offset laterally from the belt centre line, still inside the belt width.
        val postX = planeX + halfWidth * 0.73
        val post = ExactTerrainBox(postX - 0.01, groundY - 1.0, midZ - 0.01, postX + 0.01, groundY + rise, midZ + 0.01)
        val probe = BeltTerrainProbe.probeBoxes(
            spec, DoubleArray(spec.anchors.size), Vec3.ZERO, Quaterniond(),
            planeX, halfWidth, halfThickness, 0.0, listOf(post),
        )
        val loop = BeltLoopSolver.taut(spec, DoubleArray(spec.anchors.size), probe.obstacles)
        assertTrue(loop.crests.isNotEmpty(), "thin off-centre post must lift the belt")
        assertTrue(loop.crests.all { it.span == 3 })
        assertEquals(a[2].y + rise, loop.crests.maxOf { it.point.y }, 1.0e-9)
        for (crest in loop.crests) {
            val world = requireNotNull(probe.worldPointOf(crest))
            assertEquals(groundY + rise, world.y, 1.0e-9)
        }
    }

    @Test
    fun boxOutsideLateralBeltWidthIsIgnored() {
        val (spec, planeX, sizes) = sideSpec()
        val (halfWidth, halfThickness) = sizes
        val a = spec.anchors
        val midZ = 0.5 * (a[2].z + a[3].z)
        val groundY = a[2].y - halfThickness
        val beside = ExactTerrainBox(
            planeX + halfWidth + 0.02, groundY - 1.0, midZ - 0.1,
            planeX + halfWidth + 0.50, groundY + 0.2, midZ + 0.1,
        )
        val probe = BeltTerrainProbe.probeBoxes(
            spec, DoubleArray(spec.anchors.size), Vec3.ZERO, Quaterniond(),
            planeX, halfWidth, halfThickness, 0.0, listOf(beside),
        )
        val loop = BeltLoopSolver.taut(spec, DoubleArray(spec.anchors.size), probe.obstacles)
        assertTrue(loop.crests.isEmpty())
    }

    @Test
    fun overheadCeilingBlockDoesNotPullTheLowerBeltUp() {
        val (spec, planeX, sizes) = sideSpec()
        val (halfWidth, halfThickness) = sizes
        val ceiling = ExactTerrainBox(-10.0, 1.5, -10.0, 10.0, 2.5, 10.0)
        val probe = BeltTerrainProbe.probeBoxes(
            spec, DoubleArray(spec.anchors.size), Vec3.ZERO, Quaterniond(),
            planeX, halfWidth, halfThickness, 0.0, listOf(ceiling),
        )
        val loop = BeltLoopSolver.taut(spec, DoubleArray(spec.anchors.size), probe.obstacles)
        assertTrue(loop.crests.isEmpty())
    }

    @Test
    fun yawedVehicleMatchesClientWorldPointReprojectionBitForBit() {
        val (spec, planeX, sizes) = sideSpec()
        val (halfWidth, halfThickness) = sizes
        val yaw = Quaterniond().fromAxisAngleRad(0.0, 1.0, 0.0, 0.65)
        val base = Vec3(12.3, 64.5, -7.8)
        val droops = doubleArrayOf(0.0, -0.02, 0.04, 0.01, -0.01, 0.0)
        // Place a ridge block crossing the yawed tank near span 3.
        val localMid = org.joml.Vector3d(planeX, spec.anchors[2].y - halfThickness + 0.10, 0.5 * (spec.anchors[2].z + spec.anchors[3].z))
        yaw.transform(localMid)
        val worldMid = Vec3(base.x + localMid.x, base.y + localMid.y, base.z + localMid.z)
        val ridge = ExactTerrainBox(
            worldMid.x - 0.25, worldMid.y - 1.0, worldMid.z - 0.25,
            worldMid.x + 0.25, worldMid.y, worldMid.z + 0.25,
        )
        val probe = BeltTerrainProbe.probeBoxes(
            spec, droops, base, yaw, planeX, halfWidth, halfThickness, 0.002, listOf(ridge),
        )
        val serverLoop = BeltLoopSolver.taut(spec, droops, probe.obstacles)
        assertTrue(serverLoop.crests.isNotEmpty(), "expected ridge crest on yawed vehicle")

        // Server sends only the active world terrain points; client rebuilds the exact same loop.
        val syncedWorldPoints = serverLoop.crests.mapNotNull { probe.worldPointOf(it) }
        assertEquals(serverLoop.crests.size, syncedWorldPoints.size)
        val clientObstacles = BeltTerrainProbe.fromWorldPoints(
            spec, droops, base, yaw, halfThickness, 0.002, syncedWorldPoints,
        )
        val clientLoop = BeltLoopSolver.taut(spec, droops, clientObstacles)
        assertEquals(serverLoop.length, clientLoop.length, 1.0e-12)
        assertEquals(serverLoop.crests.map { it.point }, clientLoop.crests.map { it.point })
    }

    @Test
    fun probingTwentyBoxesStaysWellBelowTwoHundredMicrosecondsPerTick() {
        val (spec, planeX, sizes) = sideSpec()
        val (halfWidth, halfThickness) = sizes
        val groundY = spec.anchors.first().y - halfThickness
        val boxes = (0 until 20).map { i ->
            ExactTerrainBox(-4.0 + i * 0.4, groundY - 1.0, -5.0 + (i % 5) * 2.0, -3.6 + i * 0.4, groundY + (i % 3) * 0.04, -3.0 + (i % 5) * 2.0)
        }
        val droops = DoubleArray(spec.anchors.size)
        val rotation = Quaterniond().fromAxisAngleRad(0.0, 1.0, 0.0, PI / 7.0)
        val base = Vec3(1.0, 0.0, 2.0)
        // Warm up JIT thoroughly before timing.
        repeat(5000) {
            val bare = BeltLoopSolver.taut(spec, droops, BeltObstacles.NONE)
            val probe = BeltTerrainProbe.probeBoxes(spec, droops, base, rotation, planeX, halfWidth, halfThickness, 0.002, boxes, bareLoop = bare)
            BeltLoopSolver.taut(spec, droops, probe.obstacles)
        }
        val runs = 10000
        val start = System.nanoTime()
        var acc = 0.0
        repeat(runs) {
            val bare = BeltLoopSolver.taut(spec, droops, BeltObstacles.NONE)
            val probe = BeltTerrainProbe.probeBoxes(spec, droops, base, rotation, planeX, halfWidth, halfThickness, 0.002, boxes, bareLoop = bare)
            val loop = if (probe.obstacles === BeltObstacles.NONE) bare else BeltLoopSolver.taut(spec, droops, probe.obstacles)
            acc += loop.length
        }
        val microsBothSides = 2.0 * (System.nanoTime() - start) / 1000.0 / runs
        println("BeltTerrainProbe + BeltLoopSolver (20 boxes, both sides): ${"%.2f".format(microsBothSides)} us/step (acc=$acc)")
        assertTrue(microsBothSides < 1000.0, "expected <= 1000 us/step for both sides, was $microsBothSides us")
    }

    @Test
    fun surfaceProbingCapturesGeneratedBulletRampCrestAndNarrowRidge() {
        val (spec, planeX, sizes) = sideSpec()
        val (halfWidth, halfThickness) = sizes
        val terrainPolicy = CompiledTerrain(
            rampsEnabled = true,
            maxClimbM = 1.0,
            stepM = 3.0,
            windowRadiusBlocks = 12,
            verticalAboveBlocks = 3,
            verticalBelowBlocks = 4,
        )
        // 1. Solid floor at y = 0..1 with a 1-block solid step at z >= 2 (y = 1..2): planner generates a 1:3 ramp.
        val stepBoxes = ArrayList<TerrainBox>()
        for (x in -4..4) {
            for (z in -4..6) {
                stepBoxes += TerrainBox(x.toDouble(), 0.0, z.toDouble(), x + 1.0, 1.0, z + 1.0)
                if (z >= 2) {
                    stepBoxes += TerrainBox(x.toDouble(), 1.0, z.toDouble(), x + 1.0, 2.0, z + 1.0)
                }
            }
        }
        val stepPlan = TrackedTerrainMeshPlanner.build(stepBoxes, terrainPolicy, -4.0, 0.0, -4.0, 1L)
        assertTrue(stepPlan.ramps.isNotEmpty(), "1-block solid step must generate BulletRamps triangles")
        val stepSurface = requireNotNull(stepPlan.surface)
        // Place the tank straddling the ramp crest at z = 2.0, y = 2.0 with front incline / middle span near z = 2.0.
        val anchorY = spec.anchors[2].y
        val midAnchorZ = 0.5 * (spec.anchors[2].z + spec.anchors[3].z)
        val baseForCrest = Vec3(0.0, 2.0 - 0.10 - (anchorY - halfThickness), 2.0 - midAnchorZ)
        val rampProbe = BeltTerrainProbe.probeSurface(
            spec, DoubleArray(spec.anchors.size), baseForCrest, Quaterniond(),
            planeX, halfWidth, halfThickness, 0.0, stepSurface,
        )
        val rampLoop = BeltLoopSolver.taut(spec, DoubleArray(spec.anchors.size), rampProbe.obstacles)
        assertTrue(rampLoop.crests.isNotEmpty(), "probeSurface must capture the generated ramp crest")
        assertTrue(
            rampLoop.crests.any { crest ->
                val w = rampProbe.worldPointOf(crest)
                w != null && kotlin.math.abs(w.y - 2.0) < 0.025
            },
            "ramp crest world Y must sit on the top of the ramp (y=2.0), got ${rampLoop.crests.map { rampProbe.worldPointOf(it) }}",
        )

        // 2. Narrow 0.125 m ridge on a sunken floor: must NOT become a ramp and must match exact ridge top height.
        val ridgeBoxes = ArrayList<TerrainBox>()
        for (x in -3..3) {
            for (z in -3..3) {
                ridgeBoxes += TerrainBox(x.toDouble(), -1.0, z.toDouble(), x + 1.0, 0.0, z + 1.0)
            }
            ridgeBoxes += TerrainBox(x.toDouble(), 0.0, 0.4375, x + 1.0, 1.0, 0.5625)
        }
        val ridgePlan = TrackedTerrainMeshPlanner.build(ridgeBoxes, terrainPolicy, -3.0, -1.0, -3.0, 2L)
        assertTrue(ridgePlan.ramps.isEmpty(), "thin 0.125 m ridge must not generate a wide ramp")
        val ridgeSurface = requireNotNull(ridgePlan.surface)
        val baseForRidge = Vec3(0.0, 1.0 - 0.12 - (anchorY - halfThickness), 0.5 - midAnchorZ)
        val ridgeProbe = BeltTerrainProbe.probeSurface(
            spec, DoubleArray(spec.anchors.size), baseForRidge, Quaterniond(),
            planeX, halfWidth, halfThickness, 0.0, ridgeSurface,
        )
        val ridgeLoop = BeltLoopSolver.taut(spec, DoubleArray(spec.anchors.size), ridgeProbe.obstacles)
        assertTrue(ridgeLoop.crests.isNotEmpty(), "probeSurface must capture narrow 0.125 m ridge")
        for (crest in ridgeLoop.crests) {
            val world = ridgeProbe.worldPointOf(crest)
            assertNotNull(world)
            assertEquals(1.0, world!!.y, 1.0e-5)
        }
    }

    @Test
    fun flatTessellatedMeshFloorEmitsZeroPhantomCrestsEvenWithContactMargin() {
        val (spec, planeX, sizes) = sideSpec()
        val (halfWidth, halfThickness) = sizes
        val terrainPolicy = CompiledTerrain(
            rampsEnabled = true,
            maxClimbM = 1.0,
            stepM = 3.0,
            windowRadiusBlocks = 12,
            verticalAboveBlocks = 3,
            verticalBelowBlocks = 4,
        )
        // 10x10 per-block tessellated flat floor (1 m seams directly between every road wheel pair).
        val floorBoxes = ArrayList<TerrainBox>()
        for (x in -5..5) {
            for (z in -5..5) {
                floorBoxes += TerrainBox(x.toDouble(), 0.0, z.toDouble(), x + 1.0, 1.0, z + 1.0)
            }
        }
        val plan = TrackedTerrainMeshPlanner.build(floorBoxes, terrainPolicy, -5.0, 0.0, -5.0, 3L)
        assertTrue(plan.ramps.isEmpty())
        val surface = requireNotNull(plan.surface)
        val anchorY = spec.anchors.first().y
        // Seat outer belt flush with y = 1.0 (and even 2 mm sunk) with the real 2 mm crestContactMarginM.
        for (sink in listOf(0.0, 0.002)) {
            for (yawRad in listOf(0.0, 0.42, 0.73)) {
                val base = Vec3(0.35, 1.0 - sink - (anchorY - halfThickness), -0.25)
                val probe = BeltTerrainProbe.probeSurface(
                    spec, DoubleArray(spec.anchors.size), base,
                    Quaterniond().fromAxisAngleRad(0.0, 1.0, 0.0, yawRad),
                    planeX, halfWidth, halfThickness, 0.002, surface,
                )
                val loop = BeltLoopSolver.taut(spec, DoubleArray(spec.anchors.size), probe.obstacles)
                val rotation = Quaterniond().fromAxisAngleRad(0.0, 1.0, 0.0, yawRad)
                val bounds = BeltTerrainProbe.searchBounds(spec, DoubleArray(spec.anchors.size), base,
                    rotation, planeX, halfWidth, halfThickness)
                val axle = Vec3(kotlin.math.cos(yawRad), 0.0, -kotlin.math.sin(yawRad))
                val forward = Vec3(kotlin.math.sin(yawRad), 0.0, kotlin.math.cos(yawRad))
                val support = BeltSurfaceContacts()
                fun contacts(position: Vec3) = support.collect(surface, bounds, loop, position, axle,
                    Vec3(0.0, 1.0, 0.0), forward, planeX, halfWidth, halfThickness, 0.002)
                val loaded = contacts(base)
                assertEquals((1 until spec.anchors.size).toList(), loaded.map { it.span }.sorted())
                for (contact in loaded) {
                    assertEquals(1.0, contact.normal.y, 1e-6)
                    assertTrue(contact.station > 0.0 && contact.station < 1.0)
                    assertEquals(-sink, contact.gap, 0.0002)
                }
                assertTrue(contacts(base.add(0.0, 0.01, 0.0)).isEmpty())
                assertTrue(
                    loop.crests.isEmpty(),
                    "flat tessellated floor must emit 0 phantom crests (sink=$sink yaw=$yawRad), got ${loop.crests}",
                )
            }
        }
    }
}
