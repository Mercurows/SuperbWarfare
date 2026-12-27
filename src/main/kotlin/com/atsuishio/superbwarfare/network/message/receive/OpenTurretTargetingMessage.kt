package com.atsuishio.superbwarfare.network.message.receive

import com.atsuishio.superbwarfare.client.screens.TurretTargetingClient
import com.atsuishio.superbwarfare.ksp.annotation.RegisterPacket
import com.atsuishio.superbwarfare.network.ClientPacketPayload
import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.network.turret.TurretTargetingOpenData
import kotlinx.serialization.Serializable

@RegisterPacket
@Serializable
class OpenTurretTargetingMessage(
    private val data: TurretTargetingOpenData,
) : ClientPacketPayload() {
    init {
        require(data.catalog.size <= 128)
    }

    override fun PayloadContext.handler() {
        TurretTargetingClient.handleOpen(data)
    }
}
