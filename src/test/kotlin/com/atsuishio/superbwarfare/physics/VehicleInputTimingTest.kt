package com.atsuishio.superbwarfare.physics

import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import com.atsuishio.superbwarfare.network.message.receive.VehiclePhysicsStateMessage
import com.atsuishio.superbwarfare.serialization.ByteBufDecoder
import com.atsuishio.superbwarfare.serialization.ByteBufEncoder
import io.netty.buffer.Unpooled
import net.minecraft.network.FriendlyByteBuf

class VehicleInputTimingTest {
    private fun snapshot(sequence: Long, sampled: Long) = VehicleSnapshot(
        RigidState(sequence, sequence, Vec3.ZERO, Quaternionf(), Vec3.ZERO, Vec3.ZERO, true),
        VehiclePhysicsRenderState(), VehicleInputTiming(sequence, 1, sampled))

    @Test fun interpolatedMetadataDoesNotAcknowledgeTheNextInputBeforeItContributes() {
        val a = snapshot(1, 10); val b = snapshot(2, 20)
        assertEquals(1, a.interpolate(b, 0f).rigid.sequence)
        assertEquals(1, a.interpolate(b, .5f).rigid.sequence)
        assertEquals(2, a.interpolate(b, 1f).rigid.sequence)
        val window = VehicleLatencyWindow()
        window.sampled(1, 10); window.sampled(2, 20)
        window.arrived(a.timing, 30); window.arrived(b.timing, 40)
        assertEquals(listOf(1L, 1L), window.drawn(a.interpolate(b, 0f).source!!, 50).map { it.sequence })
        assertTrue(window.drawn(a.interpolate(b, 0f).source!!, 60).isEmpty())
        val partial = window.drawn(a.interpolate(b, .5f).source!!, 70)
        assertEquals(listOf(2L), partial.map { it.sequence }); assertFalse(partial.single().complete)
        val full = window.drawn(a.interpolate(b, 1f).source!!, 80)
        assertEquals(listOf(2L), full.map { it.sequence }); assertTrue(full.single().complete)
    }

    @Test fun controllerEpochSeparatesEqualSequenceNumbersAndRetentionIsBounded() {
        val window = VehicleLatencyWindow(2)
        val first = snapshot(1, 10)
        window.sampled(1, 10)
        window.arrived(first.timing, 20)
        assertEquals(2, window.drawn(first.interpolate(first, 1f).source!!, 30).size)
        val replacement = first.copy(timing = first.timing!!.copy(controllerEpoch = 2))
        window.arrived(replacement.timing, 40)
        assertEquals(2, window.drawn(replacement.interpolate(replacement, 1f).source!!, 50).size)
        for (i in 2L..4L) window.arrived(VehicleInputTiming(i, 2, 10), 60)
        assertTrue(window.drawn(first.interpolate(first, 1f).source!!, 70).isEmpty())
    }

    @Test fun skippingTheExactPreviousPoseDoesNotReportItAsFullyDrawn() {
        val a = snapshot(1, 10); val b = snapshot(2, 20)
        val window = VehicleLatencyWindow()
        window.sampled(1, 10); window.sampled(2, 20)
        window.arrived(a.timing, 30); window.arrived(b.timing, 40)
        val drawn = window.drawn(a.interpolate(b, .5f).source!!, 50)
        assertEquals(listOf(1L, 2L), drawn.map { it.sequence })
        assertTrue(drawn.none { it.complete })
        assertNull(window.distribution(true))
    }

    @Test fun remoteDriversClockIsNeverInterpretedAsALocalLatency() {
        val window = VehicleLatencyWindow()
        val remote = snapshot(1, 10)
        window.arrived(remote.timing, 20)
        assertTrue(window.drawn(remote.interpolate(remote, 1f).source!!, 30).isEmpty())
    }

    @Test fun arrivalAndPlaybackIntervalsAreMeasuredOnceOnTheClientClock() {
        val window = VehicleLatencyWindow()
        val state = snapshot(3, 1_000_000)
        window.sampled(3, 1_000_000)
        window.arrived(state.timing, 5_000_000)
        window.arrived(state.timing, 6_000_000)
        window.drawn(state.interpolate(state, 1f).source!!, 8_000_000)
        window.drawn(state.interpolate(state, 1f).source!!, 9_000_000)
        assertEquals(VehicleLatencyWindow.Distribution(1, 4.0, 4.0, 4.0), window.arrivalDistribution())
        assertEquals(VehicleLatencyWindow.Distribution(1, 3.0, 3.0, 3.0), window.playbackDistribution())
        assertEquals(VehicleLatencyWindow.Distribution(1, 7.0, 7.0, 7.0), window.distribution())
    }

    @Test fun actualSnapshotPacketRoundtripRetainsTheSolvedInputTiming() {
        val value = snapshot(17, 123456789).copy(timing = VehicleInputTiming(17, 3, 123456789,
            201, 202, 203, 204, 205, 206, 207, .15))
        val message = VehiclePhysicsStateMessage.of(5, value.rigid, value.render, value.timing)
        val buffer = FriendlyByteBuf(Unpooled.buffer())
        try {
            ByteBufEncoder(buffer).encodeSerializableValue(VehiclePhysicsStateMessage.serializer(), message)
            assertEquals(message, ByteBufDecoder(buffer).decodeSerializableValue(VehiclePhysicsStateMessage.serializer()))
        } finally { buffer.release() }
    }
}
