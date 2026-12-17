package com.atsuishio.superbwarfare.physics.tracked

import cn.solarmoon.spark_core.physics.terrain.SectionSnapshot
import cn.solarmoon.spark_core.physics.terrain.TerrainRegionSnapshot
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.math.floor
import kotlin.math.roundToLong
import kotlin.math.abs
import kotlin.math.hypot
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.ceil
import kotlin.math.sqrt

/**
 * Detached sampler for a tracked vehicle's local terrain mesh.
 *
 * It reads **only** the immutable [TerrainRegionSnapshot] the terrain cache hands
 * out. There is no `Level`, no `BlockState`, no `VoxelShape` and therefore no
 * main-thread block query anywhere in this path: the expensive world read already
 * happened once per section inside `PhysicsChunkManager`, and this sampler is a
 * pure data transform that any thread may run.
 *
 * AABB input is intentional. AABB is *not* installed as collision; the
 * [TrackedTerrainMeshPlanner] turns these boxes into the one mesh a tracked
 * vehicle is allowed to collide with.
 */
object TrackedTerrainSampler {

    internal data class BuildTimes(val boxesNs: Long, val meshNs: Long, val tilesNs: Long, val surfaceNs: Long)

    private val nextRegionRequest = AtomicLong()

    internal fun allocateRegionRequestId(): Long = nextRegionRequest.incrementAndGet()

    /**
     * Grid the sampling window center snaps to, blocks.
     *
     * The window must not follow suspension travel or a few centimetres of hull
     * motion: every rebuild replaces the static mesh body, and Bullet then throws
     * away every contact manifold, which costs the belt its traction for a
     * substep. Snapping to a coarse grid means an idling or slowly rolling
     * vehicle reuses exactly the same geometry.
     */
    const val WINDOW_GRID_BLOCKS = 1

    /**
     * Extra blocks beyond the running-gear envelope.
     *
     * Small on purpose. The window is a *requirement*: every section it covers
     * must be cached and settled before a mesh may be built from it, so an
     * over-sized window is not merely slower, it is unbuildable near an unloaded
     * chunk and would freeze the vehicle instead of protecting it. The compiled
     * envelope already covers every wheel station and belt run; one block of
     * margin absorbs a wheel that is exactly on a section corner.
     */
    private const val ENVELOPE_MARGIN = 0.25

    /**
     * Clear ground ahead of the longest generated ramp, metres.
     *
     * A ramp of length `Step` must already be in the installed mesh before the
     * first wheel reaches its foot. The window therefore reaches `Step` plus this
     * margin beyond the running gear in every horizontal direction.
     */
    const val RAMP_LOOKAHEAD = 1.0

    /** Horizontal travel from the window centre that requests a new mesh, metres. */
    const val REBUILD_DISTANCE = 2.0

    /** Vertical travel from the window centre that requests a new mesh, metres. */
    const val REBUILD_HEIGHT = 1.0

    /**
     * Slack built into the window radius, metres.
     *
     * The installed mesh keeps covering the running gear and the ramp look-ahead
     * until the vehicle has moved this far from the window centre. Rebuilding is
     * requested at [REBUILD_DISTANCE], so the replacement has the difference to
     * arrive while the vehicle keeps driving on the old mesh.
     */
    const val COVER_DISTANCE = 3.0

    /** Vertical slack built into the window, metres; see [COVER_DISTANCE]. */
    const val COVER_HEIGHT = 1.5

    /** Window centre for a vehicle at [center], snapped to the block grid. */
    fun snap(center: Vec3): Vec3 = Vec3(snapCenter(center.x), snapCenter(center.y), snapCenter(center.z))

    /** True while a window centred at [windowCenter] still covers a vehicle at [center]. */
    fun covers(windowCenter: Vec3, center: Vec3): Boolean =
        hypot(center.x - windowCenter.x, center.z - windowCenter.z) <= COVER_DISTANCE &&
            abs(center.y - windowCenter.y) <= COVER_HEIGHT

