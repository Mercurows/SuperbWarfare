package com.atsuishio.superbwarfare.physics

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max

class ShipPropellerSpinTest {
    private val dt = 1.0 / 60.0

    private fun run(spin: ShipPropellerSpin, throttle: Double, seconds: Double, powered: Boolean = true) {
        repeat((seconds / dt).toInt()) { spin.step(throttle, powered, dt) }
    }

    /** 从回绕后的相位求这一步的有向增量（正常转速下每步远小于半圈）。 */
    private fun signedPhaseDelta(from: Double, to: Double): Double {
        var delta = (to - from) % (2 * PI)
        if (delta > PI) delta -= 2 * PI
        if (delta < -PI) delta += 2 * PI
        return delta
    }

    @Test
    fun `forward and reverse throttle spin the propeller in opposite directions`() {
        val spin = ShipPropellerSpin()
        run(spin, 1.0, 2.0)
        assertTrue(spin.omegaRadPerS > 17.0, "forward throttle should spin forward")
        assertTrue(spin.signedRpm > 0.9f)
        assertTrue(spin.phaseRad >= 0.0 && spin.phaseRad < 2 * PI)
        val forwardBefore = spin.phaseRad
        spin.step(1.0, true, dt)
        assertTrue(signedPhaseDelta(forwardBefore, spin.phaseRad) > 0.0, "forward phase increases")
        val forwardClientStep = spin.signedRpm * ShipPropellerSpin.CLIENT_TICK_RADIANS
        assertTrue(forwardClientStep > 0f)

        run(spin, -1.0, 4.0)
        assertTrue(spin.omegaRadPerS < -17.0, "reverse throttle must spin the propeller backwards")
        assertTrue(spin.signedRpm < -0.9f)
        assertTrue(spin.phaseRad >= 0.0 && spin.phaseRad < 2 * PI)
        val reverseBefore = spin.phaseRad
        spin.step(-1.0, true, dt)
        assertTrue(signedPhaseDelta(reverseBefore, spin.phaseRad) < 0.0, "reverse phase decreases")
        val reverseClientStep = spin.signedRpm * ShipPropellerSpin.CLIENT_TICK_RADIANS
        assertTrue(reverseClientStep < 0f)
    }

    @Test
    fun `reversing the throttle eases the propeller through zero instead of flipping instantly`() {
        val spin = ShipPropellerSpin()
        var throttleSmoothed = 0.0
        fun tick(requested: Double) {
            throttleSmoothed += (requested - throttleSmoothed) * (1.0 - exp(-3.2 * dt))
            spin.step(throttleSmoothed, true, dt)
        }

        repeat(120) { tick(1.0) }
        assertTrue(spin.omegaRadPerS > 17.0)

        var previous = spin.omegaRadPerS
        var maxStep = 0.0
        var crossedZero = false
        repeat(180) {
            tick(-1.0)
            maxStep = max(maxStep, abs(spin.omegaRadPerS - previous))
            if (!crossedZero) {
                // 零速附近才允许出现反向角速度，不能从正向高速直接跳到负向高速。
                assertTrue(spin.omegaRadPerS > -1.0, "must pass through slow speed before reversing")
                if (spin.omegaRadPerS <= 0.0) crossedZero = true
            }
            previous = spin.omegaRadPerS
        }
        assertTrue(crossedZero, "propeller should cross zero while reversing")
        assertTrue(spin.omegaRadPerS < -17.0)
        assertTrue(maxStep < 1.5, "angular velocity should change smoothly, max step=$maxStep")
    }

    @Test
    fun `cutting power spins the propeller down smoothly and never reverses it`() {
        val spin = ShipPropellerSpin()
        run(spin, 1.0, 2.0)
        var previous = spin.omegaRadPerS
        repeat(120) {
            spin.step(1.0, false, dt)
            assertTrue(spin.omegaRadPerS >= 0.0)
            assertTrue(spin.omegaRadPerS <= previous + 1.0e-9)
            previous = spin.omegaRadPerS
        }
        assertTrue(abs(spin.omegaRadPerS) < 0.01)
        val stopped = spin.phaseRad
        spin.step(1.0, false, dt)
        assertEquals(stopped, spin.phaseRad, 1.0e-6)
    }

    @Test
    fun `client tick advance matches the full throttle visual speed`() {
        assertEquals(0.91f, ShipPropellerSpin.CLIENT_TICK_RADIANS, 1.0e-4f)
        val spin = ShipPropellerSpin()
        run(spin, 1.0, 2.0)
        assertEquals(
            ShipPropellerSpin.CLIENT_TICK_RADIANS.toDouble(),
            spin.signedRpm * ShipPropellerSpin.CLIENT_TICK_RADIANS.toDouble(),
            1.0e-3,
        )
        // 满油门每 50 ms 快照约转过 0.91 rad，小于半圈，不会发生最短弧方向误判。
        assertTrue(ShipPropellerSpin.CLIENT_TICK_RADIANS < PI.toFloat())
    }
}
