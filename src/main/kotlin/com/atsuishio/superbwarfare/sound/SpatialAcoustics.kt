package com.atsuishio.superbwarfare.sound

import net.minecraft.world.phys.Vec3
import kotlin.math.ceil

internal object SpatialAcoustics {
    const val SPEED = 17.0
    const val MAX_GAIN = 8f

    fun travelTicks(distance: Double) = ceil(distance / SPEED).toLong()

    fun attenuation(distance: Double, range: Float): Float {
        if (distance >= range) return 0f
        val near = minOf(8.0, range / 2.0)
        val t = ((distance - near) / (range - near)).coerceIn(0.0, 1.0)
        return (1 - t * t * (3 - 2 * t)).toFloat()
    }

    // Reserve headroom through vanilla's [0,1] category mixer. SoundEngineMixin restores it afterwards.
    fun normalizedGain(volume: Float, sample: Float, envelope: Float): Float =
        (volume * sample).coerceIn(0f, MAX_GAIN) / MAX_GAIN * envelope
}

/** One ordered wavefront per subscription. Each sample travels from its emission point, not today's entity. */
internal class PropagationQueue(private val settings: AudioSettings) {
    private class Sample(val frame: AudioFrame, val tick: Long, val emitted: Long)
    private val pending = ArrayDeque<Sample>()
    private var lastPosition = Vec3.ZERO
    private var lastTick = Long.MIN_VALUE
    private val maxTravel = SpatialAcoustics.travelTicks(settings.range + 16.0)
    val active = settings.distanceDelay && !settings.relative
    val empty get() = pending.isEmpty()

    fun push(frame: AudioFrame, tick: Long, now: Long) {
        if (tick < lastTick) return
        lastTick = tick
        if (!frame.stop) lastPosition = frame.pos
        val sample = if (frame.stop) frame.copy(pos = lastPosition) else frame
        pending.addLast(Sample(sample, tick, now))
    }

    fun drain(now: Long, listener: Vec3, consume: (AudioFrame, Long) -> Unit) {
        while (pending.isNotEmpty()) {
            val sample = pending.first()
            val age = now - sample.emitted
            if (age < 0) break
            // Re-evaluate moving listeners. Beyond the audible radius even a stale sample is silent.
            if (active && age < maxTravel && age < SpatialAcoustics.travelTicks(listener.distanceTo(sample.frame.pos))) break
            pending.removeFirst()
            consume(sample.frame, sample.tick)
        }
    }
}
