package com.atsuishio.superbwarfare.resource.model

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.resource.vehicle.DefaultVehicleResource
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.serialization.json.Json
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.packs.PackType
import net.minecraft.server.packs.resources.MultiPackResourceManager
import net.minecraft.server.packs.resources.ResourceManager
import net.minecraft.server.packs.resources.SimplePreparableReloadListener
import net.minecraft.util.profiling.ProfilerFiller
import net.minecraftforge.event.AddReloadListenerEvent
import net.minecraftforge.event.server.ServerAboutToStartEvent
import net.minecraftforge.event.server.ServerStoppedEvent
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.ModList
import java.io.Reader
import java.nio.charset.StandardCharsets
import java.nio.file.Files

/**
 * Server-only model source cache; never consults Minecraft's client resource manager or client caches.
 *
 * Paths are literal resource paths, e.g. `superbwarfare:models/bedrock/vehicle/m_1a_2.geo.json`.
 * A server data pack may override that asset at the same relative path under `data/<namespace>/`.
 * Manifests live at `assets/<namespace>/sbw/vehicles/<vehicle-path>.json`; a same-path data
 * document only overrides one if it contains resource fields (not just gameplay VehicleData).
 * Both successful and failed lookups expire together with [generation]. Consumers must likewise
 * discard their derived skeleton/pose caches when the generation changes.
 *
 * Keep the complete JSON skeleton: no static/empty bone is collapsed, including attachment markers.
 * Do not use SBM's BakedBedrockModel here: its static initializer calls the client-only
 * LightTexture.pack, despite the class living in a common package. The server runtime consumes
 * these raw documents instead; no SBM Gson singleton or renderer is initialized.
 */
object ServerVehicleModelResources {
    /** Treat these cached documents as read-only; derived per-entity poses must be separate. */
    data class LoadedModel(val geometry: JsonObject, val animation: JsonObject?, val renderScale: Float = 1f)

    private data class Key(val model: ResourceLocation, val animation: ResourceLocation?, val renderScale: Float)

