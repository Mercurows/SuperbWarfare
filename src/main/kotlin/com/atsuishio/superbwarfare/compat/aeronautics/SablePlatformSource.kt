package com.atsuishio.superbwarfare.compat.aeronautics

import com.atsuishio.superbwarfare.compat.movingplatform.*
import com.mojang.logging.LogUtils
import dev.ryanhcode.sable.companion.SableCompanion
import dev.ryanhcode.sable.companion.math.BoundingBox3d
import dev.ryanhcode.sable.sublevel.ServerSubLevel
import dev.ryanhcode.sable.sublevel.system.SubLevelPhysicsSystem
import net.minecraft.core.BlockPos
import net.minecraft.core.Position
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.chunk.LevelChunkSection
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.math.floor

internal fun ServerLevel.platforms(bounds: AABB): Sequence<ServerSubLevel> {
    val box = BoundingBox3d(bounds.minX, bounds.minY, bounds.minZ, bounds.maxX, bounds.maxY, bounds.maxZ)
    return SableCompanion.INSTANCE.getAllIntersecting(this, box).asSequence().filterIsInstance<ServerSubLevel>()
        .filter { it.level === this && !it.isRemoved && it.logicalPose().rigid() }
}

/** Only the server thread reads plots. Spark receives section-local boxes and copied frames. */
class SablePlatformSource(private val level: ServerLevel) : PlatformSource {
    internal val identity by lazy { PlatformIdentity(level.dimension().location().toString()) }
    private val cache = HashMap<Region, Geometry>()
    private var history = emptyMap<PlatformKey, PlatformFrame>()
    private var revision = 0L
    private var sequence = 0L
    internal val reactions = SableReactions()
    private var seconds = 0.0
    internal val simulationSeconds get() = seconds
    private var steps = 0
    private val diagnostics = java.lang.Boolean.getBoolean("sbw.platform.diagnostics")

    fun frame(uuid: java.util.UUID): PlatformFrame? = history.values.firstOrNull { identity.owner(it.key) == uuid }

    internal fun advance(dt: Double) {
        seconds += dt
        steps++
    }

    private fun sample(ship: ServerSubLevel, paused: Boolean): PlatformFrame? {
        val uuid = ship.uniqueId
        val key = identity.key(uuid, ship)
        val pose = ship.logicalPose()
        val old = history[key]
        val frame = pose.frame(key, sequence, seconds, paused,
            ship.latestLinearVelocity.minecraft(), ship.latestAngularVelocity.minecraft()) ?: return null
        if (diagnostics && sequence % 20 == 0L) {
            val point = frame.localPivot.add(1.0, 0.0, 1.0)
            val measured = SableCompanion.INSTANCE.getVelocity(level, point as Position)
            LogUtils.getLogger().info("Sable {} tick={} seconds={} thread={} pivot={} v={} omega={} pointV={} companionV={}",
                uuid, level.gameTime, seconds, Thread.currentThread().name, frame.worldPivot, frame.velocity, frame.omega,
                frame.motion.velocityAt(frame.world(point)), measured)
        }
        if (old == null) return frame
        if (frame.continuousFrom(old)) {
            // A change of mass distribution moves the pivot even on a stationary platform.
            if (!paused && old.localPivot != frame.localPivot) {
                val dt = seconds - old.seconds
                return frame.copy(velocity = frame.worldPivot.subtract(old.world(frame.localPivot)).scale(1 / dt))
            }
            return frame
        }
        identity.remove(uuid)
        return frame.copy(key = identity.key(uuid, ship), velocity = Vec3.ZERO, omega = Vec3.ZERO)
    }

