package com.atsuishio.superbwarfare.physics.tracked

import cn.solarmoon.spark_core.physics.terrain.ExactTerrainBox
import com.jme3.math.Vector3f
import org.joml.Vector3d
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Real terrain edges from the exact union of installed terrain boxes (plan K4, exchange 0228). The belt's
 * centre plane is x = 0.5 (normal +x), so it crosses edges along x; heights are y, travel is along z.
 * Boxes are exact binary values, as Minecraft terrain boundaries are. Limitation: axis-aligned boxes only,
 * which is what Core installs; the runtime wiring and the crease target are covered separately.
 * Revision 2 (exchanges 0230/0233): the first version dropped a crossing exactly on a box boundary of a
 * continuing edge and gave crests closer than 1e-4 m one quantised identity, so ownership could move to the
 * later crest; both are now asserted against (continuing edge, distinct exact identities, ownership steps).
 */
class TrackedBoxTerrainCornersTest {
    private val planePoint = Vector3d(0.5, 0.0, 0.0)
    private val planeNormal = Vector3d(1.0, 0.0, 0.0)

    private fun box(minX: Double, minY: Double, minZ: Double, maxX: Double, maxY: Double, maxZ: Double) =
        ExactTerrainBox(minX, minY, minZ, maxX, maxY, maxZ)

    private fun crossings(vararg boxes: ExactTerrainBox) =
        TrackedBoxTerrainCorners.crossings(boxes.toList(), planePoint, planeNormal).sortedBy { it.point.z }

    @Test
    fun anExposedStepGivesItsCrestAndFootEdges() {
        // Ground y <= 0 over z in [-4, 4]; a 1 m step on z in [1, 4]. The legacy sampled mesh missed this
        // vertical-face crest (exchange 0228); here both the crest (z = 1, y = 1) and foot (z = 1, y = 0) appear.
        val ground = box(-2.0, -1.0, -4.0, 2.0, 0.0, 4.0)
        val step = box(-2.0, 0.0, 1.0, 2.0, 1.0, 4.0)
        val found = crossings(ground, step).filter { it.point.z == 1.0 }
        assertEquals(2, found.size, "crest and foot at the step face")
        val crest = found.single { it.point.y == 1.0 }
        val foot = found.single { it.point.y == 0.0 }
        assertTrue(crest.convex, "the step's top edge is a crest")
        assertTrue(!foot.convex, "the step's bottom edge is a foot")
        assertEquals(setOf(Vector3d(0.0, 1.0, 0.0), Vector3d(0.0, 0.0, -1.0)), crest.faceNormals.toSet())
        assertEquals(setOf(Vector3d(0.0, 1.0, 0.0), Vector3d(0.0, 0.0, -1.0)), foot.faceNormals.toSet())
        assertEquals(0.5, crest.point.x)
    }

    @Test
    fun aClosedSeamIsNotAnEdge() {
        // Two coplanar ground boxes meeting at z = 0: their shared top edge is flat union surface.
        val found = crossings(box(-2.0, -1.0, -4.0, 2.0, 0.0, 0.0), box(-2.0, -1.0, 0.0, 2.0, 0.0, 4.0))
        assertTrue(found.none { it.point.z == 0.0 }, "no edge on a closed seam")
        // The outer ends remain crests.
        assertEquals(listOf(-4.0, 4.0), found.filter { it.convex && it.point.y == 0.0 }.map { it.point.z })
    }

    @Test
    fun aRealNarrowGapKeepsBothCrests() {
        val gap = Math.scalb(1.0, -50)
        val found = crossings(box(-2.0, -1.0, -4.0, 2.0, 0.0, 0.0), box(-2.0, -1.0, gap, 2.0, 0.0, 4.0))
        val inner = found.filter { it.point.y == 0.0 && it.point.z in listOf(0.0, gap) }
        assertEquals(2, inner.size, "both sides of a 2^-50 m gap are real crests")
        assertTrue(inner.all { it.convex })
        assertNotEquals(inner[0].edgeId, inner[1].edgeId, "exact identities keep the two crests apart")
        assertTrue(!inner[0].edgeId.continues(inner[1].edgeId))
    }

    @Test
    fun ownershipKeepsTheFirstOfTwoNarrowlySeparatedCrests() {
        // Exchange 0233: both crests support; reversing the candidate list must not move ownership, and only
        // the first crest leaving hands it over, within the same call.
        val gap = Math.scalb(1.0, -50)
        val found = crossings(box(-2.0, -1.0, -4.0, 2.0, 0.0, 0.0), box(-2.0, -1.0, gap, 2.0, 0.0, 4.0))
            .filter { it.point.y == 0.0 && it.point.z in listOf(0.0, gap) }
        fun corner(crossing: TrackedBoxTerrainCorners.Crossing) = TrackedTerrainSurface.Corner(
            Vector3f(crossing.point.x.toFloat(), crossing.point.y.toFloat(), crossing.point.z.toFloat()), 0f,
            Vector3f(crossing.point.x.toFloat(), crossing.point.y.toFloat(), crossing.point.z.toFloat()),
            crossing.edgeId, crossing.point.z)
        val first = corner(found.single { it.point.z == 0.0 })
        val second = corner(found.single { it.point.z == gap })
        val engagement = TrackedFoldEngagement()
        val acquired = engagement.advance(listOf(first, second), true, -.003f, -.009f)
        assertEquals(TrackedFoldEngagement.Change.ACQUIRED, acquired.change)
        assertEquals(first.edgeId, acquired.corner!!.edgeId)
        assertEquals(1L, acquired.sequence)
        val reversed = engagement.advance(listOf(second, first), true, -.003f, -.009f)
        assertEquals(TrackedFoldEngagement.Change.RETAINED, reversed.change)
        assertEquals(first.edgeId, reversed.corner!!.edgeId)
        assertEquals(1L, reversed.sequence)
        val handed = engagement.advance(listOf(second), true, -.003f, -.009f)
        assertEquals(TrackedFoldEngagement.Change.HANDED_OFF, handed.change)
        assertEquals(second.edgeId, handed.corner!!.edgeId)
        assertEquals(2L, handed.sequence)
    }

