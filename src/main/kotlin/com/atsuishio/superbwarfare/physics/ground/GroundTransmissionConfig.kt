package com.atsuishio.superbwarfare.physics.ground

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min

/**
 * 地面载具动力总成驱动类型。
 *
 * 轮式与履带载具共用同一套物理变速箱模型；轮椅等无级电驱轻型轮式载具直接归并进轮式体系，
 * 可通过 [ELECTRIC_DIRECT] 选择零速峰值扭矩的直驱外特性，并搭配硬性悬挂使用。
 */
@Serializable
enum class GroundDriveKind {
    /** 轮式载具内燃机 + 多挡变速箱（轿车、皮卡、卡车、轮式装甲车、轮式自行火炮）。 */
    @SerialName("Wheeled")
    WHEELED,

    /** 履带载具柴油/燃气轮机 + 多挡液力机械/双流传动（主战坦克、步兵战车、履带自行火炮）。 */
    @SerialName("Tracked")
    TRACKED,

    /** 轮式电驱直驱（轮椅、小型无人车、电动轻型载具）：零速最大扭矩、单挡直驱无换挡中断。 */
    @SerialName("ElectricDirect")
    ELECTRIC_DIRECT,
}

/**
 * 地面载具通用物理变速箱 JSON 配置（挂载于 `Physics.Transmission`）。
 *
 * 全部字段均为可选：附属模组或现有载具即使不写该节点，也会按整车质量、驱动轮半径、
 * 前进/倒车极速与驱动类型由 [GroundTransmissionResolver] 自动推导贴近真实世界的默认物理规格。
 */
@Serializable
data class GroundTransmissionConfig(
    /** 驱动类型覆写；留空时按载具物理模型（履带/轮式）及硬悬挂属性自动选择。 */
    @SerialName("DriveKind")
    val driveKind: GroundDriveKind? = null,

    /** 发动机额定最大功率（kW，1 hp ≈ 0.7457 kW）。 */
    @SerialName("EnginePowerKw")
    val enginePowerKw: Double? = null,

    /** 发动机峰值输出扭矩（N·m）；缺省时由额定功率与峰值扭矩转速按物理公式推导。 */
    @SerialName("PeakTorqueNm")
    val peakTorqueNm: Double? = null,

    /** 怠速转速（RPM）。 */
    @SerialName("IdleRpm")
    val idleRpm: Double? = null,

    /** 峰值扭矩平台转速（RPM）。 */
    @SerialName("PeakTorqueRpm")
    val peakTorqueRpm: Double? = null,

    /** 最高红线转速（RPM）。 */
    @SerialName("RedlineRpm")
    val redlineRpm: Double? = null,

    /** 前进挡速比列表（1 挡至最高挡，数值应递减，例如 `[4.8, 3.2, 2.2, 1.55, 1.12, 0.85]`）。 */
    @SerialName("ForwardGears")
    val forwardGears: List<Double>? = null,

    /** 倒车挡速比列表（R1 至最高倒挡，正值表示速比大小，例如 `[4.5]` 或 `[4.6, 2.4]`）。 */
    @SerialName("ReverseGears")
    val reverseGears: List<Double>? = null,

    /** 主减速比（终传比）；缺省时自动标定使最高前进挡红线刚好对应 [maxForwardSpeedMps]。 */
    @SerialName("FinalDriveRatio")
    val finalDriveRatio: Double? = null,

    /** 传动系机械效率（0.35..0.98，轮式默认 0.86，履带默认 0.78，电驱默认 0.90）。 */
    @SerialName("Efficiency")
    val efficiency: Double? = null,

    /** 低速起步液力变矩器失速增扭倍率（1.0..2.4）；电驱默认为 1.15。 */
    @SerialName("TorqueConverterRatio")
    val torqueConverterRatio: Double? = null,

    /** 平地前进最高物理车速（m/s，1 m/s = 3.6 km/h）。 */
    @SerialName("MaxForwardSpeedMps")
    val maxForwardSpeedMps: Double? = null,

    /** 平地倒车最高物理车速（m/s）。 */
    @SerialName("MaxReverseSpeedMps")
    val maxReverseSpeedMps: Double? = null,

    /** 升挡触发红线转速比（0.65..0.96，默认 0.86）。 */
    @SerialName("ShiftUpRpmRatio")
    val shiftUpRpmRatio: Double? = null,

    /** 降挡触发红线转速比（0.25..0.75，默认 0.48）。 */
    @SerialName("ShiftDownRpmRatio")
    val shiftDownRpmRatio: Double? = null,

    /** 换挡过程时长（秒，电驱自动为 0）。 */
    @SerialName("ShiftDurationSeconds")
    val shiftDurationSeconds: Double? = null,

    /** 换挡完成后的防拉锯冷却时间（秒）。 */
    @SerialName("ShiftCooldownSeconds")
    val shiftCooldownSeconds: Double? = null,

    /** 空气动力学等效阻力面积 `Cd * A`（m²）。 */
    @SerialName("DragAreaM2")
    val dragAreaM2: Double? = null,

    /** 滚动阻力系数 `Crr`（轮式公路约 0.015–0.025，重型履带约 0.045–0.065）。 */
    @SerialName("RollingResistance")
    val rollingResistance: Double? = null,

    /** 最大服务制动减速度（m/s²）。 */
    @SerialName("MaxBrakeDecelMps2")
    val maxBrakeDecelMps2: Double? = null,

    /** 满舵转向响应时间（秒，越小转向越干脆灵活）。 */
    @SerialName("SteeringResponseSeconds")
    val steeringResponseSeconds: Double? = null,

    /** 低速转向敏捷系数（0.5..2.0，用于改善低速掉头与狭窄机动手感）。 */
    @SerialName("LowSpeedAgilityBoost")
    val lowSpeedAgilityBoost: Double? = null,

    /** 履带原地中心转向线速度上限（m/s，仅履带生效）。 */
    @SerialName("PivotSpeedMps")
    val pivotSpeedMps: Double? = null,
)

