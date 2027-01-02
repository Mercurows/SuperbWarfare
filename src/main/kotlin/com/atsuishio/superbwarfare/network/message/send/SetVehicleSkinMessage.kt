package com.atsuishio.superbwarfare.network.message.send

import com.atsuishio.superbwarfare.data.vehicle_skin.VehicleSkin
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.init.ModItems
import com.atsuishio.superbwarfare.ksp.annotation.RegisterPacket
import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.network.ServerPacketPayload
import kotlinx.serialization.Serializable

@Serializable
@RegisterPacket
data class SetVehicleSkinMessage(val entityId: Int, val skinId: String) : ServerPacketPayload() {
    override fun PayloadContext.handler() {
        val player = sender()
        if (!player.isAlive || player.isSpectator || !player.isHolding(ModItems.SKIN_SPRAY.get())) return
        val vehicle = player.level().getEntity(entityId) as? VehicleEntity ?: return
        if (!vehicle.isAlive || vehicle.isWreck || vehicle.locked) return
        if (!player.canInteractWithEntity(vehicle, 0.0)) return

        val skin = skinId.ifBlank { "" }
        if (skin.isNotEmpty() && VehicleSkin.getSkins(vehicle.type).skins.none { it.id == skin }) return
        vehicle.skinId = skin
    }
}
