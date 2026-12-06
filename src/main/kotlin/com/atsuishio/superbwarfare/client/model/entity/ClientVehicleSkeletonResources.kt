package com.atsuishio.superbwarfare.client.model.entity

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.resource.model.ServerVehicleModelResources.LoadedModel
import com.atsuishio.superbwarfare.resource.vehicle.DefaultVehicleResource
import com.atsuishio.superbwarfare.tools.mc
import com.google.gson.JsonParser
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.packs.resources.ResourceManager
import net.minecraft.server.packs.resources.ResourceManagerReloadListener
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.client.event.RegisterClientReloadListenersEvent
import net.minecraftforge.eventbus.api.SubscribeEvent

/** Separate source for client prediction; never shares the integrated server's resource cache. */
@net.minecraftforge.fml.common.Mod.EventBusSubscriber(modid = Mod.MODID, bus = net.minecraftforge.fml.common.Mod.EventBusSubscriber.Bus.MOD, value = [Dist.CLIENT])
object ClientVehicleSkeletonResources : ResourceManagerReloadListener {
    var generation = 0L
        private set
    private data class Key(val model: ResourceLocation, val animation: ResourceLocation?, val scale: Float)
    private val cache = hashMapOf<Key, LoadedModel?>()

    @SubscribeEvent
    fun register(event: RegisterClientReloadListenersEvent) = event.registerReloadListener(this)

    override fun onResourceManagerReload(manager: ResourceManager) {
        cache.clear()
        generation++
    }

    fun get(resource: DefaultVehicleResource): LoadedModel? {
        val model = resource.getModels().firstOrNull { !it.isLOD() }?.model ?: return null
        val key = Key(model, resource.animation, resource.renderScale)
        if (cache.containsKey(key)) return cache[key]
        val result = try {
            fun read(path: ResourceLocation) = mc.resourceManager.getResource(path).orElseThrow()
                .openAsReader().use { JsonParser.parseReader(it).asJsonObject }
            val geometry = read(model)
            val animation = resource.animation?.let { path ->
                try { read(path) } catch (e: Exception) {
                    Mod.LOGGER.warn("Failed to load client gameplay animation {}; using static skeleton", path, e)
                    null
                }
            }
            LoadedModel(geometry, animation, resource.renderScale)
        } catch (e: Exception) {
            Mod.LOGGER.warn("Failed to load client gameplay skeleton {}", model, e)
            null
        }
        cache[key] = result
        return result
    }
}
