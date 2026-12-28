package com.atsuishio.superbwarfare.data.vehicle.subdata

import com.atsuishio.superbwarfare.serialization.kserializer.BoneNameSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
class DismountInfo {
    /** Main-model bone pivot. Empty or unavailable anchors use automatic safe dismounting. */
    @SerialName("Position")
    @Serializable(with = BoneNameSerializer::class)
    var position: String = ""

    @SerialName("CanFastRope")
    var canFastRope: Boolean = true

    @SerialName("FastRopePosition")
    @Serializable(with = BoneNameSerializer::class)
    var fastRopePosition: String = ""

    // 能否弹射成员
    @SerialName("CanEject")
    var canEject: Boolean = false

    /** Main-model pivot for ejection, independent of the normal dismount point. */
    @SerialName("EjectPosition")
    @Serializable(with = BoneNameSerializer::class)
    var ejectPosition: String = ""

    /** Local -Z of this bone; may reference the same bone as EjectPosition. */
    @SerialName("EjectDirection")
    @Serializable(with = BoneNameSerializer::class)
    var ejectDirection: String = ""

    @SerialName("EjectForce")
    var ejectForce: Double = 2.0
}
