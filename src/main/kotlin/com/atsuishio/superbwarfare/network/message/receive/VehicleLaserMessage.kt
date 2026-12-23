package com.atsuishio.superbwarfare.network.message.receive

import com.atsuishio.superbwarfare.client.renderer.entity.VehicleLaserEffect
import com.atsuishio.superbwarfare.data.gun.LaserEffectInfo
import com.atsuishio.superbwarfare.ksp.annotation.RegisterPacket
import com.atsuishio.superbwarfare.network.ClientPacketPayload
import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.serialization.kserializer.SerializedVec3
import kotlinx.serialization.Serializable

/** Snapshot the resolved style: the ammo override may change before the next entity-data update. */
@Serializable
@RegisterPacket
data class VehicleLaserMessage(
    val vehicleId: Int,
    val weapon: String,
    val slot: Int,
    val bone: String,
    val start: SerializedVec3,
    val end: SerializedVec3,
    val impact: Boolean,
    val effect: LaserEffectInfo,
    val instance: Long = 0,
    val stop: Boolean = false,
) : ClientPacketPayload() {
    override fun PayloadContext.handler() = VehicleLaserEffect.record(this@VehicleLaserMessage)
}
