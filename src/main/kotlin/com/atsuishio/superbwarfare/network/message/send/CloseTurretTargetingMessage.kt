package com.atsuishio.superbwarfare.network.message.send

import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.network.ServerPacketPayload
import com.atsuishio.superbwarfare.network.turret.TurretTargetingService
import net.minecraft.network.FriendlyByteBuf
import java.util.*

class CloseTurretTargetingMessage(
    private val sessionId: UUID,
) : ServerPacketPayload() {
    fun writeTo(buffer: FriendlyByteBuf) {
        buffer.writeUUID(sessionId)
    }

    override fun PayloadContext.handler() {
        TurretTargetingService.close(sender(), sessionId)
    }

    companion object {
        @JvmStatic
        fun readFrom(buffer: FriendlyByteBuf): CloseTurretTargetingMessage =
            CloseTurretTargetingMessage(buffer.readUUID())
    }
}
