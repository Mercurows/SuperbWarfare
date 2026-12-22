package com.atsuishio.superbwarfare.block

import com.atsuishio.superbwarfare.init.ModBlockEntities

class NuclearChargingStationBlock : ChargingStationBlock() {
    override val stationType get() = ModBlockEntities.NUCLEAR_CHARGING_STATION.get()
}
