package com.atsuishio.superbwarfare.physics.tracked

import cn.solarmoon.spark_core.physics.terrain.TerrainRevisionToken
import it.unimi.dsi.fastutil.floats.FloatArrayList
import it.unimi.dsi.fastutil.ints.IntArrayList
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin

/**
 * Pure geometry planner for a tracked vehicle's local terrain mesh.
 *
 * The output is the only terrain collision a tracked vehicle may use. It is
 * deliberately a triangle mesh:
 *
 * - horizontal tops and bottoms from the detached block collision boxes;
 * - vertical faces for every exposed side, including every rise that is not a
 *   generated ramp;
 * - discrete planar ramp triangles for the rises the vehicle is allowed to
 *   climb.
 *
 * This class knows nothing about Bullet or Minecraft. It consumes detached
 * [TerrainBox] values, so it can be unit-tested on the JVM.
 */
object TrackedTerrainMeshPlanner {

    private const val HEIGHT_EPS = 1.0e-4
    private const val MIN_RISE = 1.0e-4
    private const val FLAT_TILE_SIZE = 4

    /**
     * P1 平坦地形 4×4 m 瓦片内精确矩形合并开关（默认开启）。
     * 支持运行时或单元测试按需切换回退，便于与逐方块细分做同条件 A/B 交错对照。
     */
    @Volatile
    internal var mergeFlatTilesOverride: Boolean? = null

    internal fun isFlatTileMergingEnabled(): Boolean {
        mergeFlatTilesOverride?.let { return it }
        val prop = System.getProperty("superbwarfare.physics.mergeFlatTiles")
            ?: System.getenv("SBW_MERGE_FLAT_TILES")
        return prop == null || prop.equals("true", ignoreCase = true)
    }
    /** Slabs, stairs and full-block steps up to maxClimbM all generate smooth planar ramps. */
    private const val MIN_RAMP_RISE_M = MIN_RISE
    /**
     * Minimum clear vertical headroom above a ramp's top edge, metres.
     * Prevents impossible zero-clearance wedge ramps tucked underneath overhangs and floating
     * staircases (where ceiling.minY == highY) while keeping real 1.5 m+ archways/tunnels clear.
     */
    private const val MIN_RAMP_HEADROOM_M = 0.45
    /**
     * Maximum vertical air gap under a riser before treating it as an independent elevated deck.
     * Preserves thin-surface micro-steps (0.0625 m dirt path, 0.125 m mud/snow) while stopping
     * ground-level ramps from piercing upward through the underside of floating blocks/bridges.
     */
    private const val MAX_RISER_UNDER_GAP_M = 0.25
    private const val STAIR_MIN_STEP_M = 0.10
    private const val STAIR_MAX_STEP_M = 0.55
    private const val STAIR_APPROACH_SLICE_M = 0.25
    private const val APPROACH_COARSE_SLICE_M = 1.0
    private const val APPROACH_REFINE_STEPS = 5
    private const val APPROACH_QUANT_M = 0.025
    private const val MIN_FEASIBLE_RUN_PER_RISE = 0.45
    private const val MIN_FALLBACK_RUN_M = 0.10
    private const val EXCLUSION_SHRINK_QUANT_M = 0.05
    private const val QUANT = 10_000.0
    /** Cell size used where two same-layer ramps overlap, metres. */
    private const val COUPLE_CELL = 0.25
    private const val CORNER_ARC_SECTORS = 8
    private val cornerSectorAngle = Math.PI / (2 * CORNER_ARC_SECTORS)
    private val cornerNormals = (0..CORNER_ARC_SECTORS).map { index ->
        val angle = index * cornerSectorAngle
        cos(angle) to sin(angle)
    }
    private data class Interval(var minY: Double, var maxY: Double)

    private data class Candidate(
        val direction: RampDirection,
        val face: Double,
        val lowY: Double,
        val highY: Double,
        val step: Double,
        val lateralCell: Int,
        val companionOnly: Boolean = false,
    )

    private data class CandidateKey(
        val direction: RampDirection,
        val face: Long,
        val lowY: Long,
        val highY: Long,
        val step: Long,
        val companionOnly: Boolean,
    )

    private data class RampStrip(val ramp: TerrainRampPlan, val companionOnly: Boolean)

    private data class BoxFace(
        val p0: Vec3,
        val p1: Vec3,
        val p2: Vec3,
        val p3: Vec3,
        val desiredNormal: Vec3,
        val key: FaceKey,
        val sign: Int,
    )

    private data class FaceKey(
        val axis: Int,
        val plane: Long,
        val minA: Long,
        val maxA: Long,
        val minB: Long,
        val maxB: Long,
    )

