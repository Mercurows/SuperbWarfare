package com.atsuishio.superbwarfare.network.message.send

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.ksp.annotation.RegisterPacket
import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.network.ServerPacketPayload
import kotlinx.serialization.Serializable

/** 武器站直接鼠标控制：与 TurretAngleMessage 同款，服务端跳过视线跟随。 */
@RegisterPacket
@Serializable
data class WeaponStationAngleMessage(
    val active: Boolean,
    val yRot: Float,
    val xRot: Float,
    val stationId: String
) : ServerPacketPayload() {
    override fun PayloadContext.handler() {
        val player = sender()
        val entity = player.vehicle as? VehicleEntity ?: return
        val seatIndex = entity.getSeatIndex(player)
        if (seatIndex < 0 || !entity.controlledWeaponStationIds(seatIndex).contains(stationId)) return
        entity.applyDirectWeaponStationRequest(stationId, active, yRot, xRot)
    }
}
