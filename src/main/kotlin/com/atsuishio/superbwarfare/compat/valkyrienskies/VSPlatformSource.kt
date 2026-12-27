package com.atsuishio.superbwarfare.compat.valkyrienskies

import com.atsuishio.superbwarfare.compat.movingplatform.*
import com.mojang.logging.LogUtils
import net.minecraft.core.BlockPos
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.LevelChunkSection
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4dc
import org.joml.Quaterniond
import org.joml.Vector3d
import org.joml.Vector3dc
import java.lang.ref.WeakReference
import kotlin.math.abs
import kotlin.math.floor

/** Owned by the server tick. Neither ship handles nor chunk references cross the snapshot boundary. */
internal class VSPlatformSource(private val level: ServerLevel, private val vs: VSBindings) : PlatformSource {
    private val dimension = level.dimension().location().toString()
    private data class Life(val ship: WeakReference<Any>, val key: PlatformKey)
    private val lives = HashMap<Long, Life>()
    private val cache = HashMap<Region, Geometry>()
    private var generation = 0L
    private var revision = 0L
    private var warnedScale = false
    private val diagnostics = java.lang.Boolean.getBoolean("sbw.platform.diagnostics")

    private fun Vector3dc.mc() = Vec3(x(), y(), z())

    private fun frame(ship: Any, id: Long, sequence: Long): PlatformFrame? {
        val transform = vs.toWorld(ship) ?: return null
        val scale = transform.getScale(Vector3d())
        if (!scale.isFinite || maxOf(abs(scale.x - 1), abs(scale.y - 1), abs(scale.z - 1)) > 1e-6 ||
            abs(transform.determinant3x3() - 1) > 1e-5) {
            if (!warnedScale) LogUtils.getLogger().warn("Skipping unsupported VS platform scale {} on {}", scale, id)
            warnedScale = true
            return null
        }
        val pivot = vs.pivot(ship) ?: return null
        val center = transform.transformPosition(Vector3d(pivot))
        val velocity = vs.velocity(ship) ?: return null
        val omega = vs.omega(ship) ?: return null
        val q = transform.getNormalizedRotation(Quaterniond())
        if (!center.isFinite || !velocity.isFinite || !omega.isFinite || !q.isFinite) return null
        // Sample the authoritative heading before proxy interpolation or client camera motion.
        if (diagnostics) {
            val forward = q.transform(Vector3d(0.0, 0.0, 1.0))
            LogUtils.getLogger().info("VS ship={} tick={} headingDeg={} omegaY={}", id, sequence,
                Math.toDegrees(kotlin.math.atan2(forward.x, forward.z)), omega.y())
        }
        val life = lives[id]?.takeIf { it.ship.get() === ship } ?: Life(WeakReference(ship),
            PlatformKey(dimension, id, ++generation)).also { lives[id] = it }
        return PlatformFrame(life.key, sequence, sequence * 0.05, false, pivot.mc(), center.mc(),
            Rotation(q), velocity.mc(), omega.mc(), revision)
    }

    override fun collect(sequence: Long, sweeps: Collection<AABB>): PlatformSnapshot {
        val frames = HashMap<PlatformKey, PlatformFrame>()
        val wanted = HashMap<Region, Double>()
        val queried = HashMap<Long, PlatformFrame>()
        for (sweep in sweeps) {
            for (candidate in vs.intersecting(level, sweep.inflate(12.0)) ?: continue) {
                candidate ?: continue
                val id = vs.id(candidate) ?: continue
                val inverse = vs.toLocal(candidate) ?: continue
                val local = localBounds(sweep, inverse)
                // QueryableShipData may include unloaded ships. Check the actual loaded chunk owner below.
                if (local.xsize > 256 || local.ysize > 256 || local.zsize > 256) continue
                for (x in section(local.minX)..section(local.maxX)) for (z in section(local.minZ)..section(local.maxZ)) {
                    val chunk = level.chunkSource.getChunkNow(x, z) ?: continue
                    val loaded = vs.managing(level, x, z) ?: continue
                    if (vs.id(loaded) != id) continue
                    val f = queried[id] ?: frame(loaded, id, sequence)?.also { queried[id] = it } ?: continue
                    frames[f.key] = f
                    for (y in maxOf(level.minSection, section(local.minY))..minOf(level.maxSection - 1, section(local.maxY))) {
                        val blocks = chunk.getSection(level.getSectionIndexFromSectionY(y))
                        if (blocks.hasOnlyAir()) continue
                        val region = Region(f.key, x, y, z)
                        val priority = region.center.distanceToSqr(local.center)
                        wanted.merge(region, priority, ::minOf)
                    }
                }
            }
        }
        lives.keys.retainAll(queried.keys)
        cache.keys.retainAll(wanted.keys)
        val sections = ArrayList<CollisionSection>()
        val start = System.nanoTime()
        var built = 0
        for (region in wanted.keys.sortedBy { wanted[it] }) {
            val chunk = level.chunkSource.getChunkNow(region.x, region.z) ?: continue
            val blocks = chunk.getSection(level.getSectionIndexFromSectionY(region.y))
            val existing = cache[region]
            if (existing != null && !existing.valid(blocks)) cache.remove(region)
            var geometry = cache[region]
            if (geometry == null) {
                if (built >= 6 || (built > 0 && System.nanoTime() - start > 1_000_000)) continue
                geometry = Geometry(level, region, blocks, ++revision)
                cache[region] = geometry
                built++
            }
            if (geometry.section.boxes.isNotEmpty()) sections.add(geometry.section)
        }
        frames.replaceAll { _, f -> f.copy(revision = revision) }
        return PlatformSnapshot(frames, sections, cache.size == wanted.size, sequence)
    }

    override fun dirty(pos: BlockPos) {
        cache.keys.removeIf {
            pos.x in (it.x * 16 - 1)..(it.x * 16 + 16) && pos.y in (it.y * 16 - 1)..(it.y * 16 + 16) &&
                pos.z in (it.z * 16 - 1)..(it.z * 16 + 16)
        }
    }

    private fun section(value: Double) = floor(value / 16).toInt()

    private fun localBounds(box: AABB, inverse: Matrix4dc): AABB {
        val min = Vector3d(Double.POSITIVE_INFINITY)
        val max = Vector3d(Double.NEGATIVE_INFINITY)
        val point = Vector3d()
        for (i in 0..7) {
            inverse.transformPosition(point.set(if (i and 1 == 0) box.minX else box.maxX,
                if (i and 2 == 0) box.minY else box.maxY, if (i and 4 == 0) box.minZ else box.maxZ))
            min.min(point)
            max.max(point)
        }
        return AABB(min.x, min.y, min.z, max.x, max.y, max.z)
    }
}

private class Geometry(level: ServerLevel, region: Region, blocks: LevelChunkSection, revision: Long) {
    private val source = WeakReference(blocks)
    private val states = arrayOfNulls<BlockState>(4096)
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
            if (state.isAir) continue
            pos.set(region.x * 16 + x, region.y * 16 + y, region.z * 16 + z)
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
    fun valid(blocks: LevelChunkSection): Boolean {
        if (source.get() !== blocks) return false
        for (i in states.indices) {
            if (states[i] !== blocks.getBlockState(i and 15, i shr 8, (i shr 4) and 15)) return false
        }
        return true
    }
}

/** Consume a 16^3 occupancy array, growing each unused box along X, Z, then Y. */
internal fun mergeSolidBoxes(full: BooleanArray, result: MutableList<AABB>) {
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
