package com.atsuishio.superbwarfare.physics.air

import cn.solarmoon.spark_core.physics.body.ContactSnapshot
import com.atsuishio.superbwarfare.physics.VehicleImpact
import net.minecraft.world.phys.Vec3
import java.util.ArrayDeque

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AirImpactClassifierTest {
    @Test
    fun combineOnlyParallelContactsInOneStepAndCountSweptEntryOnce() {
        val accumulator = AirImpactAccumulator(1000.0)
        val output = ArrayDeque<VehicleImpact>()
        val up = Vec3(0.0, 1.0, 0.0)
        val wall = Vec3(1.0, 0.0, 0.0)
        fun hit(normal: Vec3, speed: Double, impulse: Float) {
            accumulator.contact(null, ContactSnapshot(Vec3.ZERO, normal, normal.scale(impulse.toDouble()), speed, impulse))
        }
        repeat(4) { hit(up, 12.0, 3000f) }
        accumulator.sweptTerrain(wall, 60.0, Vec3.ZERO)
        hit(wall, 10.0, 10000f)
        accumulator.finishStep(output)
        assertEquals(2, output.size)
        assertEquals(12000f, output.remove().contact.normalImpulse)
        val swept = output.remove().contact
        assertEquals(60000f, swept.normalImpulse)
        assertEquals(60.0, swept.closingSpeed)
        hit(up, 1.0, 1000f)
        accumulator.finishStep(output)
        assertEquals(1000f, output.single().contact.normalImpulse)
    }

    @Test
    fun firstWaterEntryStartsFourTickCooldownEvenAfterTickWrap() {
        var last: Int? = null
        val accepted = (20..29).filter { tick ->
            val ready = AirImpactClassifier.canApplyDitching(tick, last)
            if (ready) last = tick
            ready
        }
        assertEquals(listOf(20, 24, 28), accepted)
        assertTrue(AirImpactClassifier.canApplyDitching(Int.MIN_VALUE + 2, Int.MAX_VALUE - 1))
    }


    @Test
    fun `skid helicopter gentle landing deals zero damage`() {
        val out = AirImpactClassifier.classifyHullImpact(
            kind = AirCraftKind.HELICOPTER,
            gearLayout = LandingGearLayout.SKID,
            effectiveImpactMps = 4.2,
            closingSpeedMps = 4.2,
            contactNormalY = 1.0,
            chassisUpY = 0.99,
            gearDeploy = 1.0,
            maxHealth = 100f,
            currentHealth = 100f,
            isWreck = false,
            sympatheticDetonated = false,
        )
        assertEquals(AirImpactSeverity.NONE, out.severity)
        assertEquals(0f, out.damageAmount)
    }

    @Test
    fun `gear-up survivable belly slide deals mild scrape damage without instant wreck`() {
        val out = AirImpactClassifier.classifyHullImpact(
            kind = AirCraftKind.FIXED_WING,
            gearLayout = LandingGearLayout.RETRACTABLE_WHEEL,
            effectiveImpactMps = 8.5,
            closingSpeedMps = 12.0,
            contactNormalY = 0.98,
            chassisUpY = 0.95,
            gearDeploy = 0.0,
            maxHealth = 200f,
            currentHealth = 200f,
            isWreck = false,
            sympatheticDetonated = false,
        )
        assertEquals(AirImpactSeverity.BELLY_SLIDE, out.severity)
        assertTrue(out.spawnScrapeSparks)
        assertTrue(out.damageAmount in 2f..12f, "Belly slide damage should remain gentle scrape, got ${out.damageAmount}")
        assertTrue(200f - out.damageAmount > 180f)
    }

    @Test
    fun `high speed mountain crash is catastrophic while guarding sympathetic detonation`() {
        val out = AirImpactClassifier.classifyHullImpact(
            kind = AirCraftKind.FIXED_WING,
            gearLayout = LandingGearLayout.RETRACTABLE_WHEEL,
            effectiveImpactMps = 35.0,
            closingSpeedMps = 38.0,
            contactNormalY = 0.25,
            chassisUpY = 0.85,
            gearDeploy = 0.0,
            maxHealth = 200f,
            currentHealth = 80f,
            isWreck = false,
            sympatheticDetonated = false,
        )
        assertEquals(AirImpactSeverity.CATASTROPHIC_CRASH, out.severity)
        assertTrue(80f - out.damageAmount <= 0f, "Catastrophic crash should bring aircraft to wreck state")
        // 不得扣穿 -maxHealth 导致跳过 sympatheticDetonated
        assertTrue(80f - out.damageAmount > -200f)

        val whileWreck = AirImpactClassifier.classifyHullImpact(
            kind = AirCraftKind.FIXED_WING,
            gearLayout = LandingGearLayout.RETRACTABLE_WHEEL,
            effectiveImpactMps = 30.0,
            closingSpeedMps = 30.0,
            contactNormalY = 1.0,
            chassisUpY = 0.0,
            gearDeploy = 0.0,
            maxHealth = 200f,
            currentHealth = -10f,
            isWreck = true,
            sympatheticDetonated = false,
        )
        assertEquals(0f, whileWreck.damageAmount)
        assertTrue(whileWreck.capBelowWreckDiscard)
    }

    @Test
    fun `water ditching separates slow soak from violent crash`() {
        val gentle = AirImpactClassifier.classifyFluidDitching(
            speedMps = 5.0,
            maxHealth = 150f,
            currentHealth = 150f,
            isWreck = false,
            sympatheticDetonated = false,
        )
        assertEquals(AirImpactSeverity.BELLY_SLIDE, gentle.severity)
        assertTrue(gentle.damageAmount in 0.5f..5f)

        val violent = AirImpactClassifier.classifyFluidDitching(
            speedMps = 32.0,
            maxHealth = 150f,
            currentHealth = 150f,
            isWreck = false,
            sympatheticDetonated = false,
        )
        assertEquals(AirImpactSeverity.CATASTROPHIC_CRASH, violent.severity)
        assertTrue(violent.damageAmount > 10f)
    }
}
