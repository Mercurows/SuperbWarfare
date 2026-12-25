package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.network.message.receive.VehiclePhysicsStateMessage
import kotlinx.serialization.json.Json
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GroundEngineTelemetryTest {
    private val rigid = RigidState(1L, 2L, Vec3.ZERO, Quaternionf(), Vec3.ZERO, Vec3.ZERO, true)

    @Test
    fun `snapshot preserves independent normalized engine values`() {
        val render = VehiclePhysicsRenderState(engineLoad = .75f, engineRev = .25f, skidGain = .4f)
        val packet = VehiclePhysicsStateMessage.of(3, rigid, render, simulationSeconds = 1.0)
        val codec = VehiclePhysicsStateMessage.serializer()
        val decoded = Json.decodeFromString(codec, Json.encodeToString(codec, packet))
        assertTrue(decoded.isWellFormed())
        assertEquals(render.engineLoad, decoded.engineLoad)
        assertEquals(render.engineRev, decoded.engineRev)
        assertEquals(render.skidGain, decoded.skidGain)
    }

    @Test
    fun `both engine channels interpolate continuously and reject invalid snapshots`() {
        val start = VehiclePhysicsRenderState(engineLoad = 0f, engineRev = 1f, skidGain = 0f)
        val end = VehiclePhysicsRenderState(engineLoad = 1f, engineRev = 0f, skidGain = 1f)
        val sample = start.interpolate(end, .25f)
        assertEquals(.25f, sample.engineLoad)
        assertEquals(.75f, sample.engineRev)
        assertEquals(.25f, sample.skidGain)
        val packet = VehiclePhysicsStateMessage.of(3, rigid, start)
        assertTrue(start.finite())
        assertTrue(packet.isWellFormed())
        for (bad in listOf(-.1f, 1.1f, Float.NaN, Float.POSITIVE_INFINITY)) {
            assertFalse(start.copy(engineLoad = bad).finite())
            assertFalse(start.copy(engineRev = bad).finite())
            assertFalse(start.copy(skidGain = bad).finite())
            assertFalse(packet.copy(engineLoad = bad).isWellFormed())
            assertFalse(packet.copy(engineRev = bad).isWellFormed())
            assertFalse(packet.copy(skidGain = bad).isWellFormed())
        }
    }
}
