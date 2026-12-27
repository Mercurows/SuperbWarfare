package com.atsuishio.superbwarfare.block

import com.atsuishio.superbwarfare.init.ModBlockEntities
import com.mojang.serialization.MapCodec

class NuclearChargingStationBlock : ChargingStationBlock() {
    companion object {
        val CODEC: MapCodec<ChargingStationBlock> = simpleCodec { NuclearChargingStationBlock() }
    }

    override fun codec() = CODEC
    override val stationType get() = ModBlockEntities.NUCLEAR_CHARGING_STATION.get()
}
