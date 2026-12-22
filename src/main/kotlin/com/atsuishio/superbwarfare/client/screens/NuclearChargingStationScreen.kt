package com.atsuishio.superbwarfare.client.screens

import com.atsuishio.superbwarfare.block.entity.NuclearChargingStationBlockEntity
import com.atsuishio.superbwarfare.inventory.menu.NuclearChargingStationMenu
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.network.chat.Component
import net.minecraft.world.entity.player.Inventory

class NuclearChargingStationScreen(menu: NuclearChargingStationMenu, inventory: Inventory, title: Component) :
    ChargingStationScreen<NuclearChargingStationMenu>(menu, inventory, title) {
    override val capacity get() = NuclearChargingStationBlockEntity.CAPACITY

    override fun renderBg(graphics: GuiGraphics, partialTick: Float, mouseX: Int, mouseY: Int) {
        super.renderBg(graphics, partialTick, mouseX, mouseY)
        graphics.blit(TEXTURE, leftPos + 143, topPos + 53, 43, 53, 18, 18)
        graphics.drawString(font, "${menu.generationRate} FE/t", leftPos + 104, topPos + 22, 0x404040, false)
        graphics.drawString(font, "${(menu.fuelTick + 19) / 20} s", leftPos + 104, topPos + 34, 0x404040, false)
    }
}
