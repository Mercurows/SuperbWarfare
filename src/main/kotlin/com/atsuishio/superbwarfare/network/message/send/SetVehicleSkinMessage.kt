package com.atsuishio.superbwarfare.network.message.send

import com.atsuishio.superbwarfare.data.vehicle_skin.VehicleSkin
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.init.ModItems
import com.atsuishio.superbwarfare.ksp.annotation.RegisterPacket
import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.network.ServerPacketPayload
import kotlinx.serialization.Serializable
import net.minecraft.world.entity.OwnableEntity

@RegisterPacket
@Serializable
data class SetVehicleSkinMessage(val entityId: Int, val skinId: String) : ServerPacketPayload() {
    override fun PayloadContext.handler() {
        val player = sender()
        if (!player.isAlive || player.isSpectator || !player.isHolding(ModItems.SKIN_SPRAY.get())) return
        val vehicle = player.level().getEntity(entityId) as? VehicleEntity ?: return
        if (!vehicle.isAlive || vehicle.isWreck || vehicle.locked) return
        if (player.vehicle !== vehicle && !player.canReach(vehicle, 0.0)) return

        val owner = (vehicle as? OwnableEntity)?.ownerUUID ?: vehicle.automation?.ownerUUID
        if (owner != null) {
            if (owner != player.uuid) return
        } else {
            // Ordinary vehicles use the same temporary claim as the vehicle key.
            val driver = vehicle.lastDriverUUID
            if (driver.isNotBlank() && driver != "undefined" && driver != player.stringUUID) return
        }

        val skin = skinId.ifBlank { "" }
        if (skin.isNotEmpty() && VehicleSkin.getSkins(vehicle.type).skins.none { it.id == skin }) return
        vehicle.skinId = skin
    }
}
