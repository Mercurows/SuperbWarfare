package com.atsuishio.superbwarfare.entity.vehicle.utils

import com.atsuishio.superbwarfare.data.vehicle.subdata.CollisionLevel
import com.atsuishio.superbwarfare.physics.BlockContacts
import com.jme3.math.Vector3f
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class VehicleBlockCollisionTest {
    @Test fun highestServerTierIncludesLowerTiersUpToVehicleCap() {
        for (server in 0..4) for (vehicle in 0..4) {
            val mask = VehicleBlockCollision.tierMask(vehicle, server)
            for (tier in 1..4) {
                assertEquals(tier <= server && tier <= vehicle, mask and (1 shl (tier - 1)) != 0,
                    "server=$server vehicle=$vehicle tier=$tier")
            }
        }
    }

    @Test fun hardSettingBreaksSoftFoliageWhileInsideWithoutGrantingHardDamage() {
        val mask = VehicleBlockCollision.tierMask(vehicleLevel = 2, serverLevel = 3)
        val part = VehicleImpact.axisAligned(AABB(0.5, 0.0, 0.0, 1.5, 1.0, 1.0), Vec3(0.25, 0.0, 0.0))
        val foliage = AABB(0.0, 0.0, 0.0, 1.0, 1.0, 1.0)
        val speed = VehicleImpact.blockSpeed(part, foliage, passThrough = true)
        assertEquals(0.25, speed, 1e-8)
        val limits = listOf(CollisionLevel.Limit(0f, 0f, true), CollisionLevel.Limit(1f, 0.5f, false))
        assertTrue(VehicleBlockCollision.permits(mask and 1, limits, 0f, speed))
        assertFalse(VehicleBlockCollision.permits(mask and 2, limits, 0f, speed))
        assertFalse(VehicleBlockCollision.permits(mask and 4, limits, 1f, speed))
        assertEquals(0.0, VehicleImpact.blockSpeed(part, foliage.move(0.0, 0.0, 2.0), passThrough = true))
    }

    @Test fun tierPowerSpeedAndStrictEquality() {
        val limits = listOf(CollisionLevel.Limit(1f, 0.5f, false), CollisionLevel.Limit(1f, 0.5f, true))
        assertFalse(VehicleBlockCollision.permits(0, limits, 2f, 2.0))
        assertFalse(VehicleBlockCollision.permits(1, limits, 1f, 0.5))
        assertTrue(VehicleBlockCollision.permits(2, limits, 1f, 0.5))
        assertTrue(VehicleBlockCollision.permits(1, limits, 0f, 0.6))
        assertTrue(VehicleBlockCollision.permits(1, limits, 1.1f, 0.2))
        assertFalse(VehicleBlockCollision.permits(4, limits, 1f, 0.0))
        assertTrue(VehicleBlockCollision.permits(4, limits, 0f, 0.15))
    }

    @Test fun beastModeHasBothHardnessBounds() {
        assertFalse(VehicleBlockCollision.beastly(-1f))
        assertFalse(VehicleBlockCollision.beastly(0f))
        assertTrue(VehicleBlockCollision.beastly(4f))
        assertFalse(VehicleBlockCollision.beastly(50f))
    }

    @Test fun sweepCrossesThinBlockWithoutBreakingRoadOrAdjacentBlock() {
        val part = VehicleImpact.axisAligned(AABB(2.0, 1.0, 0.0, 3.0, 2.0, 1.0), Vec3(3.0, 0.0, 0.0))
        assertEquals(3.0, VehicleImpact.blockSpeed(part, AABB(1.0, 1.0, 0.0, 1.1, 2.0, 1.0)))
        assertEquals(0.0, VehicleImpact.blockSpeed(part, AABB(1.0, 0.0, 0.0, 2.0, 1.0, 1.0)))
        assertEquals(0.0, VehicleImpact.blockSpeed(part, AABB(1.0, 0.0, 0.0, 2.0, 1.04, 1.0)))
        assertEquals(0.0, VehicleImpact.blockSpeed(part, AABB(1.0, 1.0, 1.0, 2.0, 2.0, 2.0)))
    }

    @Test fun solidWallKeepsPeakPreSolveSpeedOnce() {
        val contacts = BlockContacts()
        contacts.beginTick(true)
        val point = Vector3f(2f, 1.5f, 0.5f)
        val wall = Vector3f(-1f, 0f, 0f)
        contacts.observe(Vec3(12.0, 0.0, 0.0), wall, point)
        contacts.observe(Vec3(5.0, 0.0, 0.0), wall, point)
        contacts.observe(Vec3(12.0, -2.5, 0.0), Vector3f(0f, 1f, 0f), Vector3f())
        contacts.beginTick(true)
        assertEquals(mapOf(BlockPos(2, 1, 0) to 0.6), contacts.current)
        contacts.beginTick(true)
        assertTrue(contacts.current.isEmpty())
    }
}
