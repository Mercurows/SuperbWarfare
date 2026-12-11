package com.atsuishio.superbwarfare.network.message.receive

import com.atsuishio.superbwarfare.client.screens.TurretTargetingClient
import com.atsuishio.superbwarfare.network.ClientPacketPayload
import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.network.turret.TurretTargetingResult
import net.minecraft.network.FriendlyByteBuf

class TurretTargetingResultMessage(
    private val result: TurretTargetingResult,
) : ClientPacketPayload() {
    fun writeTo(buffer: FriendlyByteBuf) {
        result.writeTo(buffer)
    }

    override fun PayloadContext.handler() {
        TurretTargetingClient.handleResult(result)
    }

    companion object {
        @JvmStatic
        fun readFrom(buffer: FriendlyByteBuf): TurretTargetingResultMessage =
            TurretTargetingResultMessage(TurretTargetingResult.readFrom(buffer))
    }
}