    @JvmOverloads
    fun build(
        boxes: List<TerrainBox>,
        terrain: CompiledTerrain,
        originX: Double,
        originY: Double,
        originZ: Double,
        contentHash: Long,
        region: TerrainBox = TerrainBox(0.0, 0.0, 0.0, 0.0, 0.0, 0.0),
        terrainRevisionHash: Long = Long.MIN_VALUE,
        requestId: Long = -1L,
        runtimeGeneration: Long = -1L,
        complete: Boolean = true,
        terrainRevision: TerrainRevisionToken? = null,
        /** Vehicle pose constrains clearance and local toe lengths on the world sheet. */
        rampGate: RampGate? = null,
        reusePanels: ((List<TerrainRampPanel>) -> TerrainMeshPlan?)? = null,
    ): TerrainMeshPlan {
        val index = BoxIndex(boxes)
        val regional = TrackedTerrainRegion()
        val strips = if (terrain.rampsEnabled) planRamps(index, terrain, rampGate, regional) else emptyList()
        // With no independent stair/partial-block strips the ordered sheet
        // fully specifies the top cuts, wall cuts and triangle collapse order.
        if (strips.isEmpty() && regional.hasRises && reusePanels != null) {
            reusePanels(regional.panels.toList())?.let { return it }
        }
        val corners = planCorners(index, strips, terrain.maxGrade, rampGate)
        val ramps = buildList {
            for (strip in strips) {
                if (!strip.companionOnly) add(strip.ramp)
            }
            addAll(corners.mapNotNull { it.companion }.distinct())
        }
        val blends = planStaggerBlends(index, ramps, corners, terrain, rampGate)
        val vertices = FloatArrayList(boxes.size * 12)
        val indices = IntArrayList(boxes.size * 6)
        var wallQuads = 0

        fun addQuad(p0: Vec3, p1: Vec3, p2: Vec3, p3: Vec3, desiredNormal: Vec3) {
            val ux = p1.x - p0.x; val uy = p1.y - p0.y; val uz = p1.z - p0.z
            val vx = p2.x - p0.x; val vy = p2.y - p0.y; val vz = p2.z - p0.z
            val flip = (uy * vz - uz * vy) * desiredNormal.x +
                (uz * vx - ux * vz) * desiredNormal.y +
                (ux * vy - uy * vx) * desiredNormal.z < 0.0
            val a = if (flip) p3 else p1
            val d = if (flip) p1 else p3
            val base = vertices.size / 3
            fun addPoint(p: Vec3) {
                vertices += (p.x - originX).toFloat()
                vertices += (p.y - originY).toFloat()
                vertices += (p.z - originZ).toFloat()
            }
            addPoint(p0)
            addPoint(a)
            addPoint(p2)
            addPoint(d)
            indices += base
            indices += base + 1
            indices += base + 2
            indices += base
            indices += base + 2
            indices += base + 3
            if (abs(desiredNormal.y) < 0.5) wallQuads++
        }

        val sheet = SupportedRampMesh(terrain.maxGrade, index::edgeHeight)
        fun addRampQuad(
            x0: Double, y0: Double, z0: Double,
            x1: Double, y1: Double, z1: Double,
            x2: Double, y2: Double, z2: Double,
            x3: Double, y3: Double, z3: Double,
        ) {
            val a = Vec3(x0, y0, z0)
            val c = Vec3(x2, y2, z2)
            sheet.triangle(a, Vec3(x1, y1, z1), c)
            sheet.triangle(a, c, Vec3(x3, y3, z3))
        }

        fun addTriangle(a: Vec3, b: Vec3, c: Vec3) {
            val base = vertices.size / 3
            for (point in listOf(a, b, c)) {
                vertices += (point.x - originX).toFloat()
                vertices += (point.y - originY).toFloat()
                vertices += (point.z - originZ).toFloat()
            }
            indices += base
            indices += base + 1
            indices += base + 2
        }

        // Tops stay at block scale on purpose. Bullet derives mesh/box contacts
        // from triangle vertices and edges; a large coplanar triangle whose
        // vertices fall outside the footprint generates *no* contact at all, so
        // merging tiles would make a hovering, unsupported vehicle. Keeping one
        // tile per supported block gives the solver vertices under every part
        // of the belt while the surface itself stays exactly planar.
        // Every face plane is indexed by the *opposite* face it would cancel
        // against: a top face disappears under a box that starts on that plane,
        // a bottom face disappears over a box that ends on it, and a wall face
        // disappears inside a neighbour that already covers that span. Exact key
        // equality is not enough: a slab on a block, or a one-block step beside a
        // two-block wall, leaves a face buried in solid geometry that Bullet would
        // otherwise collide with.
        val horizontal = PlaneGrid()
        val verticalX = PlaneGrid()
        val verticalZ = PlaneGrid()

        boxes.forEachIndexed { owner, box ->
            if (box.maxX - box.minX <= HEIGHT_EPS || box.maxY - box.minY <= HEIGHT_EPS ||
                box.maxZ - box.minZ <= HEIGHT_EPS
            ) return@forEachIndexed
            val footprint = Rect2(box.minX, box.maxX, box.minZ, box.maxZ, owner)
            horizontal.add(q(box.maxY), footprint, 1)
            horizontal.add(q(box.minY), footprint, -1)
            verticalX.add(q(box.minX), Rect2(box.minZ, box.maxZ, box.minY, box.maxY, owner), -1)
            verticalX.add(q(box.maxX), Rect2(box.minZ, box.maxZ, box.minY, box.maxY, owner), 1)
            verticalZ.add(q(box.minZ), Rect2(box.minX, box.maxX, box.minY, box.maxY, owner), -1)
            verticalZ.add(q(box.maxZ), Rect2(box.minX, box.maxX, box.minY, box.maxY, owner), 1)
        }

        val regionalWalls = RegionalWallCuts(regional.panels)
        val replacedTops = PlaneGrid()
        for (panel in regional.panels) {
            // The sheet replaces precisely this part of the supported block top.
            replacedTops.add(q(panel.floorY), Rect2(panel.x0, panel.x1, panel.z0, panel.z1, -1), -1)
        }

        fun exposedFaces(grid: PlaneGrid, plane: Double, wall: Rect2, sign: Int, axis: Int): List<Rect2> {
            var covers: MutableList<Rect2>? = null
            for (slab in grid.near(q(plane), wall)) {
                val rect = slab.rect
                if (rect.owner == wall.owner || (slab.sign == sign && rect.owner > wall.owner)) continue
                if (rect.minA <= wall.minA + HEIGHT_EPS && rect.maxA >= wall.maxA - HEIGHT_EPS &&
                    rect.minB <= wall.minB + HEIGHT_EPS && rect.maxB >= wall.maxB - HEIGHT_EPS) return emptyList()
                if (covers == null) covers = ArrayList()
                covers.add(rect)
            }
            if (axis == 1) {
                if (sign == 1 && regional.panels.isNotEmpty()) {
                    for (cover in replacedTops.near(q(plane), wall)) {
                        if (covers == null) covers = ArrayList()
                        covers.add(cover.rect)
                    }
                }
                return covers?.let { uncoveredRectangles(wall, it) } ?: listOf(wall)
            }
            for (ramp in ramps) {
                val alongX = ramp.direction == RampDirection.EAST || ramp.direction == RampDirection.WEST
                if (alongX != (axis == 0) || ramp.lateralMin >= wall.maxA || ramp.lateralMax <= wall.minA ||
                    ramp.lowY >= wall.maxB || ramp.highY <= wall.minB) continue
                val lateral = ramp.lateralMin
                val height = if (alongX) rampHeightAt(ramp, plane, lateral) else rampHeightAt(ramp, lateral, plane)
                if (height != null && height > ramp.lowY + HEIGHT_EPS) {
                    if (covers == null) covers = ArrayList()
                    covers.add(Rect2(ramp.lateralMin, ramp.lateralMax, ramp.lowY, height, -1))
                }
            }
            for (blend in blends) {
                val edge = blend.plan.edge
                val sideAxis = if (blend.plan.alongX) 2 else 0
                if (axis != sideAxis || sign != blend.sideSign || abs(plane - blend.seam) > HEIGHT_EPS) continue
                val from = min(blend.plan.crest, blend.plan.end)
                val to = max(blend.plan.crest, blend.plan.end)
                if (from >= wall.maxA || to <= wall.minA || edge.lowY >= wall.maxB || edge.highY <= wall.minB) continue
                if (covers == null) covers = ArrayList()
                covers.add(Rect2(from, to, edge.lowY, edge.highY, -1))
            }
            return covers?.let { uncoveredRectangles(wall, it) } ?: listOf(wall)
        }

        fun addWalls(grid: PlaneGrid, alongX: Boolean, plane: Double, sign: Int, wall: Rect2) {
            val axis = if (alongX) 0 else 2
            val normal = if (alongX) Vec3(sign.toDouble(), 0.0, 0.0) else Vec3(0.0, 0.0, sign.toDouble())
            fun point(a: Double, y: Double) = if (alongX) Vec3(plane, y, a) else Vec3(a, y, plane)
            for (face in exposedFaces(grid, plane, wall, sign, axis)) {
                regionalWalls.exposed(alongX, plane, sign, face.minA, face.maxA, face.minB, face.maxB) { a, b, loA, hiA, loB, hiB ->
                    val lowA = point(a, loA)
                    val lowB = point(b, loB)
                    val highA = point(a, hiA)
                    val highB = point(b, hiB)
                    if (hiA - loA > HEIGHT_EPS && hiB - loB > HEIGHT_EPS) {
                        addQuad(lowA, lowB, highB, highA, normal)
                    } else {
                        val apex = if (hiA - loA > HEIGHT_EPS) highA else highB
                        if (lowB.subtract(lowA).cross(apex.subtract(lowA)).dot(normal) > 0.0) {
                            addTriangle(lowA, lowB, apex)
                        } else {
                            addTriangle(lowB, lowA, apex)
                        }
                    }
                }
            }
        }

        val mergeFlatTiles = isFlatTileMergingEnabled()
        val unitTopsByY = HashMap<Int, HashSet<Long>>()
        val nonUnitFeatureCells = HashSet<Long>()
        var boxesMinX = Int.MAX_VALUE
        var boxesMaxX = Int.MIN_VALUE
        var boxesMinZ = Int.MAX_VALUE
        var boxesMaxZ = Int.MIN_VALUE

        boxes.forEachIndexed { owner, box ->
            val x0 = box.minX; val x1 = box.maxX
            val y0 = box.minY; val y1 = box.maxY
            val z0 = box.minZ; val z1 = box.maxZ
            if (x1 - x0 <= 0.0 || y1 - y0 <= 0.0 || z1 - z0 <= 0.0) return@forEachIndexed

            val bx0 = floor(x0 + HEIGHT_EPS).toInt()
            val bx1 = ceil(x1 - HEIGHT_EPS).toInt() - 1
            val bz0 = floor(z0 + HEIGHT_EPS).toInt()
            val bz1 = ceil(z1 - HEIGHT_EPS).toInt() - 1
            if (bx0 <= bx1 && bz0 <= bz1) {
                if (bx0 < boxesMinX) boxesMinX = bx0
                if (bx1 > boxesMaxX) boxesMaxX = bx1
                if (bz0 < boxesMinZ) boxesMinZ = bz0
                if (bz1 > boxesMaxZ) boxesMaxZ = bz1
            }

            val unitColumn = mergeFlatTiles && isWholeUnitColumn(x0, y0, z0, x1, y1, z1)
            if (mergeFlatTiles && !unitColumn) {
                markBoxCells(nonUnitFeatureCells, x0, z0, x1, z1)
            }

            // Top: hidden when another box starts on this exact plane over this
            // footprint. That is the face-cancellation rule, not a shrink test.
            val footprint = Rect2(x0, x1, z0, z1, owner)
            for (face in exposedFaces(horizontal, y1, footprint, 1, 1)) {
                if (unitColumn && isFullUnitFace(face, x0, x1, z0, z1)) {
                    val yInt = kotlin.math.round(y1).toInt()
                    val gx = kotlin.math.round(x0).toInt()
                    val gz = kotlin.math.round(z0).toInt()
                    unitTopsByY.getOrPut(yInt) { HashSet() }.add(cellKey(gx, gz))
                } else {
                    if (mergeFlatTiles) {
                        markBoxCells(nonUnitFeatureCells, face.minA, face.minB, face.maxA, face.maxB)
                    }
                    addQuad(
                        Vec3(face.minA, y1, face.minB), Vec3(face.minA, y1, face.maxB),
                        Vec3(face.maxA, y1, face.maxB), Vec3(face.maxA, y1, face.minB),
                        Vec3(0.0, 1.0, 0.0),
                    )
                }
            }
            // Bottom: a deck underside is real collision and must exist. The one
            // bottom that is skipped is the region floor: nothing inside the
            // sampled volume can reach under it, and a skin there would double the
            // floor triangle count for no contact.
            if (y0 > region.minY + HEIGHT_EPS) for (face in exposedFaces(horizontal, y0, footprint, -1, 1)) {
                addQuad(
                    Vec3(face.minA, y0, face.maxB), Vec3(face.minA, y0, face.minB),
                    Vec3(face.maxA, y0, face.minB), Vec3(face.maxA, y0, face.maxB),
                    Vec3(0.0, -1.0, 0.0),
                )
            }
            val xWall = Rect2(z0, z1, y0, y1, owner)
            val zWall = Rect2(x0, x1, y0, y1, owner)
            addWalls(verticalX, true, x0, -1, xWall)
            addWalls(verticalX, true, x1, 1, xWall)
            addWalls(verticalZ, false, z0, -1, zWall)
            addWalls(verticalZ, false, z1, 1, zWall)
        }

        if (unitTopsByY.isNotEmpty()) {
            val hasExplicitRegion = region.maxX - region.minX > HEIGHT_EPS && region.maxZ - region.minZ > HEIGHT_EPS
            val knownMinX = if (hasExplicitRegion) floor(region.minX + HEIGHT_EPS).toInt() else boxesMinX
            val knownMaxX = if (hasExplicitRegion) ceil(region.maxX - HEIGHT_EPS).toInt() - 1 else boxesMaxX
            val knownMinZ = if (hasExplicitRegion) floor(region.minZ + HEIGHT_EPS).toInt() else boxesMinZ
            val knownMaxZ = if (hasExplicitRegion) ceil(region.maxZ - HEIGHT_EPS).toInt() - 1 else boxesMaxZ
            emitMergedFlatTops(
                unitTopsByY = unitTopsByY,
                nonUnitFeatureCells = nonUnitFeatureCells,
                boxes = index,
                ramps = ramps,
                corners = corners,
                blends = blends,
                panels = regional.panels,
                knownMinX = knownMinX,
                knownMaxX = knownMaxX,
                knownMinZ = knownMinZ,
                knownMaxZ = knownMaxZ,
                addQuad = ::addQuad,
            )
        }

        // Ramps are appended after every block face. The flag array uses that
        // order, so the debug view can colour the exact triangles installed
        // into the Bullet mesh without guessing from the slope.
        val rampTriangleStart = indices.size / 3
        val unblendedStrips = if (blends.isEmpty()) ramps else buildList {
            for (strip in ramps) {
                var low = strip.lateralMin
                var high = strip.lateralMax
                for (blend in blends) {
                    if (strip != blend.trailing) continue
                    if (blend.sideSign > 0) low = max(low, blend.plan.edge.lateralMax)
                    else high = min(high, blend.plan.edge.lateralMin)
                }
                if (high - low > HEIGHT_EPS) add(strip.copy(lateralMin = low, lateralMax = high))
            }
        }
        addSurfacePatches(unblendedStrips, corners + blends, terrain, ::addRampQuad, sheet::triangle)

        regional.emit(sheet)
        sheet.emit(::addTriangle)
        val vertexArray = vertices.toFloatArray()
        val indexArray = indices.toIntArray()
        val rampTriangles = BooleanArray(indexArray.size / 3)
        for (triangle in rampTriangleStart until rampTriangles.size) rampTriangles[triangle] = true
        var finalHash = contentHash
        for (ramp in ramps) {
            finalHash = finalHash * 31L + ramp.direction.ordinal
            finalHash = finalHash * 31L + q(ramp.lowX)
            finalHash = finalHash * 31L + q(ramp.lowY)
            finalHash = finalHash * 31L + q(ramp.lowZ)
            finalHash = finalHash * 31L + q(ramp.highX)
            finalHash = finalHash * 31L + q(ramp.highY)
            finalHash = finalHash * 31L + q(ramp.highZ)
            finalHash = finalHash * 31L + q(ramp.lateralMin)
            finalHash = finalHash * 31L + q(ramp.lateralMax)
        }
        for (panel in regional.panels) finalHash = finalHash * 31 + panel.hashCode()
        for (corner in corners) finalHash = finalHash * 31 + corner.bounds.hashCode()
        for (blend in blends) finalHash = finalHash * 31 + blend.plan.hashCode()
        return TerrainMeshPlan(
            originX = originX,
            originY = originY,
            originZ = originZ,
            vertices = vertexArray,
            indices = indexArray,
            ramps = ramps,
            wallQuadCount = wallQuads,
            triangleCount = indexArray.size / 3,
            contentHash = finalHash,
            complete = complete,
            region = region,
            terrainRevisionHash = terrainRevisionHash,
            requestId = requestId,
            runtimeGeneration = runtimeGeneration,
            terrainRevision = terrainRevision,
            rampHeadingBucket = rampGate?.headingBucket ?: -1,
            rampSpeedBand = rampGate?.speedBand ?: 0,
            rampPivotDirection = rampGate?.pivotDirection ?: 0,
            rampTriangles = rampTriangles,
            panels = regional.panels,
            hasRampCandidates = regional.hasRises || ramps.isNotEmpty(),
            corners = corners.mapTo(LinkedHashSet()) { it.bounds },
            blends = blends.mapTo(LinkedHashSet()) { it.plan },
        )
    }

    /** A rectangle stored in a [PlaneGrid]; [sign] is the outward side of a vertical face, 0 for horizontal. */
    private class Slab(val rect: Rect2, val sign: Int)

    /**
     * Coplanar rectangles indexed by plane and by 1 m cell.
     *
     * A face only has to compare itself with the rectangles that share a cell
     * with it, instead of with every rectangle on the plane. On a solid layer
     * under a whole window that is the difference between a handful of
     * comparisons per face and several hundred.
     */
    private class PlaneGrid {
        private val planes = Long2ObjectOpenHashMap<Long2ObjectOpenHashMap<MutableList<Slab>>>()

        fun add(plane: Long, rect: Rect2, sign: Int) {
            val cells = planes.getOrPut(plane) { Long2ObjectOpenHashMap() }
            val slab = Slab(rect, sign)
            for (a in cellRange(rect.minA, rect.maxA)) for (b in cellRange(rect.minB, rect.maxB)) {
                cells.getOrPut(cellKey(a, b)) { ArrayList(2) }.add(slab)
            }
        }

        /** Distinct slabs on [plane] that share a cell with [face]. */
        fun near(plane: Long, face: Rect2): List<Slab> {
            val cells = planes[plane] ?: return emptyList()
            val aRange = cellRange(face.minA, face.maxA)
            val bRange = cellRange(face.minB, face.maxB)
            if (aRange.first == aRange.last && bRange.first == bRange.last) {
                return cells[cellKey(aRange.first, bRange.first)].orEmpty()
            }
            val out = ArrayList<Slab>(4)
            for (a in aRange) for (b in bRange) {
                val list = cells[cellKey(a, b)] ?: continue
                // A face touches a few cells and each holds a few slabs, so an
                // identity scan beats hashing here.
                for (slab in list) if (out.none { it === slab }) out += slab
            }
            return out
        }

        private fun cellRange(min: Double, max: Double): IntRange {
            val first = floor(min + 1.0e-7).toInt()
            val last = ceil(max - 1.0e-7).toInt() - 1
            return first..maxOf(first, last)
        }

        private fun cellKey(a: Int, b: Int): Long = (a.toLong() shl 32) xor (b.toLong() and 0xffffffffL)
    }

    /** A rectangle in the two coordinates spanning one planar face. */
    private data class Rect2(
        val minA: Double,
        val maxA: Double,
        val minB: Double,
        val maxB: Double,
        val owner: Int,
    )

    /** Return all non-occluded rectangular pieces of [face]. */
    private fun uncoveredRectangles(face: Rect2, covers: List<Rect2>): List<Rect2> {
        if (face.maxA - face.minA <= HEIGHT_EPS || face.maxB - face.minB <= HEIGHT_EPS) return emptyList()
        val relevant = covers.filter {
            it.maxA > face.minA + HEIGHT_EPS && it.minA < face.maxA - HEIGHT_EPS &&
                it.maxB > face.minB + HEIGHT_EPS && it.minB < face.maxB - HEIGHT_EPS
        }
        if (relevant.isEmpty()) return listOf(face)
        // One cover that contains the whole face hides it. This is the common case
        // for a buried face in a solid layer and needs no cut grid at all.
        for (cover in relevant) {
            if (cover.minA <= face.minA + HEIGHT_EPS && cover.maxA >= face.maxA - HEIGHT_EPS &&
                cover.minB <= face.minB + HEIGHT_EPS && cover.maxB >= face.maxB - HEIGHT_EPS
            ) return emptyList()
        }

        val aCuts = (listOf(face.minA, face.maxA) + relevant.flatMap {
            listOf(it.minA.coerceIn(face.minA, face.maxA), it.maxA.coerceIn(face.minA, face.maxA))
        }).distinct().sorted()
        val bCuts = (listOf(face.minB, face.maxB) + relevant.flatMap {
            listOf(it.minB.coerceIn(face.minB, face.maxB), it.maxB.coerceIn(face.minB, face.maxB))
        }).distinct().sorted()
        val visible = ArrayList<Rect2>()
        for (ai in 0 until aCuts.lastIndex) for (bi in 0 until bCuts.lastIndex) {
            val minA = aCuts[ai]; val maxA = aCuts[ai + 1]
            val minB = bCuts[bi]; val maxB = bCuts[bi + 1]
            if (maxA - minA <= HEIGHT_EPS || maxB - minB <= HEIGHT_EPS) continue
            val midA = (minA + maxA) * 0.5
            val midB = (minB + maxB) * 0.5
            if (relevant.any { midA > it.minA - HEIGHT_EPS && midA < it.maxA + HEIGHT_EPS &&
                    midB > it.minB - HEIGHT_EPS && midB < it.maxB + HEIGHT_EPS }) continue
            visible += Rect2(minA, maxA, minB, maxB, face.owner)
        }
        // Cancelling two disjoint patches can cut a merged floor at both
        // fractional toes. Remove the Cartesian product of unrelated cuts.
        if (visible.size < 2 || aCuts.all { it == floor(it) } || bCuts.all { it == floor(it) }) return visible
        val strips = ArrayList<Rect2>()
        for (piece in visible) {
            val previous = strips.lastOrNull()
            if (previous != null && previous.minA == piece.minA && previous.maxA == piece.maxA && previous.maxB == piece.minB) {
                strips[strips.lastIndex] = previous.copy(maxB = piece.maxB)
            } else {
                strips.add(piece)
            }
        }
        val merged = ArrayList<Rect2>()
        for (strip in strips) {
            val i = merged.indexOfLast { it.maxA == strip.minA && it.minB == strip.minB && it.maxB == strip.maxB }
            if (i < 0) merged.add(strip) else merged[i] = merged[i].copy(maxA = strip.maxA)
        }
        return merged
    }

