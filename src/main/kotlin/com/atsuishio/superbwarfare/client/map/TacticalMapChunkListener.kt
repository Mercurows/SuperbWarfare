package com.atsuishio.superbwarfare.client.map

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.client.screens.TacticalMapScreen
import com.atsuishio.superbwarfare.config.server.MapConfig
import com.atsuishio.superbwarfare.tools.mc
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.world.level.chunk.LevelChunk
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.event.TickEvent
import net.minecraftforge.event.level.ChunkEvent
import net.minecraftforge.event.level.LevelEvent
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod.EventBusSubscriber

@EventBusSubscriber(value = [Dist.CLIENT])
object TacticalMapChunkListener {
    private var suspended = false

    fun isEnabled(): Boolean {
        return try {
            MapConfig.ENABLE_TACTICAL_MAP.get()
        } catch (_: Exception) {
            false
        }
    }

    @SubscribeEvent
    fun onChunkLoad(event: ChunkEvent.Load) {
        if (event.level !is ClientLevel) return
        val chunk = event.chunk
        if (chunk is LevelChunk) {
            TacticalMapCache.queueChunkUpdate(chunk)
        }
    }

    @SubscribeEvent
    fun onChunkUnload(event: ChunkEvent.Unload) {
        if (event.level is ClientLevel) TacticalMapCache.forget(event.chunk as? LevelChunk ?: return)
    }

    @SubscribeEvent
    fun onClientTick(event: TickEvent.ClientTickEvent) {
        if (event.phase != TickEvent.Phase.END) return
        val level = mc.level ?: return
        if (suspended) return
        if (!isEnabled()) return TacticalMapCache.clear()
        // A cache failure must not prevent joining a world. Invalid individual files
        // are isolated in TacticalMapIo, this is the last resort for the session.
        try {
            TacticalMapCache.tick(level, mc.screen is TacticalMapScreen)
        } catch (e: Exception) {
            suspended = true
            Mod.LOGGER.error("Suspending tactical map cache until the next world load", e)
            TacticalMapCache.clear()
        }
    }

    @SubscribeEvent
    fun onLevelUnload(event: LevelEvent.Unload) {
        TacticalMapCache.unload(event.level as? ClientLevel ?: return)
        suspended = false
    }
}
