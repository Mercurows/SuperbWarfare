package com.atsuishio.superbwarfare.physics

import cn.solarmoon.spark_core.physics.PhysicsHost
import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import cn.solarmoon.spark_core.util.Subscription
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.physics.ground.GroundContactMotion
import com.atsuishio.superbwarfare.physics.ground.GroundDriveOutput
import com.atsuishio.superbwarfare.physics.ground.GroundWaterState
import com.jme3.bullet.joints.PhysicsJoint
import com.jme3.bullet.objects.PhysicsRigidBody
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf

/** 单个物理子系统模块在世界外构造出的刚体与关节集合（不含车体根刚体）。 */
internal data class ModuleParts(
    val bodies: List<PhysicsRigidBody>,
    val joints: List<PhysicsJoint>,
)

/**
 * 挂接在 [VehicleBody] 车体根刚体上的可组合原生物理子系统接口。
 *
 * 炮塔（[TurretMountModule]）、轮式行走（[WheeledDriveModule]）以及后续的履带/气动/浮力模块
 * 均实现本接口，使带炮塔轮式车、坦克等复合车型可直接复用组合，不再按整车类型复制整套会话与生命周期代码。
 */
internal interface NativeAssemblyModule {
    val extraBodyCount: Int
    val extraJointCount: Int

    /** 供地形预约合并的额外盒体与包围球（均在载具根坐标系）。 */
    fun extraTerrainBoxes(): List<NativeHullBox> = emptyList()
    fun extraTerrainSpheres(): List<TerrainFootprintSphere> = emptyList()
    fun terrainPadXZ(): Double = 0.5
    fun terrainPadY(): Double = 1.0

    /** 在服务端线程于物理世界外构造本模块的刚体与关节，并关联到车体 [hull]。 */
    fun constructOnServerThread(
        tag: String,
        host: PhysicsHost,
        hull: PhysicsRigidBody,
        hullPlan: NativeHullPlan,
        initialRootPosition: Vec3,
        initialRootRotation: Quaternionf,
    ): ModuleParts

    /**
     * 在物理线程将本模块的刚体与关节发布到 `PhysicsWorld` 之后调用，
     * 用于配置伺服、注册步前/接触事件订阅并初始化挂接快照。
     */
    fun onAttachedOnPhysicsThread(
        physics: PhysicsLevel,
        hull: PhysicsRigidBody,
        hullPlan: NativeHullPlan,
        stepSecondsProvider: () -> Float,
        wakeAll: () -> Unit,
    ): List<Subscription>

    /** 服务端游戏 tick 回调（装配就绪后每 tick 调用，例如更新引擎供能或调试驾驶超时）。 */
    fun onServerTick(entity: VehicleEntity, level: ServerLevel) = Unit

    /** 物理步结束后回读模块状态。整车接地由 [AssemblyGroundContacts] 统一判定。 */
    fun onPostPhysicsStep(
        hull: PhysicsRigidBody,
        hullPlan: NativeHullPlan,
        frame: Long,
        wakeAll: () -> Unit,
    ) = Unit

    /** 会话关闭时在服务端线程做的轻清理（如停掉引擎声音）。 */
    fun onCloseOnServerThread(entity: VehicleEntity?) = Unit

    /** 物理线程完成摘除后重置内部原生引用。 */
    fun onDetachedOnPhysicsThread() = Unit

    /** 返回本模块附加到诊断状态字符串上的补充信息（空字符串表示不追加）。 */
    fun diagnosticStatusSuffix(): String = ""

    /** 将本模块特有的诊断字段写入 [base]。 */
    fun enrichDiagnostic(base: VehiclePhysicsDiagnostic): VehiclePhysicsDiagnostic = base

    /** 输出本模块挂接成功后的日志描述段。 */
    fun describeAttachLog(): String = ""
}

/** 地面行走模块（轮式/履带共用）：接收驾驶输入、调试驱动并输出部件渲染态。 */
internal interface GroundDriveModule : NativeAssemblyModule {
    val deckSupport: VehicleDeckSupport
    var underTow: Boolean
    val contactMotion: GroundContactMotion
    var waterState: GroundWaterState
    val driveOutput: GroundDriveOutput?
    val latestRenderState: VehiclePhysicsRenderState
    val isGroundSupported: Boolean

    fun setDriverInput(session: VehicleBody, throttle: Double, steer: Double, brake: Boolean, invertTrackedSteering: Boolean)

    fun debugDrive(
        session: VehicleBody,
        level: ServerLevel,
        throttle: Double,
        steer: Double,
        brake: Boolean,
        durationTicks: Int,
    ): Boolean
}
