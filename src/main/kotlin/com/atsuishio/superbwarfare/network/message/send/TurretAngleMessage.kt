package com.atsuishio.superbwarfare.network.message.send

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.ksp.annotation.RegisterPacket
import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.network.ServerPacketPayload
import kotlinx.serialization.Serializable

@RegisterPacket
@Serializable
data class TurretAngleMessage(
    /** 是否处于“直接控制”模式（第一人称/瞄准）；第三人称为 false，回归旧视线追随 */
    val active: Boolean,
    val yRot: Float,
    val xRot: Float,
    /** 空 = main 主炮塔；非空 = 额外炮塔 Id */
    val turretId: String = ""
) : ServerPacketPayload() {
    override fun PayloadContext.handler() {
        val player = sender()
        val entity = player.vehicle as? VehicleEntity ?: return
        val seatIndex = entity.getSeatIndex(player)
        if (seatIndex < 0 || !entity.controlledTurretIds(seatIndex).contains(turretId.ifBlank { "main" })) return

        if (turretId.isBlank()) {
            if (entity.hasTurret() && entity.turretControllerIndex == seatIndex) {
                entity.queueTurretControl(player, active, yRot, xRot)
            }
        } else {
            entity.applyDirectTurretRequest(turretId, active, yRot, xRot)
        }
    }
}
