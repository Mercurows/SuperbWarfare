package com.atsuishio.superbwarfare.physics.air

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

internal fun JsonObject.airNumber(key: String, fallback: Double) =
    (get(key) as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() && it in 0.0..Int.MAX_VALUE.toDouble() } ?: fallback

internal fun JsonObject.hasAircraftGear() = (get("HasGear") as? JsonPrimitive)?.booleanOrNull ?: true

data class AirshipPropulsion(
    val increment: Double = 1.0,
    val decrement: Double = 1.0,
    val buoyancy: Double = 0.0,
)

internal fun JsonObject.airshipPropulsion() = AirshipPropulsion(
    airNumber("Increment", 1.0),
    airNumber("Decrement", 1.0),
    airNumber("Buoyancy", 0.0),
)

/** 转速以额定转速为 1，升降转速时间常数单位为秒。 */
data class AircraftPropulsion(
    val idleRpm: Double = 0.28,
    val reverseRpm: Double = 0.35,
    val spinUpSeconds: Double = 0.85,
    val spinDownSeconds: Double = 1.8,
    val boostThrust: Double = 0.24,
    val reverseThrust: Double = 0.35,
)

internal fun JsonObject.aircraftPropulsion(): AircraftPropulsion {
    val defaults = AircraftPropulsion()
    return AircraftPropulsion(
        airNumber("IdleRpm", defaults.idleRpm).coerceAtMost(1.0),
        airNumber("ReverseRpm", defaults.reverseRpm).coerceAtMost(1.0),
        airNumber("SpinUpTime", defaults.spinUpSeconds).coerceAtLeast(0.01),
        airNumber("SpinDownTime", defaults.spinDownSeconds).coerceAtLeast(0.01),
        airNumber("BoostThrustMultiplier", defaults.boostThrust),
        airNumber("ReverseThrustMultiplier", defaults.reverseThrust),
    )
}
