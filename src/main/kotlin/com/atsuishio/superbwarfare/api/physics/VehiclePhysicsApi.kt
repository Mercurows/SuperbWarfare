package com.atsuishio.superbwarfare.api.physics

import com.atsuishio.superbwarfare.data.vehicle.DefaultVehicleData
import com.atsuishio.superbwarfare.data.vehicle.VehicleData
import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineType
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.physics.*
import com.atsuishio.superbwarfare.physics.air.AirVehicleSpecResolver
import com.atsuishio.superbwarfare.physics.tracked.TrackedDriveCommand
import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.Vec3
import org.jetbrains.annotations.ApiStatus
import org.joml.Quaternionf

/**
 * 面向附属模组开放的载具物理运行期门面 API（Java / Kotlin 双友好）。
 *
 * 封装物理状态查询、真实冲量/角冲量/爆炸/后坐力施加、姿态重置、炮塔物理状态读取与缓存失效等操作，
 * 避免附属模组直接依赖内部 Spark/Bullet 线程状态。
 */
@ApiStatus.AvailableSince("0.8.10")
object VehiclePhysicsApi {

    /** World-space center of all assembled bodies at the last server physics step. */
    @JvmStatic
    fun centerOfMass(entity: Entity): Vec3? = VehiclePhysics.readyBody(entity)?.assemblyCenter

    /** 查询指定实体是否已被物理系统接管（含创建中与就绪态）。 */
    @JvmStatic
    fun isManaged(entity: Entity): Boolean = VehiclePhysics.isManaged(entity)

    /** 查询指定实体是否已成功装配物理体并处于原生仿真中。 */
    @JvmStatic
    fun hasBody(entity: Entity): Boolean = VehiclePhysics.hasBody(entity)

    /** 查询指定载具当前是否满足物理系统准入条件。 */
    @JvmStatic
    fun supportsPhysics(entity: Entity): Boolean = VehiclePhysics.supportsPhysics(entity)

    /** 解析指定载具的最终动力学模型。 */
    @JvmStatic
    fun resolveModel(vehicle: VehicleEntity): VehiclePhysicsModel? =
        VehiclePhysicsRegistry.resolveModel(
            vehicleId = VehicleData.getRegistryId(vehicle.type),
            data = vehicle.computed(),
            entity = vehicle,
        )

    /** 按 ID 与数据解析动力学模型。 */
    @JvmStatic
    @JvmOverloads
    fun resolveModel(vehicleId: String, data: DefaultVehicleData? = null): VehiclePhysicsModel? =
        VehiclePhysicsRegistry.resolveModel(vehicleId, data)

    /** 读取载具当前物理世界速度（m/s）；未接入物理返回 null。 */
    @JvmStatic
    fun getVelocityMps(entity: Entity): Vec3? = VehiclePhysics.currentVelocity(entity)

    /** 读取载具当前物理角速度（rad/s）；未接入物理返回 null。 */
    @JvmStatic
    fun getAngularVelocityRadPerS(entity: Entity): Vec3? = VehiclePhysics.currentAngularVelocity(entity)

    /** 读取载具当前物理世界姿态四元数；未接入物理返回 null。 */
    @JvmStatic
    fun getRotation(entity: Entity): Quaternionf? = VehiclePhysics.currentRotation(entity)

    /** 读取载具当前是否处于物理接地/接触支撑状态。 */
    @JvmStatic
    fun isGrounded(entity: Entity): Boolean = VehiclePhysics.isGrounded(entity)

    /** 读取沿载具前向投影的展示速度（km/h）；未就绪返回 NaN。 */
    @JvmStatic
    fun getDisplayKmh(entity: Entity): Double = VehiclePhysics.displayKmh(entity)

    /** 读取渲染插值用的平滑世界坐标（与客户端 `GeoVehicleRenderer` 同源）。 */
    @JvmStatic
    fun getInterpolatedWorldPosition(entity: Entity, partialTick: Float): Vec3 =
        VehiclePhysics.interpolatedWorldPosition(entity, partialTick)

    /** 读取载具最新物理渲染状态（悬挂行程、车轮转速/转角、履带段位、炮塔与炮管状态）。 */
    @JvmStatic
    fun getRenderState(entity: Entity): VehiclePhysicsRenderState = VehiclePhysics.renderState(entity)

