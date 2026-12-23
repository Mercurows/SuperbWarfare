package com.atsuishio.superbwarfare.network.message.receive

import com.atsuishio.superbwarfare.ksp.annotation.RegisterPacket
import com.atsuishio.superbwarfare.network.ClientPacketPayload
import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.serialization.kserializer.SerializedResourceLocation
import com.atsuishio.superbwarfare.sound.AudioFrame
import com.atsuishio.superbwarfare.sound.SpatialAudio
import kotlinx.serialization.Serializable

@RegisterPacket
@Serializable
internal class SpatialAudioMessage(
    val dimension: SerializedResourceLocation, val tick: Long, val frames: List<AudioFrame>,
) : ClientPacketPayload() {
    override fun PayloadContext.handler() = SpatialAudio.receive(this@SpatialAudioMessage)

    init {
        require(frames.size <= MAX_BATCH)
    }

    companion object {
        const val MAX_BATCH = 256
    }
}
