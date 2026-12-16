package com.atsuishio.superbwarfare.physics.tracked

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import com.jme3.math.Vector3f
import net.minecraft.world.phys.Vec3

/**
 * Pure geometry contract for the tracked terrain mesh.
 *
 * These cases deliberately use detached boxes. No Level and no Bullet object
 * is created: the planner must prove the ramp/wall decision before the runtime
 * is allowed to install anything.
 */
class TrackedTerrainMeshPlannerTest {

    private val terrain = CompiledTerrain(
        rampsEnabled = true,
        maxClimbM = 1.0,
        stepM = 1.0,
        windowRadiusBlocks = 8,
        verticalAboveBlocks = 6,
        verticalBelowBlocks = 8,
    )

    private fun box(x0: Int, y0: Int, z0: Int, x1: Int, y1: Int, z1: Int) =
        TerrainBox(x0.toDouble(), y0.toDouble(), z0.toDouble(), x1.toDouble(), y1.toDouble(), z1.toDouble())

    private fun floorAndStep(highBlocks: Int = 1, stepBlocks: Int = 1): List<TerrainBox> {
        val boxes = ArrayList<TerrainBox>()
        // Low flat run: two one-metre cells.
        for (x in 0..2) boxes += box(x, 0, 0, x + 1, 1, 2)
        // Raised cell, its top proving a one-block (or taller) rise.
        for (x in 3..3 + stepBlocks - 1) boxes += box(x, 0, 0, x + 1, 1 + highBlocks, 2)
        return boxes
    }

    @Test
    fun oneBlockRiseProducesAFixedLengthRamp() {
        val plan = TrackedTerrainMeshPlanner.build(
            boxes = floorAndStep(),
            terrain = terrain,
            originX = 0.0,
            originY = 0.0,
            originZ = 0.0,
            contentHash = 1L,
        )
        val ramp = plan.ramps.single()
        assertEquals(RampDirection.EAST, ramp.direction)
        assertEquals(1.0, ramp.riseM, 1.0e-6)
        assertEquals(1.0, ramp.runM, 1.0e-6)
        assertEquals(2.0, ramp.lowX, 1.0e-6)
        assertEquals(3.0, ramp.highX, 1.0e-6)
        assertTrue(plan.triangleCount > 0)
        assertTrue(plan.wallQuadCount > 0, "the non-ramp vertical faces must remain walls")
    }

    @Test
    fun twoBlockWallIsNotTurnedIntoARamp() {
        val plan = TrackedTerrainMeshPlanner.build(
            boxes = floorAndStep(highBlocks = 2),
            terrain = terrain,
            originX = 0.0,
            originY = 0.0,
            originZ = 0.0,
            contentHash = 2L,
        )
        assertTrue(plan.ramps.isEmpty())
        assertTrue(plan.wallQuadCount > 0)
    }

    @Test
    fun consecutiveOneBlockStairsGetOneRampPerRise() {
        val boxes = ArrayList<TerrainBox>()
        for (x in 0..2) boxes += box(x, 0, 0, x + 1, 1, 2)
        for (x in 3..5) boxes += box(x, 0, 0, x + 1, 1 + (x - 2), 2)
        val plan = TrackedTerrainMeshPlanner.build(
            boxes = boxes,
            terrain = terrain,
            originX = 0.0,
            originY = 0.0,
            originZ = 0.0,
            contentHash = 3L,
        )
        assertEquals(3, plan.ramps.size)
        assertEquals(listOf(1.0, 1.0, 1.0), plan.ramps.map { it.riseM })
        assertEquals(listOf(2.0, 3.0, 4.0), plan.ramps.map { it.lowX })
        assertEquals(listOf(3.0, 4.0, 5.0), plan.ramps.map { it.highX })
    }

    @Test
    fun aShortApproachUsesTheCoveredLengthInsteadOfSpanningAir() {
        val terrain = terrain.copy(stepM = 3.0)
        // Only one metre of low surface exists. The authored 3 m step must not
        // be required, and the triangle must not be extended into air.
        val shortRun = listOf(
            box(2, 0, 0, 3, 1, 2),
            box(3, 0, 0, 4, 2, 2),
        )
        val plan = TrackedTerrainMeshPlanner.build(
            boxes = shortRun,
            terrain = terrain,
            originX = 0.0,
            originY = 0.0,
            originZ = 0.0,
            contentHash = 4L,
        )
        val ramp = plan.ramps.single()
        assertEquals(1.0, ramp.runM, 1.0e-6)
        assertEquals(2.0, ramp.lowX, 1.0e-6)
        assertEquals(3.0, ramp.highX, 1.0e-6)
        assertTrue(plan.wallQuadCount > 0)
    }

    @Test
    fun aThreeMetreStepStillRampsEveryOneBlockStair() {
        val boxes = ArrayList<TerrainBox>()
        for (x in 0..5) boxes += box(x, 0, 0, x + 1, 1 + x, 1)
        val plan = TrackedTerrainMeshPlanner.build(
            boxes = boxes,
            terrain = terrain.copy(stepM = 3.0),
            originX = 0.0,
            originY = 0.0,
            originZ = 0.0,
            contentHash = 41L,
        )
        assertEquals(5, plan.ramps.size, "each one-block tread needs its own ramp, not a red wall: ${plan.ramps}")
        assertTrue(plan.ramps.all { it.runM == 1.0 && it.riseM == 1.0 })
    }

    @Test
    fun disabledRampsStillProduceATerrainMeshWithVerticalRises() {
        val plan = TrackedTerrainMeshPlanner.build(
            boxes = floorAndStep(),
            terrain = terrain.copy(rampsEnabled = false),
            originX = 0.0,
            originY = 0.0,
            originZ = 0.0,
            contentHash = 5L,
        )
        assertTrue(plan.ramps.isEmpty())
        assertTrue(plan.triangleCount > 0)
        assertTrue(plan.wallQuadCount > 0)
    }

    @Test
    fun aFlatFloorHasNoRamps() {
        val boxes = ArrayList<TerrainBox>()
        for (x in -6..6) for (z in -6..6) boxes += box(x, 0, z, x + 1, 1, z + 1)
        val plan = TrackedTerrainMeshPlanner.build(
            boxes = boxes,
            terrain = terrain,
            originX = -6.0,
            originY = 0.0,
            originZ = -6.0,
            contentHash = 7L,
        )
        assertTrue(plan.ramps.isEmpty(), "a flat floor must never generate ramps: ${plan.ramps}")
        assertTrue(plan.triangleCount > 0)
    }

    @Test
    fun aPitDoesNotInventAGroundSurface() {
        val boxes = ArrayList<TerrainBox>()
        for (x in 0..2) boxes += box(x, 0, 0, x + 1, 1, 2)
        // No high cell and no fill: this is known air, not a guessed floor.
        val plan = TrackedTerrainMeshPlanner.build(
            boxes = boxes,
            terrain = terrain,
            originX = 0.0,
            originY = 0.0,
            originZ = 0.0,
            contentHash = 6L,
        )
        assertTrue(plan.ramps.isEmpty())
        assertTrue(plan.triangleCount > 0)
    }

    private fun hasVerticalQuadAtX(plan: TerrainMeshPlan, x: Double, normalX: Double): Boolean {
        val localX = (x - plan.originX).toFloat()
        for (base in plan.indices.indices step 6) {
            val points = (0..3).map { vertex ->
                val index = when (vertex) {
                    0 -> plan.indices[base]
                    1 -> plan.indices[base + 1]
                    2 -> plan.indices[base + 2]
                    else -> plan.indices[base + 5]
                }
                Vector3f(
                    plan.vertices[index * 3],
                    plan.vertices[index * 3 + 1],
                    plan.vertices[index * 3 + 2],
                )
            }
            if (points.all { kotlin.math.abs(it.x - localX) < 1.0e-4f } &&
                points.map { it.z }.distinct().size > 1 &&
                points.map { it.y }.distinct().size > 1
            ) {
                val normal = points[1].subtract(points[0]).cross(points[2].subtract(points[0]))
                if (normal.x * normalX > 0f) return true
            }
        }
        return false
    }

    @Test
    fun sameFacingCoplanarWallsDoNotOccludeEachOther() {
        val wall = box(0, 0, 0, 1, 2, 1)
        val duplicate = wall.copy()
        val plan = TrackedTerrainMeshPlanner.build(
            boxes = listOf(wall, duplicate), terrain = terrain,
            originX = 0.0, originY = 0.0, originZ = 0.0, contentHash = 8L,
        )
        assertTrue(hasVerticalQuadAtX(plan, 0.0, -1.0), "the outward-facing MIN-X wall must remain")
        assertTrue(hasVerticalQuadAtX(plan, 1.0, 1.0), "the outward-facing MAX-X wall must remain")
    }

