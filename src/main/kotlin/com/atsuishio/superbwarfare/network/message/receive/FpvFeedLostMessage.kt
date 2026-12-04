package com.atsuishio.superbwarfare.network.message.receive

import com.atsuishio.superbwarfare.client.shader.FpvFeedLostEffect
import com.atsuishio.superbwarfare.ksp.annotation.RegisterPacket
import com.atsuishio.superbwarfare.network.ClientPacketPayload
import com.atsuishio.superbwarfare.network.PayloadContext

/**
 * 服务端通知操控者：其 RC/FPV 载具已被摧毁，客户端播放"最后一帧冻结 + NO IMAGE"效果。
 */
@RegisterPacket
object FpvFeedLostMessage : ClientPacketPayload() {
    override fun PayloadContext.handler() {
        FpvFeedLostEffect.onFeedLost()
    }
}
