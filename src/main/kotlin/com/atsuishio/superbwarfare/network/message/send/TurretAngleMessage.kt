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
    /** 炮塔 Id（main 也显式传 "main"） */
    val turretId: String,
    /** 可选：客户端 1P 持久化世界空间瞄准单位向量，供服务端 60 Hz 物理稳像实时逆解（NaN 表示不携带）。 */
    val worldAimX: Float = Float.NaN,
    val worldAimY: Float = Float.NaN,
    val worldAimZ: Float = Float.NaN,
) : ServerPacketPayload() {
    override fun PayloadContext.handler() {
        val player = sender()
        val entity = player.vehicle as? VehicleEntity ?: return
        val seatIndex = entity.getSeatIndex(player)
        if (seatIndex < 0 || !entity.controlledTurretIds(seatIndex).contains(turretId)) return

        entity.applyDirectTurretRequest(turretId, active, yRot, xRot, worldAimX, worldAimY, worldAimZ)
    }
}
