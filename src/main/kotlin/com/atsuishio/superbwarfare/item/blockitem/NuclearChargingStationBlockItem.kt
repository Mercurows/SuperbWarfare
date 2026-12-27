package com.atsuishio.superbwarfare.item.blockitem

import com.atsuishio.superbwarfare.block.entity.NuclearChargingStationBlockEntity
import com.atsuishio.superbwarfare.init.ModBlocks
import com.atsuishio.superbwarfare.init.RegistryName

@RegistryName("nuclear_charging_station")
class NuclearChargingStationBlockItem : ChargingStationBlockItem(ModBlocks.NUCLEAR_CHARGING_STATION.get()) {
    override val capacity get() = NuclearChargingStationBlockEntity.CAPACITY
}
