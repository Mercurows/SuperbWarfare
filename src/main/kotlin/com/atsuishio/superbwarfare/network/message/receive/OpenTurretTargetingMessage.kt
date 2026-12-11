package com.atsuishio.superbwarfare.network.message.receive

import com.atsuishio.superbwarfare.client.screens.TurretTargetingClient
import com.atsuishio.superbwarfare.network.ClientPacketPayload
import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.network.turret.TurretTargetingOpenData
import net.minecraft.network.FriendlyByteBuf

class OpenTurretTargetingMessage(
    private val data: TurretTargetingOpenData,
) : ClientPacketPayload() {
    fun writeTo(buffer: FriendlyByteBuf) {
        data.writeTo(buffer)
    }

    override fun PayloadContext.handler() {
        TurretTargetingClient.handleOpen(data)
    }

    companion object {
        @JvmStatic
        fun readFrom(buffer: FriendlyByteBuf): OpenTurretTargetingMessage =
            OpenTurretTargetingMessage(TurretTargetingOpenData.readFrom(buffer))
    }
}
