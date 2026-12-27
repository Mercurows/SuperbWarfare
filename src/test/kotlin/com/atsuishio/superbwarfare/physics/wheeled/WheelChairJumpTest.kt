package com.atsuishio.superbwarfare.physics.wheeled

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WheelChairJumpTest {
    @Test fun landingRearmsRepeatedJumpsAfterGroundedServerTicks() {
        val chair = WheelChairControl()
        chair.afterSolve(true)
        repeat(3) {
            assertTrue(chair.requestJump(12.0))
            assertFalse(chair.requestJump(12.0))
            assertEquals(3, chair.tickJumpCooldown(3))
            assertEquals(12.0, chair.takeJump())
            chair.afterSolve(false)
            assertFalse(chair.requestJump(12.0))
            assertEquals(3, chair.tickJumpCooldown(3))
            var remaining = 3
            repeat(3) {
                repeat(6) { chair.afterSolve(true) }
                remaining = chair.tickJumpCooldown(remaining)
            }
            assertEquals(0, remaining)
            assertEquals(0, chair.tickJumpCooldown(remaining))
        }
    }
}
