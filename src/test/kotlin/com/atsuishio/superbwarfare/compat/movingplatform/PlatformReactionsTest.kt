package com.atsuishio.superbwarfare.compat.movingplatform

import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class PlatformReactionsTest {
    private val ship = PlatformKey("overworld", 4, 1)
    private val reactions = PlatformReactions().apply { retain(setOf(ship)) }

    @Test
    fun parkedLoadAcrossWheelsAndSubstepsIsConsumedOnce() {
        val mass = 1200.0
        val weight = mass * 9.81
        repeat(6) {
            for (x in listOf(-1.0, 1.0)) {
                reactions.add(ship, Vec3(x, 0.0, 0.0), Vec3(0.0, weight / 120 / 2, 0.0))
            }
            reactions.publish()
        }
        assertTrue(reactions.drain("nether").isEmpty())
        val result = reactions.drain(ship.dimension).getValue(ship)
        assertEquals(-weight, result.linear.y / 0.05, 1e-8)
        assertEquals(0.0, result.angular.lengthSqr())
        assertTrue(reactions.drain(ship.dimension).isEmpty())
    }

    @Test
    fun offsetSideHitAndFrictionTransferOppositeMomentum() {
        reactions.add(ship, Vec3(0.0, 2.0, 0.0), Vec3(-20.0, 0.0, 5.0))
        assertTrue(reactions.drain(ship.dimension).isEmpty())
        reactions.publish()
        val result = reactions.drain(ship.dimension).getValue(ship)
        assertEquals(20.0, result.linear.x)
        assertEquals(-5.0, result.linear.z)
        assertEquals(-10.0, result.angular.x)
        assertEquals(-40.0, result.angular.z)
    }

    @Test
    fun invalidStaleAndExpiredContactsAreDiscarded() {
        reactions.add(ship, Vec3.ZERO, Vec3(Double.NaN, 0.0, 0.0))
        reactions.publish()
        assertTrue(reactions.drain(ship.dimension).isEmpty())
        reactions.add(ship, Vec3.ZERO, Vec3(0.0, 1.0, 0.0))
        reactions.publish()
        repeat(5) { reactions.retain(setOf(ship)) }
        assertTrue(reactions.drain(ship.dimension).isEmpty())
        reactions.add(ship, Vec3.ZERO, Vec3(0.0, 1.0, 0.0))
        reactions.publish()
        reactions.retain(setOf(ship.copy(generation = 2)))
        reactions.add(ship, Vec3.ZERO, Vec3(0.0, 1.0, 0.0))
        reactions.publish()
        assertTrue(reactions.drain(ship.dimension).isEmpty())
    }
}
