package com.atsuishio.superbwarfare.physics.ground

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.floatOrNull

/**
 * 地面载具音效默认表：Range 是传播半径（方块），Volume 是线性音量，0 表示静音。
 * 前四项还会乘以该车型的 EngineSoundVolume。行走、刹车和水声不受引擎总音量影响。
 * 单车覆盖示例（只填想改的字段）：
 * "EngineInfo": { "GroundSounds": { "EngineIdle": { "Range": 36, "Volume": 0.5 } } }
 */
internal enum class GroundSound(val key: String, range: Int, volume: Float) {
    //               配置名             半径  音量
    START(          "EngineStart",      64, 1.00f), // 启动
    STOP(           "EngineStop",       64, 1.00f), // 熄火
    IDLE(           "EngineIdle",       32, 0.62f), // 怠速
    RUN(            "EngineRun",        64, 1.00f), // 运行
    TRACK_BRAKE(    "TrackBrake",       32, 0.84f), // 履带刹车 / 打滑
    WHEEL_BRAKE(    "WheelBrake",       32, 0.84f), // 轮胎刹车 / 打滑
    TRACK_ROLL(     "TrackRoll",        32, 0.55f), // 履带运转
    WHEEL_ROLL(     "WheelRoll",        32, 0.30f), // 车轮运转
    SWIM(           "Swim",             24, 0.38f); // 涉水 / 浮航

    private val defaults = Settings(range.toFloat(), volume)

    fun resolve(info: JsonObject): Settings {
        val sounds = info["GroundSounds"] as? JsonObject ?: return defaults
        val entry = sounds[key] as? JsonObject ?: return defaults
        fun number(field: String) = (entry[field] as? JsonPrimitive)?.floatOrNull?.takeIf { it.isFinite() }
        return Settings(
            number("Range")?.takeIf { it > 0f }?.coerceAtMost(4096f) ?: defaults.range,
            number("Volume")?.takeIf { it >= 0f } ?: defaults.volume,
        )
    }

    class Settings(val range: Float, val volume: Float)
}
