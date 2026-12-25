package com.atsuishio.superbwarfare.physics.ground

import org.joml.Vector3d
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class GroundRunningSoundTest {
    @Test fun gearChangeSuppressesLongitudinalNoiseButKeepsSkidsAndWheelLockAudible() {
        val gate = TyreSkidGate()
        fun step(lateral: Double, locked: Boolean) =
            gate.update(.01, true, 1.0, .08, .03, lateral, locked, reversing = true)
        repeat(100) { assertEquals(0f, step(0.0, false)) }
        repeat(20) { step(.04, false) }
        assertTrue(step(.04, false) > 0f)
        assertEquals(0f, step(0.0, false))
        repeat(10) { step(0.0, true) }
        assertTrue(step(0.0, true) > 0f)
    }

    @Test fun tyresNeedLoadAndSustainedRelativeTravel() {
        for (hz in listOf(30, 60, 100, 120)) {
            val dt = 1.0 / hz
            val gate = TyreSkidGate()
            repeat(hz) { assertEquals(0f, gate.update(dt, true, 1.0, 20 * dt, 19 * dt, dt, false)) }
            repeat(hz) { assertEquals(0f, gate.update(dt, true, .3, 10 * dt, 0.0, 0.0, true)) }
            repeat(hz) { assertEquals(0f, gate.update(dt, false, 1.0, 0.0, 15 * dt, 0.0, false)) }
            assertEquals(0f, gate.update(dt, true, 3.0, .8, .1, .2, false))
            assertEquals(0f, gate.update(dt, true, 1.0, .2, .2, 0.0, false))
            repeat(hz / 4) { gate.update(dt, true, 1.0, 0.0, .0, 3 * dt, false) }
            assertTrue(gate.update(dt, true, 1.0, 0.0, .0, 3 * dt, false) > 0f)
            assertEquals(0f, gate.update(dt, false, 1.0, .3, .0, .0, false))
            repeat(hz / 10) { gate.update(dt, true, 1.0, 10 * dt, 0.0, 0.0, true) }
            assertTrue(gate.update(dt, true, 1.0, 10 * dt, 0.0, 0.0, true) > 0f)
        }
    }

    @Test fun beltNoiseRejectsJitterAndKeepsSlowMovementAudible() {
        val gate = BeltSoundGate()
        assertFalse(gate.update(.09))
        assertTrue(gate.update(.10))
        assertTrue(gate.update(.05))
        assertFalse(gate.update(.049))
        assertFalse(gate.update(.08))
    }

    @Test fun rollSkidAndWaterKeepLegacyThresholds() {
        assertEquals(0f, GroundContactMotion(.22, 1.25, true).rollGain())
        assertEquals(0f, GroundContactMotion(.8, 1.25, true).skidGain)
        val coast = GroundContactMotion(13.22, 0.0, false)
        assertEquals(1f, coast.rollGain())
        assertEquals(0f, coast.skidGain)
        assertEquals(.5f, GroundContactMotion(4.8, 0.0, true).skidGain)
        assertEquals(.5f, GroundContactMotion(0.0, 3.5, false).skidGain)
        assertEquals(.7f, GroundContactMotion(4.8, 3.5, true, groundSlip = .7f).skidGain)
        assertEquals(1f, GroundContactMotion(0.0, 0.0, false, .35).swimGain(6.25))
    }

    @Test fun steeringAndSuspensionDoNotCreateLateralSkid() {
        val hub = HubOdometer()
        val axis = Vector3d(1.0, 0.0, 0.0)
        val forward = Vector3d(0.0, 0.0, 1.0)
        val angle = PI / 4
        hub.advance(0.0, 0.0, 0.0, forward, axis, angle)
        hub.advance(sin(angle), .2, cos(angle), forward, axis, angle)
        assertEquals(0.0, hub.lateralDistance, 1e-9)
        hub.advance(sin(angle) + cos(angle), .3, cos(angle) - sin(angle), forward, axis, angle)
        assertEquals(1.0, hub.lateralDistance, 1e-9)
    }

    @Test fun wheelspinOnlyProducesFrictionAtGroundContact() {
        val drive = GroundDriveController(GroundDriveConfig())
        val spin = DriveSpin()
        val input = GroundDriveInput(1.0, 0.0, false, true, 0.0, 0.0, dt = .01)
        repeat(120) { spin.advance(.01, true, 0.0, .1, drive.step(input)) }
        assertEquals(1f, spin.slipGain)
        spin.advance(.01, false, 0.0, .1, drive.step(input))
        assertEquals(0f, spin.slipGain)
        spin.advance(.01, true, 0.0, .1, drive.step(input.copy(throttle = 0.0)))
        assertEquals(0f, spin.slipGain)
    }
}
