package com.atsuishio.superbwarfare.physics

import kotlin.math.PI
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * 单发载具武器的弹道与后坐力系数输入（纯值类型，无 Minecraft/Bullet 依赖，
 * 供生产运行时、单元测试与附属模组共享同一套预封装物理后坐力公式）。
 */
data class WeaponBallisticsInput(
    /** 单发直击伤害（来自武器 JSON `Damage`）。 */
    val damage: Double = 0.0,
    /** 单发爆炸伤害（来自武器 JSON `ExplosionDamage`）。 */
    val explosionDamage: Double = 0.0,
    /** 爆炸半径（格，来自武器 JSON `ExplosionRadius`）。 */
    val explosionRadius: Double = 0.0,
    /** 弹丸初速（格/tick，来自武器 JSON `Velocity`；1 格/tick = 20 m/s）。 */
    val velocity: Double = 0.0,
    /** 单次击发弹丸数（来自武器 JSON `ProjectileAmount`，最小 1）。 */
    val projectileAmount: Int = 1,
    /**
     * 武器独立的精简物理后坐力系数（来自武器 JSON `Weapons.<name>.RecoilFactor`）：
     * - `null` 或 `< 0.0`：未显式填写，自动回退采用 [legacyRecoilForce]；
     * - `0.0`：显式关闭该武器的物理后坐力；
     * - `> 0.0`：按预封装弹道公式计算出的标准后坐冲量乘以该系数（`1.0` = 标准物理标定）。
     */
    val recoilFactor: Double? = null,
    /** 武器原有的 `RecoilForce` 字段，仅在 [recoilFactor] 未设置时作为兼容系数回退。 */
    val legacyRecoilForce: Double = 0.0,
) {
    /** 解析最终生效的单武器无量纲后坐力系数；`<= 0.0` 表示该武器无物理后坐力。 */
    fun effectiveWeaponFactor(): Double {
        val explicit = recoilFactor
        if (explicit != null && explicit.isFinite() && explicit >= 0.0) {
            return explicit
        }
        return if (legacyRecoilForce.isFinite() && legacyRecoilForce > 0.0) legacyRecoilForce else 0.0
    }
}

/** 由精简系数字段经预封装物理公式推导出的炮管滑轨/液压复进器全套 SI 参数。 */
data class DerivedBarrelRecoil(
    val recoilMassKg: Double,
    val maxStrokeM: Double,
    val stiffnessNPerM: Double,
    val recoilDampingNsPerM: Double,
    val returnDampingNsPerM: Double,
    val preloadN: Double,
    val maxForceN: Double,
    val recoilImpulseNs: Double,
)

/**
 * 载具武器物理后坐力与炮管驻退复进器预封装公式引擎。
 *
 * 设计目标：
 * 1. **精简配置**：载具与武器 JSON 不再需要手算 7 个 SI 动力学参数，仅需填写无量纲系数字段
 *    （武器级 `RecoilFactor`、炮管级 `BarrelRecoil.RecoilFactor` / `ReturnSpeedFactor`、
 *    整车级 `Physics.RecoilFactor`）；
 * 2. **每武器独立可配**：同一载具上的主炮、机炮、同轴机枪、车顶机枪、导弹、火箭巢均可各自
 *    单独配置 `RecoilFactor`（设为 `0` 可单独关闭该武器物理后坐），甚至可在 `AmmoType.Override`
 *    中按弹种分别标定；
 * 3. **物理自洽与 60 Hz 稳定**：复进弹簧固有频率严格受限于 60 Hz 稳定带宽内，非对称液压阻尼
 *    （后坐吸收 + 过阻尼平稳复进）自动按质量与刚度闭合，彻底避免发散或撞膛弹跳；
 * 4. **100% 向后兼容**：保留旧 `RecoilForce`、`RecoilScale` 与 `BarrelRecoil` 高级 SI 覆写字段。
 */
object WeaponRecoilFormula {

    /** 60 Hz 下默认标准复进固有频率（Hz）：ω_n * dt ≈ 0.174 << 1.0，数值绝对稳定。 */
    const val BASE_RETURN_FREQUENCY_HZ: Double = 1.66

    /** 驻退阶段临界阻尼比（吸收发射冲击，抑制打底反弹）。 */
    const val RECOIL_DAMPING_RATIO: Double = 1.05

    /** 复进阶段临界阻尼比（平稳回膛，避免炮管回弹振荡）。 */
    const val RETURN_DAMPING_RATIO: Double = 1.65

    /** 标准重力加速度（m/s²），用于计算大仰角不滑膛预载力。 */
    const val STANDARD_GRAVITY: Double = 9.81

    /** 默认整车质量回退（kg），用于无整车上下文的独立调用。 */
    const val DEFAULT_VEHICLE_MASS_KG: Double = 50_000.0

    /** 旧 `Physics.RecoilScale` 基准值（1000.0 对应新 `Physics.RecoilFactor = 1.0`）。 */
    const val LEGACY_RECOIL_SCALE_REFERENCE: Double = 1_000.0

