package com.atsuishio.superbwarfare.physics.tracked

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * `Turret` block of a tracked vehicle definition (plan 0489/0491, 2026-12-02).
 *
 * Authors the rotating gun mount that [AnimatedBeltRuntime] assembles as multibody
 * links `hull -> turret (yaw) -> cradle (pitch)`: body masses, the finite-torque
 * servo limits and the servo tuning. The barrel's recoil slide is authored separately
 * in [TrackedBarrelRecoilDefinition].
 *
 * A zero mass means "not authored"; the mass plan then falls back to the vehicle's
 * `ArticulationMassFraction` split. Units: kilograms, degrees per second, newton metres.
 */
@Serializable
data class TrackedTurretDefinition(
    @SerialName("TurretMassKg")
    var turretMassKg: Double = 0.0,

    @SerialName("CradleMassKg")
    var cradleMassKg: Double = 0.0,

    @SerialName("TurretMaxRateDegPerS")
    var turretMaxRateDegPerS: Double = 40.0,

    @SerialName("TurretMaxAccelDegPerS2")
    var turretMaxAccelDegPerS2: Double = 180.0,

    @SerialName("TurretMaxTorqueNm")
    var turretMaxTorqueNm: Double = 350_000.0,

    @SerialName("BarrelMaxRateDegPerS")
    var barrelMaxRateDegPerS: Double = 25.0,

    @SerialName("BarrelMaxAccelDegPerS2")
    var barrelMaxAccelDegPerS2: Double = 125.0,

    @SerialName("BarrelMaxTorqueNm")
    var barrelMaxTorqueNm: Double = 240_000.0,

    /** Servo closed-loop bandwidth, Hz. Kept well below the 60 Hz step so the PD row never chatters. */
    @SerialName("ServoBandwidthHz")
    var servoBandwidthHz: Double = 3.0,

    /** Servo damping ratio (dimensionless). */
    @SerialName("ServoDampingRatio")
    var servoDampingRatio: Double = 0.9,

    /** Following error, degrees, beyond which a blocked joint counts as slipped and the command resets. */
    @SerialName("SlipHoldBandDeg")
    var slipHoldBandDeg: Double = 2.0,
)

/**
 * `BarrelRecoil` block: the barrel's prismatic recoil slide and its hydraulic recuperator.
 *
 * The slide runs along the barrel's local -Z; positive stroke is rearward. The recuperator
 * is asymmetric: it brakes the recoil with [recoilDampingNsPerM] and returns the barrel to
 * battery with [returnDampingNsPerM] while the spring [stiffnessNPerM] restores it.
 * Units: metres, newtons, seconds.
 */
@Serializable
data class TrackedBarrelRecoilDefinition(
    @SerialName("RecoilMassKg")
    var recoilMassKg: Double = 0.0,

    @SerialName("MaxStrokeM")
    var maxStrokeM: Double = 0.55,

    @SerialName("StiffnessNPerM")
    var stiffnessNPerM: Double = 260_000.0,

    @SerialName("RecoilDampingNsPerM")
    var recoilDampingNsPerM: Double = 52_000.0,

    @SerialName("ReturnDampingNsPerM")
    var returnDampingNsPerM: Double = 82_000.0,

    /**
     * Constant recuperator force holding the barrel in battery, newtons. It must exceed the
     * barrel's weight component along the slide at the highest elevation.
     */
    @SerialName("PreloadN")
    var preloadN: Double = 12_000.0,

    @SerialName("MaxForceN")
    var maxForceN: Double = 800_000.0,

    /** Recoil impulse for a gun whose `RecoilForce` is 1.0; scaled linearly by the gun's own value. */
    @SerialName("RecoilImpulseNs")
    var recoilImpulseNs: Double = 38_000.0,

    /** Model bone that follows the slide (render side, wired in the rendering phase). */
    @SerialName("RecoilBone")
    var recoilBone: String = "barrel_action",
)

