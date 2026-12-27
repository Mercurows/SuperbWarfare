package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.api.physics.VehiclePhysicsModel
import com.atsuishio.superbwarfare.physics.air.AirPhysicsOverride
import com.atsuishio.superbwarfare.physics.ground.GroundTransmissionConfig
import com.atsuishio.superbwarfare.physics.ground.SuspensionPartConfig
import com.atsuishio.superbwarfare.physics.ground.WheelDrive
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleDefinition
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
    @SerialName("WheelDrive") val wheelDrive: WheelDrive = WheelDrive.All,
    @SerialName("RecoilScale") val recoilScale: Double = 1000.0,
    /** 精简整车物理后坐力总倍率（1.0 = 标准预封装物理公式标定；0.0 = 关闭整车武器物理后坐；缺省时兼容 RecoilScale / 1000）。 */
    @SerialName("RecoilFactor") val recoilFactor: Double? = null,
    @SerialName("ExplosionScale") val explosionScale: Double = 100.0,
    @SerialName("SuspensionTravelUp") val suspensionTravelUp: Float = 0.18f,
    @SerialName("SuspensionTravelDown") val suspensionTravelDown: Float = 0.24f,
    @SerialName("WheelSteeringAngle") val wheelSteeringAngle: Float = 0.65f,
    @SerialName("WheelMassFraction") val wheelMassFraction: Float = 0.08f,
    /** Natural frequency of each corner on its spring, Hz; static sag is g / (2 pi f)^2. */
    @SerialName("WheelSuspensionFrequency") val wheelSuspensionFrequency: Float = 1.5f,
    /** Suspension damping as a fraction of critical. */
    @SerialName("WheelSuspensionDampingRatio") val wheelSuspensionDampingRatio: Float = 0.65f,
    /** Tyre friction coefficient along the rolling direction (calibrated for 45 deg max climb). */
    @SerialName("WheelTyreFriction") val wheelTyreFriction: Float = 1.18f,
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
    @SerialName("Air") val air: AirPhysicsOverride? = null,
    @SerialName("Tracked") val tracked: TrackedVehicleDefinition? = null,
)
