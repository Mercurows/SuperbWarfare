package com.atsuishio.superbwarfare.physics.wheeled

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.cos
import kotlin.math.sin

class WheelChairSteeringTest {
    private val chair = WheelChairControl()

    @Test fun actualTurningMotionLeansOutwardAndReversesWhenBackingUp() {
        chair.afterSolve(true)
        fun settled(speed: Double, yaw: Double): Double {
            repeat(150) { chair.updateTurnLean(speed, yaw, 9.81, .01) }
            return chair.leanAcceleration(0.0, 0.0, 0.0)
        }
        assertEquals(0.0, settled(0.0, 1.5), 1e-5)
        val slow = settled(3.0, .8)
        assertTrue(slow > 0.0)
        assertTrue(settled(10.0, .8) > slow)
        assertEquals(-slow, settled(3.0, -.8), 1e-4)
        assertEquals(-slow, settled(-3.0, .8), 1e-4)
        assertEquals(0.0, settled(10.0, 0.0), 1e-4)
    }

    @Test fun keysCanCounterOrIncreaseTurnLeanWithoutCarryingItIntoAJump() {
        chair.afterSolve(true)
        repeat(100) { chair.updateTurnLean(12.0, 1.5, 9.81, .01) }
        assertTrue(chair.leanAcceleration(1.0, 0.0, 0.0) < 0.0)
        assertEquals(0.0, chair.leanAcceleration(-1.0, Math.toRadians(22.0), 0.0), 1e-6)
        chair.afterSolve(false)
        chair.updateTurnLean(12.0, 1.5, 9.81, .01)
        assertEquals(0.0, chair.leanAcceleration(0.0, 0.0, 0.0), 1e-6)
    }

    @Test fun groundedRollCanLiftTheOppositeWheelAndEasesOffAfterTakeoff() {
        chair.afterSolve(true)
        val grounded = chair.leanAcceleration(1.0, 0.0, 0.0)
        // Approximate 30 kg chair, 0.51 m half track and 2.46 kg m² hull roll inertia.
        assertTrue(-grounded * 2.46 > 30.0 * 9.81 * .51)
        chair.afterSolve(false)
        assertTrue(chair.leanAcceleration(1.0, 0.0, 0.0) > grounded)
    }

    @Test fun leanLowersTheSelectedSideAndResistsOverRotation() {
        assertTrue(chair.leanAcceleration(1.0, 0.0, 0.0) < 0.0)
        assertTrue(chair.leanAcceleration(-1.0, 0.0, 0.0) > 0.0)
        assertTrue(chair.leanAcceleration(1.0, Math.toRadians(-18.0), 0.0) > 0.0)
        assertTrue(chair.leanAcceleration(-1.0, Math.toRadians(18.0), 0.0) < 0.0)
    }

    @Test fun holdingThenReleasingSettlesAtTargetThenReturnsUpright() {
        var angle = 0.0
        var rate = 0.0
        for (input in listOf(1.0, -1.0, 0.0)) {
            repeat(120) {
                rate += chair.leanAcceleration(input, angle, rate) * .01
                angle += rate * .01
                assertTrue(kotlin.math.abs(angle) < Math.toRadians(15.0))
            }
            assertEquals(-14.0 * input, Math.toDegrees(angle), .1)
        }
    }

    @Test fun turnsTowardHeadAtLegacyRateAndStopsWhenAligned() {
        assertEquals(Math.toRadians(100.0), chair.gazeRate(-90.0, 0.0, 1.0), 1e-8)
        assertEquals(Math.toRadians(-100.0), chair.gazeRate(90.0, 0.0, 1.0), 1e-8)
        assertEquals(0.0, chair.gazeRate(90.0, -1.0, 0.0), 1e-8)
    }

    @Test fun followsShortestArcAndReversesWheelAngleWhenBackingUp() {
        val yaw = Math.toRadians(179.0)
        val rate = chair.gazeRate(179.0, sin(yaw), cos(yaw))
        assertEquals(Math.toRadians(16.0), rate, 1e-8)
        assertTrue(chair.gazeSteer(rate, 4.0, 1.0) > 0.0)
        assertTrue(chair.gazeSteer(rate, -4.0, 1.0) < 0.0)
    }
}
