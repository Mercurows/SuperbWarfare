package com.atsuishio.superbwarfare.inventory.menu

import com.atsuishio.superbwarfare.block.entity.NuclearChargingStationBlockEntity
import com.atsuishio.superbwarfare.init.ModMenuTypes
import com.atsuishio.superbwarfare.network.dataslot.ContainerEnergyData
import com.atsuishio.superbwarfare.network.dataslot.SimpleEnergyData
import net.minecraft.world.Container
import net.minecraft.world.SimpleContainer
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack

class NuclearChargingStationMenu(
    id: Int,
    inventory: Inventory,
    container: Container = SimpleContainer(NuclearChargingStationBlockEntity.SLOT_COUNT),
    data: ContainerEnergyData = SimpleEnergyData(NuclearChargingStationBlockEntity.DATA_COUNT)
) : ChargingStationMenu(
    ModMenuTypes.NUCLEAR_CHARGING_STATION_MENU.get(), id, inventory, container, data,
    object : Slot(container, 0, 44, 54) {
        override fun mayPlace(stack: ItemStack) =
            NuclearChargingStationBlockEntity.accepts(inventory.player.level(), stack)
    },
    object : Slot(container, NuclearChargingStationBlockEntity.OUTPUT, 144, 54) {
        override fun mayPlace(stack: ItemStack) = false
    }
) {
    val generationRate get() = containerData[NuclearChargingStationBlockEntity.POWER_INDEX]

    override fun isFuel(stack: ItemStack) = slots[0].mayPlace(stack)
}
