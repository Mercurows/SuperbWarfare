package com.atsuishio.superbwarfare.physics.ground

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class DriveSpinTest {
    @Test fun lockStopsTravelAndClearsStoredSlipBeforeRelease() {
        val spin = DriveSpin()
        val out = drive(input)
        repeat(100) { spin.advance(.01, true, .0, .1, out) }
        assertTrue(spin.slipGain > 0f)
        for (contact in listOf(true, false)) {
            assertEquals(0.0, spin.advance(.01, contact, .1, 10.0, out, 2.0, locked = true))
            assertEquals(0f, spin.slipGain)
        }
        assertEquals(.1, spin.advance(.01, true, .1, 10.0, out), 1e-9)
    }

    private val config = GroundDriveConfig(massKg = 25000.0, tracked = true)
    private val input = GroundDriveInput(1.0, 0.0, false, true, 0.0, 0.0, dt = .01)

    private fun drive(request: GroundDriveInput): GroundDriveOutput {
        val controller = GroundDriveController(config)
        repeat(200) { controller.step(request) }
        return controller.step(request)
    }

    @Test fun unloadedDriveSpinsDespiteLowAxleSpeedAndDecaysWhenReleased() {
        for (gear in listOf(-1.0, 1.0)) {
            val spin = DriveSpin()
            val free = drive(input.copy(throttle = gear, groundedFraction = 0.0, gripLimitN = 0.0))
            fun step(out: GroundDriveOutput) = spin.advance(.01, false, .1, .1 * gear, out) / .01
            repeat(60) { step(free) }
            val speed = step(free)
            assertTrue(speed * gear > abs(free.targetSpeedMps) * .7)
            val idle = drive(input.copy(throttle = 0.0))
            assertTrue(abs(step(idle)) in .2..abs(speed))
            repeat(120) { step(idle) }
            assertTrue(abs(step(idle)) < .2)
        }
    }

    @Test fun normalRollingAndBriefContactLossDoNotCreateWheelspin() {
        val spin = DriveSpin()
        val out = drive(input)
        repeat(100) {
            assertEquals(.06, spin.advance(.01, true, .06, 6.1, out), 1e-9)
            assertEquals(.06, spin.advance(.01, false, .06, 6.1, out), 1e-9)
        }
    }

    @Test fun prolongedStallSpinsMoreAtHigherRevAndStopsUnderBraking() {
        val spin = DriveSpin()
        val out = drive(input)
        fun step(cmd: GroundDriveOutput, locked: Boolean = false) =
            spin.advance(.01, true, 0.0, .15, cmd, locked = locked) / .01
        repeat(20) { assertEquals(0.0, step(out)) }
        repeat(70) { step(out) }
        val stalled = step(out)
        assertTrue(stalled in 3.0..12.0)
        val high = out.copy(engineRev = 1.0)
        repeat(30) { step(high) }
        assertTrue(step(high) > stalled)
        val braking = drive(input.copy(brake = true))
        assertTrue(braking.brakeLocked)
        repeat(80) { step(braking, locked = braking.brakeLocked) }
        assertEquals(0.0, step(braking, locked = braking.brakeLocked), .001)
    }

    @Test fun airbornePivotAndLandingKeepSeparateBeltPhases() {
        val left = DriveSpin()
        val right = DriveSpin()
        val out = drive(input.copy(throttle = 0.0, steer = 1.0))
        val diff = out.pivotSpeedMps * out.steering
        repeat(100) {
            val a = left.advance(.01, false, 0.0, 0.0, out, -diff)
            val b = right.advance(.01, false, 0.0, 0.0, out, diff)
            assertEquals(-a, b, 1e-9)
        }
        assertTrue(left.advance(.01, true, 0.0, 0.0, out, -diff) < -.01)
        repeat(100) { left.advance(.01, true, 0.0, 0.0, out, -diff) }
        assertEquals(0.0, left.advance(.01, true, 0.0, 0.0, out, -diff), 1e-6)
        assertTrue(right.advance(.01, false, 0.0, 0.0, out, diff) > .01)
    }
}
