package com.atsuishio.superbwarfare.physics.ground

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/** Maximum powered speed relative to the normal limit for the selected direction. */
private const val DAMAGED_ENGINE_SPEED_RATIO = 0.10

internal fun engineSpeedScale(recovery: Double) =
    DAMAGED_ENGINE_SPEED_RATIO + (1.0 - DAMAGED_ENGINE_SPEED_RATIO) * recovery

/** Shared speed limits in metres per second for land vehicles and ships. */
internal data class DriveSpeeds(val forward: Double, val reverse: Double) {
    companion object {
        fun resolve(info: JsonObject, defaultForward: Double = 20.0, defaultReverse: Double? = null): DriveSpeeds {
            fun positive(key: String) = (info[key] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() && it > 0.0 }
            val forward = positive("MaxForwardSpeed") ?: defaultForward
            return DriveSpeeds(forward, positive("MaxReverseSpeed") ?: defaultReverse ?: forward * 0.5)
        }
    }
}

/** 从地面载具 EngineInfo 一次性解析的水陆动力参数，全部使用 SI 单位。质量包含炮塔等独立刚体。 */
data class GroundDriveConfig(
    val massKg: Double = 1000.0,
    val gravity: Double = 9.81,
    val tracked: Boolean = false,
    val maxForwardSpeedMps: Double = 20.0,
    val maxReverseSpeedMps: Double = maxForwardSpeedMps * 0.5,
    val acceleration: Double = 3.5,
    val brakePower: Double = 7.5,
    val steeringResponseSeconds: Double = 0.2,
    val pivotSpeedMps: Double = 2.5,
    val traction: Double = 1.0,
    /** 完全浸没时的浮力/车重；能漂浮与能主动推进互相独立。 */
    val buoyancy: Double = 0.3,
    /** 相对于车辆支撑面的安全水深；-1 表示防水。 */
    val wadingDepth: Double = 1.0,
    val maxWaterSpeed: Double = 0.0,
    val waterAcceleration: Double = minOf(acceleration * 0.35, maxWaterSpeed * 0.4),
) {
    /** 在约 40% 极速处由加速度受限过渡到功率受限；陆地、水推和水上偏航共享。 */
    val ratedPowerW = massKg * acceleration * maxForwardSpeedMps * 0.4

    companion object {
        fun resolve(
            engineInfo: JsonObject,
            massKg: Double,
            gravity: Double,
            tracked: Boolean,
            defaultMaxForwardSpeedMps: Double? = null,
            defaultMaxReverseSpeedMps: Double? = null,
        ): GroundDriveConfig {
            fun number(key: String) = (engineInfo[key] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() }
            fun positive(key: String) = number(key)?.takeIf { it > 0.0 }
            fun nonNegative(key: String) = number(key)?.takeIf { it >= 0.0 }

            val defaults = GroundDriveConfig()
            val (forward, reverse) = DriveSpeeds.resolve(
                engineInfo,
                defaultMaxForwardSpeedMps?.takeIf { it.isFinite() && it > 0.0 } ?: defaults.maxForwardSpeedMps,
                defaultMaxReverseSpeedMps?.takeIf { it.isFinite() && it > 0.0 },
            )
            val acceleration = positive("Acceleration") ?: defaults.acceleration
            val waterSpeed = nonNegative("MaxWaterSpeed") ?: defaults.maxWaterSpeed
            return GroundDriveConfig(
                massKg = massKg,
                gravity = gravity,
                tracked = tracked,
                maxForwardSpeedMps = forward,
                maxReverseSpeedMps = reverse,
                acceleration = acceleration,
                brakePower = positive("BrakePower") ?: defaults.brakePower,
                steeringResponseSeconds = positive("SteeringResponse") ?: defaults.steeringResponseSeconds,
                pivotSpeedMps = positive("PivotSpeed") ?: defaults.pivotSpeedMps,
                traction = positive("Traction") ?: defaults.traction,
                buoyancy = nonNegative("Buoyancy") ?: defaults.buoyancy,
                wadingDepth = number("WadingDepth")?.takeIf { it == -1.0 || it >= 0.0 } ?: defaults.wadingDepth,
                maxWaterSpeed = waterSpeed,
                waterAcceleration = positive("WaterAcceleration") ?: minOf(acceleration * 0.35, waterSpeed * 0.4),
            )
        }
    }
}
