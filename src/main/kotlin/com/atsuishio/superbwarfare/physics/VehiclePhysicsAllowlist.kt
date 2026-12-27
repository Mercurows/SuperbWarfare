package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.api.physics.VehiclePhysicsModel
import com.atsuishio.superbwarfare.api.physics.VehiclePhysicsRegistry
import com.atsuishio.superbwarfare.data.vehicle.DefaultVehicleData
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity

/**
 * 载具物理准入与动力学模型查询入口（底层统一委托至公开可扩展的 [VehiclePhysicsRegistry]）。
 *
 * 附属模组无需修改本文件，直接通过载具 JSON（`EngineType` / `Physics.Model`）或
 * [VehiclePhysicsRegistry] / `RegisterVehiclePhysicsEvent` 即可接入全部多体物理模型。
 */
object VehiclePhysicsAllowlist {

    /** 兼容别名，指向公开枚举 [VehiclePhysicsModel]。 */
    object Model {
        val WHEEL_JOINT = VehiclePhysicsModel.WHEEL_JOINT
        val TRACK_RUN = VehiclePhysicsModel.TRACK_RUN
        val HELICOPTER_MULTIBODY = VehiclePhysicsModel.HELICOPTER_MULTIBODY
        val FIXED_WING_MULTIBODY = VehiclePhysicsModel.FIXED_WING_MULTIBODY
        val DRONE_MULTIBODY = VehiclePhysicsModel.DRONE_MULTIBODY
        val AIRSHIP_MULTIBODY = VehiclePhysicsModel.AIRSHIP_MULTIBODY
        val SHIP_MULTIBODY = VehiclePhysicsModel.SHIP_MULTIBODY
        val STATIC_TURRET = VehiclePhysicsModel.STATIC_TURRET
        val NONE = VehiclePhysicsModel.NONE
    }

    @JvmOverloads
    fun resolve(
        id: String,
        data: DefaultVehicleData? = null,
        entity: VehicleEntity? = null,
    ): VehiclePhysicsModel? = VehiclePhysicsRegistry.resolveModel(id, data, entity)

    @JvmOverloads
    fun contains(id: String, data: DefaultVehicleData? = null): Boolean =
        resolve(id, data)?.isEnabled == true

    @JvmOverloads
    fun modelOf(id: String, data: DefaultVehicleData? = null, entity: VehicleEntity? = null): VehiclePhysicsModel =
        resolve(id, data, entity) ?: VehiclePhysicsModel.NONE

    fun isGroundModel(model: VehiclePhysicsModel): Boolean = model.isGround

    fun isAirModel(model: VehiclePhysicsModel): Boolean = model.isAir

    fun isShipModel(model: VehiclePhysicsModel): Boolean = model.isShip

    fun isStaticTurretModel(model: VehiclePhysicsModel): Boolean = model.isStaticTurret

    @JvmOverloads
    fun isGroundRegistered(id: String, data: DefaultVehicleData? = null, entity: VehicleEntity? = null): Boolean =
        resolve(id, data, entity)?.isGround == true

    @JvmOverloads
    fun isAirRegistered(id: String, data: DefaultVehicleData? = null, entity: VehicleEntity? = null): Boolean =
        resolve(id, data, entity)?.isAir == true

    @JvmOverloads
    fun isShipRegistered(id: String, data: DefaultVehicleData? = null, entity: VehicleEntity? = null): Boolean =
        resolve(id, data, entity)?.isShip == true

    @JvmOverloads
    fun isStaticTurretRegistered(id: String, data: DefaultVehicleData? = null, entity: VehicleEntity? = null): Boolean =
        resolve(id, data, entity)?.isStaticTurret == true

    fun enabledIds(): Set<String> = VehiclePhysicsRegistry.enabledIds()
}