    @Test
    fun oppositeFacingInternalWallsAreRemoved() {
        val left = box(0, 0, 0, 1, 2, 1)
        val right = box(1, 0, 0, 2, 2, 1)
        val plan = TrackedTerrainMeshPlanner.build(
            boxes = listOf(left, right), terrain = terrain,
            originX = 0.0, originY = 0.0, originZ = 0.0, contentHash = 9L,
        )
        assertFalse(hasVerticalQuadAtX(plan, 1.0, 1.0), "left MAX-X internal wall must be removed")
        assertFalse(hasVerticalQuadAtX(plan, 1.0, -1.0), "right MIN-X internal wall must be removed")
        assertTrue(hasVerticalQuadAtX(plan, 0.0, -1.0), "the exposed outside wall must remain")
    }

    @Test
    fun generatedRampTrianglesAreMarkedAndInclined() {
        val plan = TrackedTerrainMeshPlanner.build(
            boxes = floorAndStep(),
            terrain = terrain,
            originX = 0.0,
            originY = 0.0,
            originZ = 0.0,
            contentHash = 14L,
        )
        assertEquals(plan.indices.size / 3, plan.rampTriangles.size)
        assertTrue(plan.rampTriangles.any { it }, "the generated ramp must mark its own triangles")
        assertTrue(plan.rampTriangles.any { !it }, "block faces must stay unmarked")
        var inclined = false
        for (triangle in plan.rampTriangles.indices) {
            if (!plan.rampTriangles[triangle]) continue
            val ys = (0..2).map { vertex ->
                val index = plan.indices[triangle * 3 + vertex]
                plan.vertices[index * 3 + 1]
            }
            if (ys.max() - ys.min() > 0.2f) inclined = true
        }
        assertTrue(inclined, "a ramp triangle must use the real slope, not a flat stand-in")
        val mesh = TrackedTerrainDebugMesh.from("superbwarfare:ztz_99a", plan)
        assertFalse(mesh.vertices === plan.vertices, "the debug copy must not share the planner buffer")
        val selected = TrackedTerrainDebugSelection.of(mesh, 1.5, 1.0, 1.0)
        assertTrue(selected.triangleCount > 0)
        assertFalse(selected.truncated)
        assertTrue(
            (9 until selected.packed.size step TrackedTerrainDebugMesh.FLOATS_PER_TRIANGLE)
                .any { selected.packed[it] > 0.5f },
            "the debug selection must keep the ramp flag from the installed mesh",
        )
    }

    @Test
    fun aSmallYawDoesNotChangeTheRampHeadingBucket() {
        val straight = RampGate.forVehicle(0.0, 0.0, 0.0, 1.0, 2.0)
        val nudged = RampGate.forVehicle(0.0, 0.0, 0.05, 1.0, 2.0)
        assertEquals(straight.headingBucket, nudged.headingBucket)
        assertEquals(0.0, straight.forwardX, 1.0e-6)
        assertEquals(1.0, straight.forwardZ, 1.0e-6)
    }

    private fun forwardGate(x: Double, z: Double, lateral: Double = 1.25) = RampGate(
        originX = x,
        originZ = z,
        forwardX = 0.0,
        forwardZ = 1.0,
        lateralHalfWidthM = lateral,
    )

    @Test
    fun aSideRiseIsNotARampWhenTheNoseFacesForward() {
        val boxes = ArrayList<TerrainBox>()
        for (x in 0..4) for (z in 0..4) boxes += box(x, 0, z, x + 1, 1, z + 1)
        for (x in 1..3) boxes += box(x, 0, 4, x + 1, 2, 5)
        for (z in 1..3) boxes += box(5, 0, z, 6, 2, z + 1)
        val plan = TrackedTerrainMeshPlanner.build(
            boxes = boxes,
            terrain = terrain,
            originX = 0.0,
            originY = 0.0,
            originZ = 0.0,
            contentHash = 10L,
            rampGate = forwardGate(2.5, 2.5),
        )
        assertTrue(plan.ramps.isNotEmpty(), "the step in front of the nose must still ramp")
        assertTrue(plan.ramps.all { it.direction == RampDirection.SOUTH }, "side rises must stay walls: ${plan.ramps}")
        assertTrue(plan.wallQuadCount > 0, "the rejected side rise must remain a wall")
    }

    @Test
    fun aRiseBehindTheHullRampsWhenItClimbsAlongTheTail() {
        val boxes = ArrayList<TerrainBox>()
        for (x in 1..3) for (z in 0..5) boxes += box(x, 0, z, x + 1, 1, z + 1)
        for (x in 1..3) boxes += box(x, 0, 0, x + 1, 2, 1)
        val plan = TrackedTerrainMeshPlanner.build(
            boxes = boxes,
            terrain = terrain,
            originX = 0.0,
            originY = 0.0,
            originZ = 0.0,
            contentHash = 11L,
            rampGate = forwardGate(2.5, 4.5),
        )
        assertTrue(plan.ramps.isNotEmpty(), "a rise behind the hull must ramp: ${plan.ramps}")
        assertTrue(plan.ramps.all { it.direction == RampDirection.NORTH }, "the rear rise climbs toward the tail: ${plan.ramps}")
    }

    @Test
    fun noseAndTailRampsStayInsideTheTrackCorridor() {
        val gate = RampGate.forVehicle(0.0, 0.0, 0.0, 1.0, 2.0)
        assertTrue(gate.allows(RampDirection.SOUTH, 4.0, 0), "a rise ahead of the nose ramps")
        assertTrue(gate.allows(RampDirection.NORTH, -4.0, 0), "a rise behind the tail ramps")
        assertFalse(gate.allows(RampDirection.EAST, 4.0, 0), "a side climb stays a wall")
        assertFalse(gate.allows(RampDirection.SOUTH, 4.0, 5), "a longitudinal climb beside the tracks stays a wall")
    }

    @Test
    fun aPartialCellDoesNotInventARampOverAir() {
        val boxes = listOf(
            TerrainBox(2.0, 0.0, 0.0, 2.4, 1.0, 1.0),
            box(3, 0, 0, 4, 2, 1),
        )
        val plan = TrackedTerrainMeshPlanner.build(
            boxes = boxes,
            terrain = terrain,
            originX = 0.0,
            originY = 0.0,
            originZ = 0.0,
            contentHash = 12L,
        )
        assertTrue(plan.ramps.isEmpty(), "a stair that covers part of the approach must not span the rest: ${plan.ramps}")
        assertTrue(plan.wallQuadCount > 0, "the rise stays a wall when the approach is not covered")
    }

    @Test
    fun aLongRampSupportsTheMiddleWheelsBetweenRealEdges() {
        val boxes = ArrayList<TerrainBox>()
        for (x in 0..2) boxes += box(x, 0, 0, x + 1, 1, 1)
        boxes += box(3, 0, 0, 4, 2, 1)
        val plan = TrackedTerrainMeshPlanner.build(
            boxes = boxes,
            terrain = terrain.copy(stepM = 3.0),
            originX = 0.0,
            originY = 0.0,
            originZ = 0.0,
            contentHash = 13L,
        )
        val ramp = plan.ramps.single()
        assertEquals(RampDirection.EAST, ramp.direction)
        assertEquals(0.0, ramp.lowX, 1.0e-6)
        assertEquals(3.0, ramp.highX, 1.0e-6)
        var belowFloor = false
        var downward = false
        for (cursor in plan.indices.indices step 3) {
            val points = (0..2).map { vertex ->
                val index = plan.indices[cursor + vertex]
                Vector3f(
                    plan.vertices[index * 3],
                    plan.vertices[index * 3 + 1],
                    plan.vertices[index * 3 + 2],
                )
            }
            val normal = points[1].subtract(points[0]).cross(points[2].subtract(points[0]))
            if (!plan.rampTriangles[cursor / 3]) continue
            assertTrue(points.all { it.y == 1f && it.x == 0f || it.y == 2f && it.x == 3f })
            if (normal.y <= 0f) downward = true
            if (points.any { it.y < 0.99f }) belowFloor = true
        }
        val ray = TrackedTerrainSurface.of(plan).ray(Vector3f(1.5f, 2f, 0.5f), Vector3f(1.5f, 1f, 0.5f))
        assertEquals(0.5f, checkNotNull(ray), 0.0002f)
        assertFalse(belowFloor, "the ramp must not drop below the approach surface")
        assertFalse(downward, "the ramp normal must point up")
    }

