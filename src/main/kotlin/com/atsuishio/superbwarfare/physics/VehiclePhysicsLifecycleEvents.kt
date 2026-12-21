package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.Mod
import net.minecraftforge.event.entity.EntityLeaveLevelEvent
import net.minecraftforge.event.level.LevelEvent
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod as ForgeMod

/**
 * 原生根刚体的生命周期桥接。[VehicleEntity.remove] 是显式移除时的即时摘除点；
 * 该 Forge 监听器还覆盖区块卸载，以及任何绕过实体重写方法的移除路径。
 */
@ForgeMod.EventBusSubscriber(modid = Mod.MODID, bus = ForgeMod.EventBusSubscriber.Bus.FORGE)
object VehiclePhysicsLifecycleEvents {
    @SubscribeEvent
    fun onEntityLeave(event: EntityLeaveLevelEvent) {
        VehiclePhysics.releaseEntity(event.entity)
    }

    @SubscribeEvent
    fun onLevelUnload(event: LevelEvent.Unload) {
        (event.level as? net.minecraft.world.level.Level)?.let(VehiclePhysics::closeVehiclesNow)
    }
}
