package com.atsuishio.superbwarfare.client.map

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.Mod.Companion.loc
import com.atsuishio.superbwarfare.tools.mc
import com.mojang.blaze3d.platform.NativeImage
import net.minecraft.client.renderer.texture.DynamicTexture
import net.minecraft.resources.ResourceLocation
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** All images and textures belong to the client thread. Each LOD retains its own
 * pixels, so zooming out never requires keeping every source tile resident. */
internal class TacticalMapTiles {
    data class Key(val factor: Int, val rx: Int, val rz: Int) {
        fun location() = if (factor == 1) loc("map_tile_${rx}_${rz}") else loc("map_lod_${factor}_${rx}_${rz}")
    }

    private class Tile(val key: Key) {
        var cursor = 0
        private var remaining: Iterator<Long>? = null
        var image: NativeImage? = null
        var texture: DynamicTexture? = null
        var dirty = false

        fun restore(chunks: Map<Long, ByteArray>, deadline: Long): Boolean {
            if (chunks.isEmpty()) {
                remaining = null
                return true
            }
            // Snapshot keys only. Between ticks live updates may replace values or add keys.
            val keys = remaining ?: chunks.keys.toList().iterator()
            while (keys.hasNext()) {
                if (System.nanoTime() >= deadline) {
                    remaining = keys
                    return false
                }
                val key = keys.next()
                chunks[key]?.let { patch(key, it) }
            }
            remaining = null
            return true
        }

        fun patch(chunk: Long, raw: ByteArray) {
            val factor = key.factor
            // Same nearest-neighbour sampling as the old 128² LOD, expanded 2x.
            val step = if (factor == 1) 1 else 2 * factor
            val x0 = (chunk shr 32).toInt() * 16 - key.rx * factor * 256
            val z0 = chunk.toInt() * 16 - key.rz * factor * 256
            val startX = Math.floorMod(factor / 2 - x0, step)
            val startZ = Math.floorMod(factor / 2 - z0, step)
            if (startX >= 16 || startZ >= 16) return
            val target = image ?: NativeImage(256, 256, true).also { image = it }
            val pixels = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
            for (z in startZ until 16 step step) {
                val py = (z0 + z) / factor
                for (x in startX until 16 step step) {
                    val px = (x0 + x) / factor
                    val color = pixels.getInt((z * 16 + x) * 4)
                    target.setPixelRGBA(px, py, color)
                    if (factor > 1) {
                        target.setPixelRGBA(px + 1, py, color)
                        target.setPixelRGBA(px, py + 1, color)
                        target.setPixelRGBA(px + 1, py + 1, color)
                    }
                }
            }
            dirty = true
        }

        fun upload() {
            val existing = texture
            if (existing == null) {
                val created = DynamicTexture(image ?: return)
                mc.textureManager.register(key.location(), created)
                texture = created
            } else existing.upload()
            dirty = false
        }

        fun release() {
            try {
                if (texture == null) image?.close() else mc.textureManager.release(key.location())
            } catch (e: Exception) {
                Mod.LOGGER.warn("Cannot release tactical map texture {}", key, e)
            }
        }
    }

    private val tiles = LinkedHashMap<Key, Tile>(64, 0.75f, true)
    var visible = emptyList<Key>()

    fun texture(key: Key): ResourceLocation? = if (tiles[key]?.texture != null) key.location() else null

    fun changed(key: Long, data: ByteArray) {
        val pos = RegionPos.of(key)
        var factor = 1
        while (factor <= 64) {
            tiles[Key(factor, Math.floorDiv(pos.rx, factor), Math.floorDiv(pos.rz, factor))]?.patch(key, data)
            factor *= 2
        }
    }

    /** Null means the worker is still reading. An empty map is an unexplored tile. */
    fun advance(deadline: Long, source: (RegionPos) -> Map<Long, ByteArray>?) {
        var uploads = 0
        var scans = 0
        for (key in visible) {
            if (System.nanoTime() >= deadline) break
            val tile = tiles.getOrPut(key) { Tile(key) }
            val factor = key.factor
            while (tile.cursor < factor * factor && scans++ < 512 && System.nanoTime() < deadline) {
                val pos = RegionPos(key.rx * factor + tile.cursor % factor, key.rz * factor + tile.cursor / factor)
                val chunks = source(pos) ?: break
                if (!tile.restore(chunks, deadline)) break
                tile.cursor++
            }
            if (tile.dirty && uploads < 2 && System.nanoTime() < deadline) {
                tile.upload()
                uploads++
            }
        }
        // Allow the whole viewport plus a small panning margin, including on wide screens.
        while (tiles.size > maxOf(64, visible.size + 8)) {
            val oldest = tiles.keys.first()
            tiles.remove(oldest)?.release()
        }
    }

    fun clear() {
        tiles.values.forEach { it.release() }
        tiles.clear()
        visible = emptyList()
    }
}
