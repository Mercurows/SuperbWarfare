package com.atsuishio.superbwarfare.network.message.send

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.ksp.annotation.RegisterPacket
import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.network.ServerPacketPayload
import kotlinx.serialization.Serializable
import net.minecraft.server.level.ServerPlayer
import java.util.*

@RegisterPacket
@Serializable
data class ToggleVehicleLightsMessage(val vehicleId: Int) : ServerPacketPayload() {
    override fun PayloadContext.handler() {
        val player = sender()
        val vehicle = player.vehicle as? VehicleEntity ?: return
        if (vehicle.id != vehicleId || vehicle.getActiveDriver() !== player) return
        val tick = player.serverLevel().server.tickCount
        if (lastPress.put(player, tick) == tick) return
        vehicle.toggleVehicleLights(player)
    }

    companion object {
        private val lastPress = WeakHashMap<ServerPlayer, Int>()
    }
}
