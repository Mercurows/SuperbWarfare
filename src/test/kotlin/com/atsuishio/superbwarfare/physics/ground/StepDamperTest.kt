package com.atsuishio.superbwarfare.physics.ground

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import kotlin.math.*

class StepDamperTest {
    @Test
    fun cushionsImpactWithoutSofteningStopsOrDroop() {
        val damper = StepDamper()
        fun sample(travel: Double, stairs: Boolean = true) = damper.step(travel, 0.16, 0.01, stairs, 0.5)
        assertEquals(1.0, sample(0.02))
        assertTrue(sample(0.04) < 0.7)
        assertEquals(1.0, sample(0.15))
        assertEquals(1.5, sample(0.12, false))
        assertEquals(1.0, sample(-0.01, false))
        repeat(20) { sample(0.0, false) }
        assertEquals(1.0, sample(0.04, false))
        assertEquals(1.0, sample(0.04))
    }

    @Test
    fun repeatedRisesReduceBodyAcceleration() {
        // One tonne of sprung mass. Prescribe the same ten wheel rises for both dampers.
        fun simulate(hz: Int, stairs: Boolean): Double {
            val damper = StepDamper()
            val dt = 1.0 / hz
            var height = 0.0
            var speed = 0.0
            var previous = 0.0
            var sumSquares = 0.0
            repeat(3 * hz) { i ->
                val time = i * dt
                val rise = floor(time / 0.3)
                val phase = ((time - rise * 0.3) / 0.1).coerceIn(0.0, 1.0)
                val wheel = 0.08 * (rise + 0.5 - 0.5 * cos(PI * phase))
                val travel = wheel - height
                assertTrue(travel < 0.16)
                val scale = damper.step(travel, 0.16, dt, stairs, 0.5)
                val acceleration = 180.0 * travel + 13.0 * scale * (travel - previous) / dt
                previous = travel
                speed += acceleration * dt
                height += speed * dt
                sumSquares += acceleration * acceleration
            }
            assertEquals(0.8, height, 0.02)
            return sqrt(sumSquares / (3 * hz))
        }
        for (hz in listOf(60, 100, 120)) {
            assertTrue(simulate(hz, true) < 0.9 * simulate(hz, false))
        }
    }
}
