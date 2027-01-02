package com.atsuishio.superbwarfare.client.map.context

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.client.map.TacticalMapCache
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import net.minecraft.client.Minecraft
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.*

@Serializable
internal data class MarkerRecord(
    val version: Int,
    val name: String,
    val x: Int,
    val y: Int,
    val z: Int,
    val colorIndex: Int,
    val connections: List<String>
) {
    companion object {
        fun decode(text: String): MarkerRecord {
            val raw = text.trim()
            // Legacy names can contain both pipes and braces. Only JSON ends with a closing brace.
            if (raw.startsWith('{') && raw.endsWith('}')) {
                return Json.decodeFromString<MarkerRecord>(raw).also { require(it.version == 2) }
            }
            val fields = raw.split('|')
            require(fields.size >= 5)
            // Old five-field records end in the numeric colour, newer ones in a UUID list or an empty field.
            val hasLinks = fields.last().toIntOrNull() == null
            val start = fields.size - if (hasLinks) 5 else 4
            require(start >= 1)
            return MarkerRecord(
                2, fields.take(start).joinToString("|"), fields[start].toInt(), fields[start + 1].toInt(),
                fields[start + 2].toInt(), fields[start + 3].toInt(),
                if (hasLinks) fields.last().split(',').filter { it.isNotEmpty() } else emptyList()
            )
        }
    }
}

object MarkerPersistence {
    private fun getMarkerDir(minecraft: Minecraft): File {
        val worldId = TacticalMapCache.getWorldIdentifier()
        val dim = (minecraft.level?.dimension()?.location()?.toString() ?: "unknown").replace(":", "_")
        return File(minecraft.gameDirectory, "superbwarfare/tactical_markers/$worldId/$dim")
    }

    fun loadMarkers(
        minecraft: Minecraft,
        markers: MutableList<MapMarker>,
        connections: MutableMap<UUID, MutableSet<UUID>>
    ) {
        val dir = getMarkerDir(minecraft)
        markers.clear()
        connections.clear()
        if (Files.notExists(dir.toPath())) return
        val files = dir.listFiles() ?: return Mod.LOGGER.warn("Cannot list tactical markers in {}", dir)
        for (file in files) {
            if (!file.isFile || file.extension != "txt") continue
            try {
                val id = UUID.fromString(file.nameWithoutExtension)
                val record = MarkerRecord.decode(file.readText())
                markers.add(MapMarker(id, record.name, record.x, record.y, record.z, record.colorIndex))
                for (link in record.connections) {
                    try {
                        val target = UUID.fromString(link)
                        connections.getOrPut(id) { mutableSetOf() }.add(target)
                    } catch (e: IllegalArgumentException) {
                        Mod.LOGGER.warn("Invalid marker link in {}", file, e)
                    }
                }
            } catch (e: Exception) {
                Mod.LOGGER.warn("Cannot load tactical marker {}", file, e)
            }
        }
    }

    fun saveMarker(minecraft: Minecraft, marker: MapMarker, connections: Map<UUID, Set<UUID>>) {
        val file = File(getMarkerDir(minecraft), "${marker.id}.txt")
        try {
            val record = MarkerRecord(2, marker.name, marker.x, marker.y, marker.z, marker.colorIndex,
                connections[marker.id].orEmpty().map { it.toString() })
            writeMarker(file, record)
        } catch (e: Exception) {
            Mod.LOGGER.warn("Cannot save tactical marker {}", file, e)
        }
    }

    internal fun writeMarker(file: File, record: MarkerRecord) {
        val target = file.toPath()
        val directory = Files.createDirectories(target.parent)
        val tmp = Files.createTempFile(directory, "marker_", ".tmp")
        try {
            Files.writeString(tmp, Json.encodeToString(record))
            val saved = Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            if (!Files.exists(saved)) throw java.io.IOException("Cannot verify saved marker $saved")
        } finally {
            Files.deleteIfExists(tmp)
        }
    }

    fun deleteMarkerFile(minecraft: Minecraft, marker: MapMarker) {
        val file = File(getMarkerDir(minecraft), "${marker.id}.txt")
        try {
            Files.deleteIfExists(file.toPath())
        } catch (e: Exception) {
            Mod.LOGGER.warn("Cannot delete tactical marker {}", file, e)
        }
    }
}
