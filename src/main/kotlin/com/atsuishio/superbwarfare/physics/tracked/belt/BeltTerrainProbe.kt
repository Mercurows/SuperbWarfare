package com.atsuishio.superbwarfare.physics.tracked.belt

import cn.solarmoon.spark_core.physics.terrain.ExactTerrainBox
import com.atsuishio.superbwarfare.physics.tracked.TrackedEdgeIdentity
import com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainSurface
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.joml.Quaterniond
import org.joml.Vector3d
import kotlin.math.max
import kotlin.math.min
import kotlin.math.abs
import kotlin.math.hypot

/**
 * One terrain vertex projected into a belt span and offset to the belt centre line.
 *
 * [worldPoint] is the exact point on the terrain box (without the belt half-thickness
 * offset), so it remains fixed in the world while the chassis moves and is safe to
 * send across the network for client-side interpolation.
 */
data class ProbedTerrainPoint(
    val span: Int,
    val beltPoint: BeltPoint,
    val terrainPoint: BeltPoint,
    val worldPoint: Vec3,
) {
    internal var edge: TrackedEdgeIdentity? = null
}

/**
 * Result of probing installed terrain boxes against one side's contactable spans.
 *
 * [obstacles] feeds directly into [BeltLoopSolver.taut]. [worldPointOf] maps each
 * surviving [BeltCrest] back to its exact world-space terrain contact point.
 */
class BeltProbeResult(
    val obstacles: BeltObstacles,
    private val bySpan: List<List<ProbedTerrainPoint>>,
) {
    /** Exact world terrain point that produced [crest], or `null` if none matched. */
    fun worldPointOf(crest: BeltCrest): Vec3? = pointOf(crest)?.worldPoint

    internal fun pointOf(crest: BeltCrest): ProbedTerrainPoint? {
        val list = bySpan.getOrNull(crest.span) ?: return null
        return list.firstOrNull { it.beltPoint == crest.point }
    }

    companion object {
        val EMPTY = BeltProbeResult(BeltObstacles.NONE, emptyList())
    }
}

/**
 * Exact slab-clipped projection of Core's installed [ExactTerrainBox] terrain into
 * one side's belt plane (plan R1 stage N2, 2026-11-30).
 *
 * Instead of sampling a few discrete lateral lines — which could miss a thin fence
 * or post between sample lines — each terrain box is intersected analytically with
 * the belt's lateral slab `x in [planeX - halfWidth, planeX + halfWidth]`. Every
 * vertex of that 3D convex polytope is either a box corner inside the slab or the
 * crossing of one of the 12 box edges with one of the two slab boundary planes.
 * Because linear projection preserves convexity, the upper convex hull of those
 * vertices in the belt plane is exact across the entire belt width.
 *
 * Units: metres, world and chassis double precision. Pure and thread-safe.
 */
object BeltTerrainProbe {
    private val EMPTY_BOUNDS = AABB(0.0, 0.0, 0.0, 0.0, 0.0, 0.0)
    /**
     * World-space search AABB covering every terrain box that can touch this side's
     * contactable lower and incline spans at the current chassis pose.
     */
    fun searchBounds(
        spec: BeltLoopSpec,
        droops: DoubleArray,
        basePosition: Vec3,
        rotation: Quaterniond,
        planeX: Double,
        halfWidth: Double,
        halfThickness: Double,
        margin: Double = 0.05,
    ): AABB {
        val xMin = planeX - halfWidth - margin
        val xMax = planeX + halfWidth + margin
        var yMin = Double.POSITIVE_INFINITY
        var yMax = Double.NEGATIVE_INFINITY
        for (index in spec.anchors.indices) {
            val y = spec.anchors[index].y - droops[index]
            yMin = min(yMin, y - halfThickness - margin)
            yMax = max(yMax, y + spec.anchorWrapRadius + margin)
        }
        yMax = max(yMax, max(spec.frontGuide.center.y + spec.frontGuide.radius, spec.rearGuide.center.y + spec.rearGuide.radius) + margin)
        val zMin = spec.rearGuide.center.z - spec.rearGuide.radius - margin
        val zMax = spec.frontGuide.center.z + spec.frontGuide.radius + margin

        var worldMinX = Double.POSITIVE_INFINITY
        var worldMinY = Double.POSITIVE_INFINITY
        var worldMinZ = Double.POSITIVE_INFINITY
        var worldMaxX = Double.NEGATIVE_INFINITY
        var worldMaxY = Double.NEGATIVE_INFINITY
        var worldMaxZ = Double.NEGATIVE_INFINITY
        val scratch = Vector3d()
        for (xi in 0..1) {
            val lx = if (xi == 0) xMin else xMax
            for (yi in 0..1) {
                val ly = if (yi == 0) yMin else yMax
                for (zi in 0..1) {
                    val lz = if (zi == 0) zMin else zMax
                    scratch.set(lx, ly, lz)
                    rotation.transform(scratch)
                    val wx = basePosition.x + scratch.x
                    val wy = basePosition.y + scratch.y
                    val wz = basePosition.z + scratch.z
                    worldMinX = min(worldMinX, wx)
                    worldMinY = min(worldMinY, wy)
                    worldMinZ = min(worldMinZ, wz)
                    worldMaxX = max(worldMaxX, wx)
                    worldMaxY = max(worldMaxY, wy)
                    worldMaxZ = max(worldMaxZ, wz)
                }
            }
        }
        return AABB(worldMinX, worldMinY, worldMinZ, worldMaxX, worldMaxY, worldMaxZ)
    }

