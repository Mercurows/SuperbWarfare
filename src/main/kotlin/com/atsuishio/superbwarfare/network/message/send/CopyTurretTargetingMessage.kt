package com.atsuishio.superbwarfare.network.message.send

import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.network.ServerPacketPayload
import com.atsuishio.superbwarfare.network.turret.TurretTargetingService
import net.minecraft.network.FriendlyByteBuf
import java.util.*

class CopyTurretTargetingMessage(
    private val sessionId: UUID,
    private val requestId: Int,
) : ServerPacketPayload() {
    fun writeTo(buffer: FriendlyByteBuf) {
        buffer.writeUUID(sessionId)
        buffer.writeVarInt(requestId)
    }

    override fun PayloadContext.handler() {
        TurretTargetingService.copy(sender(), sessionId, requestId)
    }

    companion object {
        @JvmStatic
        fun readFrom(buffer: FriendlyByteBuf): CopyTurretTargetingMessage =
            CopyTurretTargetingMessage(buffer.readUUID(), buffer.readVarInt())
    }
}
