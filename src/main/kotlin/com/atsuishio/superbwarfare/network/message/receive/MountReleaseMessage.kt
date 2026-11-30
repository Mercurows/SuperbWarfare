package com.atsuishio.superbwarfare.network.message.receive

import com.atsuishio.superbwarfare.client.overlay.weapon.FpvDroneHud
import com.atsuishio.superbwarfare.ksp.annotation.RegisterPacket
import com.atsuishio.superbwarfare.network.ClientPacketPayload
import com.atsuishio.superbwarfare.network.PayloadContext

@RegisterPacket
object MountReleaseMessage : ClientPacketPayload() {
    override fun PayloadContext.handler() {
        FpvDroneHud.onMountReleased()
    }
}
