package com.atsuishio.superbwarfare.physics

/** 兼容入口，实际注册与分派已迁移至 [VehiclePhysicsAllowlist]。 */
internal object GroundVehicleAllowlist {
    fun contains(id: String): Boolean = VehiclePhysicsAllowlist.contains(id)

    fun isGround(id: String): Boolean = VehiclePhysicsAllowlist.isGroundRegistered(id)

    fun isAir(id: String): Boolean = VehiclePhysicsAllowlist.isAirRegistered(id)

    fun modelOf(id: String): VehiclePhysicsAllowlist.Model = VehiclePhysicsAllowlist.modelOf(id)

    fun enabledIds(): Set<String> = VehiclePhysicsAllowlist.enabledIds()
}
