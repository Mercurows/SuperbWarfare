package com.atsuishio.superbwarfare.client.screens

import com.atsuishio.superbwarfare.Mod.Companion.loc
import com.atsuishio.superbwarfare.block.entity.NuclearChargingStationBlockEntity
import com.atsuishio.superbwarfare.inventory.menu.NuclearChargingStationMenu
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.network.chat.Component
import net.minecraft.world.entity.player.Inventory

class NuclearChargingStationScreen(menu: NuclearChargingStationMenu, inventory: Inventory, title: Component) :
    ChargingStationScreen<NuclearChargingStationMenu>(menu, inventory, title) {
    override val capacity get() = NuclearChargingStationBlockEntity.CAPACITY
    override val texture = loc("textures/gui/nuclear_charging_station.png")

    override fun renderBg(pGuiGraphics: GuiGraphics, pPartialTick: Float, pMouseX: Int, pMouseY: Int) {
        super.renderBg(pGuiGraphics, pPartialTick, pMouseX, pMouseY)
        val rate = menu.generationRate.coerceIn(0L, FULL_RATE)
        if (rate == 0L) return

        // Keep low-power processing visible while reserving a full bar for FULL_RATE.
        val filled = (rate * BAR_HEIGHT / FULL_RATE).toInt().coerceAtLeast(1)
        val offset = BAR_HEIGHT - filled
        pGuiGraphics.blit(texture, leftPos + BAR_X, topPos + BAR_Y + offset, 177, 74 + offset, BAR_WIDTH, filled)
    }

    override fun renderTooltip(pGuiGraphics: GuiGraphics, pX: Int, pY: Int) {
        super.renderTooltip(pGuiGraphics, pX, pY)
        if (isHovering(BAR_X - 1, BAR_Y - 1, BAR_WIDTH + 2, BAR_HEIGHT + 2, pX.toDouble(), pY.toDouble())) {
            pGuiGraphics.renderTooltip(font, Component.literal("${menu.generationRate} FE/t"), pX, pY)
        }
    }

    companion object {
        const val BAR_X = 101
        const val BAR_Y = 16
        const val BAR_WIDTH = 3
        const val BAR_HEIGHT = 54
        const val FULL_RATE = 65_536L
    }
}