    /** The refresh margin includes ramp look-ahead. Exhausting that margin
     * requests a replacement; only loss of actual gear coverage requires a hold. */
    fun coversAssembly(window: AABB, center: Vec3, envelope: TerrainEnvelope): Boolean {
        val reach = assemblyRadius(envelope)
        return window.minX <= center.x - reach && window.maxX >= center.x + reach &&
            window.minZ <= center.z - reach && window.maxZ >= center.z + reach &&
            window.minY <= center.y + envelope.minY && window.maxY >= center.y + envelope.maxY
    }

    /** True when a vehicle at [center] has moved far enough to want a new window. */
    fun wantsRebuild(windowCenter: Vec3, center: Vec3): Boolean =
        hypot(center.x - windowCenter.x, center.z - windowCenter.z) > REBUILD_DISTANCE ||
            abs(center.y - windowCenter.y) > REBUILD_HEIGHT

    /** Travel during the measured latency plus one server tick, bounded by current gear coverage. */
    internal fun predictedCenter(
        center: Vec3, vx: Double, vz: Double, latencySeconds: Double,
        maxShiftM: Double = COVER_DISTANCE,
    ): Vec3 {
        val speed = hypot(vx, vz)
        if (speed < 0.05 || !speed.isFinite()) return center
        val seconds = minOf(latencySeconds.coerceAtLeast(0.0) + 0.05, maxShiftM / speed)
        return center.add(vx * seconds, 0.0, vz * seconds)
    }

    internal fun maxPreviewShift(envelope: TerrainEnvelope, terrain: CompiledTerrain): Double {
        // The predicted centre is snapped in both horizontal axes.
        val snapError = WINDOW_GRID_BLOCKS / sqrt(2.0)
        return (radius(envelope, terrain) - assemblyRadius(envelope) - snapError).coerceAtLeast(0.0)
    }

    private fun assemblyRadius(envelope: TerrainEnvelope): Double =
        hypot(maxOf(abs(envelope.minX), abs(envelope.maxX)),
            maxOf(abs(envelope.minZ), abs(envelope.maxZ))) + ENVELOPE_MARGIN

    /** Horizontal radius of every window for this envelope and policy, metres. */
    fun radius(envelope: TerrainEnvelope, terrain: CompiledTerrain): Double {
        val radialX = maxOf(abs(envelope.minX), abs(envelope.maxX))
        val radialZ = maxOf(abs(envelope.minZ), abs(envelope.maxZ))
        val lookahead = if (terrain.rampsEnabled) terrain.stepM + RAMP_LOOKAHEAD else 0.0
        return hypot(radialX, radialZ + lookahead) + ENVELOPE_MARGIN + COVER_DISTANCE
    }

    /**
     * World-space region to sample for a window centred at [windowCenter].
     *
     * The horizontal extent is the compiled running-gear envelope, plus the
     * ramp look-ahead, plus [COVER_DISTANCE] of slack, bounded by the authored
     * `WindowRadius`. The vertical extent covers the authored band and the whole
     * envelope, so a bridge deck above the hull and a pit below it are both
     * inside the region.
     */
    fun window(windowCenter: Vec3, envelope: TerrainEnvelope, terrain: CompiledTerrain): AABB {
        // A rotation-independent disk bound avoids rebuilding on every turn while
        // still containing every yawed wheel and run.
        val limit = terrain.windowRadiusBlocks.toDouble()
        val radius = radius(envelope, terrain)
        val halfBelow = halfBelow(envelope, terrain)
        val halfAbove = maxOf(terrain.verticalAboveBlocks.toDouble(), envelope.maxY + 1.0) + COVER_HEIGHT
        require(radius <= limit) {
            "running gear and ramp look-ahead exceed terrain WindowRadius=$limit (required=$radius)"
        }
        val center = snap(windowCenter)
        return AABB(
            center.x - radius, center.y - halfBelow, center.z - radius,
            center.x + radius, center.y + halfAbove, center.z + radius,
        )
    }

    private fun halfBelow(envelope: TerrainEnvelope, terrain: CompiledTerrain): Double =
        maxOf(terrain.verticalBelowBlocks.toDouble(), -envelope.minY + 1.0) + COVER_HEIGHT

    /** The window centre that [window] was built around; inverse of [window]. */
    fun centerOf(window: AABB, envelope: TerrainEnvelope, terrain: CompiledTerrain): Vec3 = Vec3(
        (window.minX + window.maxX) * 0.5,
        window.minY + halfBelow(envelope, terrain),
        (window.minZ + window.maxZ) * 0.5,
    )

