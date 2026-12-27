package com.atsuishio.superbwarfare.network.message.receive

import com.atsuishio.superbwarfare.client.screens.TurretTargetingClient
import com.atsuishio.superbwarfare.ksp.annotation.RegisterPacket
import com.atsuishio.superbwarfare.network.ClientPacketPayload
import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.network.turret.TurretTargetingResult
import kotlinx.serialization.Serializable

@RegisterPacket
@Serializable
class TurretTargetingResultMessage(
    private val result: TurretTargetingResult,
) : ClientPacketPayload() {
    override fun PayloadContext.handler() {
        TurretTargetingClient.handleResult(result)
    }
}