    @Test
    fun aRiseUnderTheHullRampsAlongTheVehicleAxis() {
        val boxes = ArrayList<TerrainBox>()
        for (x in 1..3) for (z in 1..4) boxes += box(x, 0, z, x + 1, 1, z + 1)
        for (x in 1..3) boxes += box(x, 0, 2, x + 1, 2, 3)
        val plan = TrackedTerrainMeshPlanner.build(
            boxes = boxes,
            terrain = terrain,
            originX = 0.0,
            originY = 0.0,
            originZ = 0.0,
            contentHash = 15L,
            rampGate = forwardGate(2.5, 2.5),
        )
        assertTrue(plan.ramps.any { it.direction == RampDirection.SOUTH }, "a rise under the hull must ramp: ${plan.ramps}")
        assertTrue(
            plan.ramps.all { it.direction == RampDirection.SOUTH || it.direction == RampDirection.NORTH },
            "climbs under the hull stay on the vehicle axis: ${plan.ramps}",
        )
    }

    /**
     * Two ramps climbing toward each other across a narrow gap meet along a
     * continuous crease: the surface is the higher of the two everywhere, so
     * there is no hump in the middle and no wall left at either riser.
     */
    @Test
    fun crossingRampsJoinAlongTheUpperEnvelope() {
        val boxes = ArrayList<TerrainBox>()
        for (x in listOf(0, 2, 3, 5, 6)) boxes += box(x, 0, 0, x + 1, 1, 1)
        boxes += box(1, 0, 0, 2, 2, 1)
        boxes += box(4, 0, 0, 5, 2, 1)
        val plan = TrackedTerrainMeshPlanner.build(
            boxes = boxes,
            terrain = terrain.copy(stepM = 3.0),
            originX = 0.0,
            originY = 0.0,
            originZ = 0.0,
            contentHash = 16L,
        )
        val east = plan.ramps.filter { it.direction == RampDirection.EAST && it.highX in 3.5..4.5 }
        val west = plan.ramps.filter { it.direction == RampDirection.WEST && it.highX in 1.5..2.5 }
        assertTrue(east.isNotEmpty() && west.isNotEmpty(), "both climbs must remain: ${plan.ramps}")
        var x = 2.125
        while (x < 3.9) {
            val upper = maxOf(east.maxOf { rampHeight(it, x) }, west.maxOf { rampHeight(it, x) })
            val heights = rampTriangleHeights(plan, x, 0.5)
            assertTrue(heights.isNotEmpty(), "the overlap at x=$x must still have a surface")
            assertTrue(
                heights.all { kotlin.math.abs(it - upper) < 0.03 },
                "the surface must follow the upper envelope at x=$x: $heights upper=$upper",
            )
            x += 0.25
        }
        assertFalse(hasVerticalQuadAtX(plan, 2.0, 1.0), "the west riser is covered by its ramp")
        assertFalse(hasVerticalQuadAtX(plan, 4.0, -1.0), "the east riser is covered by its ramp")
    }

    /**
     * A raised block approached from two perpendicular sides gets one ramp per
     * face, and an elliptic cone in each outside corner joins them. Along the
     * cone's edges its height equals the adjacent strip, so the slope is
     * continuous all the way around the corner.
     */
    @Test
    fun perpendicularRampsAreJoinedAroundAnOutsideCorner() {
        val boxes = ArrayList<TerrainBox>()
        for (x in 0..7) for (z in 0..7) boxes += box(x, 0, z, x + 1, 1, z + 1)
        for (x in 3..4) for (z in 3..4) boxes += box(x, 1, z, x + 1, 2, z + 1)
        val plan = TrackedTerrainMeshPlanner.build(
            boxes = boxes,
            terrain = terrain.copy(stepM = 2.0),
            originX = 0.0,
            originY = 0.0,
            originZ = 0.0,
            contentHash = 21L,
        )
        assertEquals(4, plan.ramps.map { it.direction }.toSet().size, "all four faces ramp without a gate")
        assertEquals(4, plan.cornerPatchCount, "every outside corner is joined: ${plan.ramps}")
        // Walk around the north-west corner (3, 3) on a quarter circle of radius 1.
        val heights = (0..8).map { step ->
            val angle = Math.PI + step * Math.PI / 16.0
            val x = 3.0 + kotlin.math.cos(angle) * 0.999
            val z = 3.0 + kotlin.math.sin(angle) * 0.999
            val found = rampTriangleHeights(plan, x, z)
            assertTrue(found.isNotEmpty(), "corner surface missing at ($x, $z)")
            found.max()
        }
        for (height in heights) assertEquals(1.5, height, 0.05, "the corner cone keeps the slope height: $heights")
        // The cone meets the floor at its rim and the block top at the corner.
        assertTrue(rampTriangleHeights(plan, 2.99, 2.99).all { it > 1.95 })
    }

    @Test
    fun insideTurnSmoothlyCoversBothPerpendicularRisers() {
        val policy = terrain.copy(stepM = 2.0, runPerRise = 2.0, maxGrade = 2.0)
        val boxes = listOf(
            box(-4, -1, -4, 2, 0, 2),
            box(0, 0, -4, 2, 1, 2),
            box(-4, 0, 0, 0, 1, 2),
        )
        val mesh = TrackedTerrainMeshPlanner.build(boxes, policy, 0.0, 0.0, 0.0, 1L)
        // At the middle of both 2 m approaches each strip alone is only 0.5 m high.
        // The corner joins their outer edges to both 1 m high shoulders.
        // Traverse the final triangles on and off the diagonal. Each crossing must
        // see one plane up to the shoulder, including at the subdivision edges.
        for (ix in 1..15) for (iz in 1..15) {
            val x = -2.0 + ix / 8.0
            val z = -2.0 + iz / 8.0
            val expected = minOf(1.0, (x + z + 4.0) / 2.0)
            val hits = rampTriangleHeights(mesh, x, z)
            assertTrue(hits.isNotEmpty() && hits.all { kotlin.math.abs(it - expected) < 1e-5 },
                "at ($x, $z) expected $expected, found $hits")
        }
        for (i in 1..7) {
            val x = -i * 0.25
            val edge = rampTriangleHeights(mesh, x, -2.0)
            assertTrue(edge.isNotEmpty() && edge.all { kotlin.math.abs(it - (1.0 + x / 2.0)) < 1e-5 })
        }
    }

    @Test
    fun threeBlocksInAnLBridgeTheirShortInsideArmsInAllFourOrientations() {
        val policy = terrain.copy(stepM = 2.0, runPerRise = 2.0, maxGrade = 2.0)
        for (sx in listOf(-1, 1)) for (sz in listOf(-1, 1)) {
            val boxes = mutableListOf(box(-4, -1, -4, 4, 0, 4))
            for ((x, z) in listOf(0 to 0, -1 to 0, 0 to -1)) {
                val x0 = minOf(sx * x, sx * (x + 1))
                val z0 = minOf(sz * z, sz * (z + 1))
                boxes += box(x0, 0, z0, x0 + 1, 1, z0 + 1)
            }
            val mesh = TrackedTerrainMeshPlanner.build(boxes, policy, 0.0, 0.0, 0.0, 1L)
            for (ix in 1..7) for (iz in 1..7) {
                val x = -ix / 8.0
                val z = -iz / 8.0
                val expected = minOf(1.0, 1.5 + (x + z) / 2.0)
                val hits = rampTriangleHeights(mesh, x * sx, z * sz)
                assertTrue(hits.isNotEmpty() && hits.all { kotlin.math.abs(it - expected) < 1e-5 },
                    "orientation ($sx,$sz) at ($x,$z) expected $expected, found $hits")
            }
        }
    }

    @Test
    fun aStraightApproachConnectsTheInsideOfAnLAndCoversTheSideWall() {
        val policy = terrain.copy(stepM = 2.0, runPerRise = 2.0, maxGrade = 2.0)
        val floor = box(-6, -1, -10, 6, 0, 6)
        val insideCorner = listOf(box(0, 0, 0, 1, 1, 1), box(-1, 0, 0, 0, 1, 1), box(0, 0, -1, 1, 1, 0))
        val sideWall = box(-4, 0, -4, -3, 1, 1)
        for (yawX in listOf(0.0, -0.001, 0.001)) {
            val gate = RampGate.forVehicleMotion(
                windowOriginX = -1.0, windowOriginZ = -4.0,
                centerX = -1.0, centerZ = -7.0,
                forwardX = yawX, forwardZ = 1.0, velX = 0.0, velZ = 0.0,
                envelope = TerrainEnvelope(-1.0, 1.0, -1.0, 1.0, -2.0, 2.0),
                lateralHalfWidthM = 3.0, centerY = 1.0, up = Vec3(0.0, 1.0, 0.0),
            )
            val mesh = TrackedTerrainMeshPlanner.build(listOf(floor, sideWall) + insideCorner, policy,
                0.0, 0.0, 0.0, 1L, rampGate = gate)
            assertTrue(mesh.panels.isNotEmpty())
            val heights = rampTriangleHeights(mesh, -0.75, -0.75)
            assertTrue(heights.isNotEmpty() && heights.all { kotlin.math.abs(it - 0.75) < 1e-5 }, "$heights")
            assertTrue(rampTriangleHeights(mesh, -2.75, -2.5).any { it > 0.0 })
        }
    }

