package com.atsuishio.superbwarfare.client

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.client.particle.ClientGroundDust
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import net.minecraft.client.Minecraft
import net.neoforged.api.distmarker.Dist
import net.neoforged.neoforge.client.event.ClientTickEvent
import net.neoforged.bus.api.EventPriority
import net.neoforged.bus.api.SubscribeEvent

/** Advance before entity ticks so seats and models consume the same tick pair. */
@net.neoforged.fml.common.EventBusSubscriber(modid = Mod.MODID, value = [Dist.CLIENT])
object VehiclePresentationTick {
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    fun advance(event: ClientTickEvent.Pre) {
        val minecraft = Minecraft.getInstance()
        if (minecraft.level != null && !minecraft.isPaused) {
            VehiclePhysics.advancePresentation()
            ClientGroundDust.tick(minecraft)
        }
    }
}
