package com.atsuishio.superbwarfare.network.message.send

import com.atsuishio.superbwarfare.ksp.annotation.RegisterPacket
import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.network.ServerPacketPayload
import com.atsuishio.superbwarfare.network.turret.TurretTargetingService
import com.atsuishio.superbwarfare.serialization.kserializer.SerializedUUID
import kotlinx.serialization.Serializable

@RegisterPacket
@Serializable
class CopyTurretTargetingMessage(
    private val sessionId: SerializedUUID,
    private val requestId: Int,
) : ServerPacketPayload() {
    override fun PayloadContext.handler() {
        TurretTargetingService.copy(sender(), sessionId, requestId)
    }
}
