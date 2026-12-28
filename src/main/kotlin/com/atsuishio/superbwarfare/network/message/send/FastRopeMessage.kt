package com.atsuishio.superbwarfare.network.message.send

import com.atsuishio.superbwarfare.entity.vehicle.fastrope.FastRopeEntity
import com.atsuishio.superbwarfare.ksp.annotation.RegisterPacket
import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.network.ServerPacketPayload
import kotlinx.serialization.Serializable

@Serializable
enum class RopeAction { DEPLOY, RETRACT, START, RELEASE }

@RegisterPacket
@Serializable
data class FastRopeMessage(val action: RopeAction, val vehicleId: Int, val seat: Int, val ropeId: Int) : ServerPacketPayload() {
    override fun PayloadContext.handler() {
        FastRopeEntity.handle(sender(), this@FastRopeMessage)
    }
}