    /** True when [a] and [b] cover the same snapped window. */
    fun sameWindow(a: AABB, b: AABB): Boolean =
        a.minX == b.minX && a.minY == b.minY && a.minZ == b.minZ &&
            a.maxX == b.maxX && a.maxY == b.maxY && a.maxZ == b.maxZ

    /**
     * Build one mesh plan from a detached region.
     *
     * [snapshot] is complete by construction: `PhysicsChunkManager.snapshotRegion`
     * refuses to hand out a region with a missing, inactive, dirty or
     * revision-lagging section. An unknown area can therefore never become a
     * "known empty" mesh.
     */
    fun sample(
        snapshot: TerrainRegionSnapshot,
        terrain: CompiledTerrain,
        requestId: Long,
        runtimeGeneration: Long,
        rampGate: RampGate? = null,
    ): TrackedTerrainSampleResult = sample(snapshot, terrain, requestId, runtimeGeneration, rampGate, null, null)

    internal fun sample(
        snapshot: TerrainRegionSnapshot,
        terrain: CompiledTerrain,
        requestId: Long,
        runtimeGeneration: Long,
        rampGate: RampGate?,
        cache: SectionCache?,
        recordTimes: ((BuildTimes) -> Unit)?,
    ): TrackedTerrainSampleResult {
        val started = if (recordTimes == null) 0L else System.nanoTime()
        val bounds = snapshot.bounds
        val region = TerrainBox(
            bounds.minX, bounds.minY, bounds.minZ,
            bounds.maxX, bounds.maxY, bounds.maxZ,
        )

        val boxes = ArrayList<TerrainBox>()
        var hash = 1125899906842597L

        for (section in snapshot.sections) {
            val columns = cache?.columns(section) ?: buildColumns(section)
            for ((index, column) in columns.boxes.withIndex()) {
                if (!column.intersects(region)) continue
                // Clip only merged whole cubes and only at integer block boundaries.
                // Keep partial shapes intact, including shapes extending beyond their cell.
                val world = if (index >= columns.partialCount && column.maxY - column.minY > 1.0 &&
                    (column.minY < region.minY || column.maxY > region.maxY)
                ) {
                    column.copy(minY = maxOf(column.minY, floor(region.minY)),
                        maxY = minOf(column.maxY, ceil(region.maxY)))
                } else column
                boxes.add(world)
                hash = hash * 31 + quantized(world.minX)
                hash = hash * 31 + quantized(world.minY)
                hash = hash * 31 + quantized(world.minZ)
                hash = hash * 31 + quantized(world.maxX)
                hash = hash * 31 + quantized(world.maxY)
                hash = hash * 31 + quantized(world.maxZ)
            }
        }

        // The origin and the authored policy are part of the geometry contract:
        // the same boxes with a different local origin or different ramp policy
        // must rebuild the mesh instead of silently reusing the old one.
        hash = hash * 31 + quantized(bounds.minX)
        hash = hash * 31 + quantized(bounds.minY)
        hash = hash * 31 + quantized(bounds.minZ)
        hash = hash * 31 + quantized(bounds.maxX)
        hash = hash * 31 + quantized(bounds.maxY)
        hash = hash * 31 + quantized(bounds.maxZ)
        hash = hash * 31 + terrain.windowRadiusBlocks
        hash = hash * 31 + (if (terrain.rampsEnabled) 1 else 0)
        hash = hash * 31 + quantized(terrain.maxClimbM)
        hash = hash * 31 + quantized(terrain.stepM)
        hash = hash * 31 + terrain.runPerRise.hashCode()
        hash = hash * 31 + terrain.minRunM.hashCode()
        hash = hash * 31 + terrain.maxGrade.hashCode()
        hash = hash * 31 + terrain.shortenHighRamps.hashCode()
        hash = hash * 31 + (if (terrain.speedGraded) 1 else 0)
        if (terrain.speedGraded) {
            hash = hash * 31 + quantized(terrain.lowSpeedMaxRunM)
            hash = hash * 31 + quantized(terrain.midSpeedMaxRunM)
            hash = hash * 31 + quantized(terrain.highSpeedMaxRunM)
            hash = hash * 31 + quantized(terrain.highClimbTopRunM)
        }
        // The planner hashes the resulting panels and strips, including local toe changes.
        val boxesReady = if (recordTimes == null) 0L else System.nanoTime()
        // Whole-block rises and their supported approach surface depend only on terrain
        // geometry, climb policy and discrete speed band (0/1/2), never on chassis heading
        // or fine speed jitter. Share one static world-space plan per speed band across vehicles.
        val local = rampGate?.takeIf { it.exclusion != null && it.allowNewRamps }
        val planningGate = if (local != null) {
            if (terrain.speedGraded) RampGate.worldForSpeedBand(local.speedBand) else RampGate.WORLD
        } else {
            rampGate
        }
        val input = if (cache != null) PlanInput(region, terrain, planningGate, hash, boxes) else null
        val cached = if (input != null) cache?.planned(input) else null
        fun build(
            gate: RampGate?,
            reusePanels: ((List<TerrainRampPanel>) -> TerrainMeshPlan?)? = null,
        ) = TrackedTerrainMeshPlanner.build(
            boxes = boxes,
            terrain = terrain,
            originX = bounds.minX,
            originY = bounds.minY,
            originZ = bounds.minZ,
            contentHash = hash,
            region = region,
            terrainRevisionHash = snapshot.revision.hash,
            requestId = requestId,
            runtimeGeneration = runtimeGeneration,
            terrainRevision = snapshot.revision,
            rampGate = gate,
            reusePanels = reusePanels,
        )
        val shared = cached?.forRequest(snapshot.revision, requestId, runtimeGeneration) ?: build(planningGate)
        if (cached == null && cache != null && input != null) {
            cache.attachGeometry(shared)
            cache.remember(input, shared)
        }
        // Install the same supported world sheet for every vehicle pose. A local
        // footprint cut can remove the approach slope beneath a vehicle, then keep
        // that slope deferred until the vehicle has completely cleared it. A vehicle
        // that needs the slope to climb cannot satisfy that restoration condition.
        // The shared plan already rejects unsupported spans and occupied terrain
        // volumes, so pose-based clipping would only make valid slopes disappear.
        val plan = shared
        val meshReady = if (recordTimes == null) 0L else System.nanoTime()
        // Both plans can be submitted directly to the physics thread. Finish
        // partitioning and adjacency on the worker before publishing either.
        plan.tiles
        val tilesReady = if (recordTimes == null) 0L else System.nanoTime()
        plan.surface
        recordTimes?.invoke(BuildTimes(boxesReady - started, meshReady - boxesReady,
            tilesReady - meshReady, System.nanoTime() - tilesReady))
        return TrackedTerrainSampleResult.Ready(plan)
    }