    @Test
    fun anEdgeContinuingAcrossABoxBoundaryIsFoundOnTheBoundaryWithOneIdentity() {
        // Exchange 0230: two boxes Core keeps apart (different x extents) share the top edge x = -1, y = 1
        // along z across z = 0. Planes z = -0.125, 0 and +0.125 each meet it once, with one identity.
        val boxes = listOf(box(-1.0, 0.0, -1.0, 1.0, 1.0, 0.0), box(-1.0, 0.0, 0.0, 2.0, 1.0, 1.0))
        val normal = Vector3d(0.0, 0.0, 1.0)
        val ids = listOf(-0.125, 0.0, 0.125).map { z ->
            val found = TrackedBoxTerrainCorners.crossings(boxes, Vector3d(0.0, 0.0, z), normal)
                .filter { it.point.x == -1.0 && it.point.y == 1.0 }
            assertEquals(1, found.size, "one crossing at z = $z")
            assertTrue(found.single().convex)
            found.single().edgeId
        }
        assertEquals(1, ids.toSet().size, "one identity across the box boundary")
        assertEquals(-1.0, ids[0].start)
        assertEquals(1.0, ids[0].end)
        // The edge x = 1, y = 1 of the first box ends at z = 0, where the second box's top continues: a vertex.
        val atBoundary = TrackedBoxTerrainCorners.crossings(boxes, Vector3d(0.0, 0.0, 0.0), normal)
        assertTrue(atBoundary.none { it.point.x == 1.0 && it.point.y == 1.0 }, "a real vertex is skipped")
    }

    @Test
    fun aDifferentPartitionOfTheSameUnionKeepsTheIdentity() {
        // The same 1 m step as one box or as two boxes split along x (the edge direction).
        val ground = box(-2.0, -1.0, -4.0, 2.0, 0.0, 4.0)
        val whole = crossings(ground, box(-2.0, 0.0, 1.0, 2.0, 1.0, 4.0))
        val split = crossings(ground, box(-2.0, 0.0, 1.0, 0.0, 1.0, 4.0), box(0.0, 0.0, 1.0, 2.0, 1.0, 4.0))
        val crestWhole = whole.single { it.convex && it.point.y == 1.0 && it.point.z == 1.0 }
        val crestSplit = split.single { it.convex && it.point.y == 1.0 && it.point.z == 1.0 }
        assertEquals(crestWhole.edgeId, crestSplit.edgeId, "identity follows the union, not the boxes")
        // The plane exactly on the split boundary x = 0 still meets the continuing crest once (exchange 0233).
        val onSplit = TrackedBoxTerrainCorners.crossings(listOf(ground, box(-2.0, 0.0, 1.0, 0.0, 1.0, 4.0),
            box(0.0, 0.0, 1.0, 2.0, 1.0, 4.0)), Vector3d(0.0, 0.0, 0.0), planeNormal)
            .filter { it.convex && it.point.y == 1.0 && it.point.z == 1.0 }
        assertEquals(1, onSplit.size)
        assertEquals(crestWhole.edgeId, onSplit.single().edgeId)
    }

    @Test
    fun aWindowClipKeepsTheEdgeContinuing() {
        val full = crossings(box(-2.0, -1.0, -4.0, 2.0, 0.0, 4.0), box(-2.0, 0.0, 1.0, 2.0, 1.0, 4.0))
        val clipped = crossings(box(-1.0, -1.0, -4.0, 2.0, 0.0, 4.0), box(-1.0, 0.0, 1.0, 2.0, 1.0, 4.0))
        val a = full.single { it.convex && it.point.y == 1.0 && it.point.z == 1.0 }.edgeId
        val b = clipped.single { it.convex && it.point.y == 1.0 && it.point.z == 1.0 }.edgeId
        assertTrue(a != b && a.continues(b), "a clipped extent continues the same ridge")
    }

    @Test
    fun aBoxTopGivesTwoCrestsAndAVertexIsSkipped() {
        // A single 1 m block: crests at z = 0 and z = 1 on its top. A plane through the block's x boundary
        // (x = 1) meets only vertices and edges in the plane, and reports nothing.
        val block = box(0.0, 0.0, 0.0, 1.0, 1.0, 1.0)
        val top = crossings(block).filter { it.point.y == 1.0 }
        assertEquals(listOf(0.0, 1.0), top.map { it.point.z })
        assertTrue(top.all { it.convex })
        val atBoundary = TrackedBoxTerrainCorners.crossings(listOf(block), Vector3d(1.0, 0.0, 0.0), planeNormal)
        assertTrue(atBoundary.isEmpty(), "vertices are not edges")
    }
}
