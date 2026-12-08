package com.atsuishio.superbwarfare.data.vehicle.subdata

import com.atsuishio.superbwarfare.data.StringOrVec3
import com.atsuishio.superbwarfare.serialization.kserializer.BoneNameSerializer
import com.atsuishio.superbwarfare.serialization.kserializer.SerializedVec3
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
class DismountInfo {
    /** Main-model bone pivot. Empty or unavailable anchors use automatic safe dismounting. */
    @SerialName("Position")
    @Serializable(with = BoneNameSerializer::class)
    var position: String = ""

    // 能否弹射成员
    @SerialName("CanEject")
    var canEject: Boolean = false

    /** Independent ejection offset in vehicle-local coordinates; not relative to Position's bone. */
    @SerialName("EjectPosition")
    var ejectPosition: SerializedVec3? = null

    /** Named direction or vehicle-local direction vector, independent of the dismount anchor. */
    @SerialName("EjectDirection")
    var ejectDirection: StringOrVec3? = StringOrVec3("Up")

    @SerialName("EjectForce")
    var ejectForce: Double = 2.0
}