    @Test
    fun staggeredFrontsShareTheirSurfaceAcrossTheSideOfTheLeadingRamp() {
        val ground = box(-6, -1, -9, 6, 0, 6)
        val gate = RampGate.forVehicleMotion(0.0, 0.0, 0.0, -5.0, 0.0, 1.0, 0.0, 0.0,
            TerrainEnvelope(-0.75, 0.75, -0.5, 1.0, -1.0, 1.0), 3.0)
        for (grade in listOf(2.0, Double.POSITIVE_INFINITY)) {
            val policy = terrain.copy(stepM = 2.0, runPerRise = 2.0, maxGrade = grade)
            for (mirror in listOf(false, true)) {
                val leading = if (mirror) box(0, 0, 0, 2, 1, 4) else box(-2, 0, 0, 0, 1, 4)
                val trailing = if (mirror) box(-2, 0, 1, 0, 1, 4) else box(0, 0, 1, 2, 1, 4)
                val mesh = TrackedTerrainMeshPlanner.build(listOf(ground, leading, trailing), policy,
                    0.0, 0.0, 0.0, 1L, rampGate = gate)
                for (step in 1..15) {
                    val z = -2.0 + step / 8.0
                    val faceHeight = 1.0 + z / 2.0
                    for (x in listOf(-0.01, 0.01)) {
                        val hits = rampTriangleHeights(mesh, x, z)
                        assertTrue(hits.isNotEmpty() && hits.all { kotlin.math.abs(it - faceHeight) < 0.02 },
                            "staggered front, x=$x z=$z expected $faceHeight, found $hits")
                    }
                }
            }
        }
    }

    @Test
    fun boundedShallowOuterCornerClimbsEvenlyAroundAQuarterCircle() {
        val policy = terrain.copy(stepM = 2.0, runPerRise = 2.0, maxGrade = 2.0)
        val mesh = TrackedTerrainMeshPlanner.build(listOf(box(-4, -1, -4, 4, 0, 4), box(0, 0, 0, 2, 1, 2)),
            policy, 0.0, 0.0, 0.0, 1L)
        for (angle in 5..85 step 5) {
            val radians = Math.toRadians(angle.toDouble())
            val hits = rampTriangleHeights(mesh, -kotlin.math.cos(radians), -kotlin.math.sin(radians))
            assertTrue(hits.isNotEmpty() && hits.all { kotlin.math.abs(it - 0.5) < 0.025 }, "angle=$angle, heights=$hits")
        }
    }

    @Test
    fun motionCorridorAcceptsAnObliqueShoulderBeforeTheNextThirtyDegreeHeading() {
        val angle = Math.toRadians(17.0)
        val square = RampGate.forVehicleMotion(0.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0,
            TerrainEnvelope(-0.75, 0.75, -0.5, 1.0, -1.0, 1.0), 3.0)
        val turned = RampGate.forVehicleMotion(0.0, 0.0, 0.0, 0.0, kotlin.math.sin(angle), kotlin.math.cos(angle),
            0.0, 0.0, TerrainEnvelope(-0.75, 0.75, -0.5, 1.0, -1.0, 1.0), 3.0, square.headingBucket)
        assertFalse(square.allows(RampDirection.EAST, 1.0, 4))
        assertTrue(turned.allows(RampDirection.EAST, 1.0, 4))
    }

    @Test
    fun risingGradeJoinsTwoSupportedRunsWithoutExtendingEitherApproach() {
        val policy = terrain.copy(stepM = 2.0, runPerRise = 2.0)
        val boxes = listOf(box(-3, -1, 0, 0, 0, 1), box(0, -1, 0, 1, 1, 1), box(1, -1, 0, 2, 2, 1))
        val mesh = TrackedTerrainMeshPlanner.build(boxes, policy, 0.0, 0.0, 0.0, 1L)
        // Both runs must pass through the actual shared lip. The former
        // parabola required a floating knot 6.25 cm above this block.
        val heights = rampTriangleHeights(mesh, 0.0, 0.5)
        assertTrue(heights.isNotEmpty() && heights.all { kotlin.math.abs(it - 1.0) < 1e-5 }, "$heights")
        for (i in -8..8) {
            val x = i / 16.0
            val floor = maxOf(1.0 + x * 0.5, 1.0 + x)
            val chord = 1.125 + x * 0.75
            val hits = rampTriangleHeights(mesh, x, 0.5)
            assertTrue(hits.isNotEmpty() && hits.all { it in (floor - 1e-5)..(chord + 1e-5) }, "x=$x: $hits")
        }
    }

    /** A full 99A window (24 x 24 blocks, steps everywhere) must plan quickly off-thread. */
    @Test
    fun aFullWindowPlansInBoundedTime() {
        val random = java.util.Random(99)
        val boxes = ArrayList<TerrainBox>()
        for (x in -12 until 12) for (z in -12 until 12) {
            boxes += box(x, -3, z, x + 1, 0, z + 1)
            val extra = if (random.nextInt(4) == 0) 1 + random.nextInt(2) else 0
            for (level in 0 until extra) boxes += box(x, level, z, x + 1, level + 1, z + 1)
        }
        val policy = terrain.copy(stepM = 3.0)
        TrackedTerrainMeshPlanner.build(boxes, policy, -12.0, -3.0, -12.0, 1L)
        val started = System.nanoTime()
        val plan = TrackedTerrainMeshPlanner.build(boxes, policy, -12.0, -3.0, -12.0, 2L)
        val millis = (System.nanoTime() - started) / 1_000_000.0
        println("full window: boxes=${boxes.size} ramps=${plan.ramps.size} corners=${plan.cornerPatchCount} tris=${plan.triangleCount} ${"%.1f".format(millis)} ms")
        assertTrue(millis < 2_000.0, "planning took $millis ms")
    }

    /** Superflat-like ground: several solid layers under the whole window, plus a stone pad. */
    @Test
    fun solidLayersUnderTheWholeWindowPlanCheaply() {
        val boxes = ArrayList<TerrainBox>()
        for (x in -12 until 12) for (z in -12 until 12) for (y in -4 until 0) boxes += box(x, y, z, x + 1, y + 1, z + 1)
        for (x in -5..5) for (z in -10..10) boxes += box(x, 0, z, x + 1, 1, z + 1)
        val policy = terrain.copy(stepM = 3.0)
        TrackedTerrainMeshPlanner.build(boxes, policy, -12.0, -5.0, -12.0, 1L)
        val warm = System.nanoTime()
        val plan = TrackedTerrainMeshPlanner.build(boxes, policy, -12.0, -5.0, -12.0, 2L)
        val ms = (System.nanoTime() - warm) / 1_000_000.0
        println("solid layers: boxes=${boxes.size} tris=${plan.triangleCount} ramps=${plan.ramps.size} ${"%.1f".format(ms)} ms")
        assertTrue(ms < 150.0, "planning took $ms ms")
    }

    /** The GameTest layout: a small stone floor in void, with the 99A look-ahead policy. */
    @Test
    fun aSmallFloorInVoidPlansCheaply() {
        val boxes = ArrayList<TerrainBox>()
        for (x in -5..5) for (z in -10..10) boxes += box(x, 0, z, x + 1, 1, z + 1)
        val policy = terrain.copy(stepM = 3.0)
        val cold = System.nanoTime()
        TrackedTerrainMeshPlanner.build(boxes, policy, -12.0, -3.0, -12.0, 1L)
        val coldMs = (System.nanoTime() - cold) / 1_000_000.0
        val warm = System.nanoTime()
        repeat(20) { TrackedTerrainMeshPlanner.build(boxes, policy, -12.0, -3.0, -12.0, 2L) }
        val warmMs = (System.nanoTime() - warm) / 20_000_000.0
        println("small floor: boxes=${boxes.size} cold=${"%.1f".format(coldMs)} ms warm=${"%.1f".format(warmMs)} ms")
        assertTrue(warmMs < 200.0)
    }

