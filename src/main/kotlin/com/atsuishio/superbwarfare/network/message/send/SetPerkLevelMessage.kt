package com.atsuishio.superbwarfare.network.message.send

import com.atsuishio.superbwarfare.inventory.menu.ReforgingTableMenu
import com.atsuishio.superbwarfare.ksp.annotation.RegisterPacket
import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.network.ServerPacketPayload
import com.atsuishio.superbwarfare.perk.Perk
import kotlinx.serialization.Serializable

@RegisterPacket
@Serializable
data class SetPerkLevelMessage(val msgType: Int, val add: Boolean) : ServerPacketPayload() {

    override fun PayloadContext.handler() {
        val player = sender()
        val menu = player.containerMenu as? ReforgingTableMenu ?: return
        if (!menu.stillValid(player)) return

        val type = Perk.Type.entries.getOrNull(msgType) ?: return
        menu.setPerkLevel(type, add, player.abilities.instabuild)
    }
}
