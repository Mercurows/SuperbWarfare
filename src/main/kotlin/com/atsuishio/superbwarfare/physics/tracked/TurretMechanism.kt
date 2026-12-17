package com.atsuishio.superbwarfare.physics.tracked

import com.atsuishio.superbwarfare.physics.WeaponRecoilFormula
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
 * 推荐使用精简系数字段（[recoilFactor]、[returnSpeedFactor]、[maxStrokeM]、[recoilBone]），
 * 由 [WeaponRecoilFormula.deriveBarrelRecoil] 自动推导出 60 Hz 物理稳定的质量、弹簧刚度、
 * 非对称驻退/复进阻尼、预载力、最大液压推力与基准后坐冲量。
 *
 * 仍保留旧版 7 个原始 SI 字段作为可选高级覆写，向后 100% 兼容既有数据包与附属模组。
 */
@Serializable
data class TrackedBarrelRecoilDefinition(
    /** 炮管物理后坐力主系数（1.0 = 标准主炮物理公式标定；0.0 = 关闭滑轨物理后坐）。 */
    @SerialName("RecoilFactor")
    var recoilFactor: Double = 1.0,

    /** 复进速度/刚度系数（1.0 = 标准约 1.66 Hz 复进节奏；机炮连射可设 1.4..2.0 加快回膛）。 */
    @SerialName("ReturnSpeedFactor")
    var returnSpeedFactor: Double = 1.0,

    /** 后坐行程上限（米）；留空时由 [WeaponRecoilFormula] 按整车质量自动推导。 */
    @SerialName("MaxStrokeM")
    var maxStrokeM: Double? = null,

    /** Model bone that follows the slide (render side, wired in the rendering phase). */
    @SerialName("RecoilBone")
    var recoilBone: String = "barrel_action",

    // ---- 以下均为可选高级 SI 覆写字段（留空时由预封装物理公式自动推导） ----
    @SerialName("RecoilMassKg")
    var recoilMassKg: Double? = null,

    @SerialName("StiffnessNPerM")
    var stiffnessNPerM: Double? = null,

    @SerialName("RecoilDampingNsPerM")
    var recoilDampingNsPerM: Double? = null,

    @SerialName("ReturnDampingNsPerM")
    var returnDampingNsPerM: Double? = null,

    @SerialName("PreloadN")
    var preloadN: Double? = null,

    @SerialName("MaxForceN")
    var maxForceN: Double? = null,

    @SerialName("RecoilImpulseNs")
    var recoilImpulseNs: Double? = null,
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
    val recoilFactor: Double = 1.0,
    val useExplicitImpulse: Boolean = false,
) {
    companion object {
        @JvmOverloads
        fun compile(
            definition: TrackedBarrelRecoilDefinition,
            vehicleMassKg: Double = WeaponRecoilFormula.DEFAULT_VEHICLE_MASS_KG,
        ): Pair<CompiledBarrelRecoil?, List<String>> {
            val problems = ArrayList<String>()
            fun nonNegative(name: String, value: Double) {
                if (!(value >= 0.0) || !value.isFinite()) problems += "BarrelRecoil.$name must be non-negative, was $value"
            }
            fun positive(name: String, value: Double) {
                if (!(value > 0.0) || !value.isFinite()) problems += "BarrelRecoil.$name must be positive, was $value"
            }
            nonNegative("RecoilFactor", definition.recoilFactor)
            if (!(definition.returnSpeedFactor in 0.25..3.0) || !definition.returnSpeedFactor.isFinite()) {
                problems += "BarrelRecoil.ReturnSpeedFactor must be in 0.25..3.0, was ${definition.returnSpeedFactor}"
            }
            definition.recoilMassKg?.let { nonNegative("RecoilMassKg", it) }
            definition.maxStrokeM?.let { positive("MaxStrokeM", it) }
            definition.stiffnessNPerM?.let { positive("StiffnessNPerM", it) }
            definition.recoilDampingNsPerM?.let { nonNegative("RecoilDampingNsPerM", it) }
            definition.returnDampingNsPerM?.let { nonNegative("ReturnDampingNsPerM", it) }
            definition.maxForceN?.let { positive("MaxForceN", it) }
            definition.preloadN?.let { nonNegative("PreloadN", it) }
            definition.recoilImpulseNs?.let { nonNegative("RecoilImpulseNs", it) }
            if (problems.isNotEmpty()) return null to problems

            val derived = WeaponRecoilFormula.deriveBarrelRecoil(
                vehicleMassKg = vehicleMassKg,
                recoilFactor = definition.recoilFactor,
                returnSpeedFactor = definition.returnSpeedFactor,
                maxStrokeM = definition.maxStrokeM,
                recoilMassKgOverride = definition.recoilMassKg,
                stiffnessNPerMOverride = definition.stiffnessNPerM,
                recoilDampingNsPerMOverride = definition.recoilDampingNsPerM,
                returnDampingNsPerMOverride = definition.returnDampingNsPerM,
                preloadNOverride = definition.preloadN,
                maxForceNOverride = definition.maxForceN,
                recoilImpulseNsOverride = definition.recoilImpulseNs,
            )
            if (derived.preloadN >= derived.maxForceN) {
                problems += "BarrelRecoil.PreloadN ${derived.preloadN} must be below MaxForceN ${derived.maxForceN}"
                return null to problems
            }
            return CompiledBarrelRecoil(
                recoilMassKg = derived.recoilMassKg,
                maxStrokeM = derived.maxStrokeM,
                stiffnessNPerM = derived.stiffnessNPerM,
                recoilDampingNsPerM = derived.recoilDampingNsPerM,
                returnDampingNsPerM = derived.returnDampingNsPerM,
                preloadN = derived.preloadN,
                maxForceN = derived.maxForceN,
                recoilImpulseNs = derived.recoilImpulseNs,
                recoilBone = definition.recoilBone,
                recoilFactor = definition.recoilFactor,
                useExplicitImpulse = definition.recoilImpulseNs != null,
            ) to emptyList()
        }
    }
}
