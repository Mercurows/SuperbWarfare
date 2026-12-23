package com.atsuishio.superbwarfare.physics.tracked

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.api.physics.VehiclePhysicsRegistry
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import net.minecraftforge.fml.ModList
import java.nio.charset.StandardCharsets
import java.nio.file.Files

/**
 * Read-only tracked definition loader retained for client model preparation
 * (wheel-reference and legacy track-band marker stripping).
 *
 * M0 removed the old compiled tracked runtime and its compiler. Definition
 * decoding stays pure and is still usable by datapack/resource reloads.
 *
 * MIGRATION-TODO(TRACK-01): add the new compiled/native topology here when B6
 * reintroduces tracked running gear. No runtime spec is produced in M0.
 */
object TrackedVehicleDefinitions {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** Unified vehicle data path, resolved in the id's namespace. */
    fun definitionPath(vehicleId: String): String {
        val namespace = vehicleId.substringBefore(':', Mod.MODID).ifBlank { Mod.MODID }
        val path = vehicleId.substringAfter(':')
        return "data/$namespace/sbw/vehicles/$path.json"
    }

    /** Bedrock model resource path derived from a tracked definition's `Model`. */
    fun modelPath(definition: TrackedVehicleDefinition): String {
        val id = definition.model
        val namespace = id.substringBefore(':', Mod.MODID).ifBlank { Mod.MODID }
        val path = id.substringAfter(':')
        return "assets/$namespace/$path"
    }

    /**
     * Extract [TrackedVehicleDefinition] from vehicle JSON text. Prefer the
     * `Physics.Tracked` node; also accept a standalone definition with `Model`.
     */
    fun decodeDefinition(jsonText: String): TrackedVehicleDefinition? {
        val root = json.parseToJsonElement(jsonText) as? JsonObject ?: return null
        val trackedNode = (root["Physics"] as? JsonObject)?.get("Tracked")
        if (trackedNode != null) {
            return json.decodeFromJsonElement(TrackedVehicleDefinition.serializer(), trackedNode)
        }
        if ("Model" in root) {
            return json.decodeFromJsonElement(TrackedVehicleDefinition.serializer(), root)
        }
        return null
    }

    /** Load an unparsed [TrackedVehicleDefinition] for client model reload/preparation. */
    fun loadDefinition(
        vehicleId: String,
        loader: (String) -> String? = ::resolveResource,
    ): TrackedVehicleDefinition? {
        if (loader === ::resolveResource) {
            VehiclePhysicsRegistry.vehicleData(vehicleId)?.let { return it.physics.tracked }
        }
        val text = loader(definitionPath(vehicleId)) ?: return null
        return runCatching { decodeDefinition(text) }.getOrNull()
    }

    /**
     * Cache invalidation hook for the public API/data reload. M0 has no compiled
     * tracked cache; kept so reload callers do not need a migration special case.
     */
    @Suppress("UNUSED_PARAMETER")
    fun invalidate(vehicleId: String? = null) = Unit

    /**
     * Multi-source resource read: class loader first, then loaded mod archives,
     * so addon resources in arbitrary namespaces can be inspected.
     */
    fun resolveResource(path: String): String? {
        val normalized = path.trimStart('/')
        TrackedVehicleDefinitions::class.java.classLoader.getResourceAsStream(normalized)?.use {
            return it.readBytes().toString(StandardCharsets.UTF_8)
        }
        val modList = runCatching { ModList.get() }.getOrNull() ?: return null
        val segments = normalized.split('/').filter { it.isNotEmpty() }.toTypedArray()
        if (segments.isEmpty()) return null
        for (info in modList.modFiles.asReversed()) {
            val resource = runCatching { info.file.findResource(*segments) }.getOrNull() ?: continue
            if (Files.isRegularFile(resource)) {
                return runCatching { Files.readString(resource, StandardCharsets.UTF_8) }.getOrNull()
            }
        }
        return null
    }
}
