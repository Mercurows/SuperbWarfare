package com.atsuishio.superbwarfare.physics

import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf

/**
 * 物理运行时、实体代码与客户端呈现路径之间交换的不可变位姿样本。
 * 该 DTO 在迁移期间保持稳定。
 */
data class RigidState(
    val frame: Long,
    val sequence: Long,
    val position: Vec3,
    val rotation: Quaternionf,
    val velocity: Vec3,
    val angularVelocity: Vec3,
    val grounded: Boolean,
)

/** 供原生物理诊断界面使用的诊断快照结构。 */
data class VehiclePhysicsDiagnostic(
    val frame: Long,
    val waitingForTerrain: Boolean,
    val position: Vec3,
    val velocity: Vec3,
    val rotation: Quaternionf? = null,
    val angularVelocity: Vec3 = Vec3.ZERO,
    val ready: Boolean = false,
    val active: Boolean = false,
    val grounded: Boolean = false,
    val boxes: Int = 0,
    val massKg: Float = 0f,
    val status: String = "",
    val bodies: Int = 0,
    val joints: Int = 0,
    val turretYawRad: Float = Float.NaN,
    val barrelPitchRad: Float = Float.NaN,
    val pitchNativeXRad: Float = Float.NaN,
    val yawNativeYRad: Float = Float.NaN,
    /** 后坐炮管相对耳轴沿炮轴向后滑动的实测行程（米）与速度（米/秒）。 */
    val barrelRecoilM: Float = 0f,
    val barrelRecoilVelMps: Float = 0f,
    /** 炮管相对耳轴绕 X 的残留转角，弧度；理想纯滑台应始终为零。 */
    val barrelLagRad: Float = 0f,
    /** 实测滑移向量偏离耳轴轴线的横向误差，米。 */
    val recoilLateralErrorM: Float = 0f,
    /** 实测耳轴/炮管当前指向前方的世界单位向量。 */
    val recoilAxis: Vec3 = Vec3.ZERO,
    /** 炮管相对耳轴相对零位行程的实际世界位移向量；应平行于 [recoilAxis]。 */
    val recoilShiftWorld: Vec3 = Vec3.ZERO,
)

/** 供后续稳定性观察使用的诊断结构。 */
data class VehicleStabilityObservation(
    val samples: Int,
    val maxDisplacement: Double,
    val maxHorizontalSpeed: Double,
    val minSupportContacts: Int,
    val terrainLost: Boolean,
    val maxAngularSpeed: Double = 0.0,
    val maxAngularDelta: Double = 0.0,
    val angularJitterSteps: Int = 0,
)

/**
 * 一次已完成的原生物理采样回读，位于 Minecraft 根坐标系/载具坐标系中。
 * 位置采用 [com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity] 期望的建模脚点/原点坐标系，而非 Bullet 的质心原点。
 */
internal data class NativeRootSample(
    val position: Vec3,
    val rotation: Quaternionf,
    val linearVelocity: Vec3,
    val angularVelocity: Vec3,
    val grounded: Boolean,
    val active: Boolean,
    val frame: Long,
)

/** 从原生父子刚体变换读出的炮塔关节角，弧度；正俯仰使炮口下压。 */
internal data class NativeMountSample(
    val frame: Long,
    val turretYawRad: Float,
    val barrelPitchRad: Float,
    /** `New6Dof.getAngles` 的 X（俯仰）原始值，仅用于标定方向。 */
    val pitchNativeXRad: Float = 0f,
    /** `New6Dof.getAngles` 的 Y（偏航）原始值，仅用于标定方向。 */
    val yawNativeYRad: Float = 0f,
    /** 从耳轴与炮管真实质心位置、耳轴世界朝向测得的相对滑移。 */
    val barrelRecoilM: Float = 0f,
    val barrelRecoilVelMps: Float = 0f,
    val barrelLagRad: Float = 0f,
    val recoilLateralErrorM: Float = 0f,
    val recoilAxis: Vec3 = Vec3.ZERO,
    val recoilShiftWorld: Vec3 = Vec3.ZERO,
)
