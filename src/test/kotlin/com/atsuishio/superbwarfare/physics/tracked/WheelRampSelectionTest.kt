package com.atsuishio.superbwarfare.physics.tracked

import com.atsuishio.superbwarfare.physics.CollisionPart
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class WheelRampSelectionTest {
    private val face = RampFace(RampDirection.SOUTH, 0.0, 0, 0.0, 1.0)
    private fun wheel(x: Double = 0.5, z: Double = -2.0, vx: Double = 0.0, vz: Double = 2.0) =
        WheelPath(x, 0.0, z, vx, vz, 0.4, 0.2)

    private fun mesh(vararg wheels: WheelPath, previous: WheelRampSelection? = null, hull: List<HullPath> = emptyList()): TerrainMeshPlan {
        val boxes = listOf(TerrainBox(-4.0, -1.0, -4.0, 4.0, 0.0, 4.0), TerrainBox(0.0, 0.0, 0.0, 1.0, 1.0, 1.0))
        return TrackedTerrainMeshPlanner.build(boxes, CompiledTerrain(true, 1.0, 1.0, 8, 4, 4, runPerRise = 1.0),
            0.0, 0.0, 0.0, 42L, rampGate = RampGate.WORLD.copy(wheelSelection = WheelRampSelection(wheels.toList(), previous, hull)))
    }

    private fun hull(x: Double = 0.5, y: Double = 0.8, z: Double = -2.5, vz: Double = 2.0,
                     yaw: Double = 0.0, part: CollisionPart = CollisionPart(Vec3(0.9, 0.25, 1.0), Vec3.ZERO)) =
        HullPath(part, Vec3(x, y, z), Quaternionf(), Vec3(0.0, 0.0, vz), yaw)

    @Test fun centerBlockBetweenWheelsTriggersHullRampAndRefresh() {
        val wheels = listOf(wheel(x = -0.5), wheel(x = 1.5))
        val clear = mesh(*wheels.toTypedArray())
        assertEquals(0, clear.rampCount)
        val moving = listOf(hull())
        assertTrue(clear.wheelSelection!!.changed(wheels, moving))
        val plan = mesh(*wheels.toTypedArray(), hull = moving)
        assertTrue(plan.surface!!.supportHeightAt(0.5, -0.5, -0.1, 1.2)!! > 0.4)
        assertTrue(plan.surface!!.supportHeightAt(-0.5, 0.5, -0.1, 1.2)!! < 0.1)
        assertTrue(plan.wheelSelection!!.stale(wheels, listOf(hull(vz = -2.0))))
        assertFalse(plan.wheelSelection!!.changed(wheels, listOf(hull(z = -1.2, vz = 0.0))))
    }

    @Test fun hullRespectsClearanceSideGapsRotationAndReverse() {
        fun hits(path: HullPath) = path.hits(face, 1.0, false)
        assertFalse(hits(hull(x = -0.9)))
        assertFalse(hits(hull(y = 1.26)))
        assertFalse(hits(hull(vz = 0.0)))
        assertFalse(hits(hull(vz = -2.0)))
        assertTrue(mesh(hull = listOf(hull(z = 3.5, vz = -2.0))).rampCount > 0)
        val narrow = CollisionPart(Vec3(0.2, 0.2, 1.0), Vec3(-1.0, 0.0, 0.0))
        assertFalse(hits(hull(part = narrow)))
        assertTrue(hits(hull(part = narrow.copy(rotation = Quaternionf().rotationY(1.5707964f)))))
        val east = RampFace(RampDirection.EAST, 1.6, -1, 0.0, 1.0)
        assertTrue(hull(z = -1.2, vz = 0.0, yaw = 0.5).hits(east, 1.0, false))
        assertFalse(hull(z = -1.2, vz = 0.0, yaw = 0.05).hits(east, 1.0, false))
        assertFalse(hull(z = -1.2, vz = 0.0, yaw = -0.5).hits(east, 1.0, false))
    }

    @Test fun onlyIntersectedFaceGetsAnApproach() {
        val parked = mesh(wheel(vz = 0.0))
        assertEquals(0, parked.rampCount)
        assertEquals(0, mesh(wheel(x = -0.21), wheel(x = 1.21)).rampCount)
        assertTrue(parked.wheelSelection!!.changed(listOf(wheel(x = -0.19))))
        val approaching = mesh(wheel(x = -0.19))
        assertTrue(approaching.rampCount > 0)
        assertNotEquals(parked.contentHash, approaching.contentHash)
        val surface = approaching.surface!!
        fun height(x: Double, z: Double) = surface.supportHeightAt(x, z, -0.1, 1.2)!!
        assertTrue(height(0.5, -0.5) > 0.4)
        assertTrue(height(-0.5, 0.5) < 0.1)
        assertTrue(height(1.5, 0.5) < 0.1)
        assertTrue(height(0.5, 1.5) < 0.1)
        assertTrue(height(0.5, 0.5) >= 1.0)
    }

    @Test fun diagonalReverseAndFiniteLookahead() {
        fun needs(w: WheelPath) = face.needed(listOf(w), 1.0, false)
        assertTrue(needs(wheel(x = -1.5, vx = 2.0)))
        assertFalse(needs(wheel(x = 0.5, vx = 2.0)))
        assertFalse(needs(wheel(z = -10.0)))
        assertFalse(needs(wheel(vz = -2.0)))
        assertFalse(needs(wheel(x = -0.2)))
        assertTrue(mesh(wheel(z = 3.0, vz = -2.0)).rampCount > 0)
    }

    @Test fun stopBeforeToeCancelsButStopOnRampKeepsSupport() {
        val selection = mesh(wheel()).wheelSelection!!
        assertTrue(selection.stale(listOf(wheel(vz = 0.0))))
        val stopped = wheel(z = -0.5, vz = 0.0)
        assertFalse(selection.changed(listOf(stopped)))
        assertTrue(mesh(stopped, previous = selection).rampCount > 0)
        assertEquals(0, mesh(stopped).rampCount)
        assertTrue(selection.changed(listOf(wheel(z = 2.0))))
    }
}
