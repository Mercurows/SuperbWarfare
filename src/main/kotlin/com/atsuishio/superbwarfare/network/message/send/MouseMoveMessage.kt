package com.atsuishio.superbwarfare.network.message.send

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.ksp.annotation.RegisterPacket
import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.network.ServerPacketPayload
import kotlinx.serialization.Serializable

@RegisterPacket
@Serializable
data class MouseMoveMessage(val speedX: Double, val speedY: Double) : ServerPacketPayload() {
    override fun PayloadContext.handler() {
        val player = sender()
        val entity = player.vehicle

        if (entity !is VehicleEntity || entity.firstPassenger !== player) return
        // M0: aim input is accepted only once a migrated native turret exists.
        if (!com.atsuishio.superbwarfare.physics.VehiclePhysics.supportsPhysics(entity)) return
        entity.mouseInput(speedX, speedY)
        com.atsuishio.superbwarfare.physics.VehiclePhysics.serverMouseInput(entity, speedX, speedY, player)
    }
}