    private val cache = hashMapOf<Key, LoadedModel?>()
    private val vehicleCache = hashMapOf<ResourceLocation, LoadedModel?>()
    private val manifestJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
        serializersModule = com.atsuishio.superbwarfare.serialization.serializersModule
    }
    private var resourceManager: ResourceManager? = null
    // Borrows the selected server packs. Never close this view: the server owns the shared packs.
    private var assetManager: ResourceManager? = null

    @Volatile
    @JvmStatic
    var generation: Long = 0
        private set

    /** Resolve the resource manifest without consulting the client-only VEHICLE_RESOURCE registry. */
    @JvmStatic
    @Synchronized
    fun get(vehicleId: ResourceLocation): LoadedModel? {
        val manager = resourceManager ?: return null
        if (vehicleCache.containsKey(vehicleId)) return vehicleCache[vehicleId]
        val loaded = try {
            val path = ResourceLocation(vehicleId.namespace, "sbw/vehicles/${vehicleId.path}.json")
            // The same data path normally contains gameplay VehicleData, not a resource manifest.
            // Only accept it as a manifest override when it actually defines resource fields.
            val document = readDocument(manager, path) { it.has("Models") || it.has("Model") || it.has("Animation") }
            if (document == null) {
                Mod.LOGGER.warn("Server vehicle resource manifest not found: {}", vehicleId)
                null
            } else {
                val resource = manifestJson.decodeFromString(DefaultVehicleResource.serializer(), document.toString())
                resource.setId(vehicleId.toString())
                get(resource)
            }
        } catch (e: Exception) {
            Mod.LOGGER.error("Failed to load server vehicle resource manifest {}", vehicleId, e)
            null
        }
        vehicleCache[vehicleId] = loaded
        return loaded
    }

    /** Only use from logical-server code. Returns null before server resources are available. */
    @JvmStatic
    @Synchronized
    fun get(resource: DefaultVehicleResource): LoadedModel? {
        val manager = resourceManager ?: return null
        val modelPath = resource.getModels().firstOrNull { !it.isLOD() }?.model ?: return null
        val key = Key(modelPath, resource.animation, resource.renderScale)
        if (cache.containsKey(key)) return cache[key]

        val loaded = try {
            val geometry = readDocument(manager, modelPath)
            if (geometry == null) {
                Mod.LOGGER.warn("Server vehicle model not found or invalid: {}", modelPath)
                null
            } else {
                val animation = key.animation?.let { path ->
                    readDocument(manager, path).also {
                        if (it == null) Mod.LOGGER.warn("Server vehicle animation not found or invalid: {}", path)
                    }
                }
                LoadedModel(geometry, animation, resource.renderScale)
            }
        } catch (e: Exception) {
            Mod.LOGGER.error("Failed to load server vehicle model {}", modelPath, e)
            null
        }
        cache[key] = loaded
        return loaded
    }

    /** An invalid override is logged, then falls back to the packaged asset of the exact same path. */
    private fun readDocument(
        manager: ResourceManager,
        path: ResourceLocation,
        accepts: (JsonObject) -> Boolean = { true }
    ): JsonObject? {
        // Highest priority: data/<namespace>/<literal-path>, then assets in the selected packs.
        for (source in listOfNotNull(manager, assetManager)) {
            try {
                val resource = source.getResource(path)
                if (resource.isPresent) {
                    val document = resource.get().openAsReader().use(::parseDocument)
                    if (accepts(document)) return document
                }
            } catch (e: Exception) {
                Mod.LOGGER.error("Failed to read server pack model/animation {}; trying next source", path, e)
            }
        }

        // Read assets directly from mod files: server ResourceManager only exposes SERVER_DATA.
        // Search all files since a mod may supply resources for another namespace.
        for (info in ModList.get().modFiles.asReversed()) {
            try {
                val asset = info.file.findResource("assets", path.namespace, path.path)
                if (!Files.isRegularFile(asset)) continue
                val document = Files.newBufferedReader(asset, StandardCharsets.UTF_8).use(::parseDocument)
                if (accepts(document)) return document
            } catch (e: Exception) {
                Mod.LOGGER.error("Failed to read packaged server model/animation {} from {}", path, info.file.fileName, e)
            }
        }
        return null
    }

    private fun parseDocument(reader: Reader): JsonObject {
        val json = JsonParser.parseReader(reader)
        require(json.isJsonObject) { "Bedrock document must be a JSON object" }
        return json.asJsonObject
    }

    @Synchronized
    internal fun install(manager: ResourceManager) {
        resourceManager = manager
        assetManager = try {
            manager.listPacks().use { packs -> MultiPackResourceManager(PackType.CLIENT_RESOURCES, packs.toList()) }
        } catch (e: Exception) {
            Mod.LOGGER.error("Failed to create server pack asset view; using packaged assets", e)
            null
        }
        invalidate()
    }

    @Synchronized
    internal fun invalidate() {
        cache.clear()
        vehicleCache.clear()
        generation++
    }

    @Synchronized
    internal fun stop() {
        resourceManager = null
        assetManager = null
        invalidate()
    }
}

/** Automatic Forge-bus lifecycle wiring, also active on an integrated logical server. */
@net.minecraftforge.fml.common.Mod.EventBusSubscriber(modid = Mod.MODID)
object ServerVehicleModelResourceEvents {
    @SubscribeEvent
    fun onAddReloadListeners(event: AddReloadListenerEvent) {
        event.addListener(object : SimplePreparableReloadListener<Unit>() {
            override fun prepare(manager: ResourceManager, profiler: ProfilerFiller) = Unit

            override fun apply(prepared: Unit, manager: ResourceManager, profiler: ProfilerFiller) {
                ServerVehicleModelResources.install(manager)
            }
        })
    }

    @SubscribeEvent
    fun onServerAboutToStart(event: ServerAboutToStartEvent) {
        // The initial resource reload may already have installed the manager; retain it.
        ServerVehicleModelResources.invalidate()
    }

    @SubscribeEvent
    fun onServerStopped(event: ServerStoppedEvent) {
        ServerVehicleModelResources.stop()
    }
}