/** Validated form of [TrackedTurretDefinition]; angles are converted to radians exactly once here. */
data class CompiledTurretMechanism(
    val turretMassKg: Double,
    val cradleMassKg: Double,
    val turretMaxRateRadPerS: Double,
    val turretMaxAccelRadPerS2: Double,
    val turretMaxTorqueNm: Double,
    val barrelMaxRateRadPerS: Double,
    val barrelMaxAccelRadPerS2: Double,
    val barrelMaxTorqueNm: Double,
    val servoBandwidthHz: Double,
    val servoDampingRatio: Double,
    val slipHoldBandRad: Double,
) {
    companion object {
        /** Returns the compiled block, or its validation problems. */
        fun compile(definition: TrackedTurretDefinition): Pair<CompiledTurretMechanism?, List<String>> {
            val problems = ArrayList<String>()
            fun nonNegative(name: String, value: Double) {
                if (!(value >= 0.0) || !value.isFinite()) problems += "Turret.$name must be non-negative, was $value"
            }
            fun positive(name: String, value: Double) {
                if (!(value > 0.0) || !value.isFinite()) problems += "Turret.$name must be positive, was $value"
            }
            nonNegative("TurretMassKg", definition.turretMassKg)
            nonNegative("CradleMassKg", definition.cradleMassKg)
            positive("TurretMaxRateDegPerS", definition.turretMaxRateDegPerS)
            positive("TurretMaxAccelDegPerS2", definition.turretMaxAccelDegPerS2)
            positive("TurretMaxTorqueNm", definition.turretMaxTorqueNm)
            positive("BarrelMaxRateDegPerS", definition.barrelMaxRateDegPerS)
            positive("BarrelMaxAccelDegPerS2", definition.barrelMaxAccelDegPerS2)
            positive("BarrelMaxTorqueNm", definition.barrelMaxTorqueNm)
            positive("SlipHoldBandDeg", definition.slipHoldBandDeg)
            // A PD row stays well-conditioned only well below the 60 Hz step; 0.5..8 Hz covers real servos.
            if (!(definition.servoBandwidthHz in 0.5..8.0)) {
                problems += "Turret.ServoBandwidthHz must be in 0.5..8, was ${definition.servoBandwidthHz}"
            }
            if (!(definition.servoDampingRatio in 0.3..2.0)) {
                problems += "Turret.ServoDampingRatio must be in 0.3..2, was ${definition.servoDampingRatio}"
            }
            if (problems.isNotEmpty()) return null to problems
            return CompiledTurretMechanism(
                turretMassKg = definition.turretMassKg,
                cradleMassKg = definition.cradleMassKg,
                turretMaxRateRadPerS = Math.toRadians(definition.turretMaxRateDegPerS),
                turretMaxAccelRadPerS2 = Math.toRadians(definition.turretMaxAccelDegPerS2),
                turretMaxTorqueNm = definition.turretMaxTorqueNm,
                barrelMaxRateRadPerS = Math.toRadians(definition.barrelMaxRateDegPerS),
                barrelMaxAccelRadPerS2 = Math.toRadians(definition.barrelMaxAccelDegPerS2),
                barrelMaxTorqueNm = definition.barrelMaxTorqueNm,
                servoBandwidthHz = definition.servoBandwidthHz,
                servoDampingRatio = definition.servoDampingRatio,
                slipHoldBandRad = Math.toRadians(definition.slipHoldBandDeg),
            ) to emptyList()
        }
    }
}

/** Validated form of [TrackedBarrelRecoilDefinition]. */
data class CompiledBarrelRecoil(
    val recoilMassKg: Double,
    val maxStrokeM: Double,
    val stiffnessNPerM: Double,
    val recoilDampingNsPerM: Double,
    val returnDampingNsPerM: Double,
    val preloadN: Double,
    val maxForceN: Double,
    val recoilImpulseNs: Double,
    val recoilBone: String,
) {
    companion object {
        fun compile(definition: TrackedBarrelRecoilDefinition): Pair<CompiledBarrelRecoil?, List<String>> {
            val problems = ArrayList<String>()
            fun nonNegative(name: String, value: Double) {
                if (!(value >= 0.0) || !value.isFinite()) problems += "BarrelRecoil.$name must be non-negative, was $value"
            }
            fun positive(name: String, value: Double) {
                if (!(value > 0.0) || !value.isFinite()) problems += "BarrelRecoil.$name must be positive, was $value"
            }
            nonNegative("RecoilMassKg", definition.recoilMassKg)
            positive("MaxStrokeM", definition.maxStrokeM)
            positive("StiffnessNPerM", definition.stiffnessNPerM)
            nonNegative("RecoilDampingNsPerM", definition.recoilDampingNsPerM)
            nonNegative("ReturnDampingNsPerM", definition.returnDampingNsPerM)
            positive("MaxForceN", definition.maxForceN)
            nonNegative("PreloadN", definition.preloadN)
            if (definition.preloadN >= definition.maxForceN) {
                problems += "BarrelRecoil.PreloadN ${definition.preloadN} must be below MaxForceN ${definition.maxForceN}"
            }
            nonNegative("RecoilImpulseNs", definition.recoilImpulseNs)
            if (problems.isNotEmpty()) return null to problems
            return CompiledBarrelRecoil(
                recoilMassKg = definition.recoilMassKg,
                maxStrokeM = definition.maxStrokeM,
                stiffnessNPerM = definition.stiffnessNPerM,
                recoilDampingNsPerM = definition.recoilDampingNsPerM,
                returnDampingNsPerM = definition.returnDampingNsPerM,
                preloadN = definition.preloadN,
                maxForceN = definition.maxForceN,
                recoilImpulseNs = definition.recoilImpulseNs,
                recoilBone = definition.recoilBone,
            ) to emptyList()
        }
    }
}