    @Test
    fun anObliqueHeadingRampsBothAxesAndASquareHeadingOnlyOne() {
        val square = RampGate.forVehicle(0.0, 0.0, 0.0, 1.0, 50.0)
        assertTrue(square.allows(RampDirection.SOUTH, 4.0, 0))
        assertFalse(square.allows(RampDirection.EAST, 4.0, 0), "a rise beside the hull stays a wall")
        val oblique = RampGate.forVehicle(0.0, 0.0, kotlin.math.sin(Math.toRadians(30.0)), kotlin.math.cos(Math.toRadians(30.0)), 50.0)
        assertTrue(oblique.allows(RampDirection.SOUTH, 4.0, 0))
        assertTrue(oblique.allows(RampDirection.EAST, 4.0, 0), "60 degrees off the axis still ramps")
    }

    @Test
    fun theHeadingBucketHasHysteresis() {
        val bucket = RampGate.bucketOf(0.0, 1.0)
        val nearBoundary = Math.toRadians(90.0 - 17.0)
        val x = kotlin.math.cos(nearBoundary)
        val z = kotlin.math.sin(nearBoundary)
        assertTrue(RampGate.bucketOf(x, z) != bucket, "17 degrees off is past the plain boundary")
        assertEquals(bucket, RampGate.bucketWithHysteresis(x, z, bucket), "but inside the hysteresis band")
        val far = Math.toRadians(90.0 - 25.0)
        assertTrue(RampGate.bucketWithHysteresis(kotlin.math.cos(far), kotlin.math.sin(far), bucket) != bucket)
    }

    @Test
    fun aDeckRampStaysWhenItIsAnotherLayer() {
        val boxes = ArrayList<TerrainBox>()
        for (x in 0..3) boxes += box(x, 0, 0, x + 1, 1, 1)
        boxes += box(3, 0, 0, 4, 2, 1)
        for (x in 0..3) boxes += box(x, 5, 0, x + 1, 6, 1)
        boxes += box(3, 5, 0, 4, 7, 1)
        val plan = TrackedTerrainMeshPlanner.build(
            boxes = boxes,
            terrain = terrain,
            originX = 0.0,
            originY = 0.0,
            originZ = 0.0,
            contentHash = 17L,
        )
        assertTrue(plan.ramps.any { it.lowY < 2.0 }, "the ground ramp must remain: ${plan.ramps}")
        assertTrue(plan.ramps.any { it.lowY > 5.0 }, "the deck ramp is another layer and must remain: ${plan.ramps}")
    }

    @Test
    fun proportionalRunPerRiseGeneratesCompactNonIntegerRampsAndReducesAirLift() {
        val boxes = ArrayList<TerrainBox>()
        for (x in 0..4) for (z in 0..2) boxes += box(x, 0, z, x + 1, 1, z + 1)
        // 1-block step at x=4..5
        for (z in 0..2) boxes += box(4, 1, z, 5, 2, z + 1)

        val trackedPolicy = CompiledTerrain(true, 1.0, 2.0, 8, 8, 10, runPerRise = 0.90)
        val armoredPolicy = CompiledTerrain(true, 1.0, 2.0, 8, 8, 10, runPerRise = 1.05)
        val lightPolicy = CompiledTerrain(true, 1.0, 2.0, 8, 8, 10, runPerRise = 1.20)
        val legacyPolicy = CompiledTerrain(true, 1.0, 2.0, 8, 8, 10, runPerRise = null)

        val trackedPlan = TrackedTerrainMeshPlanner.build(boxes, trackedPolicy, 0.0, 0.0, 0.0, 101L)
        val armoredPlan = TrackedTerrainMeshPlanner.build(boxes, armoredPolicy, 0.0, 0.0, 0.0, 102L)
        val lightPlan = TrackedTerrainMeshPlanner.build(boxes, lightPolicy, 0.0, 0.0, 0.0, 103L)
        val legacyPlan = TrackedTerrainMeshPlanner.build(boxes, legacyPolicy, 0.0, 0.0, 0.0, 104L)

        assertEquals(0.90, trackedPlan.ramps.single().runM, 1.0e-6)
        assertEquals(1.05, armoredPlan.ramps.single().runM, 1.0e-6)
        assertEquals(1.20, lightPlan.ramps.single().runM, 1.0e-6)
        assertEquals(2.00, legacyPlan.ramps.single().runM, 1.0e-6)

        // 1.0 m in front of the wall (x = 3.0): legacy 2 m ramp already floats +0.50 m in the air,
        // while the compact 0.90 m tracked ramp leaves x = 3.0 completely clear at ground level.
        assertTrue(rampTriangleHeights(legacyPlan, 3.0, 1.5).any { it > 1.45 })
        assertTrue(rampTriangleHeights(trackedPlan, 3.0, 1.5).isEmpty(), "0.90 m ramp must not lift ground at 1.0 m from wall")

        // Half-slab (0.5 m rise) scales down to 0.45 m / 0.525 m / 0.60 m instead of a 2.0 m air wedge.
        val slabBoxes = ArrayList<TerrainBox>()
        for (x in 0..3) slabBoxes += box(x, 0, 0, x + 1, 1, 2)
        slabBoxes += TerrainBox(4.0, 0.0, 0.0, 5.0, 1.5, 2.0)
        assertEquals(0.45, TrackedTerrainMeshPlanner.build(slabBoxes, trackedPolicy, 0.0, 0.0, 0.0, 105L).ramps.single().runM, 1.0e-6)
        assertEquals(0.525, TrackedTerrainMeshPlanner.build(slabBoxes, armoredPolicy, 0.0, 0.0, 0.0, 106L).ramps.single().runM, 1.0e-6)
        assertEquals(0.60, TrackedTerrainMeshPlanner.build(slabBoxes, lightPolicy, 0.0, 0.0, 0.0, 107L).ramps.single().runM, 1.0e-6)

        // Non-integer 1.05 m / 1.20 m ramps must evenly subdivide with no sliver edges (< 0.50 m).
        for (plan in listOf(armoredPlan, lightPlan)) {
            for (tri in plan.rampTriangles.indices) {
                if (!plan.rampTriangles[tri]) continue
                val pts = (0..2).map { v ->
                    val idx = plan.indices[tri * 3 + v]
                    Vector3f(plan.vertices[idx * 3], plan.vertices[idx * 3 + 1], plan.vertices[idx * 3 + 2])
                }
                val minEdge = minOf(pts[0].distance(pts[1]), pts[1].distance(pts[2]), pts[2].distance(pts[0]))
                assertTrue(minEdge >= 0.50f, "non-integer ramp must not emit sliver triangles: minEdge=$minEdge")
            }
        }
    }

    @Test
    fun narrowCorridorShortensNonIntegerRampToObstacleAndRejectsUltraSteepCliffEdge() {
        val lightPolicy = CompiledTerrain(true, 1.0, 2.0, 8, 8, 10, runPerRise = 1.20)
        // 1.0 m corridor between two 1-block walls: desired 1.20 m ramp cleanly trims to 1.0 m without clipping the opposing wall.
        val corridor = listOf(
            box(1, 0, 0, 2, 2, 1),
            box(2, 0, 0, 3, 1, 1),
            box(3, 0, 0, 4, 2, 1),
        )
        val corridorPlan = TrackedTerrainMeshPlanner.build(corridor, lightPolicy, 0.0, 0.0, 0.0, 108L)
        val eastRamp = corridorPlan.ramps.single { it.direction == RampDirection.EAST }
        assertEquals(1.0, eastRamp.runM, 1.0e-6, "1.20 m desired run must trim to the 1.0 m clear gap")

        // Only 0.30 m of ground right before a 1.0 m riser (73 deg) must be rejected instead of spawning an unclimbable wedge.
        val tinyLedge = listOf(
            TerrainBox(2.7, 0.0, 0.0, 3.0, 1.0, 1.0),
            box(3, 0, 0, 4, 2, 1),
        )
        val ledgePlan = TrackedTerrainMeshPlanner.build(tinyLedge, lightPolicy, 0.0, 0.0, 0.0, 109L)
        assertTrue(ledgePlan.ramps.isEmpty(), "0.30 m cliff ledge for 1.0 m rise must not build an ultra-steep ramp: ${ledgePlan.ramps}")
    }