    /**
     * Probe [boxes] for terrain points that push into each contactable span of [spec].
     *
     * [maxIntrusionM] rejects ceiling geometry above the vehicle's lower reach; by
     * default it is `spec.anchorWrapRadius` (the road-wheel radius plus half thickness),
     * above which terrain hits the chassis hull rather than bending the lower belt.
     */
    fun probeBoxes(
        spec: BeltLoopSpec,
        droops: DoubleArray,
        basePosition: Vec3,
        rotation: Quaterniond,
        planeX: Double,
        halfWidth: Double,
        halfThickness: Double,
        contactMargin: Double,
        boxes: List<ExactTerrainBox>,
        maxIntrusionM: Double = spec.anchorWrapRadius,
        bareLoop: BeltTautLoop? = null,
    ): BeltProbeResult {
        if (boxes.isEmpty()) return BeltProbeResult.EMPTY
        val bare = bareLoop ?: BeltLoopSolver.taut(spec, droops, BeltObstacles.NONE)
        val xMin = planeX - halfWidth
        val xMax = planeX + halfWidth
        val offset = halfThickness + contactMargin

        // Chassis local basis in world coordinates: dot products project world -> chassis.
        val basisX = axis(rotation, 1.0, 0.0, 0.0)
        val basisY = axis(rotation, 0.0, 1.0, 0.0)
        val basisZ = axis(rotation, 0.0, 0.0, 1.0)

        // Reuse one corner buffer across all boxes to avoid per-box array allocations.
        val scratch = BoxScratch()
        val candidates = ArrayList<ProjectedVertex>(boxes.size * 6)
        for (box in boxes) {
            collectSlabVertices(box, basePosition, basisX, basisY, basisZ, xMin, xMax, scratch, candidates)
        }
        if (candidates.isEmpty()) return BeltProbeResult.EMPTY
        return assignToSpans(bare, candidates, offset, maxIntrusionM)
    }