    /** 读取地面载具当前发动机负载（0..1）。 */
    @JvmStatic
    fun getEngineLoad(entity: Entity): Float = VehiclePhysics.renderState(entity).engineLoad

    /** 读取地面载具当前发动机运转强度（0..1，不代表实际转速）。 */
    @JvmStatic
    fun getEngineRev(entity: Entity): Float = VehiclePhysics.renderState(entity).engineRev

    /** 查询该载具是否锁定为不可调整的硬性悬挂。 */
    @JvmStatic
    fun isRigidSuspension(vehicle: VehicleEntity): Boolean {
        val data = vehicle.computed()
        return data.physics.rigidSuspension ||
            data.engineType == EngineType.WHEELCHAIR
    }

    /** 读取载具炮塔/炮管的权威物理姿态状态（含主炮后座位移）。 */
    @JvmStatic
    @JvmOverloads
    fun getArticulationState(entity: Entity, partialTick: Float = 1f): ArticulationRenderState? =
        VehiclePhysics.articulationState(entity, partialTick)

    /** 读取履带载具最近一次发布的驱动指令。 */
    @JvmStatic
    fun getTrackedDriveCommand(entity: Entity): TrackedDriveCommand? = VehiclePhysics.driveCommand(entity)

    /**
     * 在服务端向载具施加一次真实线冲量（N·s）。
     * @param worldPoint 可选世界空间作用点；传 null 时作用于质心（纯平移无力矩）。
     */
    @JvmStatic
    @JvmOverloads
    fun applyImpulse(entity: Entity, impulse: Vec3, worldPoint: Vec3? = null) {
        VehiclePhysics.impulse(entity, impulse, worldPoint)
    }

    /** 在服务端向载具施加角速度增量（rad/s）。 */
    @JvmStatic
    fun applyAngularImpulse(entity: Entity, deltaAngularVelocity: Vec3) {
        VehiclePhysics.angularImpulse(entity, deltaAngularVelocity)
    }

    /** 在服务端向载具施加由指定爆炸中心产生的物理冲击波冲量。 */
    @JvmStatic
    fun applyExplosionImpulse(entity: Entity, center: Vec3, strength: Double) {
        VehiclePhysics.explosion(entity, center, strength)
    }

    /** 在服务端按炮口位置、射击方向与后坐力大小向载具施加物理后坐力（含多体炮管驻退联动）。 */
    @JvmStatic
    @JvmOverloads
    fun applyRecoil(
        entity: Entity,
        direction: Vec3,
        force: Double,
        muzzleWorldPos: Vec3? = null,
        strokeBarrelSlide: Boolean = false,
    ) {
        VehiclePhysics.applyExternalRecoil(entity, direction, force, muzzleWorldPos, strokeBarrelSlide)
    }

    /** 供附属模组复用预封装弹道物理公式：按武器弹道参数与精简系数直接计算单发物理后坐冲量（N·s）。 */
    @JvmStatic
    @JvmOverloads
    fun computeWeaponRecoilImpulseNs(
        weapon: WeaponBallisticsInput,
        vehicleRecoilFactor: Double = 1.0,
        slideRecoilFactor: Double? = null,
    ): Double = WeaponRecoilFormula.computeShotImpulseNs(
        weapon = weapon,
        vehicleRecoilFactor = vehicleRecoilFactor,
        slideRecoilFactor = slideRecoilFactor,
    )

    /** 整车质量与返回的后坐质量均以吨计，行程用米，力用牛顿。 */
    @JvmStatic
    @JvmOverloads
    fun deriveBarrelRecoil(
        vehicleMassTonnes: Double,
        recoilFactor: Double = 1.0,
        returnSpeedFactor: Double = 1.0,
        maxStrokeM: Double? = null,
    ): DerivedBarrelRecoil = WeaponRecoilFormula.deriveBarrelRecoil(
        vehicleMassTonnes = vehicleMassTonnes,
        recoilFactor = recoilFactor,
        returnSpeedFactor = returnSpeedFactor,
        maxStrokeM = maxStrokeM,
    )

    /** 清理已缓存的航空物理规格（附属模组动态重载或替换资源后可调用）。 */
    @JvmStatic
    @JvmOverloads
    fun invalidateCaches(vehicleId: String? = null) {
        AirVehicleSpecResolver.invalidate(vehicleId)
    }
}
