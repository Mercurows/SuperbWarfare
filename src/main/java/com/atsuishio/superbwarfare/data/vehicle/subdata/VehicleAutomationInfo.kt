package com.atsuishio.superbwarfare.data.vehicle.subdata

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Optional, explicitly configured automation; SeekInfo alone never enables vehicle AI. */
@Serializable
data class VehicleAutomationInfo(
    @SerialName("Enabled")
    var enabled: Boolean = false,
    @SerialName("DefaultActive")
    var defaultActive: Boolean = false,
    @SerialName("AllowRadar")
    var allowRadar: Boolean = true,
    @SerialName("AllowConfigurator")
    var allowConfigurator: Boolean = true,
    @SerialName("Controllers")
    var controllers: List<VehicleAutomationBinding> = emptyList(),
    /** Optional controller id mirrored to the model's synced chargeProgress. */
    @SerialName("ChargeDisplay")
    var chargeDisplay: String? = null,
)

/** One controller owns exactly one declared weapon and one declared turret. */
@Serializable
data class VehicleAutomationBinding(
    @SerialName("Id")
    var id: String = "",
    @SerialName("Weapon")
    var weapon: String = "",
    @SerialName("Turret")
    var turret: String = "",
)
