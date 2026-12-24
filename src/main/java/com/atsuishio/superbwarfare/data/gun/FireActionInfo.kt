package com.atsuishio.superbwarfare.data.gun

import com.atsuishio.superbwarfare.data.StringInstanceBuilder
import com.atsuishio.superbwarfare.data.StringOrObjectFactory
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
@StringOrObjectFactory(FireActionInfo.Factory::class)
data class FireActionInfo(
    @SerialName("Type") val type: String,
    @SerialName("Range") val range: Double = 64.0,
    @SerialName("MinDistance") val minDistance: Double = 3.0,
    @SerialName("MaxDistance") val maxDistance: Double = 64.0,
    @SerialName("ScrollStep") val scrollStep: Double = 1.0,
    @SerialName("BreakDistance") val breakDistance: Double = 12.0,
    @SerialName("AllowModeSwitchWhileHolding") val allowModeSwitchWhileHolding: Boolean = true,
    @SerialName("Target") val target: Target = Target(),
    @SerialName("Primary") val primary: Grip = Grip(),
    @SerialName("Secondary") val secondary: Grip = Grip(Anchor.CenterOfMass, Rotation.KeepRotation),
    @SerialName("Physics") val physics: Physics = Physics(),
) {
    init {
        require(range.isFinite() && range > 0 && minDistance > 0 && maxDistance.isFinite() && maxDistance >= minDistance)
        require(scrollStep.isFinite() && scrollStep > 0 && breakDistance.isFinite() && breakDistance > 0)
    }

    @Serializable
    data class Target(@SerialName("AllowOccupied") val allowOccupied: Boolean = false)

    @Serializable
    enum class Anchor { HitPoint, CenterOfMass }

    @Serializable
    enum class Rotation { Free, KeepRotation }

    @Serializable
    data class Grip(
        @SerialName("Anchor") val anchor: Anchor = Anchor.HitPoint,
        @SerialName("Rotation") val rotation: Rotation = Rotation.Free,
    )

    @Serializable
    data class Physics(
        @SerialName("FrequencyHz") val frequencyHz: Double = 2.0,
        @SerialName("DampingRatio") val dampingRatio: Double = 0.9,
        @SerialName("MaxAcceleration") val maxAcceleration: Double = 35.0,
        @SerialName("MaxForce") val maxForce: Double = 3000000.0,
        @SerialName("MaxSpeed") val maxSpeed: Double = 25.0,
        @SerialName("GravityCompensation") val gravityCompensation: Double = 1.0,
    ) {
        init {
            require(frequencyHz.isFinite() && frequencyHz > 0 && dampingRatio.isFinite() && dampingRatio >= 0)
            require(maxAcceleration.isFinite() && maxAcceleration > 0 && maxForce.isFinite() && maxForce > 0)
            require(maxSpeed.isFinite() && maxSpeed > 0 && gravityCompensation.isFinite() && gravityCompensation >= 0)
        }
    }

    object Factory : StringInstanceBuilder<FireActionInfo> {
        override fun fromString(value: String) = FireActionInfo(value)
    }
}