    /**
     * Probe an installed Bullet [TrackedTerrainSurface] (block faces plus generated
     * planar ramps) for real convex terrain ridges that push into each contactable span.
     *
     * Only genuine convex ridge segments from `TrackedTerrainFeatures` (ramp crests,
     * step lips, narrow glass-pane/fence tops) are clipped analytically against the
     * belt's lateral slab `x in [planeX - halfWidth, planeX + halfWidth]`. Coplanar
     * flat-floor block seams, internal planar-ramp diagonals and concave valley edges
     * are excluded by construction, eliminating phantom high-speed crests on flat ground
     * and smooth slopes while keeping 0 mm match on real ridges and crests.
     */
    internal fun probeSurface(
        spec: BeltLoopSpec,
        droops: DoubleArray,
        basePosition: Vec3,
        rotation: Quaterniond,
        planeX: Double,
        halfWidth: Double,
        halfThickness: Double,
        contactMargin: Double,
        surface: TrackedTerrainSurface,
        bounds: AABB = if (surface.isUniformFlat) EMPTY_BOUNDS else searchBounds(spec, droops, basePosition, rotation, planeX, halfWidth, halfThickness),
        maxIntrusionM: Double = spec.anchorWrapRadius,
        bareLoop: BeltTautLoop? = null,
    ): BeltProbeResult {
        if (surface.isUniformFlat) return BeltProbeResult.EMPTY
        val bare = bareLoop ?: BeltLoopSolver.taut(spec, droops, BeltObstacles.NONE)
        val xMin = planeX - halfWidth
        val xMax = planeX + halfWidth
        val offset = halfThickness + contactMargin

        val basisX = axis(rotation, 1.0, 0.0, 0.0)
        val basisY = axis(rotation, 0.0, 1.0, 0.0)
        val basisZ = axis(rotation, 0.0, 0.0, 1.0)

        val candidates = ArrayList<ProjectedVertex>(32)
        surface.forEachConvexRidgeEdge(bounds) { ax, ay, az, bx, by, bz, edge ->
            collectSlabSegmentVertices(
                ax, ay, az, bx, by, bz,
                basePosition, basisX, basisY, basisZ,
                xMin, xMax, candidates, edge,
            )
        }
        if (candidates.isEmpty()) return BeltProbeResult.EMPTY
        return assignToSpans(bare, candidates, offset, maxIntrusionM)
    }

    /**
     * Re-project server-synced world terrain points into the current (interpolated)
     * chassis belt plane. Used on the client so terrain crests stay pinned to static
     * blocks while the chassis moves and pitches between network snapshots.
     */
    fun fromWorldPoints(
        spec: BeltLoopSpec,
        droops: DoubleArray,
        basePosition: Vec3,
        rotation: Quaterniond,
        halfThickness: Double,
        contactMargin: Double,
        worldPoints: List<Vec3>,
        maxIntrusionM: Double = spec.anchorWrapRadius,
    ): BeltObstacles {
        if (worldPoints.isEmpty()) return BeltObstacles.NONE
        val bare = BeltLoopSolver.taut(spec, droops, BeltObstacles.NONE)
        val basisY = axis(rotation, 0.0, 1.0, 0.0)
        val basisZ = axis(rotation, 0.0, 0.0, 1.0)
        val candidates = worldPoints.map { world ->
            val dx = world.x - basePosition.x
            val dy = world.y - basePosition.y
            val dz = world.z - basePosition.z
            val y = dx * basisY.x + dy * basisY.y + dz * basisY.z
            val z = dx * basisZ.x + dy * basisZ.y + dz * basisZ.z
            ProjectedVertex(y, z, world)
        }
        return assignToSpans(bare, candidates, halfThickness + contactMargin, maxIntrusionM).obstacles
    }

    private class BoxScratch {
        val wx = DoubleArray(8)
        val wy = DoubleArray(8)
        val wz = DoubleArray(8)
        val lx = DoubleArray(8)
        val ly = DoubleArray(8)
        val lz = DoubleArray(8)
    }

    private data class ProjectedVertex(val planeY: Double, val planeZ: Double, val world: Vec3, val edge: TrackedEdgeIdentity? = null)

