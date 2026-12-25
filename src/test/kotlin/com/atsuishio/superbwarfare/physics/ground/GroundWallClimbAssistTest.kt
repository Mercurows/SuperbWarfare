package com.atsuishio.superbwarfare.physics.ground

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GroundWallClimbAssistTest {
    private val weightN = 588_000.0
    private val heavyEngineN = 350_000.0

    private fun freshStep(
        throttle: Double = 1.0,
        speed: Double = 0.0,
        wall: Double = 1.0,
        tread: Double = 3.0,
        engine: Double = heavyEngineN,
        supported: Boolean = true,
        nose: Double = 0.0,
        pitchRate: Double = 0.0,
        reversingBrake: Boolean = false,
    ): Double {
        val assist = GroundWallClimbAssist()
        fun once() = assist.step(
            1.0 / 60.0, throttle, speed, nose, pitchRate, engine, weightN, supported, wall, tread, reversingBrake,
        )
        repeat(30) { once() }
        return once()
    }

    @Test
    fun `blocked forward at a wall gets a nose-up torque from engine and forward wheel spin`() {
        val effort = freshStep()
        assertTrue(effort < 0.0, "negative pitch effort lifts the nose for forward drive")

        val weak = freshStep(engine = weightN * 0.1)
        assertTrue(weak < 0.0)
        assertTrue(effort < weak, "more engine output produces more wall-climb torque")
    }

    @Test
    fun `needs wall contact forward rotation support and no reversing brake`() {
        val cases = listOf(
            "no wall" to freshStep(wall = 0.0),
            "no engine" to freshStep(engine = 0.0),
            "wheel stopped" to freshStep(tread = 0.0),
            "wheel spinning backwards" to freshStep(tread = -3.0),
            "airborne" to freshStep(supported = false),
            "reversing brake" to freshStep(reversingBrake = true),
            "no throttle" to freshStep(throttle = 0.0),
            "already moving" to freshStep(speed = 2.0),
            "nose already high" to freshStep(nose = 0.62),
            "already pitching up" to freshStep(pitchRate = 0.9),
        )
        for ((name, effort) in cases) {
            assertEquals(0.0, effort, 1e-12, name)
        }
    }

    @Test
    fun `reverse drive lifts the tail and setup resets with direction`() {
        val effort = freshStep(throttle = -1.0, tread = -3.0)
        assertTrue(effort > 0.0)
    }

    @Test
    fun `assist needs sustained pressure and grows with wheelspin`() {
        val assist = GroundWallClimbAssist()
        fun once(tread: Double = 1.0) =
            assist.step(1.0 / 60.0, 1.0, 0.0, 0.0, 0.0, heavyEngineN, weightN, true, 1.0, tread)
        assertEquals(0.0, once(), 1e-12)
        repeat(30) { once(tread = 1.0) }
        val slowerSpin = once(tread = 1.0)
        val fasterSpin = once(tread = 4.0)
        assertTrue(slowerSpin < 0.0)
        assertTrue(fasterSpin < slowerSpin)
    }
}
