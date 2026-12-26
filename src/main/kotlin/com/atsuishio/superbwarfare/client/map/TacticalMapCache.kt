package com.atsuishio.superbwarfare.client.map

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.client.map.TacticalMapTiles.Key
import com.atsuishio.superbwarfare.tools.mc
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.resources.ResourceLocation
import net.minecraft.tags.FluidTags
import net.minecraft.world.level.BlockGetter
import net.minecraft.world.level.chunk.LevelChunk
import net.minecraft.world.level.levelgen.Heightmap
import net.minecraft.world.level.material.MapColor
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.api.distmarker.OnlyIn
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

@OnlyIn(Dist.CLIENT)
object TacticalMapCache {
    const val TILE_SIZE = 256
    private val BRIGHTNESS_MODIFIERS = intArrayOf(180, 220, 255, 135)
    private val tiles = TacticalMapTiles()
    private var session: Session? = null

    private class Region {
        val chunks = hashMapOf<Long, ByteArray>()
        var restored = false
    }

    private class Session(val level: ClientLevel, val io: TacticalMapIo) {
        val queued = linkedSetOf<Long>()
        val changed = linkedSetOf<Long>()
        val regions = LinkedHashMap<RegionPos, Region>(128, 0.75f, true)
        private var scan = 0
        private var ticks = 0

        fun discover(cx: Int, cz: Int, radius: Int) {
            val width = radius * 2 + 1
            val initial = ticks++ * 32L < width * width
            val count = if (initial) 32 else if (ticks % 5 == 0) 4 else 0
            repeat(count) {
                if (scan >= width * width) scan = 0
                val key = spiralKey(cx, cz, scan++)
                if (!initial || regions[RegionPos.of(key)]?.chunks?.containsKey(key) != true) queued.add(key)
            }
        }

        fun source(pos: RegionPos): Map<Long, ByteArray>? {
            val region = regions[pos]
            if (region?.restored == true) return region.chunks
            if (!io.ready) return null
            if (!io.exists(pos)) return region?.chunks ?: emptyMap()
            io.request(pos)
            return null
        }

        fun receive(deadline: Long) {
            while (System.nanoTime() < deadline) {
                val (pos, data) = io.poll() ?: return
                val region = regions.getOrPut(pos) { Region() }
                // Live snapshots, including edits made during an outstanding read, always win.
                data.forEach { (key, raw) -> region.chunks.putIfAbsent(key, raw) }
                region.restored = true
            }
        }

        fun trim() {
            if (regions.size <= 128) return
            val iterator = regions.entries.iterator()
            while (regions.size > 128 && iterator.hasNext()) {
                val pos = iterator.next().key
                if (!io.busy(pos)) iterator.remove()
            }
        }
    }

    // Resolve the world identifier only once the client has an active player.
    // LevelEvent.Load may still refer to the previous server, or to no server at all.
    private fun start(level: ClientLevel): Session? {
        clear()
        val worldId = getWorldIdentifier()
        if (worldId == "unknown") return null
        val dim = level.dimension().location().toString().replace(':', '_')
        val dir = File(mc.gameDirectory, "superbwarfare/tactical_map_cache/$worldId/$dim")
        return Session(level, TacticalMapIo(TacticalMapStore(dir))).also { session = it }
    }

    fun clear() {
        val previous = session
        session = null
        try {
            previous?.io?.close()
        } catch (e: Exception) {
            Mod.LOGGER.warn("Cannot finish tactical map writes", e)
        }
        tiles.clear()
    }

    fun unload(level: ClientLevel) {
        if (session?.level === level) clear()
    }

    fun flushPendingDiskWrites() {
        session?.io?.flush(force = true)
    }

    fun queueChunkUpdate(chunk: LevelChunk) {
        val state = session ?: return
        if (state.level === chunk.level && mc.isSameThread) state.queued.add(chunkPosKey(chunk.pos.x, chunk.pos.z))
    }

    fun forget(chunk: LevelChunk) {
        val state = session ?: return
        if (state.level !== chunk.level || !mc.isSameThread) return
        val key = chunkPosKey(chunk.pos.x, chunk.pos.z)
        state.queued.remove(key)
        state.changed.remove(key)
    }