    /** Section snapshots of [snapshot], exposed for diagnostics and tests. */
    fun sectionCount(snapshot: TerrainRegionSnapshot): Int = snapshot.sections.size

    /** Block snapshots of [snapshot], exposed for diagnostics and tests. */
    fun blockCount(snapshot: TerrainRegionSnapshot): Int =
        snapshot.sections.sumOf { it.blocks.size }

    private fun snapCenter(value: Double): Double =
        floor(value / WINDOW_GRID_BLOCKS + 0.5) * WINDOW_GRID_BLOCKS

    private fun quantized(value: Double): Long = (value * 10_000.0).roundToLong()

    /** Equality includes exact ordered boxes, policy and the geometry planning mode.
     * The rolling hash only selects a bucket. Request and revision belong to the caller. */
    internal data class PlanInput(
        val region: TerrainBox,
        val terrain: CompiledTerrain,
        val gate: RampGate?,
        val content: Long,
        val boxes: List<TerrainBox>,
    ) {
        override fun hashCode() = 31 * content.hashCode() + gate.hashCode()
    }

    /** Per-world, bounded cache. A revision change invalidates just the edited section.
     * A stale in-flight build may finish after an edit, so always compare the snapshot.
     */
    internal class SectionCache {
        private val tiles = TrackedTerrainTiles.Cache()
        private val planned = object : LinkedHashMap<PlanInput, TerrainMeshPlan>(256, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<PlanInput, TerrainMeshPlan>) = size > 256
        }

        @Synchronized
        fun planned(input: PlanInput) = planned[input]

