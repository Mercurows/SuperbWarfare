package com.atsuishio.superbwarfare.physics.tracked

import com.jme3.math.Vector3f
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class TrackedTerrainSurfaceTest {
    private fun strip(vararg profile: Pair<Float, Float>): TrackedTerrainSurface {
        val vertices = profile.flatMap { (z, y) -> listOf(Vector3f(-1f, y, z), Vector3f(1f, y, z)) }
        val indices = (0 until profile.lastIndex).flatMap { i ->
            val a = i * 2
            listOf(a, a + 1, a + 3, a, a + 3, a + 2)
        }
        return TrackedTerrainSurface(vertices, indices.toIntArray())
    }

    @Test fun supportingLinesFindTheActualOffCentreSlopeCornerWithoutSampling() {
        val surface = strip(0f to 0f, .273f to .13f, 1f to 0f)
        val corner = surface.corner(Vector3f(0f, 0f, 0f), Vector3f(0f, 0f, 1f),
            Vector3f.UNIT_Y, Vector3f.UNIT_X, .4f, 0f)!!
        assertEquals(.273f, corner.point.z, 1e-6f)
        assertEquals(.13f, corner.point.y, 1e-6f)
        assertEquals(.13f, corner.clearance, 1e-6f)
    }

    @Test fun aPlanarSlopeAndItsTriangleDiagonalsDoNotCreateAFold() {
        val surface = strip(0f to 0f, .273f to .0546f, .71f to .142f, 1f to .2f)
        assertNull(surface.corner(Vector3f(0f, .04f, 0f), Vector3f(0f, .04f, 1f),
            Vector3f.UNIT_Y, Vector3f.UNIT_X, .4f, .04f))
    }

    @Test fun cornerFollowsWorldTerrainContinuouslyAsTheWheelIntervalMoves() {
        val surface = strip(-2f to 0f, .273f to .13f, 3f to 0f)
        for (shift in listOf(-.03f, -.001f, 0f, .001f, .03f)) {
            val corner = surface.corner(Vector3f(0f, .02f, shift), Vector3f(0f, .02f, 1f + shift),
                Vector3f.UNIT_Y, Vector3f.UNIT_X, .4f, 0f)!!
            assertEquals(.273f, corner.point.z, 1e-5f)
            assertEquals(.13f, corner.point.y, 1e-5f)
        }
    }

    @Test fun aRolledAndYawedBeltKeepsTheActualWorldRidgeAtItsCentrePlane() {
        val surface = strip(-2f to 0f, .273f to .13f, 3f to 0f)
        val rotation = com.jme3.math.Quaternion().fromAngles(.08f, .23f, .17f).toRotationMatrix()
        val along = rotation.mult(Vector3f.UNIT_Z, Vector3f())
        val normal = rotation.mult(Vector3f.UNIT_Y, Vector3f())
        val axle = rotation.mult(Vector3f.UNIT_X, Vector3f())
        val a = Vector3f(0f, .03f, -.1f)
        val corner = surface.corner(a, a.add(along), normal, axle, .4f, .04f)!!
        assertEquals(.273f, corner.terrainPoint.z, 1e-5f)
        assertEquals(.13f, corner.terrainPoint.y, 1e-5f)
        assertEquals(0f, corner.terrainPoint.subtract(a).dot(axle), 1e-5f)
        assertEquals(.04f, corner.point.subtract(corner.terrainPoint).dot(normal), 1e-6f)
    }

    @Test fun aPlateauKeepsItsWorldCornerAcrossNearlyEqualSupportHeights() {
        val surface = strip(-1f to 0f, .35f to .15f, .6f to .15f, 2f to 0f)
        var previous: Vector3f? = null
        var selected: Float? = null
        for (shift in listOf(-.02f, -.01f, 0f, .01f, .02f, .01f, 0f, -.02f)) {
            val a = Vector3f(0f, .08f, shift); val b = Vector3f(0f, .12f, 1f + shift)
            val normal = b.subtract(a).cross(Vector3f.UNIT_X, Vector3f()).normalize()
            val corner = surface.corner(a, b, normal, Vector3f.UNIT_X, .4f, .05f, previous)!!
            if (selected == null) selected = corner.terrainPoint.z
            assertEquals(selected!!, corner.terrainPoint.z, 1e-5f, "near-equal plateau edges must not alternate")
            previous = corner.terrainPoint
        }
    }

    @Test fun aPlateauReleasesTheOldCornerWhenItLeavesTheWheelInterval() {
        val surface = strip(-1f to 0f, .35f to .15f, .6f to .15f, 2f to 0f)
        val first = surface.corner(Vector3f(0f, .1f, 0f), Vector3f(0f, .1f, 1f),
            Vector3f.UNIT_Y, Vector3f.UNIT_X, .4f, 0f)!!
        val moved = surface.corner(Vector3f(0f, .1f, .4f), Vector3f(0f, .1f, 1.4f),
            Vector3f.UNIT_Y, Vector3f.UNIT_X, .4f, 0f, first.terrainPoint)!!
        assertEquals(.6f, moved.terrainPoint.z, 1e-5f)
    }

    @Test fun raysUseActualTriangleFacesAcrossGridEdgesAndRespectHoles() {
        val surface = TrackedTerrainSurface(listOf(
            Vector3f(-2f, 0f, -2f), Vector3f(2f, 0f, -2f), Vector3f(2f, 0f, 2f), Vector3f(-2f, 0f, 2f),
            Vector3f(0f, 1f, -.5f), Vector3f(1f, 1f, -.5f), Vector3f(0f, 1f, .5f)),
            intArrayOf(0, 1, 2, 0, 2, 3, 4, 5, 6))
        assertEquals(.25f, surface.ray(Vector3f(.1f, 2f, 0f), Vector3f(.1f, -2f, 0f))!!, 1e-6f)
        assertEquals(.5f, surface.ray(Vector3f(-1f, 2f, 0f), Vector3f(-1f, -2f, 0f))!!, 1e-6f)
        assertEquals(.5f, surface.ray(Vector3f(-1f, 2f, -1f), Vector3f(1f, -2f, 1f))!!, 1e-6f)
        assertNull(surface.ray(Vector3f(3f, 2f, 0f), Vector3f(3f, -2f, 0f)))
    }
}