    @JvmStatic
    fun blockChanged(level: BlockGetter, pos: BlockPos) {
        val state = session ?: return
        if (state.level === level && mc.isSameThread) state.changed.add(chunkPosKey(pos.x shr 4, pos.z shr 4))
    }

    fun tick(level: ClientLevel, open: Boolean) {
        val player = mc.player ?: return
        if (player.level() !== level) return
        val state = session?.takeIf { it.level === level } ?: start(level) ?: return
        val now = System.nanoTime()
        val deadline = now + if (open) 3_000_000L else 800_000L
        state.io.flush()
        state.receive(deadline)
        // Bounded spiral catches chunks loaded before client config/player readiness
        // and provides a slow fallback for changes without renderer notifications.
        val center = player.chunkPosition()
        state.discover(center.x, center.z, mc.options.renderDistance().get())

        val samplingDeadline = if (open) now + 1_500_000L else deadline
        var remaining = if (open) 24 else 10
        while (remaining-- > 0 && !state.io.saturated && System.nanoTime() < samplingDeadline) {
            val key = state.changed.firstOrNull() ?: state.queued.firstOrNull() ?: break
            state.changed.remove(key)
            state.queued.remove(key)
            val chunk = level.chunkSource.getChunkNow((key shr 32).toInt(), key.toInt()) ?: continue
            if (chunk.isEmpty) continue
            try {
                val raw = sample(chunk, level)
                val pos = RegionPos.of(key)
                val region = state.regions.getOrPut(pos) { Region() }
                if (raw.contentEquals(region.chunks[key])) continue
                region.chunks[key] = raw
                state.io.save(key, raw)
                tiles.changed(key, raw)
            } catch (e: Exception) {
                Mod.LOGGER.warn("Cannot sample tactical map chunk {}: {}", chunk.pos, e.message)
            }
        }
        if (open) tiles.advance(deadline, state::source)
        state.trim()
    }

    private fun spiralKey(cx: Int, cz: Int, index: Int): Long {
        if (index == 0) return chunkPosKey(cx, cz)
        val r = (kotlin.math.sqrt(index.toDouble()).toInt() + 1) / 2
        val edge = 2 * r
        val offset = index - (edge - 1) * (edge - 1)
        val step = offset % edge - r
        return when (offset / edge) {
            0 -> chunkPosKey(cx + step, cz - r)
            1 -> chunkPosKey(cx + r, cz + step)
            2 -> chunkPosKey(cx - step, cz + r)
            else -> chunkPosKey(cx - r, cz - step)
        }
    }

    private fun sample(chunk: LevelChunk, level: ClientLevel): ByteArray {
        val pixels = ByteBuffer.allocate(TacticalMapStore.RAW_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        val pos = BlockPos.MutableBlockPos()
        for (z in 0..15) {
            var previous = 0
            for (x in 0..15) {
                val index = z * 16 + x
                val worldX = chunk.pos.minBlockX + x
                val worldZ = chunk.pos.minBlockZ + z
                val surface = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x, z)
                pixels.putShort(TacticalMapStore.COLOR_BYTES + index * 2, surface.toShort())
                if (surface < level.minBuildHeight) {
                    previous = level.minBuildHeight
                    continue
                }
                pos.set(worldX, surface, worldZ)
                var state = chunk.getBlockState(pos)
                var color = state.getMapColor(level, pos)
                while (pos.y > level.minBuildHeight && color == MapColor.NONE) {
                    pos.setY(pos.y - 1)
                    state = chunk.getBlockState(pos)
                    color = state.getMapColor(level, pos)
                }
                var height = pos.y
                if (color != MapColor.NONE && !state.fluidState.isEmpty) {
                    color = if (state.fluidState.`is`(FluidTags.LAVA)) MapColor.COLOR_ORANGE else MapColor.WATER
                    height = surface
                }
                val brightness = if (x == 0) MapColor.Brightness.NORMAL else computeBrightness(height, previous, worldX, worldZ)
                previous = height
                pixels.putInt(index * 4, calculateABGR(color, brightness))
            }
        }
        return pixels.array()
    }

    private fun computeBrightness(currentY: Int, prevY: Int, worldX: Int, worldZ: Int): MapColor.Brightness {
        val d3 = (currentY - prevY).toDouble() * 0.8 + (((worldX + worldZ) and 1) - 0.5) * 0.4
        return when {
            d3 > 0.6 -> MapColor.Brightness.HIGH
            d3 < -0.6 -> MapColor.Brightness.LOW
            else -> MapColor.Brightness.NORMAL
        }
    }

