package com.atsuishio.superbwarfare.physics.air

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.minecraft.world.phys.Vec3

/** 空中载具物理构型类别。 */
enum class AirCraftKind {
    HELICOPTER,
    FIXED_WING,
    DRONE,
    FPV_DRONE,
    AIRSHIP,
}

/** 起落架结构形式（滑撬、固定轮、可收放轮）。 */
enum class LandingGearLayout {
    SKID,
    FIXED_WHEEL,
    RETRACTABLE_WHEEL,
}

/** 飞控交互输入方案（鼠标推杆机动 vs 第一人称视线跟随）。 */
enum class FlightControlScheme {
    MANUAL_STICK,
    FOLLOW_LOOK,
}

/** 空中载具起落架轮位角色。 */
enum class GearWheelRole {
    NOSE,
    MAIN,
    TAIL,
}

/**
 * 单个起落架支柱 + 机轮物理几何定义。
 *
 * [hubPositionInCom] 为相对于 Bullet Base 质心 (COM) 原点的轮心未压平静止位置。
 */
data class GearStationSpec(
    val index: Int,
    val hubPositionInCom: Vec3,
    val radius: Double,
    val halfWidth: Double,
    val role: GearWheelRole,
    val steerable: Boolean,
    val braked: Boolean,
    val travelUp: Double,
    val travelDown: Double,
    val strutAxis: Vec3 = Vec3(0.0, 1.0, 0.0),
)

/**
 * 滑撬式起落架单侧连续接触体（如 AH-6 左右长滑撬）。
 *
 * 滑撬体直接合并进机身复合形状中，底部位于 [bottomCenterInCom]。
 */
data class SkidSpec(
    val centerInCom: Vec3,
    val halfExtents: Vec3,
)

/**
 * 通用空气动力学、旋翼/推力推进系统、电传稳定控制及油气减震参数集合。
 *
 * 可由实体默认数据和 OBB 几何自动缩放推导，也可通过 `sbw/vehicles/<id>.json` 的 `Physics.Air` 微调覆写。
 */
data class AirCraftAeroSpec(
    val wingAreaM2: Double,
    val wingSpanM: Double,
    val meanChordM: Double,
    val liftSlopePerRad: Double,
    val stallAngleDeg: Double,
    val clMax: Double,
    val clZero: Double,
    val cd0: Double,
    val inducedDragFactor: Double,
    val postStallClMax: Double,
    val postStallCdMax: Double,
    val maxThrustN: Double,
    val fbwPitchGain: Double,
    val fbwYawGain: Double,
    val fbwRollGain: Double,
    val fbwMaxPitchRateDegPerS: Double,
    val fbwMaxYawRateDegPerS: Double,
    val fbwMaxRollRateDegPerS: Double,
    val clampPitchDeg: Double,
    val clampRollDeg: Double,
    /** Clean full-throttle level trim, or level trim at 32° nose-down for helicopters (m/s). */
    val maxSpeedMps: Double,
    val cruiseSpeedMps: Double,
    /** Airspeed at which the manual fixed-wing pitch and yaw rate limits begin to fall. */
    val maneuverSpeedMps: Double,
    /** Fraction of the manual pitch command retained at and above the design airspeed. */
    val highSpeedPitchFraction: Double,
    val rotorRadiusM: Double,
    val rotorMaxThrustN: Double,
    val rotorSpinUpTauSec: Double,
    val rotorAutorotationGlideRatio: Double,
    val pitchSpeedMul: Double,
    val yawSpeedMul: Double,
    val rollSpeedMul: Double,
    val liftSpeedMul: Double,
    val speedRate: Double,
    val resistanceMul: Double,
    val hasStukaSound: Boolean,
    val fuselageDragCoeff: Vec3,
    val weathervaneYawGain: Double,
    val angularDampingPerS: Vec3,
    val staticStabilityPitch: Double,
    val staticStabilityYaw: Double,
    val dihedralRollEffect: Double,
    val oleoFrequencyHz: Double,
    val oleoDampingCompression: Double,
    val oleoDampingRebound: Double,
    /** 直升机手动三轴指令的时间常数倍率，不改变刚体惯量。 */
    val rotorResponseScale: Double = 1.0,
)

/** 单个空中载具进入 Bullet MultiBody 所需的完整不可变规范。 */
data class AirPhysicsSpec(
    val vehicleId: String,
    val kind: AirCraftKind,
    val gearLayout: LandingGearLayout,
    val controlScheme: FlightControlScheme,
    val hasGear: Boolean,
    val gearRotateAngleDeg: Double,
    val gearRetractRatePerS: Double,
    val gearMassFraction: Float,
    val gearStations: List<GearStationSpec>,
    val skidFeet: List<SkidSpec>,
    val aero: AirCraftAeroSpec,
    /** 机身几何近似半尺寸（m），用于惯量保护底线与高速 sweep 防隧穿参考。 */
    val chassisHalfExtents: Vec3,
    /** 最终用于物理树质心对齐的参考偏移（实体地面脚点原点 -> Bullet Base COM）。 */
    val bodyLocalCenter: Vec3,
    /** 从原始物理参考原点到稳定物理重心的修正偏移量（m），供零件重定基准。 */
    val comCorrectionFromRaw: Vec3 = Vec3.ZERO,
    /** 飞艇无人自动悬停目标离地高度（m）。 */
    val airshipFloatHeightM: Double = 3.0,
    /** 飞艇倒车极速（m/s）。 */
    val airshipMaxBackwardMps: Double = 6.0,
    /** 飞艇最大上升速度（m/s）。 */
    val airshipMaxUpMps: Double = 4.0,
    /** 飞艇最大下降速度（m/s）。 */
    val airshipMaxDownMps: Double = 4.0,
    val wreckYawRateRadPerS: Double = -0.85,
    val wreckRollRateRadPerS: Double = 1.45,
)

/** 可选 JSON 气动调参覆写结构（位于 `data/superbwarfare/sbw/vehicles/<id>.json` 的 `Physics.Air` 字段）。 */
@Serializable
data class AirPhysicsOverride(
    @SerialName("WreckYawRateRadPerS") val wreckYawRateRadPerS: Double = -0.85,
    @SerialName("WreckRollRateRadPerS") val wreckRollRateRadPerS: Double = 1.45,
    @SerialName("ReferenceComFoot") val referenceComFoot: List<Double>? = null,
    @SerialName("WingSpanM") val wingSpanM: Double? = null,
    @SerialName("WingAreaM2") val wingAreaM2: Double? = null,
    @SerialName("StallAngleDeg") val stallAngleDeg: Double? = null,
    @SerialName("ClMax") val clMax: Double? = null,
    @SerialName("ClZero") val clZero: Double? = null,
    @SerialName("Cd0") val cd0: Double? = null,
    @SerialName("MaxThrustN") val maxThrustN: Double? = null,
    @SerialName("RotorMaxThrustN") val rotorMaxThrustN: Double? = null,
    @SerialName("MaxSpeedMps") val maxSpeedMps: Double? = null,
    @SerialName("CruiseSpeedMps") val cruiseSpeedMps: Double? = null,
    @SerialName("ManeuverSpeedMps") val maneuverSpeedMps: Double? = null,
    @SerialName("MaxPitchRateDegPerS") val maxPitchRateDegPerS: Double? = null,
    @SerialName("HighSpeedPitchFraction") val highSpeedPitchFraction: Double? = null,
    @SerialName("OleoFrequencyHz") val oleoFrequencyHz: Double? = null,
    @SerialName("GearMassFraction") val gearMassFraction: Float? = null,
)
