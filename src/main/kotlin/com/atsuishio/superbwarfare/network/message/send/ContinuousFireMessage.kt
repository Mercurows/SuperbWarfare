package com.atsuishio.superbwarfare.network.message.send

import com.atsuishio.superbwarfare.data.gun.ContinuousFire
import com.atsuishio.superbwarfare.ksp.annotation.RegisterPacket
import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.network.ServerPacketPayload
import kotlinx.serialization.Serializable

@RegisterPacket
@Serializable
data class ContinuousFireMessage(
    val request: Int,
    val action: Action,
    val modifier: Boolean = false,
    val scroll: Int = 0,
) : ServerPacketPayload() {
    @Serializable
    enum class Action { START, UPDATE, STOP, CANCEL }

    override fun PayloadContext.handler() = ContinuousFire.handle(sender(), this@ContinuousFireMessage)
}
