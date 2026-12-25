package com.atsuishio.superbwarfare.physics.wheeled

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HandbrakeDriftTest {
    @Test fun straightBrakingParkingAndLossOfGroundSupportDoNotInitiateDrift() {
        val drift = HandbrakeDrift()
        repeat(100) {
            drift.update(.01, true, 15.0, 0.0, 1.0)
            drift.update(.01, true, 2.5, 1.0, 1.0)
            drift.update(.01, true, 15.0, 1.0, 0.0)
            drift.update(.01, false, 15.0, 1.0, 1.0)
        }
        assertEquals(1.35f, drift.lateralScale(false))
        assertEquals(1f, drift.brakingScale())
        assertEquals(0.0, drift.yawAcceleration(15.0, 0.0, 1.0, 0.0))
    }

    @Test fun rearGripDropsDuringLockedTurnAndReturnsGradually() {
        for (hz in listOf(30, 60, 100, 120)) {
            val dt = 1.0 / hz
            val drift = HandbrakeDrift()
            repeat(hz / 3) { drift.update(dt, true, 12.0, 1.0, 1.0) }
            val sliding = drift.lateralScale(false)
            assertEquals(1.35f, drift.lateralScale(true))
            assertTrue(sliding in .19f.. .25f)
            assertTrue(drift.brakingScale() in .69f.. .72f)
            drift.update(dt, false, 12.0, 1.0, 1.0)
            assertTrue(drift.lateralScale(false) in sliding..1f)
            repeat(hz * 2) { drift.update(dt, false, 12.0, 1.0, 1.0) }
            assertEquals(1.35f, drift.lateralScale(false))
        }
    }

    @Test fun assistRespectsTravelDirectionAndDampsExcessiveRotation() {
        for (direction in listOf(-1.0, 1.0)) for (steer in listOf(-1.0, 1.0)) {
            val drift = HandbrakeDrift()
            val speed = 12.0 * direction
            val sign = steer * direction
            repeat(40) { drift.update(.01, true, speed, steer, 1.0) }
            assertTrue(drift.yawAcceleration(speed, 0.0, steer, 0.0) * sign in 3.9..4.0)
            assertTrue(drift.yawAcceleration(speed, 0.0, steer, 1.6 * sign) * sign < 0)
            assertTrue(drift.yawAcceleration(speed, 12.0, steer, .5 * sign) * sign < 0)
            assertEquals(0.0, drift.yawAcceleration(0.0, 0.0, steer, 0.0))
        }
    }
}