    /**
     * One piece of generated slope: a planar ramp strip, or the cone that joins
     * two perpendicular strips around an outside corner of a raised block.
     */
    private sealed class Patch {
        abstract val lowY: Double
        abstract val highY: Double
        abstract val minX: Double
        abstract val maxX: Double
        abstract val minZ: Double
        abstract val maxZ: Double

        /** Surface height at a world point, or null outside the footprint. */
        abstract fun heightAt(x: Double, z: Double): Double?

        fun contains(x: Double, z: Double): Boolean =
            x >= minX - HEIGHT_EPS && x <= maxX + HEIGHT_EPS && z >= minZ - HEIGHT_EPS && z <= maxZ + HEIGHT_EPS
    }

    private class StripPatch(val ramp: TerrainRampPlan) : Patch() {
        private val bounds = rampBounds(ramp)
        override val lowY get() = ramp.lowY
        override val highY get() = ramp.highY
        override val minX get() = bounds[0]
        override val maxX get() = bounds[1]
        override val minZ get() = bounds[2]
        override val maxZ get() = bounds[3]
        override fun heightAt(x: Double, z: Double): Double? = rampHeightAt(ramp, x, z)
    }

    /**
     * An adjacent lane starts later than its neighbour. Across this supported
     * band, interpolate from the neighbour's higher profile at the shared edge
     * to the original, trailing ramp. Near an inside corner the easing stays
     * below the linear blend while still matching the trailing strip's grade.
     */
    private class StaggerPatch(
        val plan: TerrainRampBlend,
        val trailing: TerrainRampPlan,
        val seam: Double,
        val sideSign: Int,
    ) : Patch() {
        private val edge = plan.edge
        val alongX = plan.alongX
        private val start = if (alongX) edge.lowX else edge.lowZ
        private val trailStart = if (alongX) trailing.lowX else trailing.lowZ
        private val alongMin = min(start, plan.end)
        private val alongMax = max(start, plan.end)
        override val minX = if (alongX) alongMin else edge.lateralMin
        override val maxX = if (alongX) alongMax else edge.lateralMax
        override val minZ = if (alongX) edge.lateralMin else alongMin
        override val maxZ = if (alongX) edge.lateralMax else alongMax
        override val lowY = edge.lowY
        override val highY = edge.highY

        fun cuts(xAxis: Boolean): List<Double> {
            val min = if (xAxis) minX else minZ
            val max = if (xAxis) maxX else maxZ
            val breaks = if (xAxis == alongX) listOf(min, trailStart, plan.crest, max).distinct().sorted()
                else listOf(min, max)
            return buildList {
                add(min)
                for ((from, to) in breaks.zipWithNext()) {
                    val cells = maxOf(1, ceil((to - from) / COUPLE_CELL).toInt())
                    for (cell in 1 until cells) add(from + (to - from) * cell / cells)
                    add(to)
                }
            }
        }

        fun touches(strip: StripPatch): Boolean {
            if (abs(strip.lowY - lowY) > HEIGHT_EPS || abs(strip.highY - highY) > HEIGHT_EPS) return false
            return if (alongX) {
                strip.minX < maxX - HEIGHT_EPS && strip.maxX > minX + HEIGHT_EPS &&
                    (abs(strip.maxZ - minZ) <= HEIGHT_EPS || abs(strip.minZ - maxZ) <= HEIGHT_EPS)
            } else {
                strip.minZ < maxZ - HEIGHT_EPS && strip.maxZ > minZ + HEIGHT_EPS &&
                    (abs(strip.maxX - minX) <= HEIGHT_EPS || abs(strip.minX - maxX) <= HEIGHT_EPS)
            }
        }

        override fun heightAt(x: Double, z: Double): Double? {
            if (!contains(x, z)) return null
            val along = if (alongX) x else z
            val across = if (alongX) z else x
            val u = (abs(across - seam) / (edge.lateralMax - edge.lateralMin)).coerceIn(0.0, 1.0)
            val first = ((along - start) / (plan.crest - start)).coerceIn(0.0, 1.0)
            val second = ((along - trailStart) / (plan.end - trailStart)).coerceIn(0.0, 1.0)
            val weight = if (plan.smooth) u * u * (3.0 - 2.0 * u) else u + u * u * (1.0 - u)
            val fraction = first + (second - first) * weight
            return lowY + (highY - lowY) * fraction
        }
    }

    private fun planStaggerBlends(
        boxes: BoxIndex,
        ramps: List<TerrainRampPlan>,
        corners: List<CornerPatch>,
        terrain: CompiledTerrain,
        gate: RampGate?,
    ): List<StaggerPatch> {
        if (ramps.size < 2) return emptyList()
        val byMin = ramps.groupBy { it.direction to q(it.lateralMin) }
        val byMax = ramps.groupBy { it.direction to q(it.lateralMax) }
        val result = ArrayList<StaggerPatch>()
        for (trailing in ramps) {
            val alongX = trailing.direction == RampDirection.EAST || trailing.direction == RampDirection.WEST
            val forward = if (trailing.direction == RampDirection.EAST || trailing.direction == RampDirection.SOUTH) 1 else -1
            val end = if (alongX) trailing.highX else trailing.highZ
            val neighbours = listOf(
                1 to byMax[trailing.direction to q(trailing.lateralMin)].orEmpty(),
                -1 to byMin[trailing.direction to q(trailing.lateralMax)].orEmpty(),
            )
            val bandLimit = (trailing.lateralMax - trailing.lateralMin) / neighbours.count { it.second.isNotEmpty() }.coerceAtLeast(1)
            for ((sideSign, candidates) in neighbours) {
                val seam = if (sideSign > 0) trailing.lateralMin else trailing.lateralMax
                for (leading in candidates) {
                    if (abs(leading.lowY - trailing.lowY) > HEIGHT_EPS ||
                        abs(leading.highY - trailing.highY) > HEIGHT_EPS) continue
                    val crest = if (alongX) leading.highX else leading.highZ
                    val stagger = (end - crest) * forward
                    if (stagger < -HEIGHT_EPS || stagger > trailing.runM + HEIGHT_EPS ||
                        leading.runM + stagger < trailing.runM - HEIGHT_EPS) continue
                    val width = min(terrain.stepM, bandLimit)
                    if (width <= HEIGHT_EPS) continue
                    val earlyGrade = leading.riseM / leading.runM
                    val lateGrade = trailing.riseM / trailing.runM
                    val difference = max(earlyGrade * (leading.runM + stagger - trailing.runM), lateGrade * stagger)
                    if (difference <= HEIGHT_EPS) continue
                    val gradeBound = kotlin.math.hypot(max(earlyGrade, lateGrade), 1.5 * difference / width)
                    if (gradeBound > terrain.maxGrade + HEIGHT_EPS) continue

                    val across = seam + sideSign * width
                    val edge = leading.copy(lateralMin = min(seam, across), lateralMax = max(seam, across))
                    val blend = TerrainRampBlend(edge, end, trailing.runM, smooth = true)
                    val firstPatch = StaggerPatch(blend, trailing, seam, sideSign)
                    val patch = if (corners.any { it.insideTurn && it.highY == firstPatch.highY && overlaps(it, firstPatch) }) {
                        StaggerPatch(blend.copy(smooth = false), trailing, seam, sideSign)
                    } else {
                        firstPatch
                    }
                    if (gate?.allowsBlend(patch.plan) == false) continue
                    if (!surfaceCovered(boxes, patch.minX, patch.maxX, patch.minZ, patch.maxZ, patch.lowY) ||
                        !volumeClear(boxes, patch.minX, patch.maxX, patch.minZ, patch.maxZ, patch.lowY, patch.highY)) continue
                    val shoulder = min(1.0, leading.lateralMax - leading.lateralMin)
                    val left = min(seam, seam - sideSign * shoulder)
                    val right = max(seam, seam - sideSign * shoulder)
                    val first = min(crest, end)
                    val last = max(crest, end)
                    val hasShoulder = if (last - first <= HEIGHT_EPS) true
                        else if (alongX) surfaceCovered(boxes, first, last, left, right, patch.highY)
                        else surfaceCovered(boxes, left, right, first, last, patch.highY)
                    if (!hasShoulder) continue
                    result += patch
                    break
                }
            }
        }
        return result
    }

    /**
     * Corner surface around the outside corner ([cornerX], [cornerZ]).
     *
     * [signX] and [signZ] point from the corner into the low quadrant. Along the
     * quadrant's two straight edges the surface has exactly the height of the strip
     * it touches. The outer rim is a circumscribed quarter ellipse. Each
     * facet is tangent to the ideal ellipse, so its gradient cannot exceed
     * the greater of the two adjacent strip grades.
     */
    private class CornerPatch(
        val cornerX: Double,
        val cornerZ: Double,
        val signX: Int,
        val signZ: Int,
        val runX: Double,
        val runZ: Double,
        val insideTurn: Boolean,
        override val lowY: Double,
        override val highY: Double,
        val companion: TerrainRampPlan?,
    ) : Patch() {
        override val minX get() = if (signX > 0) cornerX else cornerX - runX
        override val maxX get() = if (signX > 0) cornerX + runX else cornerX
        override val minZ get() = if (signZ > 0) cornerZ else cornerZ - runZ
        override val maxZ get() = if (signZ > 0) cornerZ + runZ else cornerZ

        val bounds = TerrainRampCorner(minX, maxX, minZ, maxZ, cornerX, cornerZ, lowY, highY, insideTurn)

        override fun heightAt(x: Double, z: Double): Double? {
            if (!contains(x, z)) return null
            val u = abs(x - cornerX) / runX
            val v = abs(z - cornerZ) / runZ
            // One diagonal plane meets both strip toes; the high platform clips
            // its upper half. All interior triangles on each side are coplanar.
            if (insideTurn) return lowY + (highY - lowY) * minOf(1.0, 2.0 - u - v)
            val sector = (atan2(v, u) / cornerSectorAngle).roundToInt()
            val (nx, nz) = cornerNormals[sector]
            val distance = u * nx + v * nz
            if (distance >= 1.0) return lowY
            return highY - (highY - lowY) * distance
        }

        fun addOuterFacets(addTriangle: (Vec3, Vec3, Vec3) -> Unit) {
            // Intersect the rim with real floor edges. A small outward adjustment
            // of the free coordinate balances the chord error between adjacent cuts.
            val apex = Vec3(cornerX, highY, cornerZ)
            val rim = ArrayList<Vec3>()
            fun point(x: Double, z: Double) = Vec3(cornerX + signX * x, lowY, cornerZ + signZ * z)
            rim.add(point(runX, 0.0))
            fun intersections(run: Double, other: Double, alongX: Boolean) {
                for (i in 1 until ceil(run).toInt()) {
                    val fraction = i / run
                    val distance = other * kotlin.math.sqrt(1.0 - fraction * fraction)
                    val offset = minOf(other, distance + (other - distance) * 0.15)
                    rim.add(if (alongX) point(i.toDouble(), offset) else point(offset, i.toDouble()))
                }
            }
            if (runX == 1.0 && runZ == 1.0) {
                // At maximum grade an inscribed chord would exceed the axial slope.
                rim.add(point(1.0, kotlin.math.sqrt(2.0) - 1.0))
                rim.add(point(kotlin.math.sqrt(2.0) - 1.0, 1.0))
            }
            intersections(runX, runZ, true)
            intersections(runZ, runX, false)
            rim.add(point(0.0, runZ))
            rim.sortBy { atan2(abs(it.z - cornerZ), abs(it.x - cornerX)) }
            for ((a, b) in rim.zipWithNext()) {
                if (signX == signZ) addTriangle(apex, b, a) else addTriangle(apex, a, b)
            }
        }
    }

    private fun sameLayer(a: Patch, b: Patch, maxClimb: Double): Boolean =
        max(a.lowY, a.highY) + maxClimb >= min(b.lowY, b.highY) - HEIGHT_EPS &&
            max(b.lowY, b.highY) + maxClimb >= min(a.lowY, a.highY) - HEIGHT_EPS