    private fun assignToSpans(
        bare: BeltTautLoop,
        candidates: List<ProjectedVertex>,
        offset: Double,
        maxIntrusionM: Double,
    ): BeltProbeResult {
        val spanCount = bare.spans.size
        val probedBySpan = List(spanCount) { ArrayList<ProbedTerrainPoint>(4) }
        val obstaclePoints = List(spanCount) { ArrayList<BeltPoint>(4) }
        var found = false
        for (spanIndex in 0 until spanCount) {
            val span = bare.spans[spanIndex]
            val fromPulley = bare.pulleys[spanIndex]
            val toPulley = bare.pulleys[spanIndex + 1]
            val chordY = span.end.y - span.start.y
            val chordZ = span.end.z - span.start.z
            val chordLength = hypot(chordY, chordZ)
            if (chordLength <= 1.0e-12) continue
            val alongY = chordY / chordLength
            val alongZ = chordZ / chordLength
            // Right normal of (alongY, alongZ) is (-alongZ, alongY).
            val inwardY = -alongZ
            val inwardZ = alongY
            val shiftY = inwardY * offset
            val shiftZ = inwardZ * offset
            val zHigh = max(fromPulley.center.z, toPulley.center.z)
            val zLow = min(fromPulley.center.z, toPulley.center.z)
            val fromR = fromPulley.radius * (1.0 + 1.0e-9)
            val fromR2 = fromR * fromR
            val toR = toPulley.radius * (1.0 + 1.0e-9)
            val toR2 = toR * toR
            val fromCy = fromPulley.center.y
            val fromCz = fromPulley.center.z
            val toCy = toPulley.center.y
            val toCz = toPulley.center.z
            val startY = span.start.y
            val startZ = span.start.z

            for (vertex in candidates) {
                val shiftedZ = vertex.planeZ + shiftZ
                if (shiftedZ > zHigh || shiftedZ < zLow) continue
                val shiftedY = vertex.planeY + shiftY
                val relY = shiftedY - startY
                val relZ = shiftedZ - startZ
                val alongCoord = relY * alongY + relZ * alongZ
                if (alongCoord <= 0.0 || alongCoord >= chordLength) continue
                val depth = relY * inwardY + relZ * inwardZ
                if (depth <= 0.0 || depth > maxIntrusionM) continue
                if (fromR > 0.0) {
                    val dy = shiftedY - fromCy
                    val dz = shiftedZ - fromCz
                    if (dy * dy + dz * dz <= fromR2) continue
                }
                if (toR > 0.0) {
                    val dy = shiftedY - toCy
                    val dz = shiftedZ - toCz
                    if (dy * dy + dz * dz <= toR2) continue
                }
                val shifted = BeltPoint(shiftedY, shiftedZ)
                probedBySpan[spanIndex] += ProbedTerrainPoint(spanIndex, shifted, BeltPoint(vertex.planeY, vertex.planeZ), vertex.world).also { it.edge = vertex.edge }
                obstaclePoints[spanIndex] += shifted
                found = true
            }
        }
        return if (found) BeltProbeResult(BeltObstacles(obstaclePoints), probedBySpan) else BeltProbeResult.EMPTY
    }

    /**
     * Exact vertices of `box ∩ {xLocal in [xMin, xMax]}` projected onto `(yLocal, zLocal)`.
     *
     * Corner bit encoding: bit 0 = maxX, bit 1 = maxY, bit 2 = maxZ.
     */
    private fun collectSlabVertices(
        box: ExactTerrainBox,
        origin: Vec3,
        basisX: Vec3,
        basisY: Vec3,
        basisZ: Vec3,
        xMin: Double,
        xMax: Double,
        scratch: BoxScratch,
        out: MutableList<ProjectedVertex>,
    ) {
        val wx = scratch.wx
        val wy = scratch.wy
        val wz = scratch.wz
        val lx = scratch.lx
        val ly = scratch.ly
        val lz = scratch.lz
        var minLocalX = Double.POSITIVE_INFINITY
        var maxLocalX = Double.NEGATIVE_INFINITY
        val ox = origin.x
        val oy = origin.y
        val oz = origin.z
        val bxx = basisX.x
        val bxy = basisX.y
        val bxz = basisX.z
        for (corner in 0..7) {
            val x = if (corner and 1 == 0) box.minX else box.maxX
            val y = if (corner and 2 == 0) box.minY else box.maxY
            val z = if (corner and 4 == 0) box.minZ else box.maxZ
            wx[corner] = x
            wy[corner] = y
            wz[corner] = z
            val px = (x - ox) * bxx + (y - oy) * bxy + (z - oz) * bxz
            lx[corner] = px
            if (px < minLocalX) minLocalX = px
            if (px > maxLocalX) maxLocalX = px
        }
        // Fast reject: box lies completely outside the belt's lateral slab.
        if (maxLocalX < xMin || minLocalX > xMax) return

        val byx = basisY.x
        val byy = basisY.y
        val byz = basisY.z
        val bzx = basisZ.x
        val bzy = basisZ.y
        val bzz = basisZ.z
        for (corner in 0..7) {
            val dx = wx[corner] - ox
            val dy = wy[corner] - oy
            val dz = wz[corner] - oz
            val py = dx * byx + dy * byy + dz * byz
            val pz = dx * bzx + dy * bzy + dz * bzz
            ly[corner] = py
            lz[corner] = pz
            if (lx[corner] in xMin..xMax) {
                out += ProjectedVertex(py, pz, Vec3(wx[corner], wy[corner], wz[corner]))
            }
        }
        // Box edges that cross either boundary plane of the lateral slab.
        for (edge in 0 until BOX_EDGES.size step 2) {
            val a = BOX_EDGES[edge]
            val b = BOX_EDGES[edge + 1]
            val xa = lx[a]
            val xb = lx[b]
            val spanX = xb - xa
            if (spanX == 0.0) continue
            for (plane in 0..1) {
                val boundary = if (plane == 0) xMin else xMax
                if ((xa - boundary) * (xb - boundary) >= 0.0) continue
                val t = (boundary - xa) / spanX
                val py = ly[a] + (ly[b] - ly[a]) * t
                val pz = lz[a] + (lz[b] - lz[a]) * t
                val world = Vec3(
                    wx[a] + (wx[b] - wx[a]) * t,
                    wy[a] + (wy[b] - wy[a]) * t,
                    wz[a] + (wz[b] - wz[a]) * t,
                )
                out += ProjectedVertex(py, pz, world)
            }
        }
    }

