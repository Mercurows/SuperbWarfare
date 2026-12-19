package com.atsuishio.superbwarfare.network

import com.atsuishio.superbwarfare.network.message.receive.*
import com.atsuishio.superbwarfare.network.message.send.ApplyTurretTargetingMessage
import com.atsuishio.superbwarfare.network.message.send.CloseTurretTargetingMessage
import com.atsuishio.superbwarfare.network.message.send.CopyTurretTargetingMessage
import com.atsuishio.superbwarfare.serialization.ByteBufDecoder
import com.atsuishio.superbwarfare.serialization.ByteBufEncoder
import com.atsuishio.superbwarfare.sound.SpatialAudioMessage
import kotlinx.serialization.serializer
import net.minecraft.network.FriendlyByteBuf
import java.util.function.BiConsumer
import java.util.function.Function

internal inline fun <reified T> encodeTo(output: FriendlyByteBuf, value: T) {
    ByteBufEncoder(output).encodeSerializableValue(serializer(), value)
}

internal inline fun <reified T> decodeFrom(input: FriendlyByteBuf): T {
    return ByteBufDecoder(input).decodeSerializableValue(serializer())
}

internal inline fun <reified T : PacketPayload> playTo(
    reg: (BiConsumer<T, FriendlyByteBuf>, Function<FriendlyByteBuf, T>, BiConsumer<T, PayloadContext>) -> Unit
) {
    val instance = T::class.objectInstance
    if (instance != null) {
        reg({ _, _ -> }, { instance }, { msg, context -> msg.handleInternal(msg, context) })
    } else {
        reg(
            { value, buf -> encodeTo(buf, value) },
            { buf -> decodeFrom(buf) },
            { msg, context -> msg.handleInternal(msg, context) }
        )
    }
}

internal inline fun <reified T : ServerPacketPayload> playToServer() {
    playTo<T> { enc, dec, handler ->
        NetworkRegistry.playToServer(T::class.java, enc, dec, handler)
    }
}

internal inline fun <reified T : ClientPacketPayload> playToClient() {
    playTo<T> { enc, dec, handler ->
        NetworkRegistry.playToClient(T::class.java, enc, dec, handler)
    }
}

fun initializeNetwork() {
    registerByteBufPayloads()
    registerGeneratedPayloads()
    // Append packets to preserve the existing packet IDs.
    playToClient<GunMuzzleFxMessage>()
    playToClient<MountedGunSoundMessage>()
    registerTurretTargetingPayloads()
    playToClient<VehicleLaserMessage>()
    registerManualPayload(
        SpatialAudioMessage::class.java,
        BiConsumer { value, buf -> value.writeTo(buf) },
        Function { buf -> SpatialAudioMessage.readFrom(buf) },
        false,
    )
    playToClient<DeckContactsMessage>()
}

private fun <T : PacketPayload> registerManualPayload(
    type: Class<T>,
    encoder: BiConsumer<T, FriendlyByteBuf>,
    decoder: Function<FriendlyByteBuf, T>,
    toServer: Boolean,
) {
    val handler = BiConsumer<T, PayloadContext> { msg, context -> msg.handleInternal(msg, context) }
    if (toServer) {
        NetworkRegistry.playToServer(type, encoder, decoder, handler)
    } else {
        NetworkRegistry.playToClient(type, encoder, decoder, handler)
    }
}

private fun registerTurretTargetingPayloads() {
    registerManualPayload(
        ApplyTurretTargetingMessage::class.java,
        BiConsumer { value, buf -> value.writeTo(buf) },
        Function { buf -> ApplyTurretTargetingMessage.readFrom(buf) },
        true,
    )
    registerManualPayload(
        CopyTurretTargetingMessage::class.java,
        BiConsumer { value, buf -> value.writeTo(buf) },
        Function { buf -> CopyTurretTargetingMessage.readFrom(buf) },
        true,
    )
    registerManualPayload(
        CloseTurretTargetingMessage::class.java,
        BiConsumer { value, buf -> value.writeTo(buf) },
        Function { buf -> CloseTurretTargetingMessage.readFrom(buf) },
        true,
    )
    registerManualPayload(
        OpenTurretTargetingMessage::class.java,
        BiConsumer { value, buf -> value.writeTo(buf) },
        Function { buf -> OpenTurretTargetingMessage.readFrom(buf) },
        false,
    )
    registerManualPayload(
        TurretTargetingResultMessage::class.java,
        BiConsumer { value, buf -> value.writeTo(buf) },
        Function { buf -> TurretTargetingResultMessage.readFrom(buf) },
        false,
    )
}

/**
 * 手写 ByteBuf 编解码的包无法被 `@RegisterPacket` 发现，需要在这里显式注册。
 *
 * 这些包与 KSP 生成的包共用同一个 messageID 计数器，所以注册顺序必须在客户端与服务端
 * 完全一致——两端运行同一份构建即可保证这一点。
 */
private fun registerByteBufPayloads() {
    val encoder = BiConsumer<CapabilitySyncMessage, FriendlyByteBuf> { value, buf -> value.writeTo(buf) }
    val decoder = Function<FriendlyByteBuf, CapabilitySyncMessage> { buf -> CapabilitySyncMessage.readFrom(buf) }
    val handler = BiConsumer<CapabilitySyncMessage, PayloadContext> { msg, context -> msg.handleInternal(msg, context) }

    NetworkRegistry.playToClient(CapabilitySyncMessage::class.java, encoder, decoder, handler)

    val terrainEncoder = BiConsumer<TrackedTerrainDebugMeshMessage, FriendlyByteBuf> { value, buf -> value.writeTo(buf) }
    val terrainDecoder = Function<FriendlyByteBuf, TrackedTerrainDebugMeshMessage> { buf ->
        TrackedTerrainDebugMeshMessage.readFrom(buf)
    }
    val terrainHandler = BiConsumer<TrackedTerrainDebugMeshMessage, PayloadContext> { msg, context ->
        msg.handleInternal(msg, context)
    }
    NetworkRegistry.playToClient(
        TrackedTerrainDebugMeshMessage::class.java,
        terrainEncoder,
        terrainDecoder,
        terrainHandler,
    )

    val shapeEncoder = BiConsumer<TrackedCollisionDebugMessage, FriendlyByteBuf> { value, buf -> value.writeTo(buf) }
    val shapeDecoder = Function<FriendlyByteBuf, TrackedCollisionDebugMessage> { buf ->
        TrackedCollisionDebugMessage.readFrom(buf)
    }
    val shapeHandler = BiConsumer<TrackedCollisionDebugMessage, PayloadContext> { msg, context ->
        msg.handleInternal(msg, context)
    }
    NetworkRegistry.playToClient(
        TrackedCollisionDebugMessage::class.java,
        shapeEncoder,
        shapeDecoder,
        shapeHandler,
    )
}