    override fun collect(sequence: Long, sweeps: Collection<AABB>): PlatformSnapshot {
        val started = System.nanoTime()
        this.sequence++
        val system = SubLevelPhysicsSystem.get(level)
        val paused = system == null || system.paused || steps == 0
        val frames = HashMap<PlatformKey, PlatformFrame>()
        val wanted = HashMap<Region, Double>()
        val blocks = HashMap<Region, LevelChunkSection>()
        var complete = true
        for (sweep in sweeps) {
            for (ship in level.platforms(sweep.inflate(12.0))) {
                val key = identity.key(ship.uniqueId, ship)
                val frame = frames[key] ?: sample(ship, paused)?.also { frames[it.key] = it } ?: continue
                val motion = frame.motion.velocityAt(sweep.center).scale(-.2)
                val local = frame.localBounds(sweep.expandTowards(motion))
                if (maxOf(local.xsize, local.ysize, local.zsize) > 256) continue
                val plot = ship.plot
                val bounds = plot.boundingBox
                val xs = maxOf(section(local.minX), bounds.minX() shr 4)..minOf(section(local.maxX), bounds.maxX() shr 4)
                val zs = maxOf(section(local.minZ), bounds.minZ() shr 4)..minOf(section(local.maxZ), bounds.maxZ() shr 4)
                val ys = maxOf(level.minSection, section(local.minY), bounds.minY() shr 4)..
                    minOf(level.maxSection - 1, section(local.maxY), bounds.maxY() shr 4)
                val center = frame.local(sweep.center)
                for (x in xs) for (z in zs) {
                    val pos = ChunkPos(x, z)
                    val chunk = plot.getChunk(plot.toLocal(pos))
                    if (chunk == null || chunk.pos != pos) {
                        complete = false
                        continue
                    }
                    for (y in ys) {
                        val section = chunk.getSection(level.getSectionIndexFromSectionY(y))
                        if (section.hasOnlyAir()) continue
                        val region = Region(frame.key, x, y, z)
                        blocks[region] = section
                        wanted.merge(region, region.center.distanceToSqr(center), ::minOf)
                    }
                }
            }
        }
        identity.retain(frames.keys)
        cache.keys.retainAll(wanted.keys)
        val sections = ArrayList<CollisionSection>()
        val start = System.nanoTime()
        var built = 0
        var hits = 0
        for (region in wanted.keys.sortedBy { wanted[it] }) {
            val states = blocks.getValue(region)
            var geometry = cache[region]
            if (geometry == null || !geometry.valid(level, states)) {
                cache.remove(region)
                if (built >= 6 || built > 0 && System.nanoTime() - start > 1_000_000) {
                    complete = false
                    continue
                }
                geometry = Geometry(level, region, states, ++revision)
                cache[region] = geometry
                built++
            } else hits++
            if (geometry.section.boxes.isNotEmpty()) sections.add(geometry.section)
        }
        frames.replaceAll { _, frame -> frame.copy(revision = revision) }
        history = frames
        if (diagnostics && this.sequence % 20 == 0L) {
            LogUtils.getLogger().info("Sable {} tick={} steps={} candidates={} hits={}/{} built={} complete={} collectNs={}",
                level.dimension().location(), sequence, steps, frames.size, hits, wanted.size, built, complete,
                System.nanoTime() - started)
        }
        steps = 0
        return PlatformSnapshot(frames, sections, complete, sequence)
    }

    override fun dirty(pos: BlockPos) {
        cache.keys.removeIf {
            pos.x in (it.x * 16 - 1)..(it.x * 16 + 16) && pos.y in (it.y * 16 - 1)..(it.y * 16 + 16) &&
                pos.z in (it.z * 16 - 1)..(it.z * 16 + 16)
        }
    }

    private fun section(value: Double) = floor(value / 16).toInt()
}

fun PlatformFrame.localBounds(box: AABB): AABB {
    val first = local(Vec3(box.minX, box.minY, box.minZ))
    var result = AABB(first, first)
    for (i in 1..7) {
        val point = local(Vec3(if (i and 1 == 0) box.minX else box.maxX,
            if (i and 2 == 0) box.minY else box.maxY, if (i and 4 == 0) box.minZ else box.maxZ))
        result = result.minmax(AABB(point, point))
    }
    return result
}
