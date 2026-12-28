package com.atsuishio.superbwarfare.entity.vehicle.utils

import com.atsuishio.superbwarfare.tools.OBB
import net.minecraft.world.phys.Vec3
import org.joml.Quaterniond
import org.joml.Vector3d
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class VehicleImpactTest {
    private fun part(x: Double, speed: Double = 0.0, z: Double = 0.0): VehicleImpact.Part {
        val box = OBB(Vector3d(x, 0.0, z), Vector3d(0.25), Quaterniond(), OBB.Part.EMPTY)
        return VehicleImpact.Part(null, box, box.move(Vec3(-speed, 0.0, 0.0)))
    }

    private fun barrel(angle: Double): VehicleImpact.Part {
        val box = OBB(Vector3d(), Vector3d(5.0, 0.1, 0.1), Quaterniond(), OBB.Part.TURRET)
        return VehicleImpact.Part(null, box, box.copy(rotation = Quaterniond().rotateY(angle)))
    }

    @Test fun stationaryHullCanStrikeAtBarrelTipButNotAtPivot() {
        val gun = listOf(barrel(0.2))
        val tip = VehicleImpact.strongest(gun, listOf(part(4.0)), false)!!
        assertTrue(tip.velocity.z > 0.7)
        assertNull(VehicleImpact.strongest(gun, listOf(part(0.5)), false))
        assertNull(VehicleImpact.strongest(listOf(barrel(0.02)), listOf(part(4.0)), false))
        assertEquals(-tip.velocity.z, VehicleImpact.strongest(listOf(part(4.0)), gun, true)!!.velocity.z, 1e-8)
    }

    @Test fun opposingVehiclesUseBothVelocitiesAtTouch() {
        val a = listOf(part(0.0, 0.5))
        val b = listOf(part(0.5, -0.7))
        assertEquals(1.2, VehicleImpact.strongest(a, b, true)!!.velocity.x, 1e-8)
        assertEquals(-1.2, VehicleImpact.strongest(b, a, true)!!.velocity.x, 1e-8)
    }

    @Test fun onlyTheMovingVehicleIsTheStrikerInEitherOrder() {
        val wall = listOf(part(0.5))
        val moving = listOf(part(0.0, 0.7))
        val forward = VehicleImpact.strongest(moving, wall, true)!!
        val reverse = VehicleImpact.strongest(wall, moving, true)!!
        assertTrue(forward.firstApproach > forward.secondApproach)
        assertEquals(forward.firstApproach, reverse.secondApproach, 1e-8)
        assertNull(VehicleImpact.strongest(wall, moving, false))
    }

    @Test fun sweepCatchesPassThroughAndSelectsOneHit() {
        val hit = VehicleImpact.strongest(listOf(part(1.0, 2.0), part(0.0, 0.6)), listOf(part(0.0)), false)
        assertEquals(2.0, hit!!.velocity.x, 1e-8)
    }

    @Test fun sharedMotionSeparationAndSlidingAreHarmless() {
        val moving = listOf(part(0.0, 1.0))
        assertNull(VehicleImpact.strongest(moving, listOf(part(0.5, 1.0)), true))
        assertNull(VehicleImpact.strongest(listOf(part(0.0, -0.4)), listOf(part(0.5)), false))
        assertNull(VehicleImpact.strongest(moving, listOf(part(0.0, z = 0.6)), false))
    }
}