    @Test
    fun proportionalRunPerRiseBlanketsStairsWithoutExposingLowerLip() {
        val trackedPolicy = CompiledTerrain(true, 1.0, 2.0, 8, 8, 10, runPerRise = 0.90)
        val lightPolicy = CompiledTerrain(true, 1.0, 2.0, 8, 8, 10, runPerRise = 1.20)
        val isolatedStair = ArrayList<TerrainBox>()
        for (x in 0..3) isolatedStair += box(x, 0, 0, x + 1, 1, 1)
        isolatedStair += TerrainBox(3.0, 1.0, 0.0, 4.0, 1.5, 1.0)
        isolatedStair += TerrainBox(3.5, 1.5, 0.0, 4.0, 2.0, 1.0)

        // Tracked 0.90 ratio must expand isolated stair to 1.0 m (minimum to blanket lower lip at x=3, y=1.5), not 2.0 m.
        val trackedStair = TrackedTerrainMeshPlanner.build(isolatedStair, trackedPolicy, 0.0, 0.0, 0.0, 110L).ramps.single()
        assertEquals(1.0, trackedStair.runM, 1.0e-6)
        assertEquals(1.0, trackedStair.lowY, 1.0e-6)

        // Light 1.20 ratio keeps compact 1.20 m run on isolated stair (much shorter than legacy 2.0 m).
        val lightStair = TrackedTerrainMeshPlanner.build(isolatedStair, lightPolicy, 0.0, 0.0, 0.0, 111L).ramps.single()
        assertEquals(1.20, lightStair.runM, 1.0e-6)
        assertEquals(1.0, lightStair.lowY, 1.0e-6)
    }

    @Test
    fun perVehicleLimitsIncludeTwoBlocksAndPreserveUnsupportedWalls() {
        val tracked = terrain.copy(runPerRise = 0.9).forVehicle(VehicleRampSettings(2.0, 1.0, 1.0), true)
        val light = terrain.copy(stepM = 2.0, runPerRise = 1.2)
        val boxes = listOf(box(0, -1, 0, 4, 0, 3), box(4, -1, 0, 5, 2, 1),
            box(4, -1, 1, 5, 1, 2), box(5, -1, 1, 6, 2, 2), box(4, -1, 2, 5, 3, 3))
        fun build(policy: CompiledTerrain) = TrackedTerrainMeshPlanner.build(boxes, policy, 0.0, 0.0, 0.0, 1L)
        val ramps = build(tracked).ramps.filter { it.direction == RampDirection.EAST }
        assertEquals(listOf(1.0, 1.0, 2.0), ramps.map { it.riseM }.sorted())
        assertTrue(ramps.all { it.runM == 1.0 })
        assertFalse(build(light).ramps.any { it.riseM > 1.0 })
        val customWheel = light.forVehicle(VehicleRampSettings(2.0, 1.25, 1.75), false)
        assertTrue(build(customWheel).ramps.any { it.riseM == 2.0 && it.runM == 1.75 })
        val short = listOf(TerrainBox(3.2, -1.0, 0.0, 4.0, 0.0, 1.0), box(4, -1, 0, 5, 2, 1))
        assertTrue(TrackedTerrainMeshPlanner.build(short, tracked, 0.0, 0.0, 0.0, 1L).ramps.isEmpty())
        assertTrue(TrackedTerrainMeshPlanner.build(short, tracked.copy(minRunM = 0.2), 0.0, 0.0, 0.0, 1L).ramps.isEmpty())
    }

    @Test
    fun outsideCornerTrianglesRespectTwoToOneGradeInEveryQuadrant() {
        val boxes = listOf(box(-4, -1, -4, 4, 0, 4), box(-1, 0, -1, 1, 2, 1))
        val policy = terrain.forVehicle(VehicleRampSettings(2.0, 1.0, 1.0), true)
        val mesh = TrackedTerrainMeshPlanner.build(boxes, policy, 0.0, 0.0, 0.0, 1L)
        assertEquals(4, mesh.cornerPatchCount)
        for (triangle in mesh.rampTriangles.indices.filter { mesh.rampTriangles[it] }) {
            val points = (0..2).map { k ->
                val i = mesh.indices[3 * triangle + k] * 3
                Vector3f(mesh.vertices[i], mesh.vertices[i + 1], mesh.vertices[i + 2])
            }
            val normal = points[1].subtract(points[0]).cross(points[2].subtract(points[0])).normalize()
            assertTrue(normal.y >= 1.0 / kotlin.math.sqrt(5.0) - 1e-6, "triangle $triangle has normal $normal")
        }
    }

    @Test
    fun reverseInputImmediatelySelectsRearAndRetainsAnOpposingRoll() {
        fun gate(speed: Double, drive: Double) = RampGate.forVehicleMotion(
            0.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, speed,
            TerrainEnvelope(-1.0, 1.0, -0.5, 1.0, -1.0, 1.0), 2.0, driveInput = drive)
        fun rear(gate: RampGate) = gate.allowsCandidate(RampDirection.NORTH, -4.0, 0, 0.0, 1.0, -4.0, -3.0)
        fun nose(gate: RampGate) = gate.allowsCandidate(RampDirection.SOUTH, 4.0, 0, 0.0, 1.0, 3.0, 4.0)
        for (speed in listOf(0.0, -0.01, -0.20, -3.0)) assertTrue(rear(gate(speed, -1.0)))
        assertTrue(nose(gate(0.0, 1.0)))
        assertTrue(nose(gate(3.0, -1.0)))
        assertTrue(rear(gate(3.0, -1.0)))
    }

    @Test
    fun stationaryPivotKeepsBothSideRampsRegardlessOfTurnDirection() {
        val floor = box(-5, -1, -6, 5, 0, 6)
        val boxes = listOf(floor, box(3, 0, 1, 4, 1, 2), box(-4, 0, -2, -3, 1, -1))
        fun ramps(turn: Int): TerrainMeshPlan {
            val gate = RampGate.forVehicleMotion(
                0.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0,
                TerrainEnvelope(-1.0, 1.0, -0.5, 1.0, -2.0, 2.0), 2.0,
                pivotDirection = turn,
            )
            return TrackedTerrainMeshPlanner.build(boxes, terrain.copy(stepM = 2.0, runPerRise = 2.0),
                0.0, 0.0, 0.0, 1L, rampGate = gate)
        }
        val stationary = ramps(0)
        for (sign in listOf(-1.0, 1.0)) {
            val side = rampTriangleHeights(stationary, 2.5 * sign, 1.5 * sign)
            assertTrue(side.isNotEmpty() && side.all { kotlin.math.abs(it - 0.5) < 1e-5 })
        }
        assertEquals(stationary.panels, ramps(1).panels)
        assertEquals(stationary.panels, ramps(-1).panels)
    }

    @Test
    fun speedChangeKeepsAnOccupiedRunAndBlendsItWithTheLongerNeighbour() {
        val settings = VehicleRampSettings(2.0, 0.5, 3.0, 2.0)
        val policy = terrain.forVehicle(settings, tracked = true)
        val floor = box(-5, -1, -6, 6, 0, 6)
        val boxes = listOf(floor, box(0, 0, 0, 5, 1, 4))
        val envelope = TerrainEnvelope(-0.4, 0.4, -0.5, 1.0, -0.75, 0.75)
        fun gate(x: Double, z: Double, speed: Double, ramps: List<TerrainRampPlan> = emptyList()) =
            RampGate.forVehicleMotion(0.0, 0.0, x, z, 0.0, 1.0, 0.0, speed, envelope, 4.5,
                installedRamps = ramps)
        fun build(gate: RampGate) = TrackedTerrainMeshPlanner.build(boxes, policy, 0.0, 0.0, 0.0, 1L, rampGate = gate)
        val slow = build(gate(-1.0, -4.0, 0.0))
        val before = slow.panels.filter { it.x0 == 0.0 && it.z0 == -2.0 }
        assertEquals(1, before.size)
        assertEquals(0.0, before.single().y00, 1e-6)
        assertEquals(0.5, before.single().y01, 1e-6)
        val movingGate = gate(0.4, -2.0, 16.0).copy(installedPanels = slow.panels)
        val fast = build(movingGate)
        assertTrue(fast.panels.containsAll(before)) {
            "before=$before after=${fast.panels.filter { it.x0 in 0.0..0.99 && it.z0 in -2.0..-1.01 }}"
        }
        assertTrue(fast.panels.all { movingGate.allowsPanel(it) })
        assertEquals(1.0 / 3.0, rampTriangleHeights(fast, 4.5, -2.0).first(), 1e-5)
        for (z in listOf(-2.75, -2.25, -1.5, -0.75)) {
            val left = rampTriangleHeights(fast, 3.999, z)
            val right = rampTriangleHeights(fast, 4.001, z)
            assertTrue(left.isNotEmpty() && right.isNotEmpty(), "missing join at z=$z: $left / $right")
            assertTrue(kotlin.math.abs(left.max() - right.max()) < 0.01, "discontinuous join at z=$z: $left / $right")
        }
    }

