package com.atsuishio.superbwarfare.data.vehicle.subdata

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
class VehicleGearAnimations {
    @SerialName("Up")
    var up: String? = null

    @SerialName("Down")
    var down: String? = null
}
