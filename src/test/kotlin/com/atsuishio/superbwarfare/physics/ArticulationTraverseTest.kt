package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.data.vehicle.subdata.OBBInfo
import net.minecraft.world.phys.Vec2
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ArticulationTraverseTest {
    private val boxes = listOf(
        OBBInfo(size = Vec3(1.0, 0.5, 1.0), transform = "Turret"),
        OBBInfo(size = Vec3(0.1, 0.1, 1.0), transform = "Barrel"),
    )

    private fun resolve(traverse: Vec2?) = ArticulationResolver.resolve(
        ArticulationSource(
            Vec3(0.0, 2.0, 0.0), Vec3(0.0, 0.3, 0.5), boxes, Vec2(-514f, 514f), Vec2(-10f, 45f), traverse,
        ),
        Vec3.ZERO,
    )

    @Test
    fun authoredTraverseSetsTheServoRateOfEachAxis() {
        // [pitch, yaw] degrees per 20 Hz tick.
        val (turret, barrel) = resolve(Vec2(12.5f, 10f))

        assertEquals(Math.toRadians(200.0), turret!!.maxRateRadPerS, 1.0e-9)
        assertEquals(Math.toRadians(250.0), barrel!!.maxRateRadPerS, 1.0e-9)
        assertEquals(turret.maxRateRadPerS / 0.035, turret.maxAccelRadPerS2, 1.0e-9)
    }

    @Test
    fun withoutAnAuthoredTraverseTheServoDefaultsStay() {
        val (turret, barrel) = resolve(null)

        assertEquals(Math.toRadians(40.0), turret!!.maxRateRadPerS, 1.0e-9)
        assertEquals(Math.toRadians(40.0), barrel!!.maxRateRadPerS, 1.0e-9)
    }
}
