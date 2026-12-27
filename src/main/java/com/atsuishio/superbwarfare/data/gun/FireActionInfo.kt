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
    @SerialName("Motion") val motion: Motion = Motion.Physics,
    @SerialName("Target") val target: Target = Target(),
    @SerialName("Primary") val primary: Grip = Grip(),
    @SerialName("Secondary") val secondary: Grip = Grip(Anchor.CenterOfMass, Rotation.KeepRotation),
    @SerialName("Physics") val physics: Physics = Physics(),
    @SerialName("Vanilla") val vanilla: Vanilla = Vanilla(),
    @SerialName("Impact") val impact: Impact = Impact(),
) {
    init {
        require(range.isFinite() && range > 0 && minDistance > 0 && maxDistance.isFinite() && maxDistance >= minDistance)
        require(scrollStep.isFinite() && scrollStep > 0 && breakDistance.isFinite() && breakDistance > 0)
    }

    @Serializable
    enum class Motion { Physics, Vanilla, Auto }

    @Serializable
    enum class TargetType { PhysicsVehicle, Living }

    @Serializable
    data class Target(
        @SerialName("Types") val types: Set<TargetType> = setOf(TargetType.PhysicsVehicle),
        @SerialName("AllowOccupied") val allowOccupied: Boolean = false,
    )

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

    @Serializable
    data class Vanilla(
        @SerialName("Strength") val strength: Double = 0.35,
        @SerialName("Damping") val damping: Double = 0.8,
        @SerialName("MaxSpeed") val maxSpeed: Double = 3.5,
        @SerialName("GravityCompensation") val gravityCompensation: Double = 1.0,
    ) {
        init {
            require(strength.isFinite() && strength > 0 && damping in 0.0..1.0)
            require(maxSpeed.isFinite() && maxSpeed > 0 && gravityCompensation.isFinite() && gravityCompensation >= 0)
        }
    }

    @Serializable
    data class Impact(
        @SerialName("Enabled") val enabled: Boolean = false,
        @SerialName("MinSpeed") val minSpeed: Double = 0.8,
        @SerialName("DamageMultiplier") val damageMultiplier: Double = 4.0,
        @SerialName("MaxDamage") val maxDamage: Double = 100.0,
        @SerialName("Ground") val ground: Boolean = true,
        @SerialName("Wall") val wall: Boolean = true,
        @SerialName("Ceiling") val ceiling: Boolean = true,
        @SerialName("TrackTicks") val trackTicks: Int = 60,
        @SerialName("CooldownTicks") val cooldownTicks: Int = 5,
    ) {
        init {
            require(minSpeed.isFinite() && minSpeed >= 0 && damageMultiplier.isFinite() && damageMultiplier >= 0)
            require(maxDamage.isFinite() && maxDamage >= 0 && trackTicks >= 0 && cooldownTicks >= 0)
        }
    }

    object Factory : StringInstanceBuilder<FireActionInfo> {
        override fun fromString(value: String) = FireActionInfo(value)
    }
}
