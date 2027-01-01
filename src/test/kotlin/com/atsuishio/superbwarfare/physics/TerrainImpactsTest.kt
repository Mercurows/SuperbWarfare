package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.entity.vehicle.damage.DamageModify
import com.jme3.math.Vector3f
import com.simsilica.mathd.Vec3d
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class TerrainImpactsTest {
    private val wall = Vector3f(-1f, 0f, 0f)
    private val floor = Vector3f(0f, 1f, 0f)
    private val impacts = TerrainImpacts()

    @Test fun scrapeSurvivesFlatArmorWithoutBoostingOtherHits() {
        val scrape = 0.6f
        val afterDefault = DamageModify.reduceDamage(scrape, 5f, scrape)
        assertEquals(scrape, DamageModify.reduceDamage(afterDefault, 10f, scrape))
        assertEquals(0f, DamageModify.reduceDamage(scrape, 5f, 0f))
        assertEquals(0f, DamageModify.reduceDamage(0f, 5f, scrape))
        assertEquals(0.3f, DamageModify.reduceDamage(0.3f, 5f, scrape))
        assertEquals(15f, DamageModify.reduceDamage(20f, 5f, scrape))
    }

    @Test fun overturnedHelicopterScrapesOncePerIntervalWithoutConsumingWallHit() {
        val sideways = Quaternionf().rotateZ(1.57f)
        val inverted = Quaternionf().rotateX(3.14f)
        repeat(6) { impacts.observe(Vec3(5.0, 0.0, 0.0), floor, 0f, true, sideways) }
        impacts.observe(Vec3(11.0, 0.0, 0.0), floor, 0f, true, sideways)
        assertEquals(1.5f, impacts.drainScrape(10), 1e-5f)
        impacts.observe(Vec3(8.0, 0.0, 0.0), floor, 0f, true, inverted)
        impacts.observe(Vec3(8.0, 0.0, 0.0), wall, 0f, true, inverted)
        assertEquals(0f, impacts.drainScrape(11))
        assertEquals(0.4, impacts.drain(false, 0f)!!.speed)
        assertEquals(0f, impacts.drainScrape(20))
        impacts.observe(Vec3(5.0, 0.0, 0.0), floor, 0f, true, inverted)
        assertEquals(0.6f, impacts.drainScrape(21), 1e-5f)
    }

    @Test fun scrapeRequiresGroundTiltAndTangentialMotion() {
        val tipped = Quaternionf().rotateZ(1.57f)
        val velocity = Vec3(10.0, 0.0, 0.0)
        impacts.observe(velocity, floor, 0f, true)
        impacts.observe(velocity, floor, 0f, true, Quaternionf().rotateZ(0.7f))
        impacts.observe(velocity, floor, 0.5f, true, tipped)
        impacts.observe(velocity, wall, 0f, true, tipped)
        impacts.observe(Vec3.ZERO, floor, 0f, true, tipped)
        impacts.observe(Vec3(0.0, -20.0, 0.0), floor, 0f, true, tipped)
        impacts.observe(Vec3(0.0, 0.0, 0.8), floor, 0f, true, tipped)
        assertEquals(0f, impacts.drainScrape(10))
    }

    @Test fun movingWallAndRotatingDeckUseTheHullVelocityAtTheSamePoint() {
        val p = Vec3d(4.0, 0.0, 3.0)
        val spin = Vec3(0.0, 3.0, 0.0)
        val deck = DeckMotion().set(Vec3.ZERO, Vec3(20.0, 0.0, 0.0), spin)
        val hull = DeckMotion().set(Vec3(0.0, 0.0, 2.0), Vec3(26.0, 0.0, 0.0), spin)
        impacts.observePlatform(hull, deck, p, wall, 0f, false)
        impacts.observePlatform(hull, deck, p, floor, 0f, true, Quaternionf().rotateZ(1.57f))
        assertNull(impacts.drain(false, 0f))
        assertEquals(0f, impacts.drainScrape(40))
        hull.set(Vec3.ZERO, Vec3.ZERO, Vec3.ZERO)
        deck.set(Vec3.ZERO, Vec3(-12.0, 0.0, 0.0), Vec3.ZERO)
        impacts.observePlatform(hull, deck, p, wall, 0f, false)
        assertEquals(0.6, impacts.drain(false, 0f)!!.speed, 1e-9)
        deck.set(Vec3.ZERO, Vec3(20.0, 12.0, 0.0), Vec3.ZERO)
        hull.set(Vec3.ZERO, Vec3(20.0, 0.0, 0.0), Vec3.ZERO)
        impacts.observePlatform(hull, deck, p, floor, 0f, true)
        assertEquals(-0.6, impacts.drain(false, 0f)!!.verticalSpeed!!, 1e-9)
    }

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
