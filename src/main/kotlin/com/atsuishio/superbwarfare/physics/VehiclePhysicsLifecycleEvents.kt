package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.Mod
import net.minecraft.world.level.Level
import net.minecraftforge.event.level.LevelEvent
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod as ForgeMod

/**
 * 维度卸载时的物理会话兜底清理。
 * 单个载具实体的销毁、区块卸载与客户端取消追踪已由 [com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity.remove]
 * 与 [com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity.onRemovedFromWorld] 直接处理，无需订阅全局实体离开事件。
 */
@ForgeMod.EventBusSubscriber(modid = Mod.MODID, bus = ForgeMod.EventBusSubscriber.Bus.FORGE)
object VehiclePhysicsLifecycleEvents {
    @SubscribeEvent
    fun onLevelUnload(event: LevelEvent.Unload) {
        (event.level as? Level)?.let(VehiclePhysics::closeVehicles)
    }
}
