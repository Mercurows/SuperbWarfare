package com.atsuishio.superbwarfare.compat.movingplatform

import com.atsuishio.superbwarfare.init.ModTags
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.LevelChunkSection
import net.minecraft.world.phys.AABB
import java.lang.ref.WeakReference

class Geometry(level: ServerLevel, region: Region, blocks: LevelChunkSection, revision: Long) {
    private val source = WeakReference(blocks)
    private val states = arrayOfNulls<BlockState>(4096)
    private val neighbors = HashMap<BlockPos, BlockState>()
    val section: CollisionSection
    init {
        val boxes = ArrayList<AABB>()
        val pos = BlockPos.MutableBlockPos()
        val full = BooleanArray(4096)
        for (i in states.indices) {
            val x = i and 15
            val z = (i shr 4) and 15
            val y = i shr 8
            val state = blocks.getBlockState(x, y, z)
            states[i] = state
            if (state.isAir || state.`is`(ModTags.Blocks.VEHICLE_PASS_THROUGH)) continue
            pos.set(region.x * 16 + x, region.y * 16 + y, region.z * 16 + z)
            // Dynamic edge shapes may change when an adjacent section is edited by a piston or command.
            if (state.block.hasDynamicShape()) {
                for (direction in Direction.entries) {
                    val neighbor = pos.relative(direction)
                    if (neighbor.x shr 4 != region.x || neighbor.y shr 4 != region.y || neighbor.z shr 4 != region.z) {
                        neighbors[neighbor] = level.chunkSource.getChunkNow(neighbor.x shr 4, neighbor.z shr 4)?.getBlockState(neighbor) ?: continue
                    }
                }
            }
            val shape = state.getCollisionShape(level, pos)
            if (shape.isEmpty) continue
            if (shape === net.minecraft.world.phys.shapes.Shapes.block()) full[i] = true
            else shape.forAllBoxes { a, b, c, d, e, f ->
                boxes.add(AABB(x + a - 8, y + b - 8, z + c - 8, x + d - 8, y + e - 8, z + f - 8))
            }
        }
        mergeSolidBoxes(full, boxes)
        section = CollisionSection(region, revision, boxes.toList())
    }

    // Also detects edits made without Forge break/place events, including commands and contraptions.
    fun valid(level: ServerLevel, blocks: LevelChunkSection): Boolean {
        if (source.get() !== blocks) return false
        for (i in states.indices) {
            if (states[i] !== blocks.getBlockState(i and 15, i shr 8, (i shr 4) and 15)) return false
        }
        return neighbors.all { (pos, state) -> level.chunkSource.getChunkNow(pos.x shr 4, pos.z shr 4)?.getBlockState(pos) === state }
    }
}

/** Consume a 16^3 occupancy array, growing each unused box along X, Z, then Y. */
fun mergeSolidBoxes(full: BooleanArray, result: MutableList<AABB>) {
    for (i in full.indices) {
        if (!full[i]) continue
        val x = i and 15
        val z = (i shr 4) and 15
        val y = i shr 8
        var endX = x + 1
        while (endX < 16 && full[i + endX - x]) endX++
        var endZ = z + 1
        while (endZ < 16 && (x until endX).all { full[y * 256 + endZ * 16 + it] }) endZ++
        var endY = y + 1
        while (endY < 16 && (z until endZ).all { row ->
                (x until endX).all { full[endY * 256 + row * 16 + it] }
            }) endY++
        for (dy in y until endY) for (dz in z until endZ) full.fill(false,
            dy * 256 + dz * 16 + x, dy * 256 + dz * 16 + endX)
        result.add(AABB(x - 8.0, y - 8.0, z - 8.0, endX - 8.0, endY - 8.0, endZ - 8.0))
    }
}
