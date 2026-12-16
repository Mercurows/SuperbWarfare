package com.atsuishio.superbwarfare.physics.tracked

import net.minecraft.world.phys.Vec3
import org.joml.Quaterniond
import org.joml.Vector3d
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class TrackedJunctionPlaneTest {
    private val axes = listOf(Vec3(1.0, 0.0, 0.0), Vec3(0.0, 1.0, 0.0), Vec3(0.0, 0.0, 1.0))
    private fun rotate(q: Quaterniond, p: Vec3) = q.transform(Vector3d(p.x, p.y, p.z)).let { Vec3(it.x, it.y, it.z) }

    @Test fun bothInstalledSurfaceRotationsMatchIndependentFiniteDifferencesAndVirtualWork() {
        val frame = Quaterniond().rotateXYZ(.21, 1.1, -.17)
        val a = rotate(frame, Vec3(0.0, -.3, 1.0).normalize())
        val b = rotate(frame, Vec3(0.0, .17, 1.0).normalize())
        val plane = TrackedJunctionPlane.between(a, b)
        val epsilon = 1e-5
        for (side in 0..1) for (axis in axes) {
            fun value(sign: Double): Vec3 {
                val q = Quaterniond().rotationAxis(sign * epsilon, axis.x, axis.y, axis.z)
                return TrackedJunctionPlane.between(if (side == 0) rotate(q, a) else a,
                    if (side == 1) rotate(q, b) else b).direction
            }
            val numeric = value(1.0).subtract(value(-1.0)).scale(1 / (2 * epsilon))
            val derivative = if (side == 0) plane.previous else plane.next
            assertTrue(numeric.distanceTo(derivative.velocity(axis)) < 1e-10)
        }
        val wa = Vec3(.2, -.3, .1); val wb = Vec3(-.12, .17, .3)
        val torque = Vec3(2.0, -7.0, 3.0)
        val reactions = plane.reaction(torque)
        val rate = plane.rate(wa, wb)
        assertEquals(torque.dot(plane.direction.cross(rate)), reactions.first.dot(wa) + reactions.second.dot(wb), 1e-12)
        val sum = reactions.first.add(reactions.second)
        assertTrue(sum.distanceTo(torque.subtract(plane.direction.scale(torque.dot(plane.direction)))) < 1e-12)
    }

    @Test fun aSharedCutConnectsTheActualWidthAndThicknessEdgesOnBothPitchDirections() {
        for (angle in listOf(-.4, -.02, 0.0, .3)) {
            val a = Vec3(0.0, -.1, 1.0).normalize()
            val b = rotate(Quaterniond().rotateX(angle), a)
            val n = TrackedJunctionPlane.between(a, b).direction
            for (x in listOf(-.2, .2)) for (y in listOf(-.03, .03)) {
                fun cut(d: Vec3): Vec3 {
                    val transverse = Vec3(1.0, 0.0, 0.0).scale(x).add(d.cross(Vec3(1.0, 0.0, 0.0)).scale(y))
                    return transverse.subtract(d.scale(n.dot(transverse) / n.dot(d)))
                }
                assertTrue(cut(a).distanceTo(cut(b)) < 1e-12, "two real faces coincide without averaging the captured endpoints")
            }
        }
    }

    @Test fun coincidentZeroHalvesUseTheSameTwoLiveNeighboursThroughFoldCollapse() {
        val previous = Vec3(0.0, -.2, 1.0).normalize(); val next = Vec3(0.0, .1, 1.0).normalize()
        val expected = TrackedJunctionPlane.between(previous, next)
        val surfaces = listOf(TrackedJunctionPlane.Surface(previous, 1.0), TrackedJunctionPlane.Surface(Vec3(1.0, 0.0, 0.0), 0.0),
            TrackedJunctionPlane.Surface(Vec3(0.0, 1.0, 0.0), 0.0), TrackedJunctionPlane.Surface(next, 1.0))
        for (join in 1..3) assertEquals(expected.direction, TrackedJunctionPlane.at(surfaces, join).direction)
        assertTrue(expected.direction.distanceTo(TrackedJunctionPlane.between(previous.scale(1.0000001), next.scale(.9999999)).direction) < 1e-12)
        assertThrows(IllegalArgumentException::class.java) { TrackedJunctionPlane.between(previous, previous.scale(-1.0)) }
        assertThrows(IllegalArgumentException::class.java) { TrackedJunctionPlane.at(surfaces.map { it.copy(length = 0.0) }, 1) }
    }
}
