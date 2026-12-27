package com.atsuishio.superbwarfare.physics.ground

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class GroundStepAssistTest {
    private val assist = GroundStepAssist()

    private fun step(face: Double = 1.0, grounded: Boolean = true, throttle: Double = 1.0,
                     nose: Double = 0.12, speed: Double = 0.0, up: Double = 0.0, rate: Double = 0.0) =
        assist.step(1.0 / 60, throttle, 18.0 * throttle, face, grounded, nose, rate, speed, up)

    @Test fun singleCurbAtSpeedCannotSustainLiftOrPitchAfterCrossing() {
        assertNull(step(face = 0.0, speed = 10.0))
        repeat(12) {
            val impact = step(speed = 9.0)!!
            assertTrue(impact.pitch in -0.15..0.0 && impact.lift <= 0.13)
        }
        val rising = step(speed = 9.0, up = 2.0, rate = 1.0)!!
        assertTrue(rising.pitch > 0.0)
        assertEquals(0.0, rising.lift)
        val clear = step(face = 0.0, rate = 0.8)!!
        assertTrue(clear.pitch > 0.0)
        assertEquals(0.0, clear.lift)
        assertEquals(0.0, clear.push)
    }

    @Test fun blockedStartBuildsAssistanceButNeverLiftsWithFullWeight() {
        val first = step()!!
        repeat(24) { step() }
        val stuck = step()!!
        assertTrue(stuck.lift > first.lift && stuck.lift < 0.75)
        assertTrue(stuck.push > 0.5 && stuck.pitch < first.pitch)
        val reverse = step(throttle = -1.0, nose = -0.12)!!
        assertTrue(reverse.pitch > 0.0 && reverse.lift > 0.0 && reverse.push < 0.0)
    }

    @Test fun airborneHullReceivesNoAssistEvenImmediatelyAfterImpact() {
        assertNull(step(grounded = false))
        assertNotNull(step())
        assertNull(step(grounded = false))
        assertNull(step(face = 0.0, grounded = false))
        assertNotNull(step())
    }

    @Test fun crestAndInputReleaseStopAssistance() {
        val crest = step(nose = .74, up = 7.0, rate = 1.0)!!
        assertEquals(0.0, crest.lift)
        assertTrue(crest.pitch > 0.0)
        assertNull(step(throttle = 0.0))
        assertNull(step(face = 0.0))
        assertNotNull(step())
        assertNull(step(throttle = -1.0, face = 0.0))
        assertNull(step(nose = .92))
    }

    @Test fun unloadedDrivenAxleStillReportsTheImpact() {
        val contacts = GroundContactBudget(1, 10000.0, 1f)
        contacts.record(0, true, 0.0, 0.0, 0.0, 0.0)
        contacts.prepareClimb(1.0, .1, 1.0)
        assertEquals(1.0, contacts.stepContact)
    }
}
