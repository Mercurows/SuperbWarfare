package com.atsuishio.superbwarfare.network.message.send

import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.network.ServerPacketPayload
import com.atsuishio.superbwarfare.network.turret.TurretTargetingService
import com.atsuishio.superbwarfare.network.turret.TurretTargetingStatus
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.FriendlyByteBuf
import java.util.*

class ApplyTurretTargetingMessage(
    private val sessionId: UUID,
    private val requestId: Int,
    private val reset: Boolean,
    private val config: CompoundTag?,
) : ServerPacketPayload() {
    fun writeTo(buffer: FriendlyByteBuf) {
        buffer.writeUUID(sessionId)
        buffer.writeVarInt(requestId)
        buffer.writeBoolean(reset)
        buffer.writeBoolean(config != null)
        config?.let { buffer.writeNbt(it) }
    }

    override fun PayloadContext.handler() {
        val player = sender()
        if (reset) {
            TurretTargetingService.apply(player, sessionId, requestId, true, null)
            return
        }
        val decoded = config ?: run {
            TurretTargetingService.apply(player, sessionId, requestId, false, null)
            return
        }
        TurretTargetingService.apply(player, sessionId, requestId, false, decoded)
    }

    companion object {
        @JvmStatic
        fun readFrom(buffer: FriendlyByteBuf): ApplyTurretTargetingMessage {
            val sessionId = buffer.readUUID()
            val requestId = buffer.readVarInt()
            val reset = buffer.readBoolean()
            val hasConfig = buffer.readBoolean()
            val config = if (hasConfig) buffer.readNbt() else null
            return ApplyTurretTargetingMessage(sessionId, requestId, reset, config)
        }

        @JvmStatic
        fun statusName(status: TurretTargetingStatus): String = status.name.lowercase()
    }
}
