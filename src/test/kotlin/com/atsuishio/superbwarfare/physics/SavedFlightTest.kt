package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.physics.air.AirCraftKind
import com.atsuishio.superbwarfare.physics.air.AircraftEnergyMeter
import com.atsuishio.superbwarfare.physics.air.HelicopterCollective
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.DoubleTag
import net.minecraft.nbt.ListTag
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class SavedFlightTest {
    private val flight = SavedFlight(
        AirCraftKind.FIXED_WING, Vec3(71.5, -4.2, 20.0), Vec3(0.0, 0.5, 0.0),
        grounded = false, piloted = true, running = true, throttle = 1.6, rpm = 0.98f,
        phase = -2f, hover = false, gearUp = true, gearDeploy = 0.15f,
    )

    @Test
    fun `flight NBT preserves boost rotation gear and helicopter hover`() {
        val tag = CompoundTag()
        assertNull(SavedFlight.read(tag))
        flight.write(tag)
        assertEquals(flight, SavedFlight.read(tag))
        val heli = flight.copy(kind = AirCraftKind.HELICOPTER, hover = true, throttle = 0.56, gearUp = false, gearDeploy = 1f)
        heli.write(tag)
        val restored = SavedFlight.read(tag)!!
        assertEquals(heli, restored)
        val collective = HelicopterCollective(1.0)
        collective.reset(restored.throttle)
        collective.update(false, true, 0.0, false, false, false, null)
        assertEquals(heli.throttle, collective.value)
    }

    @Test
    fun `legacy motion converts blocks per tick and normalizes helicopter power`() {
        val tag = CompoundTag().apply {
            putFloat("Power", 0.06f)
            putFloat("BodyQX", 0f)
            putBoolean("HoverMode", true)
            put("Motion", ListTag().apply {
                add(DoubleTag.valueOf(1.5))
                add(DoubleTag.valueOf(-0.25))
                add(DoubleTag.valueOf(0.0))
            })
        }
        val restored = SavedFlight.legacy(tag, AirCraftKind.HELICOPTER)!!
        assertEquals(Vec3(30.0, -5.0, 0.0), restored.velocity)
        assertEquals(0.5, restored.throttle)
        assertEquals(0.95f, restored.rpm, 1e-5f)
        assertTrue(restored.hover && restored.running)
        flight.write(tag)
        assertNull(SavedFlight.legacy(tag, AirCraftKind.HELICOPTER))
    }

    @Test
    fun `wheel velocity includes angular motion around hull center`() {
        assertEquals(flight.velocity, flight.velocityAt(Vec3.ZERO))
        assertEquals(Vec3(73.5, -4.2, 19.0), flight.velocityAt(Vec3(2.0, -1.0, 4.0)))
    }

    @Test
    fun `coasting engine stays off and malformed values cannot reach the solver`() {
        val tag = CompoundTag()
        val off = flight.copy(running = false, throttle = 0.0, rpm = 0.45f)
        off.write(tag)
        assertEquals(off, SavedFlight.read(tag))
        off.copy(velocity = Vec3(Double.NaN, 0.0, 0.0), throttle = Double.NaN, rpm = Float.POSITIVE_INFINITY).write(tag)
        val safe = SavedFlight.read(tag)!!
        assertEquals(Vec3.ZERO, safe.velocity)
        assertEquals(0.0, safe.throttle)
        assertEquals(0f, safe.rpm)
    }

    @Test
    fun `resuming consumes running energy without another ignition`() {
        val info = Json.parseToJsonElement("""{"EnergyCostRate":100,"EngineStartEnergy":500}""").jsonObject
        val meter = AircraftEnergyMeter(info)
        meter.resume()
        assertEquals(100, meter.tick(true, 1.0, 200))
        assertTrue(meter.running)
        meter.stop()
        assertEquals(0, meter.tick(true, 1.0, 200))
        assertFalse(meter.running)
    }
}