    @Test
    fun insideTurnMayBeInstalledBelowTheNoseButNeverThroughItsHighShoulder() {
        val corner = TerrainRampCorner(0.0, 2.0, 0.0, 2.0, 2.0, 2.0, 0.0, 1.0, insideTurn = true)
        // Only the first 0.2 m along either strip overlaps. Even their summed rises fit below 0.25 m.
        val nose = FootprintExclusion(-0.8, -0.8, 0.0, 1.0, 1.0, 1.0,
            centerY = 1.25, up = Vec3(0.0, 1.0, 0.0), bottomLocalY = -1.0)
        assertTrue(nose.clearsCorner(corner))
        assertFalse(nose.copy(centerX = 1.0).clearsCorner(corner))
        assertFalse(nose.copy(centerY = 1.08).clearsCorner(corner))
    }

    @Test
    fun pitchedFootprintAllowsOnlyRampsEntirelyBelowRunningGear() {
        val tilted = FootprintExclusion(0.0, 0.0, 0.0, 1.0, 1.5, 4.0, centerY = 1.5,
            up = net.minecraft.world.phys.Vec3(0.0, 0.8, -0.6), bottomLocalY = -1.0)
        assertTrue(tilted.clearsRamp(RampDirection.SOUTH, 0.0, 1.0, 2.0, 3.0, 1.0, 2.0))
        assertFalse(tilted.clearsRamp(RampDirection.NORTH, 0.0, 1.0, -3.0, -2.0, 1.0, 2.0))
        assertFalse(tilted.copy(up = net.minecraft.world.phys.Vec3(0.0, 1.0, 0.0))
            .clearsRamp(RampDirection.SOUTH, 0.0, 1.0, 2.0, 3.0, 1.0, 2.0))
    }

