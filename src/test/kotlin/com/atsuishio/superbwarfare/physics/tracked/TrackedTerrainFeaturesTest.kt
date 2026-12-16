package com.atsuishio.superbwarfare.physics.tracked

import com.jme3.math.Vector3f
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class TrackedTerrainFeaturesTest {
    private fun strip(vararg profile: Pair<Float, Float>, reverse: Boolean = false): TrackedTerrainSurface {
        val vertices = profile.flatMap { (z, y) -> listOf(Vector3f(-1f, y, z), Vector3f(1f, y, z)) }
        val triangles = (0 until profile.lastIndex).flatMap { i ->
            val a = i * 2
            listOf(listOf(a, a + 1, a + 3), listOf(a, a + 3, a + 2))
        }
        return TrackedTerrainSurface(vertices,
            (if (reverse) triangles.reversed().map { it.reversed() } else triangles).flatten().toIntArray())
    }

    private fun corners(surface: TrackedTerrainSurface, from: Float = 0f, to: Float = 1f) = surface.corners(
        Vector3f(0f, 0f, from), Vector3f(0f, 0f, to), Vector3f.UNIT_Y, Vector3f.UNIT_X, .4f, 0f)

    @Test fun exactRidgesAndFeetSurviveWhilePlanarTriangleDiagonalsDoNot() {
        val surface = strip(-1f to 0f, .2f to 0f, .4f to .1f, .6f to 0f, 2f to 0f)
        val found = corners(surface)
        assertEquals(listOf(.2f, .4f, .6f), found.map { it.terrainPoint.z }.sorted())
        assertEquals(1, found.count { it.convex })
        assertTrue(found.single { it.convex }.coveredWidth > .79f)
        val plane = strip(-1f to -.1f, .3f to .03f, 2f to .2f)
        assertTrue(corners(plane).isEmpty())
    }

    @Test fun theFirstLowerRidgeIsRetainedWhenAHigherRidgeEnters() {
        val surface = strip(-1f to 0f, .2f to .08f, .35f to 0f, .7f to .2f, 2f to 0f)
        val tracker = TrackedFoldEngagement()
        val first = tracker.advance(corners(surface, 0f, .5f).filter { it.convex }, true, -.003f, -.009f)
        assertEquals(.2f, first.corner!!.terrainPoint.z, 1e-6f)
        val held = tracker.advance(corners(surface).filter { it.convex }, true, -.003f, -.009f)
        assertEquals(first.corner.edgeId, held.corner!!.edgeId)
        assertEquals(TrackedFoldEngagement.Change.RETAINED, held.change)
        assertEquals(.08f, held.corner.clearance, 1e-6f, "clearance belongs to the retained edge")
        val handoff = tracker.advance(corners(surface, .3f, 1.3f).filter { it.convex }, true, -.003f, -.009f)
        assertEquals(.7f, handoff.corner!!.terrainPoint.z, 1e-6f)
        assertEquals(TrackedFoldEngagement.Change.HANDED_OFF, handoff.change)
        assertEquals(first.sequence + 1, handoff.sequence)
    }

    @Test fun ownershipSurvivesMeshReorderWindingAndUnchangedRebuild() {
        val profile = arrayOf(-1f to 0f, .2f to .08f, .35f to 0f, .7f to .2f, 2f to 0f)
        val tracker = TrackedFoldEngagement()
        val first = tracker.advance(corners(strip(*profile)).filter { it.convex }, true, -.003f, -.009f)
        val rebuilt = tracker.advance(corners(strip(*profile, reverse = true), -.01f, 1.01f).filter { it.convex },
            true, -.003f, -.009f)
        assertEquals(first.corner!!.edgeId, rebuilt.corner!!.edgeId)
        assertEquals(first.sequence, rebuilt.sequence)
    }

    @Test fun reverseEntryOrderAndContactNoiseDoNotUseHeightRanking() {
        val surface = strip(-1f to 0f, .2f to .2f, .4f to 0f, .7f to .08f, 2f to 0f)
        val tracker = TrackedFoldEngagement()
        val candidates = corners(surface).filter { it.convex }
        val first = tracker.advance(candidates, false, -.003f, -.009f)
        assertEquals(.7f, first.corner!!.terrainPoint.z, 1e-6f)
        val noise = candidates.map { if (it.edgeId == first.corner.edgeId) it.copy(clearance = -.005f) else it }
        assertEquals(first.corner.edgeId, tracker.advance(noise, false, -.003f, -.009f).corner!!.edgeId)
        val removed = tracker.advance(candidates.filter { it.edgeId != first.corner.edgeId }, false, -.003f, -.009f)
        assertEquals(.2f, removed.corner!!.terrainPoint.z, 1e-6f)
        assertEquals(TrackedFoldEngagement.Change.HANDED_OFF, removed.change)
    }

    @Test fun aTJunctionWeldsASplitFaceEdgeInsteadOfLosingTheRidge() {
        val vertices = listOf(Vector3f(-1f, 0f, -1f), Vector3f(1f, 0f, -1f),
            Vector3f(-1f, .1f, .4f), Vector3f(0f, .1f, .4f), Vector3f(1f, .1f, .4f),
            Vector3f(-1f, 0f, 2f), Vector3f(1f, 0f, 2f))
        val surface = TrackedTerrainSurface(vertices, intArrayOf(0, 1, 4, 0, 4, 2, 2, 3, 5, 3, 6, 5, 3, 4, 6))
        val ridge = corners(surface).single { it.convex }
        assertEquals(.4f, ridge.terrainPoint.z, 1e-6f)
        assertNotNull(ridge.edgeId)
        assertEquals(.8f, ridge.coveredWidth, 1e-6f)
    }

    @Test fun temporaryLossOfSupportDoesNotHandOwnershipToALaterCorner() {
        val surface = strip(-1f to 0f, .2f to .08f, .35f to 0f, .7f to .2f, 2f to 0f)
        val tracker = TrackedFoldEngagement()
        val candidates = corners(surface).filter { it.convex }
        val first = tracker.advance(candidates, true, -.003f, -.009f)
        val gap = candidates.map { if (it.edgeId == first.corner!!.edgeId) it.copy(clearance = -.03f) else it }
        val unsupported = tracker.advance(gap, true, -.003f, -.009f)
        assertEquals(first.corner!!.edgeId, unsupported.corner!!.edgeId)
        assertEquals(first.sequence, unsupported.sequence)
        assertFalse(unsupported.supported)
        val supported = tracker.advance(candidates, true, -.003f, -.009f)
        assertTrue(supported.supported)
        assertEquals(first.sequence, supported.sequence)
        val handoff = tracker.advance(candidates.filter { it.edgeId != first.corner.edgeId }, true, -.003f, -.009f)
        assertEquals(.7f, handoff.corner!!.terrainPoint.z, 1e-6f)
        assertEquals(TrackedFoldEngagement.Change.HANDED_OFF, handoff.change)
    }

    @Test fun trailingTangentRetainsTheFirstEdgeUntilItActuallyLeaves() {
        val surface = strip(-1f to 0f, .2f to .08f, .35f to 0f, .7f to .2f, 2f to 0f)
        val tracker = TrackedFoldEngagement()
        val first = tracker.advance(corners(surface).filter { it.convex }, true, -.003f, -.009f)
        for (from in listOf(.1995f, .2f)) {
            val decision = tracker.advance(corners(surface, from, 1f).filter { it.convex }, true, -.003f, -.009f)
            assertEquals(first.corner!!.edgeId, decision.corner!!.edgeId)
            assertEquals(first.sequence, decision.sequence)
        }
        val next = tracker.advance(corners(surface, .20001f, 1f).filter { it.convex }, true, -.003f, -.009f)
        assertEquals(.7f, next.corner!!.terrainPoint.z, 1e-6f)
        assertEquals(TrackedFoldEngagement.Change.HANDED_OFF, next.change)
    }

    @Test fun retainedIdentityDoesNotReactivateSupportInsideTheHysteresisBand() {
        val tracker = TrackedFoldEngagement()
        val found = corners(strip(-1f to 0f, .2f to .08f, .35f to 0f, .7f to .2f, 2f to 0f)).filter { it.convex }
        val first = tracker.advance(found, true, -.003f, -.009f)
        fun clearance(value: Float) = found.map { if (it.edgeId == first.corner!!.edgeId) it.copy(clearance = value) else it }
        assertTrue(tracker.advance(clearance(-.005f), true, -.003f, -.009f).supported)
        assertFalse(tracker.advance(clearance(-.010f), true, -.003f, -.009f).supported)
        val retired = tracker.snapshot()
        for (value in listOf(-.008f, -.005f, -.0031f)) {
            val decision = tracker.advance(clearance(value), true, -.003f, -.009f)
            assertFalse(decision.supported)
            assertEquals(first.corner!!.edgeId, decision.corner!!.edgeId)
            assertEquals(first.sequence, decision.sequence)
        }
        val restored = TrackedFoldEngagement().also { it.restore(retired) }
        assertFalse(restored.advance(clearance(-.005f), true, -.003f, -.009f).supported, "rollback must preserve inactive support")
        assertTrue(tracker.advance(clearance(-.003f), true, -.003f, -.009f).supported)
        assertEquals(first.sequence, tracker.snapshot().sequence)
    }

    @Test fun installedSurfaceSeparationRetiresSupportWithoutLettingTheLaterEdgeStealIdentity() {
        val tracker = TrackedFoldEngagement()
        val found = corners(strip(-1f to 0f, .2f to .08f, .35f to 0f, .7f to .2f, 2f to 0f)).filter { it.convex }
        val first = tracker.advance(found, true, -.003f, -.009f)
        val edge = first.corner!!.edgeId
        fun next(gap: Float) = tracker.advance(found, true, -.003f, -.009f) {
            minOf(it.clearance, if (it.edgeId == edge) -gap else 0f)
        }
        assertTrue(next(.008f).supported)
        val separated = next(.015f)
        assertFalse(separated.supported, "a close endpoint chord cannot support a separated installed surface")
        assertEquals(edge, separated.corner!!.edgeId)
        assertEquals(first.sequence, separated.sequence)
        val saved = tracker.snapshot()
        for (gap in listOf(.008f, .005f, .0031f)) assertFalse(next(gap).supported)
        assertTrue(next(.003f).supported)
        tracker.restore(saved)
        assertFalse(next(.005f).supported, "rollback preserves the independent actual-support hysteresis")
        val handoff = tracker.advance(found.filter { it.edgeId != edge }, true, -.003f, -.009f) { 0f }
        assertEquals(.7f, handoff.corner!!.terrainPoint.z, 1e-6f)
        assertEquals(TrackedFoldEngagement.Change.HANDED_OFF, handoff.change)
        assertEquals(first.sequence + 1, handoff.sequence)
    }

    @Test fun clippedRidgeExtentsPreserveEngagementWhileDisconnectedEdgesDoNot() {
        fun mesh(lo: Float, hi: Float) = TrackedTerrainSurface(
            listOf(Vector3f(lo, 0f, -1f), Vector3f(hi, 0f, -1f),
                Vector3f(lo, .1f, .4f), Vector3f(hi, .1f, .4f),
                Vector3f(lo, 0f, 2f), Vector3f(hi, 0f, 2f)), intArrayOf(0, 1, 3, 0, 3, 2, 2, 3, 5, 2, 5, 4))
        val tracker = TrackedFoldEngagement()
        val old = tracker.advance(corners(mesh(-2f, 2f)), true, -.003f, -.009f)
        val clipped = tracker.advance(corners(mesh(-1f, 1f)), true, -.003f, -.009f)
        assertEquals(TrackedFoldEngagement.Change.RETAINED, clipped.change)
        assertEquals(old.sequence, clipped.sequence)
        val disconnected = mesh(3f, 5f).corners(Vector3f(4f, 0f, 0f), Vector3f(4f, 0f, 1f),
            Vector3f.UNIT_Y, Vector3f.UNIT_X, .4f, 0f).single()
        assertFalse(clipped.corner!!.edgeId!!.continues(disconnected.edgeId!!))
    }

    @Test fun rolledAndYawedCrossSectionsClassifyTheRealRidgeIndependentlyOfTriangleOrder() {
        val profile = arrayOf(-1f to 0f, .2f to 0f, .4f to .1f, .6f to 0f, 2f to 0f)
        val rotation = com.jme3.math.Quaternion().fromAngles(.08f, .43f, .17f).toRotationMatrix()
        val along = rotation.mult(Vector3f.UNIT_Z, Vector3f())
        val normal = rotation.mult(Vector3f.UNIT_Y, Vector3f())
        val axle = rotation.mult(Vector3f.UNIT_X, Vector3f())
        val a = Vector3f(0f, .03f, 0f)
        val first = strip(*profile).corners(a, a.add(along), normal, axle, .4f, .04f)
        val rebuilt = strip(*profile, reverse = true).corners(a, a.add(along), normal, axle, .4f, .04f)
        assertEquals(1, first.count { it.convex })
        assertEquals(.4f, first.single { it.convex }.terrainPoint.z, 1e-6f)
        assertEquals(first.map { it.edgeId to it.convex }, rebuilt.map { it.edgeId to it.convex })
    }

    @Test fun theActualObliqueEdgeDefinesOneFixedPlaneAcrossReorderClippingAndWheelMotion() {
        val skew = .12f
        fun mesh(width: Float, reverse: Boolean): TrackedTerrainSurface {
            val vertices = listOf(-1f to 0f, .4f to .1f, 2f to 0f).flatMap { (z, y) ->
                listOf(Vector3f(-width, y, z - width * skew), Vector3f(width, y, z + width * skew))
            }
            val triangles = listOf(listOf(0, 1, 3), listOf(0, 3, 2), listOf(2, 3, 5), listOf(2, 5, 4))
            return TrackedTerrainSurface(vertices,
                (if (reverse) triangles.reversed().map { it.reversed() } else triangles).flatten().toIntArray())
        }
        val expected = Vector3f(-skew, 0f, 1f).normalize()
        val tracker = TrackedFoldEngagement()
        var coordinate: Float? = null
        for (width in listOf(2f, 1f)) for (reverse in listOf(false, true)) for (pitch in listOf(-.08f, .13f)) {
            val frame = com.jme3.math.Quaternion().fromAngles(pitch, .23f, .17f).toRotationMatrix()
            val a = Vector3f(.01f, .02f, 0f)
            val found = mesh(width, reverse).corners(a, a.add(frame.mult(Vector3f.UNIT_Z, Vector3f())),
                frame.mult(Vector3f.UNIT_Y, Vector3f()), frame.mult(Vector3f.UNIT_X, Vector3f()), .4f, .04f)
            val decision = tracker.advance(found.filter { it.convex }, true, -.003f, -.009f)
            val plane = decision.corner!!.stationPlane(Vector3f.UNIT_Y)!!
            assertTrue(expected.distance(plane.normal) < 1e-6f)
            assertEquals(.4f * expected.z, plane.coordinate, 1e-6f)
            if (coordinate == null) coordinate = plane.coordinate
            assertEquals(coordinate!!, plane.coordinate, 1e-6f, "wheel pose and clipping cannot move a static ridge chart")
            assertEquals(1L, decision.sequence, "the same real edge retains ownership across all rebuilds")
            assertEquals(plane.coordinate, plane.normal.dot(Vector3f(.31f, .1f, .4f + .31f * skew)), 1e-6f)
        }
    }

    @Test fun ridgeStationPlaneRotatesWithTheActualTerrainAndRejectsVerticalOrInvalidRidges() {
        val point = Vector3f(.3f, .2f, .4f)
        val edge = Vector3f(1f, .03f, .12f)
        val plane = TrackedTerrainStation.fromEdge(point, edge, Vector3f.UNIT_Y)!!
        val turn = com.jme3.math.Quaternion().fromAngles(.21f, 1.1f, -.17f).toRotationMatrix()
        val rotated = TrackedTerrainStation.fromEdge(turn.mult(point, Vector3f()), turn.mult(edge, Vector3f()),
            turn.mult(Vector3f.UNIT_Y, Vector3f()))!!
        val expected = turn.mult(plane.normal, Vector3f())
        val sign = if (expected.dot(rotated.normal) >= 0) 1f else -1f
        assertTrue(expected.mult(sign).distance(rotated.normal) < 1e-6f)
        assertEquals(plane.coordinate * sign, rotated.coordinate, 1e-6f)
        assertNull(TrackedTerrainStation.fromEdge(point, Vector3f.UNIT_Y, Vector3f.UNIT_Y))
        assertNull(TrackedTerrainStation.fromEdge(point, Vector3f.ZERO, Vector3f.UNIT_Y))
        assertNull(TrackedTerrainStation.fromEdge(point, edge, Vector3f(Float.NaN, 1f, 0f)))
    }
}
