package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.api.physics.VehiclePhysicsModel
import com.atsuishio.superbwarfare.physics.air.AirPhysicsOverride
import com.atsuishio.superbwarfare.physics.ground.GroundTransmissionConfig
import com.atsuishio.superbwarfare.physics.ground.SuspensionPartConfig
import com.atsuishio.superbwarfare.physics.ground.WheelDrive
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleDefinition
import com.atsuishio.superbwarfare.physics.tracked.VehicleRampSettings
import com.atsuishio.superbwarfare.serialization.kserializer.SerializedVec3
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.minecraft.world.phys.Vec3

@Serializable
data class VehiclePhysicsSettings(
    @SerialName("CenterOfMassOffset") val centerOfMassOffset: SerializedVec3 = Vec3.ZERO,
    @SerialName("Gravity") val gravity: Double = 9.81,
    @SerialName("Friction") val friction: Float = 0.7f,
    @SerialName("Restitution") val restitution: Float = 0.05f,
    @SerialName("LinearDamping") val linearDamping: Float = 0.01f,
    @SerialName("AngularDamping") val angularDamping: Float = 0.15f,
    @SerialName("DriveScale") val driveScale: Double = 1.0,
    @SerialName("WheelDrive") val wheelDrive: WheelDrive = WheelDrive.All,
    @SerialName("SteeringScale") val steeringScale: Double = 1.0,
    @SerialName("RecoilScale") val recoilScale: Double = 1000.0,
    /** 精简整车物理后坐力总倍率（1.0 = 标准预封装物理公式标定；0.0 = 关闭整车武器物理后坐；缺省时兼容 RecoilScale / 1000）。 */
    @SerialName("RecoilFactor") val recoilFactor: Double? = null,
    @SerialName("ExplosionScale") val explosionScale: Double = 100.0,
    @SerialName("SuspensionEnabled") val suspensionEnabled: Boolean = true,
    @SerialName("SuspensionTravelUp") val suspensionTravelUp: Float = 0.18f,
    @SerialName("SuspensionTravelDown") val suspensionTravelDown: Float = 0.24f,
    @SerialName("SuspensionFrequency") val suspensionFrequency: Float = 2.2f,
    @SerialName("SuspensionCompressionDamping") val suspensionCompressionDamping: Float = 1200f,
    @SerialName("SuspensionReboundDamping") val suspensionReboundDamping: Float = 700f,
    @SerialName("SuspensionAntiRoll") val suspensionAntiRoll: Float = 0.65f,
    @SerialName("SuspensionMaxForce") val suspensionMaxForce: Float = 250000f,
    @SerialName("SuspensionMaxSupportAcceleration") val suspensionMaxSupportAcceleration: Float = 2.5f,
    @SerialName("SuspensionCompressionVelocityLimit") val suspensionCompressionVelocityLimit: Float = 8f,
    @SerialName("SuspensionSideOffset") val suspensionSideOffset: Float = 0.72f,
    @SerialName("SuspensionVisualScale") val suspensionVisualScale: Float = 1f,
    @SerialName("SuspensionVisualMaxOffset") val suspensionVisualMaxOffset: Float = .3f,
    @SerialName("TrackPhaseScale") val trackPhaseScale: Float = 1f,
    @SerialName("TrackRollingResistance") val trackRollingResistance: Float = .015f,
    /** Reserved from authored mass for the two continuous support plates. */
    @SerialName("TrackSupportMassFraction") val trackSupportMassFraction: Float = .08f,
    /** Explicit whole-side sprung-mode ratios, converted to SI c=2*zeta*m*omega.
     * WHEEL retains its existing per-wheel SI compression/rebound coefficients.
     */
    @SerialName("TrackCompressionDampingRatio") val trackCompressionDampingRatio: Float = .65f,
    @SerialName("TrackReboundDampingRatio") val trackReboundDampingRatio: Float = .45f,
    /** Hard per-side suspension row limit in N, never raised to fit weight.
     * Bump-stop/contact constraints remain separate from the elastic/viscous row.
     */
    @SerialName("TrackMaxSuspensionForce") val trackMaxSuspensionForce: Float = 1_000_000f,
    /** Authored pivot/turn limiter: the differential steering tracks this yaw
     * rate (rad/s) instead of a raw differential demand, so a tracked vehicle
     * can never spin up to friction-saturation. */
    @SerialName("TrackMaxYawRate") val trackMaxYawRate: Float = .8f,
    /** Yaw-rate error gain, relative to the track half-width. */
    @SerialName("TrackYawResponse") val trackYawResponse: Float = 0.6f,
    /** First-order smoothing time (s) applied to the commanded track speeds. */
    @SerialName("TrackYawSmoothing") val trackYawSmoothing: Float = .3f,
    /** Maximum controlled yaw-rate change in rad/s^2. */
    @SerialName("TrackMaxYawAcceleration") val trackMaxYawAcceleration: Float = 4f,
    @SerialName("MaxSteeringTorque") val maxSteeringTorque: Float = 5_000_000f,
    @SerialName("AngularVelocityLimit") val angularVelocityLimit: Float = 6f,
    @SerialName("AngularVelocityDamping") val angularVelocityDamping: Float = 2f,
    @SerialName("TireLongitudinalStiffness") val tireLongitudinalStiffness: Float = 18000f,
    @SerialName("TireLateralStiffness") val tireLateralStiffness: Float = 22000f,
    @SerialName("WheelDriveTorque") val wheelDriveTorque: Float = 180000f,
    @SerialName("WheelSteeringAngle") val wheelSteeringAngle: Float = 0.65f,
    @SerialName("WheelSteeringForce") val wheelSteeringForce: Float = 250000f,
    @SerialName("WheelMassFraction") val wheelMassFraction: Float = 0.08f,
    /** Tire/bearing rolling resistance for WHEEL bodies. Native Bullet has no
     * rolling friction here, so without it a free wheel coasts forever and a
     * settling vehicle can never come to rest. */
    @SerialName("WheelRollingResistance") val wheelRollingResistance: Float = .015f,
    // Multibody wheeled running gear (WheeledTreeRuntime) road-vehicle handling defaults.
    /** Natural frequency of each corner on its spring, Hz; static sag is g / (2 pi f)^2. */
    @SerialName("WheelSuspensionFrequency") val wheelSuspensionFrequency: Float = 1.5f,
    /** Suspension damping as a fraction of critical. */
    @SerialName("WheelSuspensionDampingRatio") val wheelSuspensionDampingRatio: Float = 0.65f,
    /** Tyre friction coefficient along the rolling direction (calibrated for 45 deg max climb). */
    @SerialName("WheelTyreFriction") val wheelTyreFriction: Float = 1.18f,
    /** Tyre friction coefficient across the rolling direction. */
    @SerialName("WheelLateralFriction") val wheelLateralFriction: Float = 1.3f,
    /**
     * Share of the lateral tyre grip that full steering lock may ask for at speed. The
     * rest is left for drive, braking and bumps; 1 would corner on the sliding limit.
     */
    @SerialName("WheelCorneringGripShare") val wheelCorneringGripShare: Float = 0.65f,
    /** Largest drive acceleration asked of the tyres, m/s^2. */
    @SerialName("WheelAcceleration") val wheelAcceleration: Float = 4f,
    /** Largest braking deceleration asked of the tyres, m/s^2. */
    @SerialName("WheelBrakeDeceleration") val wheelBrakeDeceleration: Float = 7f,
    /** Seconds to steer from straight ahead to full lock. */
    @SerialName("WheelSteerTime") val wheelSteerTime: Float = 0.8f,
    @SerialName("ArticulationEnabled") val articulationEnabled: Boolean = true,
    @SerialName("ArticulationMassFraction") val articulationMassFraction: Float = 0.03f,
    @SerialName("ArticulationServoForce") val articulationServoForce: Float = 200000f,
    /** 可选显式物理动力学模型覆盖；留空时由 [com.atsuishio.superbwarfare.api.physics.VehiclePhysicsRegistry] 按 EngineType 自动推导。 */
    @SerialName("Model") val model: VehiclePhysicsModel? = null,
    /** 当载具 OBB 全部归属可动炮塔或缺失主车体盒时，可选显式声明底座碰撞盒半尺寸（米）。 */
    @SerialName("FallbackHullSize") val fallbackHullSize: SerializedVec3? = null,
    /** 与 [fallbackHullSize] 配套的底座碰撞盒局部中心（载具脚底系，米）。 */
    @SerialName("FallbackHullCenter") val fallbackHullCenter: SerializedVec3? = null,
    /** 固定炮台/迫击炮是否保留实体原始欧拉角（避免静态炮台物理覆写部署朝向）。 */
    @SerialName("PreserveEntityAngles") val preserveEntityAngles: Boolean = false,
    /** 轮式轻型载具是否允许按空格跳跃（如轮椅、便携式设备或附属轻型跳跳车）。 */
    @SerialName("CanJump") val canJump: Boolean = false,
    /**
     * 是否为硬性悬挂（无弹性避震，如轮椅、刚架手推车、载具装配台）。
     * 为 true 时严格禁止并忽略一切逐部位或全局悬挂阻尼/硬度调参。
     */
    @SerialName("RigidSuspension") val rigidSuspension: Boolean = false,
    /** 地面载具通用物理变速箱配置（轮式与履带共用，留空时按载具质量与极速自动推导）。 */
    @SerialName("Transmission") val transmission: GroundTransmissionConfig? = null,
    /**
     * 逐悬挂部位调参列表（轮式车轮与履带负重轮通用，支持按骨骼名、左右侧或序号精确调整硬度、阻尼与行程）。
     * 若 [rigidSuspension] 为 true 或单条目 `Rigid` 为 true，则不允许调整。
     */
    @SerialName("SuspensionParts") val suspensionParts: List<SuspensionPartConfig> = emptyList(),
    @SerialName("BulletRamps") val bulletRamps: VehicleRampSettings? = null,
    @SerialName("Air") val air: AirPhysicsOverride? = null,
    @SerialName("Tracked") val tracked: TrackedVehicleDefinition? = null,
)
