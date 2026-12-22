package com.atsuishio.superbwarfare.item.blockitem

import com.atsuishio.superbwarfare.client.tooltip.component.ChargingStationImageComponent
import com.atsuishio.superbwarfare.config.server.MiscConfig
import com.atsuishio.superbwarfare.init.RegistryName
import net.minecraft.world.inventory.tooltip.TooltipComponent
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.block.Block
import java.util.*
import kotlin.math.roundToInt

@RegistryName("charging_station")
open class ChargingStationBlockItem(block: Block) : BlockItem(block, Properties().stacksTo(1)) {
    open val capacity: Int get() = MiscConfig.CHARGING_STATION_MAX_ENERGY.get()

    override fun isBarVisible(pStack: ItemStack): Boolean {
        val tag = getBlockEntityData(pStack)
        val energy = tag?.getInt("Energy") ?: 0
        return energy != capacity && energy != 0
    }

    override fun getBarWidth(pStack: ItemStack): Int {
        val tag = getBlockEntityData(pStack)
        val energy = tag?.getInt("Energy") ?: 0
        return (energy * 13F / capacity.coerceAtLeast(1)).roundToInt()
    }

    override fun getBarColor(pStack: ItemStack): Int {
        return 0xFFFF00
    }

    override fun getTooltipImage(pStack: ItemStack): Optional<TooltipComponent> {
        return Optional.of(ChargingStationImageComponent(pStack))
    }
}
