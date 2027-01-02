package com.atsuishio.superbwarfare.data.vehicle.subdata

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

internal const val PART_REGEN_FRACTION_PER_TICK = 0.00125f

/** Only a destroyed part enters repair mode. Keep the flag until its last missing HP is restored. */
internal fun partRepairing(hp: Float, max: Float, previous: Boolean): Boolean =
    max > 0f && hp < max && (hp <= 0f || previous)

internal fun partRecovery(hp: Float, max: Float, damaged: Boolean): Double =
    if (partRepairing(hp, max, damaged)) (hp.toDouble() / max).coerceIn(0.0, 1.0) else 1.0

/** Only positive health values enable part damage. */
@Serializable
class PartHealth {
    @SerialName("LeftWheel")
    var leftWheel: Float = 0f

    @SerialName("RightWheel")
    var rightWheel: Float = 0f

    @SerialName("MainEngine")
    var mainEngine: Float = 0f

    @SerialName("SubEngine")
    var subEngine: Float = 0f
}

/** LateralOffset is in blocks, positive to the left. Omitted MaxHealth leaves thrust intact. */
@Serializable
data class AircraftEngineInfo(
    @SerialName("Id") val id: String,
    @SerialName("MaxHealth") val maxHealth: Float = 0f,
    @SerialName("ThrustWeight") val thrustWeight: Double = 1.0,
    @SerialName("LateralOffset") val lateralOffset: Double = 0.0,
    @SerialName("PropellerBone") val propellerBone: String? = null
)
