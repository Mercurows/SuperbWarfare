package com.atsuishio.superbwarfare.network.message.receive

import com.atsuishio.superbwarfare.client.renderer.special.TowingChainRenderer
import com.atsuishio.superbwarfare.ksp.annotation.RegisterPacket
import com.atsuishio.superbwarfare.network.ClientPacketPayload
import com.atsuishio.superbwarfare.network.PayloadContext
import kotlinx.serialization.Serializable

@RegisterPacket
@Serializable
data class TowLinkMessage(
    val dimension: String, val key: String, val first: String, val second: String,
    val firstId: Int, val secondId: Int, val length: Double,
    val ax: Double, val ay: Double, val az: Double,
    val bx: Double, val by: Double, val bz: Double
) : ClientPacketPayload() {
    override fun PayloadContext.handler() {
        TowingChainRenderer.receive(this@TowLinkMessage)
    }
}