/**
 * 编译完成、已做边界校验的不可变地面物理变速箱运行规格。
 *
 * 由 [GroundTransmissionResolver] 统一生成，轮式 [com.atsuishio.superbwarfare.physics.wheeled.WheeledTreeRuntime]
 * 与履带 [com.atsuishio.superbwarfare.physics.tracked.AnimatedBeltRuntime] 共享同一数据契约。
 */
data class ResolvedGroundTransmissionSpec(
    val driveKind: GroundDriveKind,
    val vehicleMassKg: Double,
    val driveWheelRadiusM: Double,
    val gravity: Double,
    val enginePowerKw: Double,
    val peakTorqueNm: Double,
    val idleRpm: Double,
    val peakTorqueRpm: Double,
    val redlineRpm: Double,
    val forwardGears: List<Double>,
    val reverseGears: List<Double>,
    val finalDriveRatio: Double,
    val efficiency: Double,
    val torqueConverterRatio: Double,
    val maxForwardSpeedMps: Double,
    val maxReverseSpeedMps: Double,
    val shiftUpRpmRatio: Double,
    val shiftDownRpmRatio: Double,
    val shiftDurationSeconds: Double,
    val shiftCooldownSeconds: Double,
    val dragAreaM2: Double,
    val rollingResistance: Double,
    val maxBrakeDecelMps2: Double,
    val steeringResponseSeconds: Double,
    val lowSpeedAgilityBoost: Double,
    val pivotSpeedMps: Double,
) {
    /** 给定挡位索引（正为前进挡 `1..N`，负为倒挡 `-1..-M`）的速比；空挡返回 0。 */
    fun gearRatio(gear: Int): Double = when {
        gear > 0 -> forwardGears[(gear - 1).coerceIn(0, forwardGears.lastIndex)]
        gear < 0 -> reverseGears[(-gear - 1).coerceIn(0, reverseGears.lastIndex)]
        else -> 0.0
    }

    /** 给定挡位在红线转速下的理论车速（m/s）。 */
    fun gearRedlineSpeedMps(gear: Int): Double {
        val ratio = gearRatio(gear) * finalDriveRatio
        if (ratio <= 1.0e-6) return 0.0
        val wheelRadPerSec = (redlineRpm * 2.0 * PI / 60.0) / ratio
        return wheelRadPerSec * driveWheelRadiusM
    }
}

/**
 * 根据载具质量、驱动轮半径、基础前后极速与可选 JSON 配置解析出完整物理变速箱规格。
 */
object GroundTransmissionResolver {
    private const val WATTS_PER_KW = 1000.0
    private const val RPM_TORQUE_CONST = 9549.29658551372

