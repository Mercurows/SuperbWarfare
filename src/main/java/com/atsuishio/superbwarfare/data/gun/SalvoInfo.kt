package com.atsuishio.superbwarfare.data.gun

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** 载具多发射点齐射；默认沿用原有的单点选择规则。 */
@Serializable
data class SalvoInfo(
    @SerialName("Enabled") val enabled: Boolean = false,
    @SerialName("AmmoConsumption") val ammoConsumption: String = "Shared",
) {
    fun bounded(): SalvoInfo {
        val consumption = if (ammoConsumption.trim().equals("PerPosition", true)) "PerPosition" else "Shared"
        return if (consumption == ammoConsumption) this else copy(ammoConsumption = consumption)
    }
}
