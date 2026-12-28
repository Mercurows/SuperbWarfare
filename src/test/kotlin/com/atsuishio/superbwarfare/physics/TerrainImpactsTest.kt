package com.atsuishio.superbwarfare.physics

import com.jme3.math.Vector3f
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class TerrainImpactsTest {
    private val wall = Vector3f(-1f, 0f, 0f)
    private val floor = Vector3f(0f, 1f, 0f)
    private val impacts = TerrainImpacts()

    @Test fun wallUsesWholeHullSpeedBeforeStopping() {
        impacts.observe(Vec3(12.0, 0.0, 16.0), wall, 0f, false)
        impacts.observe(Vec3.ZERO, wall, 0f, false)
        val hit = impacts.drain(false, 0f)!!
        assertEquals(1.0, hit.speed)
        assertEquals(11.52f, hit.damage(false, 0f), 0.0001f)
        assertNull(impacts.drain(false, 0f))
    }

    @Test fun hardLandingUsesVerticalThresholdAndTotalSpeed() {
        impacts.observe(Vec3(16.0, -12.0, 0.0), floor, 0f, false)
        val hit = impacts.drain(false, 0f)!!
        assertEquals(1.728f, hit.damage(false, 0f), 0.0001f)
    }

    @Test fun unsafeAircraftLandingUsesWholeSpeedAndRoll() {
        val velocity = Vec3(24.0, -7.0, 0.0)
        impacts.observe(velocity, floor, 0f, true)
        assertNull(impacts.drain(false, 0f))
        impacts.observe(velocity, floor, 0f, true)
        val crash = impacts.drain(true, 30f)!!
        assertEquals(10.115f, crash.damage(true, 30f), 0.0001f)
    }

    @Test fun restingSlidingRecedingAndDisabledContactsDoNotHurt() {
        impacts.observe(Vec3(50.0, 0.0, 0.0), floor, 0f, true)
        impacts.observe(Vec3(0.0, 0.0, 50.0), wall, 0f, false)
        impacts.observe(Vec3(-20.0, 0.0, 0.0), wall, 0f, false)
        impacts.observe(Vec3(0.0, 20.0, 0.0), floor, 0f, false)
        impacts.observe(Vec3(50.0, 0.0, 0.0), wall, 5000f, false)
        impacts.observe(Vec3(4.0, 0.0, 0.0), wall, 0f, false)
        assertNull(impacts.drain(true, 0f))
    }

    @Test fun fastDownhillTravelIsNotALanding() {
        val slope = Vector3f(0.6f, 0.8f, 0f)
        impacts.observe(Vec3(24.0, -18.0, 0.0), slope, 0f, false)
        assertNull(impacts.drain(false, 0f))
    }

    @Test fun multiplePartsAndSubstepsResolveOnceAtHighestDamage() {
        impacts.observe(Vec3(0.0, -40.0, 0.0), floor, 0f, false)
        impacts.observe(Vec3(0.0, -10.0, 0.0), floor, 0f, false)
        impacts.observe(Vec3(10.0, 0.0, 0.0), wall, 0f, false)
        assertEquals(-2.0, impacts.drain(false, 0f)!!.verticalSpeed!!)
        assertNull(impacts.drain(false, 0f))
    }
}