    private fun overlaps(a: Patch, b: Patch): Boolean =
        a.minX < b.maxX - HEIGHT_EPS && a.maxX > b.minX + HEIGHT_EPS &&
            a.minZ < b.maxZ - HEIGHT_EPS && a.maxZ > b.minZ + HEIGHT_EPS

    /**
     * Triangulate every generated slope as one continuous surface per layer.
     *
     * - Every vertex takes the **highest** same-layer patch at that point, so two
     *   overlapping ramps meet along a continuous crease instead of leaving a
     *   hump or a seam, and the corner cones join perpendicular strips.
     * - A cell is emitted only by the patch that is highest at the cell centre,
     *   so overlapping patches never produce two coincident surfaces.
     * - Strips that overlap nothing keep ~1 block quads (Bullet needs vertices
     *   under the wheels, see [build]); overlapping strips and corners use
     *   [COUPLE_CELL] so the crease is followed closely.
     * - Patches from another layer (a deck several blocks up) are ignored.
     */
    private fun addSurfacePatches(
        ramps: List<TerrainRampPlan>,
        corners: List<Patch>,
        terrain: CompiledTerrain,
        addQuad: (
            Double, Double, Double, Double, Double, Double,
            Double, Double, Double, Double, Double, Double,
        ) -> Unit,
        addTriangle: (Vec3, Vec3, Vec3) -> Unit,
    ) {
        val patches: List<Patch> = ramps.map { StripPatch(it) } + corners
        if (patches.isEmpty()) return
        val blends = corners.filterIsInstance<StaggerPatch>()
        val boundedGrade = terrain.maxGrade.isFinite()
        val layer = patches.indices.map { index ->
            patches.indices.filter { other ->
                val patch = patches[index]
                val neighbour = patches[other]
                // The legacy envelope samples shared boundaries too. A patch farther
                // than heightAt's tolerance cannot contribute to any of these vertices.
                val nearby = if (boundedGrade) index == other || overlaps(patch, neighbour) else
                    patch.minX <= neighbour.maxX + HEIGHT_EPS && patch.maxX >= neighbour.minX - HEIGHT_EPS &&
                        patch.minZ <= neighbour.maxZ + HEIGHT_EPS && patch.maxZ >= neighbour.minZ - HEIGHT_EPS
                nearby && sameLayer(patch, neighbour, terrain.maxClimbM)
            }
        }

        fun envelope(index: Int, x: Double, z: Double): Double? {
            var best: Double? = null
            for (other in layer[index]) {
                val height = patches[other].heightAt(x, z) ?: continue
                if (best == null || height > best) best = height
            }
            return best
        }

        fun owns(index: Int, x: Double, z: Double): Boolean {
            val own = patches[index].heightAt(x, z) ?: return false
            for (other in layer[index]) {
                if (other == index) continue
                val height = patches[other].heightAt(x, z) ?: continue
                if (height > own + HEIGHT_EPS) return false
                if (abs(height - own) <= HEIGHT_EPS && other < index) return false
            }
            return true
        }

        val overlap = BooleanArray(patches.size) { index ->
            layer[index].any { it != index && overlaps(patches[index], patches[it]) }
        }
        fun patchCuts(index: Int, xAxis: Boolean): List<Double> {
            val patch = patches[index]
            if (patch is StaggerPatch) return patch.cuts(xAxis)
            val fine = overlap[index] || patch is CornerPatch
            if (patch is StripPatch && !fine && blends.none { it.touches(patch) }) {
                if (xAxis == (patch.ramp.direction == RampDirection.EAST || patch.ramp.direction == RampDirection.WEST)) {
                    return if (xAxis) listOf(patch.minX, patch.maxX) else listOf(patch.minZ, patch.maxZ)
                }
            }
            val maxCell = 1.0
            val spanX = patch.maxX - patch.minX
            val spanZ = patch.maxZ - patch.minZ
            // Evenly subdivide non-integer runs (e.g. 1.05 m -> 2x 0.525 m) to avoid sliver triangles.
            val insideTurn = patch is CornerPatch && patch.insideTurn
            val divisionsX = maxOf(1, ceil(spanX / maxCell - 1.0e-9).toInt())
            val divisionsZ = maxOf(1, ceil(spanZ / maxCell - 1.0e-9).toInt())
            // Equal normalized steps put the oblique plateau boundary on cell
            // diagonals even when the two physical approach lengths differ.
            val nx = if (insideTurn) maxOf(divisionsX, divisionsZ) else divisionsX
            val nz = if (insideTurn) nx else divisionsZ
            val neighbours = if (patch is StripPatch) blends.filter { it.touches(patch) } else emptyList()
            return if (xAxis) sharedCuts(patch.minX, patch.maxX, nx, true, neighbours)
            else sharedCuts(patch.minZ, patch.maxZ, nz, false, neighbours)
        }

        // Blend and corner grids used to assign their overlapping cells on
        // different cuts. A single set of cuts makes ownership exclusive and
        // gives both sides of each interior edge the same vertices and heights.
        val transitionGrids = HashMap<Int, Pair<List<Double>, List<Double>>>()
        for (start in patches.indices) {
            if (patches[start] !is StaggerPatch || !overlap[start] || start in transitionGrids) continue
            val group = linkedSetOf(start)
            val queue = ArrayDeque<Int>()
            queue.addLast(start)
            while (queue.isNotEmpty()) {
                val index = queue.removeFirst()
                for (other in layer[index]) {
                    if (overlaps(patches[index], patches[other]) && group.add(other)) queue.addLast(other)
                }
            }
            val xs = group.flatMap { patchCuts(it, true) }.distinctBy(::q).sorted()
            val zs = group.flatMap { patchCuts(it, false) }.distinctBy(::q).sorted()
            for (index in group) transitionGrids[index] = xs to zs
        }

        for ((index, patch) in patches.withIndex()) {
            if (patch is CornerPatch && !patch.insideTurn && !overlap[index]) {
                patch.addOuterFacets(addTriangle)
                continue
            }
            val insideTurn = patch is CornerPatch && patch.insideTurn
            val fine = patch !is StripPatch || overlap[index]
            val grid = transitionGrids[index]
            val xs = grid?.first?.filter { it >= patch.minX - HEIGHT_EPS && it <= patch.maxX + HEIGHT_EPS }
                ?: patchCuts(index, true)
            val zs = grid?.second?.filter { it >= patch.minZ - HEIGHT_EPS && it <= patch.maxZ + HEIGHT_EPS }
                ?: patchCuts(index, false)
            for (ix in 0 until xs.lastIndex) {
                val x = xs[ix]
                val x1 = xs[ix + 1]
                for (iz in 0 until zs.lastIndex) {
                    val z = zs[iz]
                    val z1 = zs[iz + 1]
                    if (owns(index, (x + x1) * 0.5, (z + z1) * 0.5)) {
                        val h00 = envelope(index, x, z)
                        val h01 = envelope(index, x, z1)
                        val h11 = envelope(index, x1, z1)
                        val h10 = envelope(index, x1, z)
                        if (h00 != null && h01 != null && h11 != null && h10 != null) {
                            // A corner cell entirely at floor height would duplicate
                            // the block top that is already in the mesh.
                            val flat = patch !is StripPatch &&
                                maxOf(h00, h01, h11, h10) <= patch.lowY + HEIGHT_EPS
                            if (!flat) {
                                // Strip intersections form valleys; corner caps form ridges.
                                // Choosing the other diagonal invents a steeper triangle across the crease.
                                val flip = if (patch is CornerPatch) h00 + h11 < h01 + h10 else h00 + h11 > h01 + h10
                                if ((boundedGrade || insideTurn) && fine && flip) {
                                    addQuad(x, h01, z1, x1, h11, z1, x1, h10, z, x, h00, z)
                                } else {
                                    addQuad(x, h00, z, x, h01, z1, x1, h11, z1, x1, h10, z)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun evenlySpaced(min: Double, max: Double, cells: Int): List<Double> =
        List(cells + 1) { index -> if (index == cells) max else min + (max - min) * index / cells }

    private fun sharedCuts(min: Double, max: Double, cells: Int, xAxis: Boolean, neighbours: List<StaggerPatch>): List<Double> {
        val base = evenlySpaced(min, max, cells)
        val shared = neighbours.filter { it.alongX == xAxis }
        if (shared.isEmpty()) return base
        val unshared = base.filter { point ->
            point == min || point == max || shared.none {
                if (xAxis) point > it.minX + HEIGHT_EPS && point < it.maxX - HEIGHT_EPS
                else point > it.minZ + HEIGHT_EPS && point < it.maxZ - HEIGHT_EPS
            }
        }
        val seamCuts = shared.flatMap { it.cuts(xAxis) }.filter { it > min + HEIGHT_EPS && it < max - HEIGHT_EPS }
        return (unshared + seamCuts).distinctBy(::q).sorted()
    }

    /**
     * Outside corners where two perpendicular ramps of the same rise meet.
     *
     * Ramp A climbs along X onto face `x = X0`, ramp B climbs along Z onto face
     * `z = Z0`. They share the outside corner (X0, Z0) of one raised block when
     * A's lateral range starts at Z0 on B's raised side and B's starts at X0 on
     * A's raised side. The low quadrant between them gets a [CornerPatch], but
     * only over real, unobstructed low surface.
     */
    private fun planCorners(boxes: BoxIndex, strips: List<RampStrip>, maxGrade: Double, gate: RampGate?): List<CornerPatch> {
        val out = ArrayList<CornerPatch>()
        val seen = HashSet<TerrainRampCorner>()
        val alongX = strips.filter { it.ramp.direction == RampDirection.EAST || it.ramp.direction == RampDirection.WEST }
        val alongZ = strips.filter { it.ramp.direction == RampDirection.SOUTH || it.ramp.direction == RampDirection.NORTH }
        for (xStrip in alongX) for (zStrip in alongZ) {
            if (xStrip.companionOnly && zStrip.companionOnly) continue
            val a = xStrip.ramp
            val b = zStrip.ramp
            if (abs(a.lowY - b.lowY) > HEIGHT_EPS || abs(a.highY - b.highY) > HEIGHT_EPS) continue
            val climbX = if (a.direction == RampDirection.EAST) 1 else -1
            val climbZ = if (b.direction == RampDirection.SOUTH) 1 else -1
            val cornerX = a.highX
            val cornerZ = b.highZ
            // A's strip must start at the corner and run onto B's raised side;
            // B's strip must start at the corner and run onto A's raised side.
            val aStart = if (climbZ > 0) a.lateralMin else a.lateralMax
            val bStart = if (climbX > 0) b.lateralMin else b.lateralMax
            val outside = abs(aStart - cornerZ) <= HEIGHT_EPS && abs(bStart - cornerX) <= HEIGHT_EPS
            val inside = !outside
            if (outside && (xStrip.companionOnly || zStrip.companionOnly)) continue
            var fraction = 1.0
            if (inside) {
                if (cornerX < b.lateralMin - HEIGHT_EPS || cornerX > b.lateralMax + HEIGHT_EPS ||
                    cornerZ < a.lateralMin - HEIGHT_EPS || cornerZ > a.lateralMax + HEIGHT_EPS) continue
                // Clip the join to the two actual shoulders. Equal fractions of the
                // approach runs meet at the same height, including short three-block Ls.
                val armX = if (climbX > 0) cornerX - b.lateralMin else b.lateralMax - cornerX
                val armZ = if (climbZ > 0) cornerZ - a.lateralMin else a.lateralMax - cornerZ
                fraction = minOf(1.0, armX / a.runM, armZ / b.runM)
                if (fraction * minOf(a.runM, b.runM) <= HEIGHT_EPS) continue
            }
            // Each triangle's two gradient components are bounded by the two strip grades.
            if (inside && kotlin.math.hypot(a.riseM / a.runM, b.riseM / b.runM) > maxGrade + HEIGHT_EPS) continue
            val companion = when {
                xStrip.companionOnly -> cornerShoulder(a, cornerZ, cornerZ - climbZ * b.runM * fraction)
                zStrip.companionOnly -> cornerShoulder(b, cornerX, cornerX - climbX * a.runM * fraction)
                else -> null
            }
            val corner = CornerPatch(
                cornerX = cornerX,
                cornerZ = cornerZ,
                signX = -climbX,
                signZ = -climbZ,
                runX = a.runM * fraction,
                runZ = b.runM * fraction,
                insideTurn = inside,
                lowY = if (fraction == 1.0) a.lowY else a.highY - fraction * a.riseM,
                highY = a.highY,
                companion = companion,
            )
            if (!seen.add(corner.bounds) || (gate != null && !gate.allowsCorner(corner.bounds))) continue
            if (!surfaceCovered(boxes, corner.minX, corner.maxX, corner.minZ, corner.maxZ, a.lowY)) continue
            if (!volumeClear(boxes, corner.minX, corner.maxX, corner.minZ, corner.maxZ, a.lowY, a.highY)) continue
            out += corner
        }
        return out
    }

    /** Keep only the whole collision cells needed to join the perpendicular shoulder. */
    private fun cornerShoulder(ramp: TerrainRampPlan, from: Double, to: Double): TerrainRampPlan {
        val low = max(ramp.lateralMin, floor(min(from, to) + HEIGHT_EPS))
        val high = min(ramp.lateralMax, ceil(max(from, to) - HEIGHT_EPS))
        val middle = (low + high) * 0.5
        val foot = rampPoint(ramp, 0.0, middle)
        val top = rampPoint(ramp, ramp.runM, middle)
        return ramp.copy(lowX = foot.x, lowZ = foot.z, highX = top.x, highZ = top.z, lateralMin = low, lateralMax = high)
    }

    /** True when no box occupies the column above [lowY] and below [highY] over the rectangle. */
    private fun volumeClear(
        boxes: BoxIndex,
        minX: Double,
        maxX: Double,
        minZ: Double,
        maxZ: Double,
        lowY: Double,
        highY: Double,
    ): Boolean {
        for (box in boxes.query(minX, maxX, minZ, maxZ)) {
            if (box.maxX <= minX + HEIGHT_EPS || box.minX >= maxX - HEIGHT_EPS) continue
            if (box.maxZ <= minZ + HEIGHT_EPS || box.minZ >= maxZ - HEIGHT_EPS) continue
            if (box.maxY > lowY + HEIGHT_EPS && box.minY < highY - HEIGHT_EPS) return false
        }
        return true
    }

    /**
     * True when the ramp's swept volume plus [MIN_RAMP_HEADROOM_M] above [highY] is unobstructed.
     * Rejects zero-clearance blind pockets beneath floating stairs/overhangs without clipping
     * drivable tunnels, bridges or archways.
     */
    private fun rampHeadroomClear(
        boxes: BoxIndex,
        minX: Double,
        maxX: Double,
        minZ: Double,
        maxZ: Double,
        lowY: Double,
        highY: Double,
    ): Boolean = volumeClear(boxes, minX, maxX, minZ, maxZ, lowY, highY + MIN_RAMP_HEADROOM_M)

    /**
     * Uniform cell index over the detached boxes. Every geometric query in the
     * planner touches a few cells instead of every box in the window.
     */
    private class BoxIndex(val boxes: List<TerrainBox>) {
        private val cells = Long2ObjectOpenHashMap<MutableList<Int>>()

        init {
            boxes.forEachIndexed { index, box ->
                val x0 = floor(box.minX + 1.0e-7).toInt()
                val x1 = ceil(box.maxX - 1.0e-7).toInt() - 1
                val z0 = floor(box.minZ + 1.0e-7).toInt()
                val z1 = ceil(box.maxZ - 1.0e-7).toInt() - 1
                for (x in x0..x1) for (z in z0..z1) cells.getOrPut(key(x, z)) { ArrayList(2) }.add(index)
            }
        }

        /** Recover integer block edges inside greedily merged boxes. A partial
         * shape contributes its own bounds. Keep stacked decks independent. */
        fun edgeHeight(p: Vec3): Double? {
            var support = Double.NEGATIVE_INFINITY
            val gridX = p.x == floor(p.x)
            val gridZ = p.z == floor(p.z)
            for (x in floor(p.x - HEIGHT_EPS).toInt()..floor(p.x + HEIGHT_EPS).toInt()) {
                for (z in floor(p.z - HEIGHT_EPS).toInt()..floor(p.z + HEIGHT_EPS).toInt()) {
                    val bucket = cells[key(x, z)] ?: continue
                    for (index in bucket) {
                        val box = boxes[index]
                        if (p.x !in box.minX..box.maxX || p.z !in box.minZ..box.maxZ || p.y < box.minY) continue
                        val edgeX = gridX || p.x == box.minX || p.x == box.maxX
                        val edgeZ = gridZ || p.z == box.minZ || p.z == box.maxZ
                        if (!edgeX && !edgeZ) continue
                        if (p.y == box.maxY || edgeX && edgeZ && p.y <= box.maxY) return p.y
                        if (box.maxY < p.y) support = maxOf(support, box.maxY)
                    }
                }
            }
            return support.takeIf { it.isFinite() }
        }

        fun query(minX: Double, maxX: Double, minZ: Double, maxZ: Double): List<TerrainBox> {
            val x0 = floor(minX + 1.0e-7).toInt()
            val x1 = ceil(maxX - 1.0e-7).toInt() - 1
            val z0 = floor(minZ + 1.0e-7).toInt()
            val z1 = ceil(maxZ - 1.0e-7).toInt() - 1
            if (x0 == x1 && z0 == z1) {
                return cells[key(x0, z0)].orEmpty().map { boxes[it] }
            }
            val seen = HashSet<Int>()
            val out = ArrayList<TerrainBox>()
            for (x in x0..maxOf(x0, x1)) for (z in z0..maxOf(z0, z1)) {
                for (index in cells[key(x, z)].orEmpty()) if (seen.add(index)) out += boxes[index]
            }
            return out
        }

        private fun key(x: Int, z: Int): Long = (x.toLong() shl 32) xor (z.toLong() and 0xffffffffL)
    }

    /** Point on the ramp, [along] metres up the climb and [lateral] on the face. */
    private fun rampPoint(ramp: TerrainRampPlan, along: Double, lateral: Double): Vec3 {
        val t = if (ramp.runM <= 1.0e-9) 0.0 else along / ramp.runM
        val y = ramp.lowY + (ramp.highY - ramp.lowY) * t
        return when (ramp.direction) {
            RampDirection.EAST -> Vec3(ramp.lowX + along, y, lateral)
            RampDirection.WEST -> Vec3(ramp.lowX - along, y, lateral)
            RampDirection.SOUTH -> Vec3(lateral, y, ramp.lowZ + along)
            RampDirection.NORTH -> Vec3(lateral, y, ramp.lowZ - along)
        }
    }

    private fun planRamps(
        boxes: BoxIndex,
        terrain: CompiledTerrain,
        gate: RampGate?,
        regional: TrackedTerrainRegion,
    ): List<RampStrip> {
        if (terrain.stepM <= MIN_RISE || terrain.maxClimbM <= MIN_RISE) return emptyList()
        val cells = cellTops(boxes.boxes)
        if (cells.isEmpty()) return emptyList()
        val candidates = ArrayList<Candidate>()
        val regionalRises = ArrayList<RegionalRise>()
        val legacyEdges = HashMap<Candidate, Pair<RampGround, RampGround>>()
        val footprint = gate?.exclusion
        // Local motion may approach one arm of an L with the other arm parallel
        // to travel. Consider it only in conjunction with a forward strip.
        val considerCornerShoulders = gate?.exclusion != null && terrain.runPerRise != null
        val directions = arrayOf(
            RampDirection.EAST to (1 to 0),
            RampDirection.WEST to (-1 to 0),
            RampDirection.SOUTH to (0 to 1),
            RampDirection.NORTH to (0 to -1),
        )
        for ((cellKey, tops) in cells) {
            val x = cellX(cellKey)
            val z = cellZ(cellKey)
            val sorted = tops.sorted()
            for (lowY in sorted) {
                for ((direction, delta) in directions) {
                    val highX = x + delta.first
                    val highZ = z + delta.second
                    val highTops = cells[cellKey(highX, highZ)] ?: continue
                    val highY = highTops.asSequence()
                        .filter { terrain.allowsStepRise(lowY, it) }
                        .sorted()
                        .firstOrNull { connectedRiser(boxes, RampGround(highX, highZ, it), lowY) }
                        ?: continue
                    val face = when (direction) {
                        RampDirection.EAST -> x + 1.0
                        RampDirection.WEST -> x.toDouble()
                        RampDirection.SOUTH -> z + 1.0
                        RampDirection.NORTH -> z.toDouble()
                    }
                    val lateralCell = if (direction == RampDirection.EAST || direction == RampDirection.WEST) z else x
                    val rise = highY - lowY
                    val targetRun = terrain.targetRunFor(rise, gate?.speedBand ?: 0)
                    val preservedRun = gate?.preservedRun(direction, face, lateralCell, lowY, highY)
                    val desiredRun = preservedRun ?: targetRun
                    val available = coveredApproachLength(boxes, direction, face, desiredRun, lateralCell, lowY, highY)
                    if (available <= MIN_RISE || !terrain.acceptsRun(rise, available)) continue
                    val minRunByPolicy = max(terrain.minRunM, rise / terrain.maxGrade)
                    val minFeasible = if (terrain.runPerRise != null) {
                        max(minRunByPolicy, min(desiredRun, max(MIN_FALLBACK_RUN_M, rise * MIN_FEASIBLE_RUN_PER_RISE)))
                    } else {
                        minRunByPolicy
                    }
                    if (available < minFeasible - HEIGHT_EPS) continue
                    val high = highFootprint(direction, x, z, lateralCell)
                    if (!surfaceCovered(boxes, high[0], high[1], high[2], high[3], highY)) continue
                    val low = RampGround(x, z, lowY)
                    val crest = RampGround(highX, highZ, highY)
                    // Full supported ground is planned in world space. Only partial blocks
                    // need the independent strip and stair solver below.
                    if (terrain.runPerRise != null && solidRiser(boxes, crest, lowY) &&
                        surfaceCovered(boxes, x.toDouble(), x + 1.0, z.toDouble(), z + 1.0, lowY)
                    ) {
                        val run = if (footprint == null) available else {
                            clearedRun(gate, direction, face, lateralCell, lowY, highY, minFeasible, available,
                                allDirections = true) ?: available
                        }
                        // A shortened approach can use the last full supported cell. This
                        // keeps clearance cuts local to the foot instead of subdividing a
                        // whole terrace at each small change of chassis orientation.
                        val floored = floor(run)
                        val aligned = if (run < targetRun && floored > MIN_RISE &&
                            floored >= minFeasible - HEIGHT_EPS && terrain.acceptsRun(rise, floored)
                        ) {
                            floored
                        } else {
                            run
                        }
                        regionalRises.add(RegionalRise(low, crest, aligned))
                        if (gate?.regionalSurface == true) continue
                    }
                    val directRun = if (gate == null) available else clearedRun(gate, direction, face, lateralCell, lowY, highY, minFeasible, available)
                    val chosenRun = directRun ?: gate?.takeIf { considerCornerShoulders }?.let {
                        clearedRun(it, direction, face, lateralCell, lowY, highY, minFeasible, available,
                            forCornerShoulder = true)
                    }
                    if (chosenRun == null || !terrain.acceptsRun(rise, chosenRun)) continue
                    val candidate = Candidate(
                        direction = direction,
                        face = face,
                        lowY = lowY,
                        highY = highY,
                        step = chosenRun,
                        lateralCell = lateralCell,
                        companionOnly = directRun == null,
                    )
                    candidates.add(candidate)
                    legacyEdges[candidate] = low to crest
                }
            }
        }
        regional.plan(
            rises = regionalRises,
            terrain = terrain,
            gate = gate,
            tops = { x, z -> cells[cellKey(x, z)].orEmpty() },
            hasClearSupport = { x0, x1, z0, z1, floorY, highest ->
                surfaceCovered(boxes, x0, x1, z0, z1, floorY) &&
                    if (highest > floorY + MIN_RISE) rampHeadroomClear(boxes, x0, x1, z0, z1, floorY, highest)
                    else volumeClear(boxes, x0, x1, z0, z1, floorY, highest)
            },
            hasSolidStep = { cell, base -> solidRiser(boxes, cell, base) },
        )
        if (regional.replaced.isNotEmpty()) candidates.removeAll { legacyEdges[it] in regional.replaced }
        planStairCandidates(boxes, cells, terrain, gate, candidates)
        if (candidates.isEmpty()) return emptyList()

        val grouped = LinkedHashMap<CandidateKey, MutableList<Candidate>>()
        // Opposing strips meet on the real floor, including callers without a motion gate.
        val lanes = candidates.groupBy { Triple(it.lateralCell, it.lowY, it.direction) }
        for (original in candidates) {
            val opposite = when (original.direction) {
                RampDirection.EAST -> RampDirection.WEST
                RampDirection.WEST -> RampDirection.EAST
                RampDirection.NORTH -> RampDirection.SOUTH
                RampDirection.SOUTH -> RampDirection.NORTH
            }
            val sign = if (original.direction == RampDirection.EAST || original.direction == RampDirection.SOUTH) 1 else -1
            var run = original.step
            for (other in lanes[Triple(original.lateralCell, original.lowY, opposite)].orEmpty()) {
                val width = (original.face - other.face) * sign
                if (terrain.runPerRise == null && width > 0 && width < original.step + other.step) run = min(run, width * 0.5)
            }
            if (!terrain.acceptsRun(original.highY - original.lowY, run)) continue
            val candidate = if (run == original.step) original else original.copy(step = run)
            val key = CandidateKey(
                candidate.direction,
                q(candidate.face),
                q(candidate.lowY),
                q(candidate.highY),
                q(candidate.step),
                candidate.companionOnly,
            )
            grouped.getOrPut(key) { ArrayList() }.add(candidate)
        }

        val ramps = ArrayList<RampStrip>()
        for ((key, list) in grouped) {
            list.sortBy { it.lateralCell }
            var start = 0
            while (start < list.size) {
                var end = start
                while (end + 1 < list.size && list[end + 1].lateralCell == list[end].lateralCell + 1) end++
                val first = list[start]
                val last = list[end]
                // World coordinates are kept absolute here; the mesh builder
                // subtracts the proxy origin exactly once.
                val worldLatMin = first.lateralCell.toDouble()
                val worldLatMax = last.lateralCell + 1.0
                val ramp = when (key.direction) {
                    RampDirection.EAST, RampDirection.WEST -> {
                        val lowX = if (key.direction == RampDirection.EAST) first.face - first.step else first.face + first.step
                        TerrainRampPlan(
                            direction = key.direction,
                            lowX = lowX,
                            lowY = first.lowY,
                            lowZ = (worldLatMin + worldLatMax) * .5,
                            highX = first.face,
                            highY = first.highY,
                            highZ = (worldLatMin + worldLatMax) * .5,
                            lateralMin = worldLatMin,
                            lateralMax = worldLatMax,
                            riseM = first.highY - first.lowY,
                            runM = first.step,
                        )
                    }
                    RampDirection.SOUTH, RampDirection.NORTH -> {
                        val lowZ = if (key.direction == RampDirection.SOUTH) first.face - first.step else first.face + first.step
                        TerrainRampPlan(
                            direction = key.direction,
                            lowX = (worldLatMin + worldLatMax) * .5,
                            lowY = first.lowY,
                            lowZ = lowZ,
                            highX = (worldLatMin + worldLatMax) * .5,
                            highY = first.highY,
                            highZ = first.face,
                            lateralMin = worldLatMin,
                            lateralMax = worldLatMax,
                            riseM = first.highY - first.lowY,
                            runM = first.step,
                        )
                    }
                }
                ramps += RampStrip(ramp, key.companionOnly)
                start = end + 1
            }
        }
        return ramps
    }

    /**
     * True when solid geometry connects [lowY] up to [crest.y] inside the column without a
     * floating deck gap (> [MAX_RISER_UNDER_GAP_M]). Prevents ground floors from spawning
     * penetrating ramps into the underside of floating blocks, bridges or elevated staircases.
     */
    private fun connectedRiser(boxes: BoxIndex, crest: RampGround, lowY: Double): Boolean {
        val column = boxes.query(crest.x.toDouble(), crest.x + 1.0, crest.z.toDouble(), crest.z + 1.0)
        var solidTop = lowY
        for (box in column.sortedBy { it.minY }) {
            if (box.maxX <= crest.x + HEIGHT_EPS || box.minX >= crest.x + 1.0 - HEIGHT_EPS ||
                box.maxZ <= crest.z + HEIGHT_EPS || box.minZ >= crest.z + 1.0 - HEIGHT_EPS) continue
            if (box.maxY <= lowY + HEIGHT_EPS) continue
            if (box.minY > solidTop + MAX_RISER_UNDER_GAP_M + HEIGHT_EPS) break
            solidTop = maxOf(solidTop, box.maxY)
            if (solidTop >= crest.y - HEIGHT_EPS) return true
        }
        return false
    }

    /** Full-width solid material must connect the lip to the lower level; an elevated deck is a separate layer. */
    private fun solidRiser(boxes: BoxIndex, crest: RampGround, lowY: Double): Boolean {
        val column = boxes.query(crest.x.toDouble(), crest.x + 1.0, crest.z.toDouble(), crest.z + 1.0)
        var solidTop = lowY
        for (box in column.sortedBy { it.minY }) {
            if (box.minY > solidTop + HEIGHT_EPS) break
            if (box.minX > crest.x + HEIGHT_EPS || box.maxX < crest.x + 1.0 - HEIGHT_EPS ||
                box.minZ > crest.z + HEIGHT_EPS || box.maxZ < crest.z + 1.0 - HEIGHT_EPS) continue
            solidTop = maxOf(solidTop, box.maxY)
            if (solidTop >= crest.y - HEIGHT_EPS) return true
        }
        return false
    }

    /** Longest cleared approach, in metres, within the terrain's supported run interval. */
    private fun clearedRun(
        gate: RampGate, direction: RampDirection, face: Double, lateralCell: Int,
        lowY: Double, highY: Double, minimum: Double, available: Double,
        forCornerShoulder: Boolean = false,
        allDirections: Boolean = false,
    ): Double? {
        fun allowed(run: Double): Boolean {
            val foot = rampFootprint(direction, face, run, lateralCell)
            if (allDirections) {
                return gate.exclusion?.clearsRamp(direction, foot[0], foot[1], foot[2], foot[3], lowY, highY) != false
            }
            return gate.allowsCandidate(direction, face, lateralCell, foot[0], foot[1], foot[2], foot[3], lowY, highY,
                forCornerShoulder = forCornerShoulder)
        }
        if (allowed(available)) return available
        if (minimum >= available - HEIGHT_EPS || !allowed(minimum)) return null
        // Shorten a supported toe if the complete run would overlap the vehicle.
        var lo = minimum
        var hi = available
        repeat(6) {
            val middle = 0.5 * (lo + hi)
            if (allowed(middle)) lo = middle else hi = middle
        }
        val snapped = max(minimum, floor(lo / EXCLUSION_SHRINK_QUANT_M + 1.0e-7) * EXCLUSION_SHRINK_QUANT_M)
        return snapped.takeIf { allowed(it) }
    }

    /**
     * Generates ramp candidates for solid two-tier stair blocks (full-cell lower half + far-half
     * upper step) whose split top would otherwise fail full-cell [surfaceCovered].
     *
     * For consecutive stairs, the preceding stair's far half provides 0.5 m of real support at
     * [baseY], giving a seamless 1.0 m (45°) ramp from `cellEdge - 0.5` to `cellEdge + 0.5` that
     * completely blankets both crisp stair edges. For an isolated stair on flat ground, the ramp
     * extends up to [CompiledTerrain.stepM] (2.0 m max) over real approach ground.
     */
    private fun planStairCandidates(
        boxes: BoxIndex,
        cells: Map<Long, List<Double>>,
        terrain: CompiledTerrain,
        gate: RampGate?,
        out: MutableList<Candidate>,
    ) {
        // Fast O(N) short-circuit: skip stair detection completely when no sub-block slab/stair boxes exist.
        if (boxes.boxes.none { val h = it.maxY - it.minY; h > STAIR_MIN_STEP_M && h <= STAIR_MAX_STEP_M + HEIGHT_EPS }) {
            return
        }
        val directions = arrayOf(
            RampDirection.EAST,
            RampDirection.WEST,
            RampDirection.SOUTH,
            RampDirection.NORTH,
        )
        for (cellKey in cells.keys) {
            val x = cellX(cellKey)
            val z = cellZ(cellKey)
            val cx0 = x.toDouble()
            val cx1 = cx0 + 1.0
            val cz0 = z.toDouble()
            val cz1 = cz0 + 1.0
            val cellBoxes = boxes.query(cx0, cx1, cz0, cz1)
            if (cellBoxes.size < 2) continue

            val baseTiers = ArrayList<Pair<Double, Double>>(2)
            for (box in cellBoxes) {
                if (box.minX > cx0 + HEIGHT_EPS || box.maxX < cx1 - HEIGHT_EPS) continue
                if (box.minZ > cz0 + HEIGHT_EPS || box.maxZ < cz1 - HEIGHT_EPS) continue
                val h = box.maxY - box.minY
                if (h > STAIR_MIN_STEP_M && h <= STAIR_MAX_STEP_M + HEIGHT_EPS) {
                    val pair = box.minY to box.maxY
                    if (baseTiers.none { abs(it.first - pair.first) <= HEIGHT_EPS && abs(it.second - pair.second) <= HEIGHT_EPS }) {
                        baseTiers += pair
                    }
                }
            }
            if (baseTiers.isEmpty()) continue

            for ((baseY, midY) in baseTiers) {
                for (direction in directions) {
                    val nearRect = when (direction) {
                        RampDirection.EAST -> doubleArrayOf(cx0, cx0 + 0.5, cz0, cz1)
                        RampDirection.WEST -> doubleArrayOf(cx0 + 0.5, cx1, cz0, cz1)
                        RampDirection.SOUTH -> doubleArrayOf(cx0, cx1, cz0, cz0 + 0.5)
                        RampDirection.NORTH -> doubleArrayOf(cx0, cx1, cz0 + 0.5, cz1)
                    }
                    val farRect = when (direction) {
                        RampDirection.EAST -> doubleArrayOf(cx0 + 0.5, cx1, cz0, cz1)
                        RampDirection.WEST -> doubleArrayOf(cx0, cx0 + 0.5, cz0, cz1)
                        RampDirection.SOUTH -> doubleArrayOf(cx0, cx1, cz0 + 0.5, cz1)
                        RampDirection.NORTH -> doubleArrayOf(cx0, cx1, cz0, cz0 + 0.5)
                    }
                    // Identify the upper half-step top inside farRect above midY.
                    var highY = Double.NaN
                    for (box in cellBoxes) {
                        if (box.maxY <= midY + STAIR_MIN_STEP_M || box.maxY > midY + STAIR_MAX_STEP_M + HEIGHT_EPS) continue
                        if (box.minY > midY + HEIGHT_EPS) continue
                        if (box.maxX <= farRect[0] + HEIGHT_EPS || box.minX >= farRect[1] - HEIGHT_EPS) continue
                        if (box.maxZ <= farRect[2] + HEIGHT_EPS || box.minZ >= farRect[3] - HEIGHT_EPS) continue
                        if (highY.isNaN() || box.maxY < highY) highY = box.maxY
                    }
                    if (highY.isNaN()) continue
                    if (highY - baseY > terrain.maxClimbM + HEIGHT_EPS) continue
                    if (!surfaceCovered(boxes, farRect[0], farRect[1], farRect[2], farRect[3], highY)) continue
                    // Near half must be open above midY so full solid cubes are excluded.
                    if (!volumeClear(boxes, nearRect[0], nearRect[1], nearRect[2], nearRect[3], midY, highY)) continue

                    val lateralCell = if (direction == RampDirection.EAST || direction == RampDirection.WEST) z else x
                    val face = when (direction) {
                        RampDirection.EAST, RampDirection.WEST -> cx0 + 0.5
                        RampDirection.SOUTH, RampDirection.NORTH -> cz0 + 0.5
                    }
                    val cellEdge = when (direction) {
                        RampDirection.EAST -> cx0
                        RampDirection.WEST -> cx1
                        RampDirection.SOUTH -> cz0
                        RampDirection.NORTH -> cz1
                    }
                    val stairRise = highY - baseY
                    val upperRise = (highY - midY).coerceAtLeast(HEIGHT_EPS)
                    // Minimum run that keeps the ramp plane at or above the lower stair lip (midY at cellEdge).
                    val minBlanketRun = 0.5 * stairRise / upperRise
                    val targetRun = terrain.targetRunFor(stairRise, gate?.speedBand ?: 0)
                    val preservedRun = gate?.preservedRun(direction, face, lateralCell, baseY, highY)
                    val desiredStairRun = max(minBlanketRun, preservedRun ?: targetRun).coerceAtMost(terrain.stepM)
                    val maxExtra = (desiredStairRun - 0.5).coerceAtLeast(0.0)
                    var extraApproach = 0.0
                    if (maxExtra > 1.0e-9) {
                        val fullExtra = approachSlice(direction, cellEdge, 0.0, maxExtra, lateralCell)
                        if (surfaceCovered(boxes, fullExtra[0], fullExtra[1], fullExtra[2], fullExtra[3], baseY) &&
                            rampHeadroomClear(boxes, fullExtra[0], fullExtra[1], fullExtra[2], fullExtra[3], baseY, highY)
                        ) {
                            extraApproach = maxExtra
                        } else {
                            while (extraApproach < maxExtra - 1.0e-9) {
                                val next = min(maxExtra, extraApproach + STAIR_APPROACH_SLICE_M)
                                val slice = approachSlice(direction, cellEdge, extraApproach, next, lateralCell)
                                if (!surfaceCovered(boxes, slice[0], slice[1], slice[2], slice[3], baseY) ||
                                    !rampHeadroomClear(boxes, slice[0], slice[1], slice[2], slice[3], baseY, highY)
                                ) {
                                    break
                                }
                                extraApproach = next
                            }
                        }
                    }

                    val rampLowY: Double
                    val rampStep: Double
                    if (extraApproach >= minBlanketRun - 0.5 - HEIGHT_EPS) {
                        rampLowY = baseY
                        rampStep = min(desiredStairRun, 0.5 + extraApproach)
                    } else {
                        // Cliff-edge stair with no low ground ahead: only ramp the supported internal tread.
                        rampLowY = midY
                        rampStep = 0.5
                    }
                    if (!terrain.acceptsRun(highY - rampLowY, rampStep)) continue
                    val foot = rampFootprint(direction, face, rampStep, lateralCell)
                    if (gate != null && !gate.allowsCandidate(direction, face, lateralCell, foot[0], foot[1], foot[2], foot[3], rampLowY, highY)) {
                        continue
                    }
                    out += Candidate(
                        direction = direction,
                        face = face,
                        lowY = rampLowY,
                        highY = highY,
                        step = rampStep,
                        lateralCell = lateralCell,
                    )
                }
            }
        }
    }

    /**
     * Metres of real, unobstructed [lowY] surface available behind [face], capped by [step].
     *
     * Fast-paths full coverage in one check, and otherwise walks in sub-block slices with
     * binary refinement so continuous non-integer ramp runs stop cleanly at real ledges or
     * opposing obstacles without spanning air or clipping walls.
     */
    private fun coveredApproachLength(
        boxes: BoxIndex,
        direction: RampDirection,
        face: Double,
        step: Double,
        lateralCell: Int,
        lowY: Double,
        highY: Double,
    ): Double {
        if (step <= MIN_RISE) return 0.0
        val full = approachSlice(direction, face, 0.0, step, lateralCell)
        if (surfaceCovered(boxes, full[0], full[1], full[2], full[3], lowY) &&
            rampHeadroomClear(boxes, full[0], full[1], full[2], full[3], lowY, highY)
        ) {
            return step
        }
        var covered = 0.0
        while (covered < step - 1.0e-9) {
            val next = min(step, covered + APPROACH_COARSE_SLICE_M)
            val slice = approachSlice(direction, face, covered, next, lateralCell)
            if (!surfaceCovered(boxes, slice[0], slice[1], slice[2], slice[3], lowY) ||
                !rampHeadroomClear(boxes, slice[0], slice[1], slice[2], slice[3], lowY, highY)
            ) {
                // Fast prune: if even the first 2.5 cm beyond `covered` is missing/blocked
                // (the common integer block-edge boundary), stop immediately with zero bisection.
                val probeEnd = min(next, covered + APPROACH_QUANT_M)
                if (probeEnd - covered <= HEIGHT_EPS) break
                val probe = approachSlice(direction, face, covered, probeEnd, lateralCell)
                if (!surfaceCovered(boxes, probe[0], probe[1], probe[2], probe[3], lowY) ||
                    !rampHeadroomClear(boxes, probe[0], probe[1], probe[2], probe[3], lowY, highY)
                ) {
                    break
                }
                var lo = probeEnd
                var hi = next
                repeat(APPROACH_REFINE_STEPS) {
                    val mid = 0.5 * (lo + hi)
                    if (mid - lo <= HEIGHT_EPS) return@repeat
                    val sub = approachSlice(direction, face, lo, mid, lateralCell)
                    if (surfaceCovered(boxes, sub[0], sub[1], sub[2], sub[3], lowY) &&
                        rampHeadroomClear(boxes, sub[0], sub[1], sub[2], sub[3], lowY, highY)
                    ) {
                        lo = mid
                    } else {
                        hi = mid
                    }
                }
                covered = floor(lo / APPROACH_QUANT_M + 1.0e-7) * APPROACH_QUANT_M
                break
            }
            covered = next
        }
        return covered
    }

    /** One slice of the approach, as minX, maxX, minZ, maxZ. [from] is nearer the face. */
    private fun approachSlice(
        direction: RampDirection,
        face: Double,
        from: Double,
        to: Double,
        lateralCell: Int,
    ): DoubleArray {
        val lat0 = lateralCell.toDouble()
        val lat1 = lat0 + 1.0
        return when (direction) {
            RampDirection.EAST -> doubleArrayOf(face - to, face - from, lat0, lat1)
            RampDirection.WEST -> doubleArrayOf(face + from, face + to, lat0, lat1)
            RampDirection.SOUTH -> doubleArrayOf(lat0, lat1, face - to, face - from)
            RampDirection.NORTH -> doubleArrayOf(lat0, lat1, face + from, face + to)
        }
    }

    /**
     * Horizontal footprint of one candidate ramp, as minX, maxX, minZ, maxZ.
     *
     * The whole rectangle must be a real walkable top. A stair or slab that
     * only occupies part of a cell is not that top: ramping across the rest
     * would put a triangle over air, and the road wheel falls through it.
     */
    private fun rampFootprint(
        direction: RampDirection,
        face: Double,
        step: Double,
        lateralCell: Int,
    ): DoubleArray {
        val lat0 = lateralCell.toDouble()
        val lat1 = lat0 + 1.0
        return when (direction) {
            RampDirection.EAST -> doubleArrayOf(face - step, face, lat0, lat1)
            RampDirection.WEST -> doubleArrayOf(face, face + step, lat0, lat1)
            RampDirection.SOUTH -> doubleArrayOf(lat0, lat1, face - step, face)
            RampDirection.NORTH -> doubleArrayOf(lat0, lat1, face, face + step)
        }
    }

    /** The high cell this candidate climbs onto, same axis order as [rampFootprint]. */
    private fun highFootprint(
        direction: RampDirection,
        cellX: Int,
        cellZ: Int,
        lateralCell: Int,
    ): DoubleArray {
        val lat0 = lateralCell.toDouble()
        val lat1 = lat0 + 1.0
        return when (direction) {
            RampDirection.EAST -> doubleArrayOf((cellX + 1).toDouble(), (cellX + 2).toDouble(), lat0, lat1)
            RampDirection.WEST -> doubleArrayOf((cellX - 1).toDouble(), cellX.toDouble(), lat0, lat1)
            RampDirection.SOUTH -> doubleArrayOf(lat0, lat1, (cellZ + 1).toDouble(), (cellZ + 2).toDouble())
            RampDirection.NORTH -> doubleArrayOf(lat0, lat1, (cellZ - 1).toDouble(), cellZ.toDouble())
        }
    }

    /**
     * True when boxes whose top is [topY] cover the whole rectangle.
     *
     * Cell membership is not enough: `cellTops` records a cell as soon as any
     * AABB touches it, including a stair that covers a quarter of the cell.
     */
    private fun surfaceCovered(
        boxes: BoxIndex,
        minX: Double,
        maxX: Double,
        minZ: Double,
        maxZ: Double,
        topY: Double,
    ): Boolean {
        if (maxX - minX <= HEIGHT_EPS || maxZ - minZ <= HEIGHT_EPS) return false
        val covers = ArrayList<Rect2>()
        for (box in boxes.query(minX, maxX, minZ, maxZ)) {
            if (abs(box.maxY - topY) > HEIGHT_EPS) continue
            if (box.maxY - box.minY <= HEIGHT_EPS) continue
            if (box.maxX <= minX + HEIGHT_EPS || box.minX >= maxX - HEIGHT_EPS) continue
            if (box.maxZ <= minZ + HEIGHT_EPS || box.minZ >= maxZ - HEIGHT_EPS) continue
            if (box.minX <= minX + HEIGHT_EPS && box.maxX >= maxX - HEIGHT_EPS &&
                box.minZ <= minZ + HEIGHT_EPS && box.maxZ >= maxZ - HEIGHT_EPS
            ) return true
            covers += Rect2(
                box.minX.coerceAtLeast(minX),
                box.maxX.coerceAtMost(maxX),
                box.minZ.coerceAtLeast(minZ),
                box.maxZ.coerceAtMost(maxZ),
                -1,
            )
        }
        if (covers.isEmpty()) return false
        return uncoveredRectangles(Rect2(minX, maxX, minZ, maxZ, -2), covers).isEmpty()
    }


    private fun cellTops(boxes: List<TerrainBox>): Map<Long, List<Double>> {
        val intervals = Long2ObjectLinkedOpenHashMap<MutableList<Interval>>()
        for (box in boxes) {
            if (box.maxX - box.minX <= HEIGHT_EPS || box.maxY - box.minY <= HEIGHT_EPS ||
                box.maxZ - box.minZ <= HEIGHT_EPS
            ) continue
            val minX = floor(box.minX + 1.0e-7).toInt()
            val maxX = ceil(box.maxX - 1.0e-7).toInt() - 1
            val minZ = floor(box.minZ + 1.0e-7).toInt()
            val maxZ = ceil(box.maxZ - 1.0e-7).toInt() - 1
            for (x in minX..maxX) for (z in minZ..maxZ) {
                intervals.getOrPut(cellKey(x, z)) { ArrayList() }
                    .add(Interval(box.minY, box.maxY))
            }
        }
        val result = Long2ObjectLinkedOpenHashMap<List<Double>>()
        for ((key, value) in intervals) {
            value.sortBy { it.minY }
            val merged = ArrayList<Interval>()
            for (interval in value) {
                val last = merged.lastOrNull()
                if (last != null && interval.minY <= last.maxY + HEIGHT_EPS) {
                    if (interval.maxY > last.maxY) last.maxY = interval.maxY
                } else {
                    merged += Interval(interval.minY, interval.maxY)
                }
            }
            val tops = merged.map { it.maxY }.distinctBy { q(it) }
            if (tops.isNotEmpty()) result[key] = tops
        }
        return result
    }


    /** minX, maxX, minZ, maxZ of one ramp footprint. */
    private fun rampBounds(ramp: TerrainRampPlan): DoubleArray = when (ramp.direction) {
        RampDirection.EAST, RampDirection.WEST -> doubleArrayOf(
            min(ramp.lowX, ramp.highX), max(ramp.lowX, ramp.highX), ramp.lateralMin, ramp.lateralMax,
        )
        RampDirection.SOUTH, RampDirection.NORTH -> doubleArrayOf(
            ramp.lateralMin, ramp.lateralMax, min(ramp.lowZ, ramp.highZ), max(ramp.lowZ, ramp.highZ),
        )
    }

    /** Height of [ramp] at a world point, or null outside its footprint. */
    private fun rampHeightAt(ramp: TerrainRampPlan, x: Double, z: Double): Double? {
        val t = when (ramp.direction) {
            RampDirection.EAST -> {
                if (x < ramp.lowX - HEIGHT_EPS || x > ramp.highX + HEIGHT_EPS ||
                    z < ramp.lateralMin - HEIGHT_EPS || z > ramp.lateralMax + HEIGHT_EPS
                ) return null
                if (ramp.runM <= 1.0e-9) 0.0 else (x - ramp.lowX) / ramp.runM
            }
            RampDirection.WEST -> {
                if (x < ramp.highX - HEIGHT_EPS || x > ramp.lowX + HEIGHT_EPS ||
                    z < ramp.lateralMin - HEIGHT_EPS || z > ramp.lateralMax + HEIGHT_EPS
                ) return null
                if (ramp.runM <= 1.0e-9) 0.0 else (ramp.lowX - x) / ramp.runM
            }
            RampDirection.SOUTH -> {
                if (x < ramp.lateralMin - HEIGHT_EPS || x > ramp.lateralMax + HEIGHT_EPS ||
                    z < ramp.lowZ - HEIGHT_EPS || z > ramp.highZ + HEIGHT_EPS
                ) return null
                if (ramp.runM <= 1.0e-9) 0.0 else (z - ramp.lowZ) / ramp.runM
            }
            RampDirection.NORTH -> {
                if (x < ramp.lateralMin - HEIGHT_EPS || x > ramp.lateralMax + HEIGHT_EPS ||
                    z < ramp.highZ - HEIGHT_EPS || z > ramp.lowZ + HEIGHT_EPS
                ) return null
                if (ramp.runM <= 1.0e-9) 0.0 else (ramp.lowZ - z) / ramp.runM
            }
        }.coerceIn(0.0, 1.0)
        return ramp.lowY + (ramp.highY - ramp.lowY) * t
    }

    private fun overlapsXZ(a: TerrainRampPlan, b: TerrainRampPlan): Boolean {
        val aa = rampBounds(a)
        val bb = rampBounds(b)
        return aa[0] < bb[1] - HEIGHT_EPS && aa[1] > bb[0] + HEIGHT_EPS &&
            aa[2] < bb[3] - HEIGHT_EPS && aa[3] > bb[2] + HEIGHT_EPS
    }

    private fun heightBandsOverlap(a: TerrainRampPlan, b: TerrainRampPlan, maxClimb: Double): Boolean {
        val a0 = min(a.lowY, a.highY)
        val a1 = max(a.lowY, a.highY)
        val b0 = min(b.lowY, b.highY)
        val b1 = max(b.lowY, b.highY)
        return a1 + maxClimb >= b0 - HEIGHT_EPS && b1 + maxClimb >= a0 - HEIGHT_EPS
    }

    private data class TileRect(val x0: Int, val x1: Int, val z0: Int, val z1: Int)

    private fun isWholeInteger(value: Double): Boolean =
        abs(value - kotlin.math.round(value)) <= HEIGHT_EPS

    private fun isWholeUnitColumn(
        x0: Double, y0: Double, z0: Double,
        x1: Double, y1: Double, z1: Double,
    ): Boolean = isWholeInteger(x0) && isWholeInteger(z0) && isWholeInteger(y1) &&
        abs((x1 - x0) - 1.0) <= HEIGHT_EPS &&
        abs((z1 - z0) - 1.0) <= HEIGHT_EPS &&
        (y1 - y0) >= 1.0 - HEIGHT_EPS

    private fun isFullUnitFace(
        face: Rect2,
        x0: Double, x1: Double, z0: Double, z1: Double,
    ): Boolean = abs(face.minA - x0) <= HEIGHT_EPS && abs(face.maxA - x1) <= HEIGHT_EPS &&
        abs(face.minB - z0) <= HEIGHT_EPS && abs(face.maxB - z1) <= HEIGHT_EPS

    private fun markBoxCells(target: MutableSet<Long>, minX: Double, minZ: Double, maxX: Double, maxZ: Double) {
        val x0 = floor(minX + HEIGHT_EPS).toInt()
        val x1 = ceil(maxX - HEIGHT_EPS).toInt() - 1
        val z0 = floor(minZ + HEIGHT_EPS).toInt()
        val z1 = ceil(maxZ - HEIGHT_EPS).toInt() - 1
        for (gx in x0..x1) {
            for (gz in z0..z1) {
                target.add(cellKey(gx, gz))
            }
        }
    }

    /**
     * P1：对同一世界 4×4 m 瓦片内满足全部平坦安全条件的水平顶面执行确定性二维贪心矩形合并。
     *
     * 合并铁律：
     * 1. 严格限制在世界坐标系 4×4 m 瓦片边界内（负坐标向下取整），绝不跨瓦片合并；
     * 2. 任何接壤斜坡、坡脚、坡顶、L 型角、过渡混合带、半砖/非整格方块、高度跳变或凹坑的单元均保持 1×1 细分；
     * 3. 瓦片内合并结果执行整数切分不动点消除 T-junction，确保全部输出顶点锚定在原始整数方块角点且零裂缝；
     * 4. 窗口外部区域不误判为凹坑，保证跨车辆与移动窗口的同地形瓦片输出完全一致。
     */
    private fun emitMergedFlatTops(
        unitTopsByY: Map<Int, Set<Long>>,
        nonUnitFeatureCells: Set<Long>,
        boxes: BoxIndex,
        ramps: List<TerrainRampPlan>,
        corners: List<CornerPatch>,
        blends: List<StaggerPatch>,
        panels: Iterable<TerrainRampPanel>,
        knownMinX: Int,
        knownMaxX: Int,
        knownMinZ: Int,
        knownMaxZ: Int,
        addQuad: (Vec3, Vec3, Vec3, Vec3, Vec3) -> Unit,
    ) {
        // 收集所有斜坡、坡脚、坡顶与过渡区覆及的单元格（按高度带记录，避免多层高架桥误伤平地层）
        val slopeLockedByY = HashMap<Int, HashSet<Long>>()
        fun lockSlopeFootprint(minX: Double, maxX: Double, minZ: Double, maxZ: Double, lowY: Double, highY: Double) {
            val pad = HEIGHT_EPS
            val x0 = floor(minX - pad).toInt()
            val x1 = ceil(maxX + pad).toInt() - 1
            val z0 = floor(minZ - pad).toInt()
            val z1 = ceil(maxZ + pad).toInt() - 1
            val y0 = floor(min(lowY, highY) - HEIGHT_EPS).toInt()
            val y1 = ceil(max(lowY, highY) + HEIGHT_EPS).toInt()
            for (y in y0..y1) {
                val bucket = slopeLockedByY.getOrPut(y) { HashSet() }
                for (gx in x0..x1) {
                    for (gz in z0..z1) {
                        bucket.add(cellKey(gx, gz))
                    }
                }
            }
        }
        for (ramp in ramps) {
            val b = rampBounds(ramp)
            lockSlopeFootprint(b[0], b[1], b[2], b[3], ramp.lowY, ramp.highY)
        }
        for (corner in corners) {
            lockSlopeFootprint(corner.minX, corner.maxX, corner.minZ, corner.maxZ, corner.lowY, corner.highY)
        }
        for (blend in blends) {
            lockSlopeFootprint(blend.minX, blend.maxX, blend.minZ, blend.maxZ, blend.lowY, blend.highY)
        }
        for (panel in panels) {
            val topY = maxOf(panel.y00, panel.y01, panel.y10, panel.y11)
            val botY = minOf(panel.y00, panel.y01, panel.y10, panel.y11, panel.floorY)
            lockSlopeFootprint(panel.x0, panel.x1, panel.z0, panel.z1, botY, topY)
        }

        val upNormal = Vec3(0.0, 1.0, 0.0)
        val sortedYs = unitTopsByY.keys.sorted()

        for (yInt in sortedYs) {
            val layerCells = unitTopsByY.getValue(yInt)
            if (layerCells.isEmpty()) continue
            val yDouble = yInt.toDouble()
            val slopeLocked = slopeLockedByY[yInt]

            fun hasOverheadObstruction(gx: Int, gz: Int): Boolean {
                val nearby = boxes.query(gx.toDouble(), gx + 1.0, gz.toDouble(), gz + 1.0)
                for (box in nearby) {
                    if (box.maxX <= gx + HEIGHT_EPS || box.minX >= gx + 1.0 - HEIGHT_EPS) continue
                    if (box.maxZ <= gz + HEIGHT_EPS || box.minZ >= gz + 1.0 - HEIGHT_EPS) continue
                    if (box.maxY > yDouble + HEIGHT_EPS && box.minY < yDouble + 1.0 - HEIGHT_EPS) return true
                }
                return false
            }

            fun isCellMergeable(gx: Int, gz: Int): Boolean {
                val selfKey = cellKey(gx, gz)
                if (selfKey in nonUnitFeatureCells) return false
                if (slopeLocked != null && selfKey in slopeLocked) return false
                if (hasOverheadObstruction(gx, gz)) return false
                for (dx in -1..1) {
                    for (dz in -1..1) {
                        if (dx == 0 && dz == 0) continue
                        val nx = gx + dx
                        val nz = gz + dz
                        if (nx < knownMinX || nx > knownMaxX || nz < knownMinZ || nz > knownMaxZ) continue
                        val nKey = cellKey(nx, nz)
                        if (nKey !in layerCells) return false
                        if (nKey in nonUnitFeatureCells) return false
                        if (slopeLocked != null && nKey in slopeLocked) return false
                        if (hasOverheadObstruction(nx, nz)) return false
                    }
                }
                return true
            }

            // 按世界 4×4 m 瓦片坐标分组（负坐标向下取整）
            val tiles = HashMap<Long, MutableList<Long>>()
            for (key in layerCells) {
                val gx = cellX(key)
                val gz = cellZ(key)
                val tileX = Math.floorDiv(gx, FLAT_TILE_SIZE)
                val tileZ = Math.floorDiv(gz, FLAT_TILE_SIZE)
                tiles.getOrPut(cellKey(tileX, tileZ)) { ArrayList(16) }.add(key)
            }

            val sortedTileKeys = tiles.keys.sortedWith(compareBy(::cellX, ::cellZ))
            for (tKey in sortedTileKeys) {
                val tileX = cellX(tKey)
                val tileZ = cellZ(tKey)
                val baseX = tileX * FLAT_TILE_SIZE
                val baseZ = tileZ * FLAT_TILE_SIZE
                val present = BooleanArray(FLAT_TILE_SIZE * FLAT_TILE_SIZE)
                val mergeable = BooleanArray(FLAT_TILE_SIZE * FLAT_TILE_SIZE)
                var presentCount = 0
                var mergeableCount = 0
                for (cKey in tiles.getValue(tKey)) {
                    val gx = cellX(cKey)
                    val gz = cellZ(cKey)
                    val lx = gx - baseX
                    val lz = gz - baseZ
                    val idx = lz * FLAT_TILE_SIZE + lx
                    present[idx] = true
                    presentCount++
                    val ok = isCellMergeable(gx, gz)
                    mergeable[idx] = ok
                    if (ok) mergeableCount++
                }

                // 仅当该 4×4 m 瓦片内所有已存在顶面均属于无特征干扰的纯净平坦区域时才合并；
                // 凡触及斜坡、坡脚、坡顶、L 型角、半砖、台阶或凹坑的过渡瓦片，整片保留原有 1×1 细分，
                // 避免在坡脚/坡顶 4 m 履带接地过渡带产生细长条带或接触权重失衡。
                val rects = if (presentCount > 0 && mergeableCount == presentCount) {
                    mergeTileGridNoTJunction(present, mergeable)
                } else {
                    buildList(presentCount) {
                        for (lz in 0 until FLAT_TILE_SIZE) {
                            for (lx in 0 until FLAT_TILE_SIZE) {
                                if (present[lz * FLAT_TILE_SIZE + lx]) {
                                    add(TileRect(lx, lx + 1, lz, lz + 1))
                                }
                            }
                        }
                    }
                }
                val flipDiagonal = ((tileX + tileZ) and 1) != 0
                for (r in rects) {
                    val rx0 = (baseX + r.x0).toDouble()
                    val rx1 = (baseX + r.x1).toDouble()
                    val rz0 = (baseZ + r.z0).toDouble()
                    val rz1 = (baseZ + r.z1).toDouble()
                    // 棋盘镜像交替对角线：消除全部瓦片同向斜对角线造成的左右履带接触相位不对称与系统性偏航，
                    // 在 X/Z/斜向行驶下保持全局统计对称。
                    if (flipDiagonal && (r.x1 - r.x0 > 1 || r.z1 - r.z0 > 1)) {
                        addQuad(
                            Vec3(rx0, yDouble, rz1),
                            Vec3(rx1, yDouble, rz1),
                            Vec3(rx1, yDouble, rz0),
                            Vec3(rx0, yDouble, rz0),
                            upNormal,
                        )
                    } else {
                        addQuad(
                            Vec3(rx0, yDouble, rz0),
                            Vec3(rx0, yDouble, rz1),
                            Vec3(rx1, yDouble, rz1),
                            Vec3(rx1, yDouble, rz0),
                            upNormal,
                        )
                    }
                }
            }
        }
    }

    /**
     * 在 4×4 局部网格内执行确定性二维贪心矩形合并，随后做零 T-junction 整数切分不动点。
     * - 完整 4×4 可合并平地直接产出单个 `TileRect(0, 4, 0, 4)`（2 个三角形）；
     * - 部分可合并瓦片在保证零 T-junction 与整数顶点的前提下最大化条带/矩形合并。
     */
    private fun mergeTileGridNoTJunction(present: BooleanArray, mergeable: BooleanArray): List<TileRect> {
        val visited = BooleanArray(FLAT_TILE_SIZE * FLAT_TILE_SIZE)
        val rects = ArrayList<TileRect>(16)

        for (lz in 0 until FLAT_TILE_SIZE) {
            for (lx in 0 until FLAT_TILE_SIZE) {
                val idx = lz * FLAT_TILE_SIZE + lx
                if (!present[idx] || visited[idx]) continue
                if (!mergeable[idx]) {
                    visited[idx] = true
                    rects.add(TileRect(lx, lx + 1, lz, lz + 1))
                    continue
                }
                // 先沿 X 扩展最大宽度，再沿 Z 扩展最大深度（确定性二维贪心）
                var endX = lx + 1
                while (endX < FLAT_TILE_SIZE) {
                    val nextIdx = lz * FLAT_TILE_SIZE + endX
                    if (!present[nextIdx] || !mergeable[nextIdx] || visited[nextIdx]) break
                    endX++
                }
                var endZ = lz + 1
                outer@ while (endZ < FLAT_TILE_SIZE) {
                    for (x in lx until endX) {
                        val rowIdx = endZ * FLAT_TILE_SIZE + x
                        if (!present[rowIdx] || !mergeable[rowIdx] || visited[rowIdx]) break@outer
                    }
                    endZ++
                }
                for (z in lz until endZ) {
                    for (x in lx until endX) {
                        visited[z * FLAT_TILE_SIZE + x] = true
                    }
                }
                rects.add(TileRect(lx, endX, lz, endZ))
            }
        }

        // 单矩形（包含最常见的完整 4×4 平地瓦片）天然无内部 T-junction，零额外开销直接返回
        if (rects.size <= 1) return rects

        // 瓦片内零 T-junction 不动点：如果某矩形共享边上存在相邻矩形的内部整数顶点，则沿该整数坐标切分
        var current = rects
        while (true) {
            val next = ArrayList<TileRect>(current.size)
            var changed = false
            for (r in current) {
                if (r.x1 - r.x0 == 1 && r.z1 - r.z0 == 1) {
                    next.add(r)
                    continue
                }
                var xCutMask = 0
                var zCutMask = 0
                for (other in current) {
                    if (other === r) continue
                    // 共享垂直边（other 紧贴 r 的西边或东边）→ 检查严格落入 (r.z0, r.z1) 的 Z 顶点
                    if (other.x1 == r.x0 || other.x0 == r.x1) {
                        if (other.z0 in (r.z0 + 1) until r.z1) zCutMask = zCutMask or (1 shl other.z0)
                        if (other.z1 in (r.z0 + 1) until r.z1) zCutMask = zCutMask or (1 shl other.z1)
                    }
                    // 共享水平边（other 紧贴 r 的北边或南边）→ 检查严格落入 (r.x0, r.x1) 的 X 顶点
                    if (other.z1 == r.z0 || other.z0 == r.z1) {
                        if (other.x0 in (r.x0 + 1) until r.x1) xCutMask = xCutMask or (1 shl other.x0)
                        if (other.x1 in (r.x0 + 1) until r.x1) xCutMask = xCutMask or (1 shl other.x1)
                    }
                }
                if (xCutMask == 0 && zCutMask == 0) {
                    next.add(r)
                    continue
                }
                changed = true
                val xs = ArrayList<Int>(5)
                xs.add(r.x0)
                for (x in (r.x0 + 1) until r.x1) if ((xCutMask and (1 shl x)) != 0) xs.add(x)
                xs.add(r.x1)
                val zs = ArrayList<Int>(5)
                zs.add(r.z0)
                for (z in (r.z0 + 1) until r.z1) if ((zCutMask and (1 shl z)) != 0) zs.add(z)
                zs.add(r.z1)
                for (zi in 0 until zs.lastIndex) {
                    for (xi in 0 until xs.lastIndex) {
                        next.add(TileRect(xs[xi], xs[xi + 1], zs[zi], zs[zi + 1]))
                    }
                }
            }
            current = next
            if (!changed) break
        }
        return current
    }

    private fun cellKey(x: Int, z: Int): Long =
        (x.toLong() shl 32) xor (z.toLong() and 0xffffffffL)

    private fun cellX(key: Long): Int = (key shr 32).toInt()
    private fun cellZ(key: Long): Int = key.toInt()

    private fun q(value: Double): Long = (value * QUANT).roundToLong()
}
