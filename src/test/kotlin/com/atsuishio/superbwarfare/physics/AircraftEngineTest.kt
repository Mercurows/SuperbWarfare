package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.physics.air.AircraftEnergyMeter
import com.atsuishio.superbwarfare.physics.air.AircraftThrottle
import com.atsuishio.superbwarfare.physics.air.aircraftPropulsion
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AircraftEngineTest {
    private val info = Json.parseToJsonElement(
        """{
            "EnergyCostRate": 100, "IdleEnergyCostRate": 10, "EngineStartEnergy": 50,
            "BoostEnergyCostRate": 150, "MaxBoostPower": 2, "BoostDecay": 0.04,
            "Increment": 2, "Decrement": 0.5, "MaxReversePower": 0.1, "MinFlightPower": 0.05,
            "IdleRpm": 0.4, "ReverseRpm": 0.5, "SpinUpTime": 1.2, "SpinDownTime": 2.3,
            "BoostThrustMultiplier": 0.6, "ReverseThrustMultiplier": 0.2
        }""",
    ).jsonObject

    @Test
    fun `start requires energy and charges once per ignition including restarts`() {
        val meter = AircraftEnergyMeter(info)
        assertEquals(0, meter.tick(true, 0.0, 50))
        assertFalse(meter.running)
        assertEquals(60, meter.tick(true, 0.0, 500))
        assertTrue(meter.running)
        assertEquals(10, meter.tick(true, 0.0, 440))
        assertEquals(0, meter.tick(false, 1.0, 430))
        assertFalse(meter.running)
        assertEquals(150, meter.tick(true, 1.0, 430))
        assertEquals(0, meter.tick(true, 1.0, 0))
        assertFalse(meter.running)
        meter.tick(true, 1.0, null)
        assertTrue(meter.running)
    }

    @Test
    fun `reverse uses absolute load and boost charges only excess with fractional carry`() {
        val meter = AircraftEnergyMeter(info)
        assertEquals(69, meter.tick(true, -0.1, 1000))
        assertEquals(100, meter.tick(true, 1.0, 1000))
        assertEquals(175, meter.tick(true, 1.5, 1000))
        assertEquals(32, meter.tick(true, 0.25, 1000))
        assertEquals(33, meter.tick(true, 0.25, 1000))
    }

    @Test
    fun `manual throttle honors flight floor reverse limit boost and travel`() {
        val throttle = AircraftThrottle(info, false)
        fun tick(power: Double, ground: Boolean = false, up: Boolean = false, down: Boolean = false,
                 boost: Boolean = false, travel: Double = 1.0) =
            throttle.update(power, ground, up, down, boost, false, travel)
        assertEquals(0.01, tick(0.0, up = true, travel = 0.5), 1e-8)
        assertEquals(0.996, tick(1.0, down = true), 1e-8)
        assertEquals(1.0, tick(1.0, up = true))
        assertEquals(1.03, tick(1.0, up = true, boost = true), 1e-8)
        assertEquals(2.0, tick(2.0, ground = true, up = true))
        assertEquals(1.96, tick(2.0), 1e-8)
        assertEquals(0.05, tick(0.05, down = true))
        assertEquals(-0.1, tick(-0.1, ground = true, down = true))
    }

    @Test
    fun `propulsion settings override defaults and reject invalid time constants`() {
        val p = info.aircraftPropulsion()
        assertEquals(0.4, p.idleRpm)
        assertEquals(0.5, p.reverseRpm)
        assertEquals(1.2, p.spinUpSeconds)
        assertEquals(2.3, p.spinDownSeconds)
        assertEquals(0.6, p.boostThrust)
        assertEquals(0.2, p.reverseThrust)
        val safe = Json.parseToJsonElement("""{"SpinUpTime":0,"SpinDownTime":-1}""").jsonObject.aircraftPropulsion()
        assertTrue(safe.spinUpSeconds > 0)
        assertEquals(1.8, safe.spinDownSeconds)
    }
}
