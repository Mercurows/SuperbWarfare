package com.atsuishio.superbwarfare.network.message.send

import com.atsuishio.superbwarfare.entity.vehicle.model.SyncedBonePose
import com.atsuishio.superbwarfare.entity.vehicle.model.VehicleBoneSync
import com.atsuishio.superbwarfare.ksp.annotation.RegisterPacket
import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.network.ServerPacketPayload
import com.atsuishio.superbwarfare.serialization.kserializer.SerializedUUID
import kotlinx.serialization.Serializable

/**
 * 客户端 → 服务端：同步 `SyncedBones` 中列出的骨骼相对绑定姿态的局部姿态。
 *
 * 服务端会校验来源玩家、距离、骨骼白名单与姿态数值，并把结果应用到服务端骨架（见 [VehicleBoneSync]）。
 */
@RegisterPacket
@Serializable
data class VehicleBoneSyncMessage(
    val vehicle: SerializedUUID,
    val bones: List<SyncedBonePose>,
) : ServerPacketPayload() {
    override fun PayloadContext.handler() {
        VehicleBoneSync.receive(sender(), vehicle, bones)
    }
}