    @Test
    fun emptyAndPartialVehicleOverridesInheritTheOtherDimensions() {
        val original = terrain.copy(stepM = 2.0, runPerRise = 1.1)
        assertEquals(original, original.forVehicle(null, tracked = false))
        val lowerCap = original.forVehicle(VehicleRampSettings(maxClimb = 0.75), tracked = false)
        assertEquals(0.75, lowerCap.maxClimbM)
        assertEquals(0.55, lowerCap.targetRunFor(0.5), 1e-9)
        val range = original.forVehicle(VehicleRampSettings(minRun = 0.75, maxRun = 1.5), tracked = false)
        assertEquals(1.0, range.maxClimbM)
        assertEquals(0.75, range.targetRunFor(0.5))
        assertEquals(1.1, range.targetRunFor(1.0))
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException::class.java) {
            VehicleRampSettings(minRun = 2.0, maxRun = 1.0)
        }
    }

    @Test
    fun asynchronousRebuildChangesOnlyUnoccupiedPartsOfAMergedStrip() {
        val old = TerrainRampPlan(RampDirection.SOUTH, 0.0, 0.0, 0.0, 0.0, 2.0, 1.0, -1.0, 1.0, 2.0, 1.0)
        val gate = RampGate.forVehicleMotion(0.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0,
            TerrainEnvelope(-0.6, 0.6, -1.0, 1.0, -2.0, 2.0), 2.0, installedRamps = listOf(old))
        assertTrue(gate.clearsAtInstall(old.copy(lateralMin = -2.0, lateralMax = 2.0)))
        assertFalse(gate.clearsAtInstall(old.copy(highY = 1.5, riseM = 1.5)))
        val corner = TerrainRampCorner(-0.5, 0.5, 0.0, 1.0, 0.5, 1.0, 0.0, 2.0)
        val tilted = FootprintExclusion(0.0, 0.0, 0.0, 1.0, 1.0, 1.0,
            centerY = 2.0, up = net.minecraft.world.phys.Vec3(0.0, 0.8, -0.6), bottomLocalY = -0.25)
        assertTrue(tilted.clearsCorner(corner))
        assertFalse(tilted.clearsCorner(corner.copy(apexZ = 0.0)))
        assertFalse(gate.allowsCorner(corner))
        assertTrue(gate.copy(installedCorners = setOf(corner)).allowsCorner(corner))
    }

    @Test
    fun partiallyRampedMergedWallKeepsTheExposedLane() {
        val boxes = listOf(box(-2, -1, 0, 0, 0, 1), box(0, -1, 0, 1, 2, 3))
        val policy = terrain.forVehicle(VehicleRampSettings(2.0, 1.0, 1.0), tracked = true)
        val mesh = TrackedTerrainMeshPlanner.build(boxes, policy, 0.0, 0.0, 0.0, 1L)
        assertEquals(1, mesh.ramps.size)
        var wallArea = 0.0
        for (tri in mesh.rampTriangles.indices) {
            val points = (0..2).map { k ->
                val i = mesh.indices[3 * tri + k] * 3
                Vector3f(mesh.vertices[i], mesh.vertices[i + 1], mesh.vertices[i + 2])
            }
            if (points.all { it.x == 0f }) {
                val normal = points[1].subtract(points[0]).cross(points[2].subtract(points[0]))
                if (normal.x < 0f) wallArea -= normal.x / 2
            }
        }
        // Two unsupported lanes each keep their complete 3 m side; the approach covers the third.
        assertEquals(6.0, wallArea, 1e-6)
    }

    @Test
    fun pitWallRampShrinksRunToClearNoseInsteadOfDeadlockingOnDistantHighY() {
        // Vehicle nose sits at z = 2.8 facing SOUTH toward a 2-block pit wall at z = 4.0.
        // Desired 1.5 m run would reach z = 2.5 (under nose); planner must shrink run cleanly
        // to ~1.05..1.15 m directly in front of the nose while respecting 2:1 maxGrade (>= 1.0 m).
        val boxes = listOf(box(-3, -1, -4, 4, 0, 4), box(-3, -1, 4, 4, 2, 7))
        val policy = terrain.copy(runPerRise = 0.90).forVehicle(VehicleRampSettings(2.0, 0.5, 1.5), tracked = true)
        val envelope = TerrainEnvelope(-1.4, 1.4, -0.7, 0.9, -2.8, 2.8)
        val gate = RampGate.forVehicleMotion(
            windowOriginX = 0.0, windowOriginZ = 0.0,
            centerX = 0.0, centerZ = 0.0,
            forwardX = 0.0, forwardZ = 1.0,
            velX = 0.0, velZ = 0.0,
            envelope = envelope,
            lateralHalfWidthM = 2.4,
            driveInput = 1.0,
            centerY = 0.7,
            up = net.minecraft.world.phys.Vec3(0.0, 1.0, 0.0),
        )
        val mesh = TrackedTerrainMeshPlanner.build(boxes, policy, 0.0, 0.0, 0.0, 1L, rampGate = gate)
        val ramp = mesh.panels.single { it.x0 == 0.0 && it.z1 == 4.0 }
        assertEquals(2.0, ramp.y01 - ramp.y00, 1e-6)
        assertTrue(ramp.z1 - ramp.z0 in 1.0..1.20)
        assertTrue(mesh.panels.all { gate.allowsPanel(it) })
    }

    @Test
    fun finiteDiagonalTerracesStayContinuousBesideACliffInAllHeadings() {
        // Birch steps from the saved world, relative to Y=-60. The back drops five blocks.
        val boxes = mutableListOf(box(4, -4, 61, 24, 0, 80))
        val rows = listOf("00012345", "11111234", "00000123", "00000012", "00000011")
        for ((row, heights) in rows.withIndex()) {
            for ((column, digit) in heights.withIndex()) {
                if (digit == '0') continue
                boxes += box(9 + column, 0, 67 + row, 10 + column, digit.digitToInt(), 68 + row)
            }
        }
        val policy = terrain.forVehicle(VehicleRampSettings(2.0, 0.5, 3.0, 2.0), true)
        // Oblique clearance cuts at the toe leave short partial edges between lanes.
        val headings = (0 until 360 step 45).toList() + listOf(30, 150, 152, 210, 330, 332)
        for (speed in 0..16 step 4) for (heading in headings) {
            val angle = Math.toRadians(heading.toDouble())
            val gate = RampGate.forVehicleMotion(10.0, 74.0, 10.0, 74.0,
                kotlin.math.sin(angle), -kotlin.math.cos(angle),
                speed * kotlin.math.sin(angle), -speed * kotlin.math.cos(angle),
                TerrainEnvelope(-1.8, 1.8, -1.0, 1.0, -3.5, 3.5), 2.8,
                centerY = 1.0, up = Vec3(0.0, 1.0, 0.0))
            val mesh = TrackedTerrainMeshPlanner.build(boxes, policy, 0.0, 0.0, 0.0, 1L, rampGate = gate)
            for (i in mesh.vertices.indices step 3) {
                val x = mesh.vertices[i].toDouble()
                val y = mesh.vertices[i + 1].toDouble()
                val z = mesh.vertices[i + 2].toDouble()
                assertTrue(boxes.any { box ->
                    if (x !in box.minX..box.maxX || y !in box.minY..box.maxY || z !in box.minZ..box.maxZ) false
                    else listOf(x % 1.0 == 0.0, z % 1.0 == 0.0, y == box.maxY || y == box.minY).count { it } >= 2
                }, "unanchored mesh vertex ($x,$y,$z) at heading=$heading speed=$speed")
            }
            // At the back edge the last real crest is one block below the infinite plane.
            // The slope flattens across Z as it reaches the cliff.

            for (x in listOf(14.9999, 15.0001, 14.25, 14.75, 15.25, 15.75)) {
                for (offset in listOf(0.1, -0.4, 0.6)) {
                    val z = 84 + offset - x
                    val expected = x - maxOf(z, 68.0) + 57
                    val hits = rampTriangleHeights(mesh, x, z)
                    assertTrue(hits.isNotEmpty() && hits.all { kotlin.math.abs(it - expected) < 1e-4 },
                        "heading=$heading ($x,$z) expected=$expected hits=$hits " +
                            mesh.panels.filter { x in it.x0..it.x1 && z in it.z0..it.z1 })
                }
            }
            val surface = checkNotNull(mesh.surface)
            fun top(x: Float, z: Float): Float {
                val fraction = checkNotNull(surface.ray(Vector3f(x, 6f, z), Vector3f(x, -1f, z)))
                return 6f - 7f * fraction
            }
            // Probe both sides of every internal grid line, including the toes.
            // At grade 2:1 the separation permits < 0.0001 m of elevation change.
            val delta = 0.00002f
            for (x in 9..16) for (z in 67..71) for (index in 1..9) {
                val u = x + index * 0.1f
                val v = z + index * 0.1f
                val dx = kotlin.math.abs(top(x - delta, v) - top(x + delta, v))
                val dz = kotlin.math.abs(top(u, z + 1 - delta) - top(u, z + 1 + delta))
                assertTrue(maxOf(dx, dz) < 1e-4f) {
                    "heading=$heading speed=$speed ($u,$v) dx=$dx dz=$dz"
                }
            }
            assertTrue(hasVerticalQuadAtX(mesh, 17.0, 1.0))
        }
    }

    @Test
    fun diagonalTerracesShareOneSupportedFaceAcrossTheTravelCorridor() {
        val boxes = mutableListOf<TerrainBox>()
        // The low corners of the raised blocks touch the plane (x + z) / 2.
        for (x in -4..8) for (z in -4..8) {
            val top = Math.floorDiv(x + z, 2).coerceIn(0, 5)
            boxes += box(x, -1, z, x + 1, top, z + 1)
        }
        val policy = terrain.forVehicle(VehicleRampSettings(2.0, 0.5, 3.0, 2.0), true)
        val gate = RampGate.forVehicleMotion(0.0, 0.0, -3.0, -3.0, 0.7, 0.7, 0.0, 0.0,
            TerrainEnvelope(-0.5, 0.5, -0.5, 0.5, -0.8, 0.8), 1.5)
        val mesh = TrackedTerrainMeshPlanner.build(boxes, policy, 0.0, 0.0, 0.0, 1L, rampGate = gate)
        for (offset in listOf(-2.0, 0.0, 2.0)) for (step in 4..14) {
            val t = step * 0.25
            val hits = rampTriangleHeights(mesh, t + offset, t - offset)
            assertTrue(hits.isNotEmpty() && hits.all { kotlin.math.abs(it - t) < 1e-4 },
                "diagonal at $t, offset $offset: $hits")
        }
        for (tri in mesh.rampTriangles.indices) {
            val points = (0..2).map { k ->
                val i = mesh.indices[tri * 3 + k] * 3
                Vector3f(mesh.vertices[i], mesh.vertices[i + 1], mesh.vertices[i + 2])
            }
            val center = points[0].add(points[1]).addLocal(points[2]).divideLocal(3f)
            val normal = points[1].subtract(points[0]).cross(points[2].subtract(points[0]))
            if (center.x in 1f..4f && center.z in 1f..4f && center.y > 0f) {
                assertTrue(kotlin.math.abs(normal.y) > 1e-6, "wall inside diagonal at $center")
            }
        }
    }

    @Test
    fun equalPitBanksMeetOnTheSameFallLineInAllFourCorners() {
        val boxes = listOf(box(-3, -1, -3, 8, 0, 8), box(-3, 0, -3, 0, 1, 8),
            box(5, 0, -3, 8, 1, 8), box(0, 0, -3, 5, 1, 0), box(0, 0, 5, 5, 1, 8))
        val policy = terrain.forVehicle(VehicleRampSettings(2.0, 0.5, 3.0, 2.0), true)
        val gate = RampGate.forVehicleMotion(0.0, 0.0, -5.0, -5.0, 0.0, 1.0, 0.0, 0.0,
            TerrainEnvelope(-0.5, 0.5, -0.5, 0.5, -0.8, 0.8), 2.0)
        val mesh = TrackedTerrainMeshPlanner.build(boxes, policy, 0.0, 0.0, 0.0, 1L, rampGate = gate)
        for (i in 1..19) for (j in 1..19) {
            val x = i * 0.25
            val z = j * 0.25
            val distance = minOf(x, z, 5.0 - x, 5.0 - z)
            val expected = maxOf(0.0, 1.0 - distance / 2.0)
            val hits = rampTriangleHeights(mesh, x, z)
            if (expected > 0.0) assertTrue(hits.isNotEmpty(), "missing bank at ($x,$z)")
            assertTrue(hits.all { kotlin.math.abs(it - expected) < 1e-5 }, "($x,$z) expected $expected, got $hits")
        }
    }

    @Test
    fun shallowGrooveRetainsItsFloorAndJoinsBothBanksFromOneApproach() {
        val boxes = listOf(box(-3, -1, -2, 4, 0, 3),
            box(-3, 0, -2, 0, 1, 3), box(1, 0, -1, 4, 1, 3))
        val policy = terrain.forVehicle(VehicleRampSettings(2.0, 0.5, 3.0, 2.0), true)
        val gate = RampGate.forVehicleMotion(0.0, 0.0, -4.0, 0.5, 1.0, 0.0, 0.0, 0.0,
            TerrainEnvelope(-0.5, 0.5, -0.5, 0.5, -0.8, 0.8), 2.0)
        val mesh = TrackedTerrainMeshPlanner.build(boxes, policy, 0.0, 0.0, 0.0, 1L, rampGate = gate)
        for (z in listOf(-0.25, 0.5, 1.25)) for (step in 0..8) {
            val x = step / 8.0
            val expected = kotlin.math.abs(2 * x - 1)
            val hits = rampTriangleHeights(mesh, x, z)
            assertTrue(hits.isNotEmpty() && hits.all { kotlin.math.abs(it - expected) < 1e-4 },
                "groove at ($x,$z): $hits, expected $expected")
        }
    }

    private fun rampHeight(ramp: TerrainRampPlan, x: Double): Double {
        val t = when (ramp.direction) {
            RampDirection.EAST -> (x - ramp.lowX) / ramp.runM
            RampDirection.WEST -> (ramp.lowX - x) / ramp.runM
            else -> 0.0
        }.coerceIn(0.0, 1.0)
        return ramp.lowY + (ramp.highY - ramp.lowY) * t
    }

    private fun rampTriangleHeights(plan: TerrainMeshPlan, x: Double, z: Double): List<Double> {
        val out = ArrayList<Double>()
        for (triangle in plan.rampTriangles.indices) {
            if (!plan.rampTriangles[triangle]) continue
            val points = (0..2).map { vertex ->
                val index = plan.indices[triangle * 3 + vertex]
                Vector3f(
                    (plan.originX + plan.vertices[index * 3]).toFloat(),
                    (plan.originY + plan.vertices[index * 3 + 1]).toFloat(),
                    (plan.originZ + plan.vertices[index * 3 + 2]).toFloat(),
                )
            }
            triangleHeightAt(points, x, z)?.let { out += it }
        }
        return out
    }

    private fun triangleHeightAt(points: List<Vector3f>, x: Double, z: Double): Double? {
        val a = points[0]
        val b = points[1]
        val c = points[2]
        val denom = (b.z - c.z) * (a.x - c.x) + (c.x - b.x) * (a.z - c.z)
        if (kotlin.math.abs(denom) < 1.0e-6f) return null
        val u = ((b.z - c.z) * (x - c.x) + (c.x - b.x) * (z - c.z)) / denom
        val v = ((c.z - a.z) * (x - c.x) + (a.x - c.x) * (z - c.z)) / denom
        val w = 1.0 - u - v
        if (u < -1.0e-3 || v < -1.0e-3 || w < -1.0e-3) return null
        return u * a.y + v * b.y + w * c.y
    }
}
