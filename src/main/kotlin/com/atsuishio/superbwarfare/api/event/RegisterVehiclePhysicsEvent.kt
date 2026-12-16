package com.atsuishio.superbwarfare.api.event

import com.atsuishio.superbwarfare.api.physics.VehiclePhysicsModel
import com.atsuishio.superbwarfare.api.physics.VehiclePhysicsRegistry
import com.atsuishio.superbwarfare.data.vehicle.DefaultVehicleData
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.EntityType
import net.minecraftforge.eventbus.api.Event
import net.minecraftforge.fml.event.IModBusEvent
import net.minecraftforge.registries.RegistryObject
import org.jetbrains.annotations.ApiStatus
import java.util.function.BiFunction
import java.util.function.BiPredicate

/**
 * 在 MOD 事件总线的 CommonSetup 阶段触发，供附属模组声明式注册自定义载具物理模型、
 * 模型解析器或物理准入谓词。
 *
 * 附属模组在自己的 MOD 事件总线上监听。Forge 在并行初始化结束后按模组加载顺序广播。
 */
@ApiStatus.AvailableSince("0.8.10")
class RegisterVehiclePhysicsEvent : Event(), IModBusEvent {

    fun register(vehicleId: String, model: VehiclePhysicsModel) {
        VehiclePhysicsRegistry.register(vehicleId, model)
    }

    fun register(id: ResourceLocation, model: VehiclePhysicsModel) {
        VehiclePhysicsRegistry.register(id, model)
    }

    fun <T : VehicleEntity> register(type: EntityType<T>, model: VehiclePhysicsModel) {
        VehiclePhysicsRegistry.register(type, model)
    }

    fun <T : VehicleEntity> register(type: RegistryObject<EntityType<T>>, model: VehiclePhysicsModel) {
        VehiclePhysicsRegistry.register(type.get(), model)
    }

    fun disable(vehicleId: String) {
        VehiclePhysicsRegistry.disable(vehicleId)
    }

    fun registerModelResolver(resolver: BiFunction<String, DefaultVehicleData?, VehiclePhysicsModel?>) {
        VehiclePhysicsRegistry.registerModelResolver(resolver)
    }

    fun registerAdmissionPredicate(predicate: BiPredicate<VehicleEntity, DefaultVehicleData>) {
        VehiclePhysicsRegistry.registerAdmissionPredicate(predicate)
    }
}