    @JvmStatic
    fun resolve(
        config: GroundTransmissionConfig?,
        vehicleMassKg: Double,
        driveWheelRadiusM: Double,
        isTracked: Boolean,
        isElectricDefault: Boolean = false,
        defaultMaxForwardSpeedMps: Double,
        defaultMaxReverseSpeedMps: Double,
        defaultSteeringResponseSeconds: Double? = null,
        defaultPivotSpeedMps: Double? = null,
        defaultRollingResistance: Double? = null,
        defaultMaxBrakeDecelMps2: Double? = null,
        gravity: Double = 9.81,
    ): ResolvedGroundTransmissionSpec {
        val massKg = vehicleMassKg.takeIf { it.isFinite() && it > 1.0 } ?: 5_000.0
        val radiusM = driveWheelRadiusM.takeIf { it.isFinite() && it > 0.04 } ?: 0.45
        val g = gravity.takeIf { it.isFinite() && it > 0.1 } ?: 9.81

        val kind = config?.driveKind ?: when {
            isTracked -> GroundDriveKind.TRACKED
            isElectricDefault -> GroundDriveKind.ELECTRIC_DIRECT
            else -> GroundDriveKind.WHEELED
        }

        val maxFwd = (config?.maxForwardSpeedMps ?: defaultMaxForwardSpeedMps)
            .takeIf { it.isFinite() && it > 0.5 }
            ?.coerceIn(1.5, 45.0)
            ?: if (kind == GroundDriveKind.TRACKED) 16.0 else 22.0
        val maxRev = (config?.maxReverseSpeedMps ?: defaultMaxReverseSpeedMps)
            .takeIf { it.isFinite() && it > 0.3 }
            ?.coerceIn(1.0, maxFwd)
            ?: (maxFwd * if (kind == GroundDriveKind.TRACKED) 0.70 else 0.65).coerceIn(2.0, 24.0)

        // 地面载具充沛推重比基线（kW/t，兼顾档位感与爽快接近原版的加速手感）：
        val defaultPowerKw = when (kind) {
            GroundDriveKind.ELECTRIC_DIRECT -> max(massKg * 0.10, 2.8)
            GroundDriveKind.TRACKED -> {
                val massTonnes = massKg / 1000.0
                val kwPerTonne = when {
                    massTonnes <= 20.0 -> 48.0
                    massTonnes <= 60.0 -> 45.0
                    else -> 42.0
                }
                massTonnes * kwPerTonne
            }
            GroundDriveKind.WHEELED -> {
                val massTonnes = massKg / 1000.0
                val kwPerTonne = when {
                    massTonnes <= 4.5 -> 80.0
                    massTonnes <= 18.0 -> 50.0
                    massTonnes <= 40.0 -> 46.0
                    else -> 42.0
                }
                max(massTonnes * kwPerTonne, 30.0)
            }
        }
        val powerKw = (config?.enginePowerKw ?: defaultPowerKw)
            .takeIf { it.isFinite() && it > 0.2 }
            ?.coerceIn(0.5, 50_000.0)
            ?: defaultPowerKw

        val defaultIdleRpm = when (kind) {
            GroundDriveKind.ELECTRIC_DIRECT -> 120.0
            GroundDriveKind.TRACKED -> 750.0
            GroundDriveKind.WHEELED -> if (massKg < 6_000.0) 800.0 else 650.0
        }
        val defaultRedlineRpm = when (kind) {
            GroundDriveKind.ELECTRIC_DIRECT -> 3_600.0
            GroundDriveKind.TRACKED -> 2_400.0
            GroundDriveKind.WHEELED -> if (massKg < 6_000.0) 5_600.0 else 2_600.0
        }
        val idleRpm = (config?.idleRpm ?: defaultIdleRpm).coerceIn(50.0, 2_000.0)
        val redlineRpm = (config?.redlineRpm ?: defaultRedlineRpm).coerceIn(idleRpm + 400.0, 15_000.0)
        val defaultPeakRpm = when (kind) {
            GroundDriveKind.ELECTRIC_DIRECT -> idleRpm + (redlineRpm - idleRpm) * 0.25
            GroundDriveKind.TRACKED -> idleRpm + (redlineRpm - idleRpm) * 0.48
            GroundDriveKind.WHEELED -> idleRpm + (redlineRpm - idleRpm) * (if (massKg < 6_000.0) 0.58 else 0.45)
        }
        val peakTorqueRpm = (config?.peakTorqueRpm ?: defaultPeakRpm).coerceIn(idleRpm + 100.0, redlineRpm - 150.0)

        // 按真实发动机低中速扭矩储备系数（约 1.25× 额定功率点扭矩）推导峰值扭矩
        val torqueReserve = when (kind) {
            GroundDriveKind.ELECTRIC_DIRECT -> 1.35
            GroundDriveKind.TRACKED -> 1.30
            GroundDriveKind.WHEELED -> 1.25
        }
        val ratedPowerRpm = idleRpm + (redlineRpm - idleRpm) * 0.88
        val derivedPeakTorque = (RPM_TORQUE_CONST * powerKw / ratedPowerRpm) * torqueReserve
        val peakTorqueNm = (config?.peakTorqueNm ?: derivedPeakTorque)
            .takeIf { it.isFinite() && it > 1.0 }
            ?.coerceIn(2.0, 200_000.0)
            ?: derivedPeakTorque

        val defaultForwardGears = when (kind) {
            GroundDriveKind.ELECTRIC_DIRECT -> listOf(3.2)
            GroundDriveKind.TRACKED -> listOf(4.90, 3.35, 2.32, 1.65, 1.20, 0.88)
            GroundDriveKind.WHEELED -> if (massKg < 6_000.0) {
                listOf(3.85, 2.35, 1.58, 1.14, 0.84)
            } else {
                listOf(5.10, 3.45, 2.35, 1.64, 1.18, 0.86)
            }
        }
        val forwardGears = config?.forwardGears
            ?.filter { it.isFinite() && it > 0.05 }
            ?.sortedDescending()
            ?.takeIf { it.isNotEmpty() }
            ?: defaultForwardGears

        // 若未显式写 FinalDriveRatio，自动标定使最高挡红线刚好对应 1.03 × maxForwardSpeedMps
        val topGear = forwardGears.last()
        val maxWheelRadPerS = (maxFwd * 1.03) / radiusM
        val derivedFinalDrive = ((redlineRpm * 2.0 * PI / 60.0) / (maxWheelRadPerS * topGear)).coerceIn(0.5, 60.0)
        val finalDrive = (config?.finalDriveRatio ?: derivedFinalDrive)
            .takeIf { it.isFinite() && it > 0.1 }
            ?.coerceIn(0.2, 100.0)
            ?: derivedFinalDrive

        // 若未显式写倒挡速比，反推出恰好使倒挡红线对应 maxReverseSpeedMps 的倒挡速比（多倒挡时按等比分配）；
        // 若显式写了倒挡速比但最高倒挡红线低于 maxRev，自动等比例下调速比避免倒车提前撞红线断油。
        val revTopRatio = ((redlineRpm * 2.0 * PI / 60.0) / ((maxRev * 1.03 / radiusM) * finalDrive))
            .coerceIn(topGear * 0.65, 30.0)
        val defaultReverseGears = when {
            kind == GroundDriveKind.ELECTRIC_DIRECT -> listOf(revTopRatio)
            maxRev >= maxFwd * 0.40 -> listOf(max(revTopRatio * 1.75, forwardGears.first() * 0.72), revTopRatio)
            else -> listOf(revTopRatio)
        }
        val rawReverseGears = config?.reverseGears
            ?.filter { it.isFinite() && it > 0.05 }
            ?.sortedDescending()
            ?.takeIf { it.isNotEmpty() }
            ?: defaultReverseGears
        val reverseGears = if (rawReverseGears.last() > revTopRatio * 1.05) {
            val scale = revTopRatio / rawReverseGears.last()
            rawReverseGears.map { (it * scale).coerceAtLeast(0.1) }
        } else {
            rawReverseGears
        }

        val efficiency = (config?.efficiency ?: when (kind) {
            GroundDriveKind.ELECTRIC_DIRECT -> 0.92
            GroundDriveKind.TRACKED -> 0.85
            GroundDriveKind.WHEELED -> 0.90
        }).coerceIn(0.35, 0.98)

        val torqueConverter = (config?.torqueConverterRatio ?: when (kind) {
            GroundDriveKind.ELECTRIC_DIRECT -> 1.15
            GroundDriveKind.TRACKED -> 1.90
            GroundDriveKind.WHEELED -> if (massKg < 6_000.0) 1.50 else 1.75
        }).coerceIn(1.0, 2.6)

        val shiftUp = (config?.shiftUpRpmRatio ?: 0.88).coerceIn(0.65, 0.96)
        val shiftDown = (config?.shiftDownRpmRatio ?: 0.50).coerceIn(0.20, min(0.75, shiftUp - 0.12))
        val shiftDuration = (config?.shiftDurationSeconds ?: when (kind) {
            GroundDriveKind.ELECTRIC_DIRECT -> 0.0
            GroundDriveKind.TRACKED -> 0.09
            GroundDriveKind.WHEELED -> if (massKg < 6_000.0) 0.08 else 0.12
        }).coerceIn(0.0, 1.0)
        val shiftCooldown = (config?.shiftCooldownSeconds ?: 0.25).coerceIn(0.05, 2.0)

        val defaultDragArea = when (kind) {
            GroundDriveKind.ELECTRIC_DIRECT -> 0.45
            GroundDriveKind.TRACKED -> 3.6
            GroundDriveKind.WHEELED -> if (massKg < 6_000.0) 1.2 else 3.0
        }
        val dragArea = (config?.dragAreaM2 ?: defaultDragArea).coerceIn(0.1, 30.0)
        val rollingRes = (config?.rollingResistance ?: defaultRollingResistance ?: when (kind) {
            GroundDriveKind.ELECTRIC_DIRECT -> 0.012
            GroundDriveKind.TRACKED -> 0.020
            GroundDriveKind.WHEELED -> 0.012
        }).coerceIn(0.005, 0.20)

        val brakeDecel = (config?.maxBrakeDecelMps2 ?: defaultMaxBrakeDecelMps2 ?: when (kind) {
            GroundDriveKind.ELECTRIC_DIRECT -> 7.5
            GroundDriveKind.TRACKED -> 7.0
            GroundDriveKind.WHEELED -> if (massKg < 6_000.0) 8.5 else 6.8
        }).coerceIn(2.0, 18.0)

        val defaultSteerTime = defaultSteeringResponseSeconds ?: when (kind) {
            GroundDriveKind.ELECTRIC_DIRECT -> 0.20
            GroundDriveKind.TRACKED -> if (massKg <= 20_000.0) 0.22 else 0.30
            GroundDriveKind.WHEELED -> when {
                massKg < 6_000.0 -> 0.28
                massKg < 20_000.0 -> 0.42
                else -> 0.56
            }
        }
        val steerTime = (config?.steeringResponseSeconds ?: defaultSteerTime).coerceIn(0.08, 2.0)
        val agilityBoost = (config?.lowSpeedAgilityBoost ?: when (kind) {
            GroundDriveKind.ELECTRIC_DIRECT -> 1.35
            GroundDriveKind.TRACKED -> if (massKg <= 25_000.0) 1.15 else 1.0
            GroundDriveKind.WHEELED -> if (massKg < 6_000.0) 1.25 else 1.05
        }).coerceIn(0.5, 2.0)

        val pivotSpeed = (config?.pivotSpeedMps ?: defaultPivotSpeedMps ?: when {
            massKg <= 20_000.0 -> 4.8
            massKg <= 50_000.0 -> 4.1
            else -> 3.6
        }).coerceIn(1.0, 10.0)

        return ResolvedGroundTransmissionSpec(
            driveKind = kind,
            vehicleMassKg = massKg,
            driveWheelRadiusM = radiusM,
            gravity = g,
            enginePowerKw = powerKw,
            peakTorqueNm = peakTorqueNm,
            idleRpm = idleRpm,
            peakTorqueRpm = peakTorqueRpm,
            redlineRpm = redlineRpm,
            forwardGears = forwardGears,
            reverseGears = reverseGears,
            finalDriveRatio = finalDrive,
            efficiency = efficiency,
            torqueConverterRatio = torqueConverter,
            maxForwardSpeedMps = maxFwd,
            maxReverseSpeedMps = maxRev,
            shiftUpRpmRatio = shiftUp,
            shiftDownRpmRatio = shiftDown,
            shiftDurationSeconds = shiftDuration,
            shiftCooldownSeconds = shiftCooldown,
            dragAreaM2 = dragArea,
            rollingResistance = rollingRes,
            maxBrakeDecelMps2 = brakeDecel,
            steeringResponseSeconds = steerTime,
            lowSpeedAgilityBoost = agilityBoost,
            pivotSpeedMps = pivotSpeed,
        )
    }

    /** 功率（kW）换算为瓦特，供外部测试与诊断调用。 */
    fun powerWatts(spec: ResolvedGroundTransmissionSpec): Double = spec.enginePowerKw * WATTS_PER_KW
}
