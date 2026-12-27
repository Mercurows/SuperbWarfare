package com.atsuishio.superbwarfare.client

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import net.minecraft.client.Minecraft
import net.neoforged.api.distmarker.Dist
import net.neoforged.neoforge.client.event.ClientTickEvent
import net.neoforged.bus.api.EventPriority
import net.neoforged.bus.api.SubscribeEvent

/** Advance before entity ticks so seats and models consume the same tick pair. */
@net.neoforged.fml.common.EventBusSubscriber(modid = Mod.MODID, value = [Dist.CLIENT])
object VehiclePresentationTick {
    private var renderFrameCounter: Long = 0L
    private var lastAdvancedRenderFrame: Long = Long.MIN_VALUE

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    fun onRenderTick(event: net.neoforged.neoforge.client.event.RenderFrameEvent.Pre) {
        renderFrameCounter++
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    fun advance(event: ClientTickEvent.Pre) {
        val minecraft = Minecraft.getInstance()
        val level = minecraft.level ?: return
        if (minecraft.isPaused) {
            VehiclePhysics.drainInboundSnapshots()
            return
        }
        // 单一渲染帧内因上一帧渲染耗时较长而连续补跑的第 2..N 个 catch-up tick：
        // 先即时消费 Netty 线程新到快照，若仍触及最新快照边界则不计入虚假网络饥饿惩罚。
        val sameFrameCatchUp = lastAdvancedRenderFrame == renderFrameCounter
        lastAdvancedRenderFrame = renderFrameCounter
        VehiclePhysics.advancePresentation(level, allowStarvePenalty = !sameFrameCatchUp)
    }
}