    /** 单发物理冲量安全上限（N·s），防止异常配置导致刚体/多体数值溢出。 */
    const val MAX_SHOT_IMPULSE_NS: Double = 500_000.0

    private const val REFERENCE_STROKE_M: Double = 0.55
    private const val REFERENCE_VELOCITY_MPS: Double = 400.0
    private const val LOW_VELOCITY_THRESHOLD_MPS: Double = 160.0
    private const val CALIBER_IMPULSE_COEFF: Double = 95.0
    private const val CALIBER_POWER_EXPONENT: Double = 0.90
    private const val FALLBACK_NON_BALLISTIC_IMPULSE_NS: Double = 1_000.0

    /**
     * 解析整车总后坐力倍率：优先采用 `Physics.RecoilFactor`，未设置时兼容旧 `Physics.RecoilScale / 1000.0`。
     */
    @JvmStatic
    fun resolveVehicleFactor(settings: VehiclePhysicsSettings): Double {
        val explicit = settings.recoilFactor
        if (explicit != null && explicit.isFinite()) {
            return explicit.coerceAtLeast(0.0)
        }
        val legacy = settings.recoilScale
        return if (legacy.isFinite() && legacy > 0.0) {
            legacy / LEGACY_RECOIL_SCALE_REFERENCE
        } else {
            0.0
        }
    }

    /**
     * 计算单发武器在 `RecoilFactor = 1.0` 下的口径基准物理后坐冲量（N·s）。
     *
     * 公式依据弹丸毁伤能量当量 `E = Damage + 0.60 * ExplosionDamage + 2.0 * ExplosionRadius²`
     * 与出膛初速修正因子推导，能够连续覆盖 7.62mm 机枪、12.7mm 重机枪、20–40mm 机炮、
     * 105–125mm 主战坦克炮、155mm 榴弹炮及低初速发射筒导弹，并按单次弹丸数叠加动量。
     */
    @JvmStatic
    fun computeBaseCaliberImpulseNs(weapon: WeaponBallisticsInput): Double {
        val dmg = if (weapon.damage.isFinite()) weapon.damage.coerceAtLeast(0.0) else 0.0
        val expDmg = if (weapon.explosionDamage.isFinite()) weapon.explosionDamage.coerceAtLeast(0.0) else 0.0
        val expRad = if (weapon.explosionRadius.isFinite()) weapon.explosionRadius.coerceAtLeast(0.0) else 0.0
        val powerIndex = dmg + 0.60 * expDmg + 2.0 * expRad * expRad
        val pellets = weapon.projectileAmount.coerceIn(1, 32).toDouble()
        if (powerIndex <= 1.0e-3) {
            return FALLBACK_NON_BALLISTIC_IMPULSE_NS * pellets
        }
        val rawVel = if (weapon.velocity.isFinite()) weapon.velocity else 0.0
        val effectiveVelMps = when {
            rawVel <= 0.0 -> 300.0
            // 极高数值（如激光射线 6e9）采用中性参考初速，避免速度项畸变
            rawVel >= 10_000.0 -> REFERENCE_VELOCITY_MPS
            else -> (rawVel * VehiclePhysicsUnits.TICKS_PER_SECOND).coerceIn(15.0, 1_500.0)
        }
        val speedFactor = if (effectiveVelMps < LOW_VELOCITY_THRESHOLD_MPS) {
            // 导弹发射筒/航弹投掷等低出筒初速武器自然衰减反冲，符合无后坐发射物理特性
            val baseAtLow = (LOW_VELOCITY_THRESHOLD_MPS / REFERENCE_VELOCITY_MPS).pow(0.35)
            (effectiveVelMps / LOW_VELOCITY_THRESHOLD_MPS).pow(1.2) * baseAtLow
        } else {
            (effectiveVelMps / REFERENCE_VELOCITY_MPS).pow(0.35).coerceIn(0.60, 1.45)
        }
        val perProjectile = (CALIBER_IMPULSE_COEFF * powerIndex.pow(CALIBER_POWER_EXPONENT) * speedFactor)
            .coerceIn(60.0, 150_000.0)
        return (perProjectile * pellets).coerceAtMost(MAX_SHOT_IMPULSE_NS)
    }

    /**
     * 计算载具单次击发的最终物理后坐冲量（N·s）。
     *
     * @param weapon 开火武器的弹道参数与独立后坐力系数
     * @param vehicleRecoilFactor 整车级总后坐力系数（通常由 [resolveVehicleFactor] 给出）
     * @param slideRecoilFactor 仅对驱动物理炮管滑轨的主炮生效的滑轨系数（非滑轨武器传 `null`）
     * @param explicitSlideImpulseNs 兼容旧 JSON 显式覆写的 `BarrelRecoil.RecoilImpulseNs`；非空时按旧式线性缩放
     */
    @JvmStatic
    @JvmOverloads
    fun computeShotImpulseNs(
        weapon: WeaponBallisticsInput,
        vehicleRecoilFactor: Double = 1.0,
        slideRecoilFactor: Double? = null,
        explicitSlideImpulseNs: Double? = null,
    ): Double {
        if (!vehicleRecoilFactor.isFinite() || vehicleRecoilFactor <= 0.0) return 0.0
        val weaponFactor = weapon.effectiveWeaponFactor()
        if (weaponFactor <= 0.0) return 0.0
        if (explicitSlideImpulseNs != null && explicitSlideImpulseNs.isFinite() && explicitSlideImpulseNs >= 0.0) {
            return (explicitSlideImpulseNs * weaponFactor * vehicleRecoilFactor).coerceIn(0.0, MAX_SHOT_IMPULSE_NS)
        }
        val slideFactor = when {
            slideRecoilFactor == null -> 1.0
            !slideRecoilFactor.isFinite() || slideRecoilFactor <= 0.0 -> return 0.0
            else -> slideRecoilFactor
        }
        val baseImpulse = computeBaseCaliberImpulseNs(weapon)
        return (baseImpulse * weaponFactor * slideFactor * vehicleRecoilFactor).coerceIn(0.0, MAX_SHOT_IMPULSE_NS)
    }

