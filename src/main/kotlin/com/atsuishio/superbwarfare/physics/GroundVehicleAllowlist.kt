package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.api.physics.VehiclePhysicsModel
import com.atsuishio.superbwarfare.data.vehicle.DefaultVehicleData
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity

/** 兼容入口，实际注册与分派已迁移至 [com.atsuishio.superbwarfare.api.physics.VehiclePhysicsRegistry]。 */
object GroundVehicleAllowlist {
    @JvmOverloads
    fun contains(id: String, data: DefaultVehicleData? = null): Boolean = VehiclePhysicsAllowlist.contains(id, data)

    @JvmOverloads
    fun isGround(id: String, data: DefaultVehicleData? = null, entity: VehicleEntity? = null): Boolean =
        VehiclePhysicsAllowlist.isGroundRegistered(id, data, entity)

    @JvmOverloads
    fun isAir(id: String, data: DefaultVehicleData? = null, entity: VehicleEntity? = null): Boolean =
        VehiclePhysicsAllowlist.isAirRegistered(id, data, entity)

    @JvmOverloads
    fun modelOf(id: String, data: DefaultVehicleData? = null, entity: VehicleEntity? = null): VehiclePhysicsModel =
        VehiclePhysicsAllowlist.modelOf(id, data, entity)

    fun enabledIds(): Set<String> = VehiclePhysicsAllowlist.enabledIds()
}
