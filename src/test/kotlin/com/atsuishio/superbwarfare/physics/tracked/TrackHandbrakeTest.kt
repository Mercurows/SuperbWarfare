package com.atsuishio.superbwarfare.physics.tracked

import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelSide
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TrackHandbrakeTest {
    private val brake = TrackHandbrake()

    @Test fun switchSidesAndReleaseWithoutWaitingForGripRecovery() {
        fun check(space: Boolean, steer: Double, left: Boolean, right: Boolean) {
            brake.update(.01, space, steer, 12.0, true)
            assertEquals(left, brake.locked(WheelSide.LEFT))
            assertEquals(right, brake.locked(WheelSide.RIGHT))
        }
        check(true, 0.0, true, true)
        check(true, 1.0, true, false)
        check(true, -1.0, false, true)
        check(true, 0.0, true, true)
        check(false, 1.0, false, false)
    }

    @Test fun noGripLossWhenSlowAirborneOrBrakingStraight() {
        brake.update(.01, true, -1.0, -2.0, true)
        assertTrue(brake.locked(WheelSide.RIGHT))
        brake.update(.01, true, 1.0, 15.0, false)
        brake.update(.01, true, 0.0, 15.0, true)
        brake.update(.01, false, 1.0, 15.0, true)
        assertEquals(1f, brake.lateralGrip(1.0))
        assertEquals(1.0, brake.lateralDamping())
    }

    @Test fun driftingInReverseKeepsMoreGripAtCenterAndRecoversGradually() {
        repeat(50) { brake.update(.01, true, 1.0, -12.0, true) }
        assertTrue(brake.locked(WheelSide.LEFT))
        val end = brake.lateralGrip(-1.0)
        assertTrue(end < brake.lateralGrip(0.0))
        assertTrue(brake.lateralDamping() < .2)
        brake.update(.01, false, 0.0, -12.0, true)
        assertTrue(brake.lateralGrip(-1.0) > end && brake.lateralGrip(-1.0) < 1f)
        repeat(120) { brake.update(.01, false, 0.0, -12.0, true) }
        assertEquals(1f, brake.lateralGrip(-1.0))
    }
}
