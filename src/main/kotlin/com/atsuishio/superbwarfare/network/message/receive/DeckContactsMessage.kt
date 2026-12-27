package com.atsuishio.superbwarfare.network.message.receive

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.entity.vehicle.utils.DeckPresentation
import com.atsuishio.superbwarfare.ksp.annotation.RegisterPacket
import com.atsuishio.superbwarfare.network.ClientPacketPayload
import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.tools.clientLevel
import kotlinx.serialization.Serializable

@Serializable
data class DeckAnchor(val id: Int, val x: Float, val y: Float, val z: Float, val obbIndex: Int)

/** Complete contact set for one hull. Never accepted as movement input from a client. */
@Serializable
@RegisterPacket
data class DeckContactsMessage(val vehicleId: Int, val anchors: List<DeckAnchor>) : ClientPacketPayload() {
    override fun PayloadContext.handler() {
        val vehicle = clientLevel?.getEntity(vehicleId) as? VehicleEntity ?: return
        DeckPresentation.receive(vehicle, anchors)
    }
}