    /**
     * 通过精简系数字段自动推导炮管滑轨与液压复进器全套 SI 动力学参数。
     *
     * 任意高级 SI 覆写参数传入非空值时优先保留覆写值，未传入的字段全部按物理闭合公式自动算出。
     */
    @JvmStatic
    @JvmOverloads
    fun deriveBarrelRecoil(
        vehicleMassKg: Double = DEFAULT_VEHICLE_MASS_KG,
        recoilFactor: Double = 1.0,
        returnSpeedFactor: Double = 1.0,
        maxStrokeM: Double? = null,
        recoilMassKgOverride: Double? = null,
        stiffnessNPerMOverride: Double? = null,
        recoilDampingNsPerMOverride: Double? = null,
        returnDampingNsPerMOverride: Double? = null,
        preloadNOverride: Double? = null,
        maxForceNOverride: Double? = null,
        recoilImpulseNsOverride: Double? = null,
    ): DerivedBarrelRecoil {
        val safeVehicleMass = if (vehicleMassKg.isFinite() && vehicleMassKg > 0.0) {
            vehicleMassKg.coerceAtLeast(1_000.0)
        } else {
            DEFAULT_VEHICLE_MASS_KG
        }
        val safeRecoilFactor = if (recoilFactor.isFinite()) recoilFactor.coerceAtLeast(0.0) else 1.0
        val safeReturnFactor = if (returnSpeedFactor.isFinite()) returnSpeedFactor.coerceIn(0.25, 3.0) else 1.0

        val stroke = maxStrokeM ?: run {
            val nominalMass = (safeVehicleMass * 0.045).coerceIn(180.0, 5_000.0)
            (0.18 + 0.37 * ((nominalMass - 200.0) / 2_200.0).coerceIn(0.0, 1.35)).coerceIn(0.18, 0.72)
        }
        val strokeScale = (stroke / REFERENCE_STROKE_M).coerceIn(0.35, 1.25)
        val derivedMass = (safeVehicleMass * 0.045 * strokeScale).coerceIn(180.0, 5_000.0)
        // RecoilMassKg 为 0 表示使用质量分配计划自动拆分，此处保留兼容语义，但内部动力学公式使用等效质量
        val authoredMass = recoilMassKgOverride?.takeIf { it.isFinite() && it >= 0.0 }
        val effectiveMass = authoredMass?.takeIf { it > 0.0 } ?: derivedMass

        val freqHz = (BASE_RETURN_FREQUENCY_HZ * sqrt(safeReturnFactor)).coerceIn(0.70, 3.20)
        val omega = 2.0 * PI * freqHz
        val stiffness = stiffnessNPerMOverride ?: (effectiveMass * omega * omega)
        val criticalScale = 2.0 * sqrt(max(stiffness * effectiveMass, 1.0))
        val recoilDamping = recoilDampingNsPerMOverride ?: (RECOIL_DAMPING_RATIO * criticalScale)
        val returnDamping = returnDampingNsPerMOverride ?: (RETURN_DAMPING_RATIO * criticalScale)

        val defaultPreload = (0.55 * effectiveMass * STANDARD_GRAVITY)
            .coerceAtMost(0.18 * stiffness * stroke)
            .coerceAtLeast(500.0)
        val preload = preloadNOverride ?: defaultPreload
        val defaultMaxForce = max(5.5 * stiffness * stroke + preload, 12.0 * preload)
        val maxForce = maxForceNOverride ?: max(defaultMaxForce, preload * 2.0 + 1_000.0)
        val defaultImpulse = (effectiveMass * stroke * omega * 2.75 * safeRecoilFactor)
            .coerceIn(0.0, MAX_SHOT_IMPULSE_NS)
        val impulse = recoilImpulseNsOverride ?: defaultImpulse

        return DerivedBarrelRecoil(
            recoilMassKg = authoredMass ?: derivedMass,
            maxStrokeM = stroke,
            stiffnessNPerM = stiffness,
            recoilDampingNsPerM = recoilDamping,
            returnDampingNsPerM = returnDamping,
            preloadN = preload,
            maxForceN = maxForce,
            recoilImpulseNs = impulse,
        )
    }
}
