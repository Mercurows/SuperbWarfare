package com.atsuishio.superbwarfare.data.gun

import com.atsuishio.superbwarfare.data.ModColorSerializer
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

// 沿用 HUD 的颜色写法；透明度由各层独立控制。
private object LaserRgbSerializer : KSerializer<Int> {
    override val descriptor = PrimitiveSerialDescriptor("LaserRgb", PrimitiveKind.INT)
    override fun deserialize(decoder: Decoder): Int {
        val rgb = if (decoder is kotlinx.serialization.json.JsonDecoder) ModColorSerializer.deserialize(decoder).get()
        else decoder.decodeInt() // FriendlyByteBuf transmits the already parsed RGB value.
        return rgb and 0xFFFFFF
    }
    override fun serialize(encoder: Encoder, value: Int) = encoder.encodeInt(value and 0xFFFFFF)
}

private fun Float.limit(min: Float, max: Float) = if (isFinite()) coerceIn(min, max) else min

/** 载具射线的纯视觉参数，长度单位为方块，时间单位为 tick。 */
@Serializable
data class LaserEffectInfo(
    @SerialName("Enabled") val enabled: Boolean = true,
    @SerialName("ShowInFirstPerson") val showInFirstPerson: Boolean = true,
    @SerialName("Mode") val mode: String = "Pulse",
    @SerialName("FollowBone") val followBone: Boolean = false,
    @SerialName("Shape") val shape: String = "Circle",
    @SerialName("Color") @Serializable(with = LaserRgbSerializer::class) val color: Int = 0xFF3333,
    @SerialName("CoreColor") @Serializable(with = LaserRgbSerializer::class) val coreColor: Int = 0xFFFFFF,
    @SerialName("GlowColor") @Serializable(with = LaserRgbSerializer::class) val glowColor: Int? = null,
    @SerialName("EndColor") @Serializable(with = LaserRgbSerializer::class) val endColor: Int? = null,
    @SerialName("FadeColor") @Serializable(with = LaserRgbSerializer::class) val fadeColor: Int? = null,
    @SerialName("Width") val width: Float = 0.2f,
    @SerialName("Height") val height: Float? = null,
    @SerialName("Rotation") val rotation: Float = 0f,
    @SerialName("Duration") val duration: Float = 6f,
    @SerialName("FadeIn") val fadeIn: Float = 0f,
    @SerialName("FadeOut") val fadeOut: Float = 3f,
    @SerialName("CoreRatio") val coreRatio: Float = 0.3f,
    @SerialName("CoreAlpha") val coreAlpha: Float = 1f,
    @SerialName("BeamAlpha") val beamAlpha: Float = 0.65f,
    @SerialName("GlowScale") val glowScale: Float = 2.5f,
    @SerialName("GlowAlpha") val glowAlpha: Float = 0.1f,
    @SerialName("StartScale") val startScale: Float = 1f,
    @SerialName("EndScale") val endScale: Float = 0.7f,
    @SerialName("MuzzleGlow") val muzzleGlow: LaserGlowInfo? = null,
    @SerialName("ImpactGlow") val impactGlow: LaserGlowInfo? = null,
    @SerialName("EnergyRing") val energyRing: LaserRingInfo? = null,
    @SerialName("Helix") val helix: LaserHelixInfo? = null,
    @SerialName("Flicker") val flicker: LaserFlickerInfo? = null,
) {
    /** 数据包和弹种 Override 共用此入口，不在逐帧渲染时分配副本。 */
    fun bounded(): LaserEffectInfo {
        val life = duration.limit(0.1f, 200f)
        val rise = fadeIn.limit(0f, life)
        return copy(
            mode = when (mode.trim().lowercase()) {
                "continuous" -> "Continuous"
                "wavepulse" -> "WavePulse"
                else -> "Pulse"
            },
            shape = if (shape.trim().equals("Rectangle", true)) "Rectangle" else "Circle",
            width = width.limit(0.001f, 16f), height = height?.limit(0.001f, 16f),
            rotation = if (rotation.isFinite()) rotation % 360f else 0f,
            duration = life, fadeIn = rise, fadeOut = fadeOut.limit(0f, life - rise),
            coreRatio = coreRatio.limit(0f, 1f), coreAlpha = coreAlpha.limit(0f, 1f),
            beamAlpha = beamAlpha.limit(0f, 1f), glowAlpha = glowAlpha.limit(0f, 1f),
            glowScale = glowScale.limit(0f, 8f), startScale = startScale.limit(0f, 8f), endScale = endScale.limit(0f, 8f),
            muzzleGlow = muzzleGlow?.bounded(), impactGlow = impactGlow?.bounded(),
            energyRing = energyRing?.bounded(), helix = helix?.bounded(), flicker = flicker?.bounded(),
        )
    }
}

@Serializable
data class LaserGlowInfo(
    @SerialName("Enabled") val enabled: Boolean = true,
    @SerialName("Color") @Serializable(with = LaserRgbSerializer::class) val color: Int? = null,
    @SerialName("Size") val size: Float = 1.5f,
) {
    fun bounded() = copy(size = size.limit(0f, 32f))
}

@Serializable
data class LaserRingInfo(
    @SerialName("Enabled") val enabled: Boolean = true,
    @SerialName("Color") @Serializable(with = LaserRgbSerializer::class) val color: Int? = null,
    @SerialName("Animated") val animated: Boolean = true,
    @SerialName("Count") val count: Int = 3,
    @SerialName("Size") val size: Float = 1.8f,
    @SerialName("Width") val width: Float = 0.06f,
) {
    fun bounded() = copy(count = count.coerceIn(1, 16), size = size.limit(0.01f, 16f), width = width.limit(0.001f, 2f))
}

@Serializable
data class LaserHelixInfo(
    @SerialName("Enabled") val enabled: Boolean = true,
    @SerialName("Color") @Serializable(with = LaserRgbSerializer::class) val color: Int? = null,
    @SerialName("Count") val count: Int = 2,
    @SerialName("RadiusScale") val radiusScale: Float = 1.2f,
    @SerialName("Width") val width: Float = 0.025f,
    @SerialName("Turns") val turns: Float = 8f,
    @SerialName("Speed") val speed: Float = 2f,
) {
    fun bounded() = copy(
        count = count.coerceIn(1, 4), radiusScale = radiusScale.limit(0f, 8f),
        width = width.limit(0.001f, 2f), turns = turns.limit(0f, 32f), speed = speed.limit(-20f, 20f),
    )
}

@Serializable
data class LaserFlickerInfo(
    @SerialName("Enabled") val enabled: Boolean = true,
    @SerialName("Amplitude") val amplitude: Float = 0.08f,
    @SerialName("Frequency") val frequency: Float = 2f,
) {
    fun bounded() = copy(amplitude = amplitude.limit(0f, 1f), frequency = frequency.limit(0f, 20f))
}
