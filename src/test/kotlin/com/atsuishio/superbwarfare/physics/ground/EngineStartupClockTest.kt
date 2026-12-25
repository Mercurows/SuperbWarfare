package com.atsuishio.superbwarfare.physics.ground

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EngineStartupClockTest {
    @Test
    fun `startup lasts exactly the authored number of ticks`() {
        val clock = EngineStartupClock()
        assertFalse(clock.active)

        clock.begin(38)
        assertTrue(clock.active)
        repeat(37) {
            assertFalse(clock.tick())
            assertTrue(clock.active)
        }
        assertTrue(clock.tick())
        assertFalse(clock.active)
        assertFalse(clock.tick())
    }

    @Test
    fun `zero tick startup completes immediately and cancel clears an active start`() {
        val clock = EngineStartupClock()
        clock.begin(0)
        assertTrue(clock.tick())
        assertFalse(clock.active)

        clock.begin(38)
        clock.cancel()
        assertFalse(clock.active)
        assertFalse(clock.tick())
    }
}
