package com.atsuishio.superbwarfare.physics.ground

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import kotlin.math.abs

class GroundSpeedRecoveryTest {
    @Test fun repeatedImpactsPreserveEntrySpeedAcrossPhysicsRates() {
        for (hz in listOf(30, 60, 120)) {
            val assist = GroundStepAssist()
            val dt = 1.0 / hz
            var speed = 12.0
            fun tick(rough: Boolean) {
                val effort = assist.step(dt, 1.0, 18.0, 0.0, true, 0.0, 0.0, speed, 0.0,
                    unevenContact = rough) ?: return
                assertEquals(0.0, effort.lift)
                assertEquals(0.0, effort.pitch)
                speed += effort.push * 9.81 * dt
                assertTrue(speed <= 12.0)
            }
            tick(false)
            repeat(10) {
                speed -= 1.5
                repeat(hz / 2) { tick(it == 0) }
                // Horizontal recovery alone, without counting wheel torque.
                assertTrue(speed > 11.4, "speed=$speed at $hz Hz")
            }
        }
    }

    @Test fun briefUnloadingRestoresSpeedOnlyUponLanding() {
        val assist = GroundStepAssist()
        fun step(speed: Double, grounded: Boolean, throttle: Double = 1.0) =
            assist.step(1.0 / 60, throttle, 15.0 * throttle, 0.0, grounded, 0.0, 0.0, speed, 0.0)
        assertNull(step(10.0, true))
        repeat(4) { assertNull(step(8.0, false)) }
        val landing = step(8.0, true)!!
        assertTrue(landing.push > 0.0)
        assertEquals(0.0, landing.lift)
        assertNull(step(7.0, true, 0.0))
        assertNull(step(7.0, true))
        repeat(30) { assertNull(step(5.0, false)) }
        assertNull(step(5.0, true))
    }

    @Test fun recoveryRespectsTurnsReverseAndDriverLimits() {
        val assist = GroundStepAssist()
        fun push(speed: Double, throttle: Double, steering: Double = 0.0): Double {
            val effort = assist.step(.016, throttle, throttle * 12.0, 0.0, true, 0.0, 0.0, speed, 0.0,
                unevenContact = true, steering = steering)
            return effort?.push ?: 0.0
        }
        assertEquals(0.0, push(-10.0, -1.0))
        val reverse = push(-7.0, -1.0)
        assertTrue(reverse < 0.0)
        assertTrue(abs(push(-7.0, -1.0, 1.0)) < abs(reverse) * .25)
        assertEquals(0.0, push(-7.0, -.5))
        assertEquals(0.0, push(1.0, 1.0))
        assertEquals(0.0, push(13.0, 1.0))
    }

    @Test fun ordinaryFlatRoadSpeedChangesDoNotTriggerRecovery() {
        val recovery = GroundSpeedRecovery()
        repeat(60) {
            val speed = 12.0 - it * .05
            assertEquals(0.0, recovery.step(.016, 1.0, 18.0, speed, 0.0, true, false, 0.0, 9.81))
        }
    }
}
