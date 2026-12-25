package com.atsuishio.superbwarfare.client

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.client.particle.ClientGroundDust
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import net.minecraft.client.Minecraft
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.event.TickEvent
import net.minecraftforge.eventbus.api.EventPriority
import net.minecraftforge.eventbus.api.SubscribeEvent

/** Advance before entity ticks so seats and models consume the same tick pair. */
@net.minecraftforge.fml.common.Mod.EventBusSubscriber(modid = Mod.MODID, value = [Dist.CLIENT])
object VehiclePresentationTick {
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    fun advance(event: TickEvent.ClientTickEvent) {
        if (event.phase != TickEvent.Phase.START) return
        val minecraft = Minecraft.getInstance()
        if (minecraft.level != null && !minecraft.isPaused) {
            VehiclePhysics.advancePresentation()
            ClientGroundDust.tick(minecraft)
        }
    }
}
