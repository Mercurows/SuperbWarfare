package com.atsuishio.superbwarfare.physics.ground

import kotlin.math.abs
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class GroundRecoveryTest {
    private val recovery = GroundRecovery()
    private fun push(dir: Double = 1.0, speed: Double = 0.0, contacts: Int = 2, count: Int = 12,
                     hull: Boolean = true, brake: Boolean = false) =
        recovery.step(.01, dir, speed, dir * 10, contacts, count, hull, brake)

    @Test fun narrowPillarAndRearRollersAllowEscapeInBothDirections() {
        for (dir in listOf(1.0, -1.0)) {
            assertEquals(0.0, abs(push(dir)))
            repeat(45) { push(dir) }
            assertTrue(push(dir) * dir > 1.0)
            assertEquals(0.0, push(dir, speed = 4.0))
        }
    }

    @Test fun oneLoadedTyreCanPullButFullContactDoesNotBoostNormalLaunch() {
        repeat(50) { assertEquals(0.0, push(contacts = 4, count = 4, hull = false)) }
        repeat(50) { push(contacts = 1, count = 4, hull = false) }
        assertTrue(push(contacts = 1, count = 4, hull = false) > .8)
    }

    @Test fun lossOfSupportOrInputCancelsImmediately() {
        repeat(50) { push() }
        assertTrue(push(contacts = 0, hull = true) > 1.0)
        assertEquals(0.0, push(contacts = 0, hull = false))
        repeat(50) { push() }
        assertEquals(0.0, push(brake = true))
        repeat(50) { push() }
        assertEquals(0.0, push(dir = 0.0))
    }
}
