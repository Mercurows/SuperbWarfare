package com.atsuishio.superbwarfare.network.message.receive

import com.atsuishio.superbwarfare.client.gun.GravityBeam
import com.atsuishio.superbwarfare.ksp.annotation.RegisterPacket
import com.atsuishio.superbwarfare.network.ClientPacketPayload
import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.serialization.kserializer.SerializedVec3
import kotlinx.serialization.Serializable
import net.minecraft.world.phys.Vec3

@RegisterPacket
@Serializable
data class GravityGripMessage(
    val playerId: Int,
    val request: Int,
    val vehicleId: Int = -1,
    val anchor: SerializedVec3 = Vec3.ZERO,
    val secondary: Boolean = false,
) : ClientPacketPayload() {
    override fun PayloadContext.handler() = GravityBeam.receive(this@GravityGripMessage)
}
