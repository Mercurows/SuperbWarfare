package com.atsuishio.superbwarfare.client.lighting

import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import java.nio.FloatBuffer

/** Light-local opaque blocks. Each float exactly represents one 20-bit vertical column. */
internal class BlockShadowGrid {
    companion object {
        private const val SIDE = 20
        private const val LIMIT = 6
        private const val STRIDE = 1 + SIDE * SIDE / 4
        const val CAPACITY = LIMIT * STRIDE
    }

    private var level: ClientLevel? = null
    private var tick = 0L
    private val cache = HashMap<BlockPos, FloatArray>()
    private var selected = emptySet<LightDraw>()
    var used = 0
        private set

    fun begin(world: ClientLevel?, draws: List<LightDraw>) {
        used = 0
        if (level !== world || tick != world?.gameTime) {
            cache.clear()
            level = world
            tick = world?.gameTime ?: 0L
        }
        selected = draws.filter { !it.firstPerson && it.light.shadowThickness > 0f }
            .sortedByDescending { it.strength * it.light.radius / (4.0 + it.point.length()) }
            .take(LIMIT).toSet()
    }

    fun write(draw: LightDraw, data: FloatBuffer, base: Int): Int {
        if (draw !in selected) return 0
        val world = level ?: return 0
        val p = draw.light.position
        val origin = BlockPos.containing(p).offset(-SIDE / 2, -SIDE / 2, -SIDE / 2)
        val columns = cache[origin] ?: run {
            if (cache.size >= LIMIT * 2) return 0
            val pos = BlockPos.MutableBlockPos()
            val result = FloatArray(SIDE * SIDE)
            for (z in 0 until SIDE) for (x in 0 until SIDE) {
                val bx = origin.x + x
                val bz = origin.z + z
                val chunk = world.chunkSource.getChunkNow(bx shr 4, bz shr 4) ?: continue
                var bits = 0
                for (y in 0 until SIDE) {
                    pos.set(bx, origin.y + y, bz)
                    val state = chunk.getBlockState(pos)
                    if (!state.isAir && state.isSolidRender(world, pos)) bits = bits or (1 shl y)
                }
                result[z * SIDE + x] = bits.toFloat()
            }
            cache[origin] = result
            result
        }
        val index = base + used
        val offset = index * 4
        data.put(offset, (p.x - origin.x).toFloat())
        data.put(offset + 1, (p.y - origin.y).toFloat())
        data.put(offset + 2, (p.z - origin.z).toFloat())
        data.put(offset + 3, SIDE.toFloat())
        data.put(offset + 4, columns, 0, columns.size)
        used += STRIDE
        return index
    }
}