        @Synchronized
        fun remember(input: PlanInput, plan: TerrainMeshPlan) {
            planned[input] = plan
        }

        private val meshes = object : LinkedHashMap<Long, TerrainMeshPlan>(128, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, TerrainMeshPlan>): Boolean = size > 128
        }

        // Only share the immutable spatial queries and tiles. Request ids, revision
        // tokens and pose-dependent clearance decisions belong to the new plan.
        // Lazy initialization coalesces identical builds outside this cache lock.
        @Synchronized
        fun attachGeometry(plan: TerrainMeshPlan) {
            val previous = meshes[plan.contentHash]
            if (previous != null && previous.originX == plan.originX &&
                previous.originY == plan.originY && previous.originZ == plan.originZ &&
                previous.vertices.contentEquals(plan.vertices) && previous.indices.contentEquals(plan.indices) &&
                previous.rampTriangles.contentEquals(plan.rampTriangles)
            ) {
                plan.geometry = previous.geometry
                return
            }
            plan.geometry = TerrainMeshPlan.Geometry(plan, tiles)
            meshes[plan.contentHash] = plan
        }

        private data class CachedSection(val snapshot: SectionSnapshot, val columns: Columns)
        private val sections = object : LinkedHashMap<Long, CachedSection>(512, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, CachedSection>): Boolean = size > 512
        }

        @Synchronized
        fun columns(section: SectionSnapshot): Columns {
            val key = section.sectionPos.asLong()
            val old = sections[key]
            if (old != null && old.snapshot.revision == section.revision &&
                old.snapshot.hasSameBlockCollision(section)) return old.columns
            val columns = buildColumns(section)
            sections[key] = CachedSection(section, columns)
            return columns
        }
    }

    // Keep one top per horizontal block for wheel contact. Vertical runs eliminate
    // buried faces without merging across decks, voids, or partial collision boxes.
    internal data class Columns(val boxes: List<TerrainBox>, val partialCount: Int)

    private fun buildColumns(section: SectionSnapshot): Columns {
        if (section.blocks.isEmpty()) return Columns(emptyList(), 0)
        val origin = section.sectionPos.origin()
        val occupied = IntArray(256)
        val out = ArrayList<TerrainBox>()
        for (block in section.blocks) {
            if (block.fullCube) {
                val index = block.z * 16 + block.x
                occupied[index] = occupied[index] or (1 shl block.y)
            } else {
                appendBoxes(out, block, origin.x, origin.y, origin.z)
            }
        }
        val partialCount = out.size
        for (index in occupied.indices) {
            var mask = occupied[index]
            if (mask == 0) continue
            val x = (origin.x + index % 16).toDouble()
            val z = (origin.z + index / 16).toDouble()
            while (mask != 0) {
                val start = mask.countTrailingZeroBits()
                val end = start + (mask ushr start).inv().countTrailingZeroBits()
                out.add(TerrainBox(x, origin.y + start.toDouble(), z, x + 1, origin.y + end.toDouble(), z + 1))
                mask = mask and (-1 shl end)
            }
        }
        return Columns(out, partialCount)
    }

    private fun appendBoxes(out: MutableList<TerrainBox>, block: SectionSnapshot.BlockShapeSnapshot,
                            originX: Int, originY: Int, originZ: Int) {
        for (part in block.boxes) {
            if (part.maxX <= part.minX || part.maxY <= part.minY || part.maxZ <= part.minZ) continue
            out.add(TerrainBox(
                originX + block.x + part.minX, originY + block.y + part.minY, originZ + block.z + part.minZ,
                originX + block.x + part.maxX, originY + block.y + part.maxY, originZ + block.z + part.maxZ,
            ))
        }
    }

    /** Kept for callers that only need the raw box list of a region. */
    fun boxesOf(snapshot: TerrainRegionSnapshot, bounds: AABB): List<TerrainBox> {
        val out = ArrayList<TerrainBox>()
        for (section in snapshot.sections) {
            val origin = section.sectionPos.origin()
            for (block in section.blocks) appendBoxes(out, block, origin.x, origin.y, origin.z)
        }
        val region = TerrainBox(bounds.minX, bounds.minY, bounds.minZ, bounds.maxX, bounds.maxY, bounds.maxZ)
        return out.filter { it.intersects(region) }
    }
}
