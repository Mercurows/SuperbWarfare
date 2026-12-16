package com.atsuishio.superbwarfare.sound

import com.atsuishio.superbwarfare.network.ClientPacketPayload
import com.atsuishio.superbwarfare.network.PayloadContext
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.resources.ResourceLocation
import net.minecraft.sounds.SoundSource
import net.minecraft.world.phys.Vec3
import java.util.UUID

internal data class AudioSettings(
    val sound: ResourceLocation, val category: SoundSource, val seed: Long,
    val range: Float, val doppler: Float, val loop: Boolean, val gap: Int,
    val relative: Boolean, val delay: Int, val distanceDelay: Boolean,
    val fadeIn: Int, val fadeOut: Int, val entityId: Int, val entityUUID: UUID?,
)

// A new subscription always gets a fresh id, even when returning to the same source.
internal data class AudioFrame(
    val id: Long, val pos: Vec3, val velocity: Vec3, val volume: Float, val pitch: Float,
    val start: AudioSettings? = null, val stop: Boolean = false, val immediate: Boolean = false,
)

internal class SpatialAudioMessage(
    val dimension: ResourceLocation, val tick: Long, val frames: List<AudioFrame>,
) : ClientPacketPayload() {
    override fun PayloadContext.handler() = SpatialAudio.receive(this@SpatialAudioMessage)

    fun writeTo(buf: FriendlyByteBuf) = with(buf) {
        writeResourceLocation(dimension)
        writeVarLong(tick)
        writeVarInt(frames.size)
        for (f in frames) {
            writeVarLong(f.id)
            writeByte(when {
                f.immediate -> CANCEL
                f.stop -> STOP
                f.start != null -> START
                else -> UPDATE
            })
            if (f.stop) continue
            writeDouble(f.pos.x); writeDouble(f.pos.y); writeDouble(f.pos.z)
            writeFloat(f.velocity.x.toFloat()); writeFloat(f.velocity.y.toFloat()); writeFloat(f.velocity.z.toFloat())
            writeFloat(f.volume); writeFloat(f.pitch)
            val s = f.start ?: continue
            writeResourceLocation(s.sound); writeEnum(s.category); writeLong(s.seed)
            writeFloat(s.range); writeFloat(s.doppler); writeBoolean(s.loop); writeVarInt(s.gap)
            writeBoolean(s.relative); writeVarInt(s.delay); writeBoolean(s.distanceDelay)
            writeVarInt(s.fadeIn); writeVarInt(s.fadeOut)
            writeBoolean(s.entityUUID != null)
            if (s.entityUUID != null) {
                writeVarInt(s.entityId)
                writeUUID(s.entityUUID)
            }
        }
    }

    companion object {
        const val MAX_BATCH = 256
        private const val UPDATE = 0
        private const val START = 1
        private const val STOP = 2
        private const val CANCEL = 3

        fun readFrom(buf: FriendlyByteBuf) = with(buf) {
            val dimension = readResourceLocation()
            val tick = readVarLong()
            val count = readVarInt()
            require(count in 0..MAX_BATCH)
            SpatialAudioMessage(dimension, tick, List(count) {
                val id = readVarLong()
                val type = readUnsignedByte().toInt()
                require(type in UPDATE..CANCEL)
                if (type >= STOP) return@List AudioFrame(id, Vec3.ZERO, Vec3.ZERO, 0f, 1f, stop = true, immediate = type == CANCEL)
                val pos = Vec3(readDouble(), readDouble(), readDouble())
                val velocity = Vec3(readFloat().toDouble(), readFloat().toDouble(), readFloat().toDouble())
                val volume = readFloat()
                val pitch = readFloat()
                val settings = if (type == START) {
                    val sound = readResourceLocation()
                    val category = readEnum(SoundSource::class.java)
                    val seed = readLong()
                    val range = readFloat()
                    val doppler = readFloat()
                    val loop = readBoolean()
                    val gap = readVarInt()
                    val relative = readBoolean()
                    val delay = readVarInt()
                    val distanceDelay = readBoolean()
                    val fadeIn = readVarInt()
                    val fadeOut = readVarInt()
                    val bound = readBoolean()
                    AudioSettings(sound, category, seed, range, doppler, loop, gap, relative, delay, distanceDelay,
                        fadeIn, fadeOut, if (bound) readVarInt() else -1, if (bound) readUUID() else null)
                } else null
                AudioFrame(id, pos, velocity, volume, pitch, settings)
            })
        }
    }
}
