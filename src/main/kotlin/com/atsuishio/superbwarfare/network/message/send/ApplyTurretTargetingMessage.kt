package com.atsuishio.superbwarfare.network.message.send

import com.atsuishio.superbwarfare.ksp.annotation.RegisterPacket
import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.network.ServerPacketPayload
import com.atsuishio.superbwarfare.network.turret.TurretTargetingService
import com.atsuishio.superbwarfare.network.turret.TurretTargetingStatus
import com.atsuishio.superbwarfare.serialization.kserializer.SerializedTag
import com.atsuishio.superbwarfare.serialization.kserializer.SerializedUUID
import kotlinx.serialization.Serializable
import net.minecraft.nbt.CompoundTag

@RegisterPacket
@Serializable
class ApplyTurretTargetingMessage(
    private val sessionId: SerializedUUID,
    private val requestId: Int,
    private val reset: Boolean,
    private val config: SerializedTag?,
) : ServerPacketPayload() {
    override fun PayloadContext.handler() {
        val decoded = if (reset) null else config as? CompoundTag
        TurretTargetingService.apply(sender(), sessionId, requestId, reset, decoded)
    }

    companion object {
        @JvmStatic
        fun statusName(status: TurretTargetingStatus): String = status.name.lowercase()
    }
}