    private fun calculateABGR(mapColor: MapColor, brightness: MapColor.Brightness): Int {
        if (mapColor == MapColor.NONE) return 0
        val mod = BRIGHTNESS_MODIFIERS[brightness.id]
        val col = mapColor.col
        val r = ((col shr 16) and 0xFF) * mod / 255
        val g = ((col shr 8) and 0xFF) * mod / 255
        val b = (col and 0xFF) * mod / 255
        return (0xFF shl 24) or (b shl 16) or (g shl 8) or r
    }

    fun getWorldIdentifier(): String {
        val mc = mc
        // Single player: use level name + world seed for uniqueness
        if (mc.hasSingleplayerServer() && mc.singleplayerServer != null) {
            val server = mc.singleplayerServer!!
            val levelName = server.worldData.levelName
            val seed = server.overworld().seed
            return "${levelName}_$seed"
        }
        // Multiplayer: hash server address (SHA-256, truncated to 8 bytes hex)
        val server = mc.currentServer
        if (server != null) {
            val digest = MessageDigest.getInstance("SHA-256")
            val hash = digest.digest(server.ip.toByteArray(Charsets.UTF_8))
            return hash.take(8).joinToString("") { "%02x".format(it) }
        }
        return "unknown"
    }

    /**
     * Compute the LOD merge factor for the current zoom level.
     * Returns a power of 2: 1 = native tiles, 2 = merge 2x2, 4 = merge 4x4, etc.
     * Capped at 64 to keep LOD tile creation cost bounded.
     */
    fun computeLodMergeFactor(zoom: Double): Int {
        if (zoom >= 2.0) return 1
        val tileScreenPixels = TILE_SIZE * zoom / 5.0
        if (tileScreenPixels >= 128.0) return 1
        var factor = 1
        while (factor * tileScreenPixels < 128.0 && factor < 64) factor = factor shl 1
        return factor
    }

    fun getTileTexture(rx: Int, rz: Int) = tiles.texture(Key(1, rx, rz))
    fun getLodTileTexture(factor: Int, rx: Int, rz: Int): ResourceLocation? = tiles.texture(Key(factor, rx, rz))

    internal fun getVisibleTiles(centerBlockX: Int, centerBlockZ: Int, blockRadius: Int) =
        getVisibleLodTiles(centerBlockX, centerBlockZ, blockRadius, 1)

    internal fun getVisibleLodTiles(
        centerBlockX: Int,
        centerBlockZ: Int,
        blockRadius: Int,
        factor: Int
    ): List<Key> {
        val lodSize = TILE_SIZE * factor
        val halfSize = lodSize / 2
        val margin = if (factor == 1) blockRadius else blockRadius + halfSize
        val minRX = Math.floorDiv(centerBlockX - margin, lodSize)
        val maxRX = Math.floorDiv(centerBlockX + margin, lodSize)
        val minRZ = Math.floorDiv(centerBlockZ - margin, lodSize)
        val maxRZ = Math.floorDiv(centerBlockZ + margin, lodSize)

        return buildList {
            for (rx in minRX..maxRX) {
                for (rz in minRZ..maxRZ) {
                    add(Key(factor, rx, rz))
                }
            }
        }.sortedBy { key ->
            val tcX = key.rx.toLong() * lodSize + halfSize - centerBlockX
            val tcZ = key.rz.toLong() * lodSize + halfSize - centerBlockZ
            tcX * tcX + tcZ * tcZ
        }.also { tiles.visible = it }
    }

    fun getCachedHeight(worldX: Int, worldZ: Int): Short? {
        val state = session ?: return null
        val key = chunkPosKey(worldX shr 4, worldZ shr 4)
        val pos = RegionPos.of(key)
        val raw = state.regions[pos]?.chunks?.get(key) ?: state.source(pos)?.get(key) ?: return null
        if (raw.size != TacticalMapStore.RAW_BYTES) return null
        val offset = TacticalMapStore.COLOR_BYTES + ((worldZ and 15) * 16 + (worldX and 15)) * 2
        return ((raw[offset].toInt() and 255) or (raw[offset + 1].toInt() shl 8)).toShort()
    }
}
