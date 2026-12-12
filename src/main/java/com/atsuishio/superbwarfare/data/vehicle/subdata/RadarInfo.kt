package com.atsuishio.superbwarfare.data.vehicle.subdata

import com.atsuishio.superbwarfare.serialization.kserializer.BoneNameSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
class RadarInfo {
    @SerialName("Direction")
    @Serializable(with = BoneNameSerializer::class)
    var direction: String = "Default"

    @SerialName("Range")
    var range: Float = 128f

    @SerialName("Angle")
    var angle: Float = 60f

    @SerialName("RotateSpeed")
    var rotateSpeed: Float = 1f

    @SerialName("ShareWithTeammates")
    var shareWithTeammates: Boolean = false

    @SerialName("MaxTargetHeight")
    var maxTargetHeight: Double = 114514.0

    @SerialName("MinTargetHeight")
    var minTargetHeight: Double = -64.0

    @SerialName("AffectedByStealthTarget")
    var affectedByStealthTarget = true
}