    /**
     * Exact endpoints of `segment(a, b) ∩ {xLocal in [xMin, xMax]}` projected onto `(yLocal, zLocal)`.
     */
    private fun collectSlabSegmentVertices(
        ax: Double, ay: Double, az: Double,
        bx: Double, by: Double, bz: Double,
        origin: Vec3,
        basisX: Vec3,
        basisY: Vec3,
        basisZ: Vec3,
        xMin: Double,
        xMax: Double,
        out: MutableList<ProjectedVertex>,
        edge: TrackedEdgeIdentity,
    ) {
        val ox = origin.x; val oy = origin.y; val oz = origin.z
        val bxx = basisX.x; val bxy = basisX.y; val bxz = basisX.z
        val la = (ax - ox) * bxx + (ay - oy) * bxy + (az - oz) * bxz
        val lb = (bx - ox) * bxx + (by - oy) * bxy + (bz - oz) * bxz
        if (max(la, lb) < xMin || min(la, lb) > xMax) return

        var t0 = 0.0
        var t1 = 1.0
        val dx = lb - la
        if (abs(dx) > 1.0e-12) {
            val uMin = (xMin - la) / dx
            val uMax = (xMax - la) / dx
            val low = min(uMin, uMax)
            val high = max(uMin, uMax)
            t0 = max(t0, low)
            t1 = min(t1, high)
            if (t0 > t1) return
        }
        val byx = basisY.x; val byy = basisY.y; val byz = basisY.z
        val bzx = basisZ.x; val bzy = basisZ.y; val bzz = basisZ.z
        val p0x = ax + (bx - ax) * t0
        val p0y = ay + (by - ay) * t0
        val p0z = az + (bz - az) * t0
        out += projectWorld(p0x, p0y, p0z, ox, oy, oz, byx, byy, byz, bzx, bzy, bzz, edge)
        if (t1 - t0 > 1.0e-9) {
            val p1x = ax + (bx - ax) * t1
            val p1y = ay + (by - ay) * t1
            val p1z = az + (bz - az) * t1
            out += projectWorld(p1x, p1y, p1z, ox, oy, oz, byx, byy, byz, bzx, bzy, bzz, edge)
        }
    }

    private fun projectWorld(
        wx: Double, wy: Double, wz: Double,
        ox: Double, oy: Double, oz: Double,
        byx: Double, byy: Double, byz: Double,
        bzx: Double, bzy: Double, bzz: Double,
        edge: TrackedEdgeIdentity? = null,
    ): ProjectedVertex {
        val dx = wx - ox; val dy = wy - oy; val dz = wz - oz
        return ProjectedVertex(
            dx * byx + dy * byy + dz * byz,
            dx * bzx + dy * bzy + dz * bzz,
            Vec3(wx, wy, wz), edge,
        )
    }

    private fun axis(rotation: Quaterniond, x: Double, y: Double, z: Double): Vec3 {
        val vector = Vector3d(x, y, z)
        rotation.transform(vector)
        return Vec3(vector.x, vector.y, vector.z)
    }

    /** Twelve edges of a box with bit-encoded corners (bit 0 = X, bit 1 = Y, bit 2 = Z). */
    private val BOX_EDGES = intArrayOf(
        0, 1, 2, 3, 4, 5, 6, 7, // X edges
        0, 2, 1, 3, 4, 6, 5, 7, // Y edges
        0, 4, 1, 5, 2, 6, 3, 7, // Z edges
    )
}
