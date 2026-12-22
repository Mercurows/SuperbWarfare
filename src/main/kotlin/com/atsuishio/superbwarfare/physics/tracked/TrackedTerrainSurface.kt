package com.atsuishio.superbwarfare.physics.tracked

import com.jme3.math.Vector3f
import net.minecraft.world.phys.AABB
import kotlin.math.*

/** Ray queries on the exact installed terrain triangles. No wheel/plate GJK
 * queries, native ray-result allocations or replacement support geometry. */
internal class TrackedTerrainSurface(vertices: List<Vector3f>, indices: IntArray,
                                      val contactMargin: Float = 0f,
                                      private val rampTriangles: BooleanArray? = null) {
    internal class Triangle(
        val id: Int,
        val a: Vector3f,
        val ab: Vector3f,
        val ac: Vector3f,
        val normalY: Float,
        val surfAx: Double, val surfAy: Double, val surfAz: Double,
        val surfBx: Double, val surfBy: Double, val surfBz: Double,
        val surfCx: Double, val surfCy: Double, val surfCz: Double,
        val surfMinY: Double, val surfMaxY: Double,
    )
    private val triangles: List<Triangle> = buildList(indices.size / 3) {
        var cursor = 0
        var nextId = 0
        while (cursor + 2 < indices.size) {
            val va = vertices[indices[cursor]]
            val vb = vertices[indices[cursor + 1]]
            val vc = vertices[indices[cursor + 2]]
            cursor += 3
            val ab = vb.subtract(va)
            val ac = vc.subtract(va)
            val n = ab.cross(ac, Vector3f())
            val len = n.length()
            val nx = if (len > 1.0e-7f) n.x / len else 0f
            val ny = if (len > 1.0e-7f) n.y / len else 0f
            val nz = if (len > 1.0e-7f) n.z / len else 0f
            // Expand the mesh triangle along its outward face normal by
            // contactMargin so the queried physical surface matches Bullet's GJK
            // MeshCollisionShape surface on both flat tops and generated ramps.
            val ox = (nx * contactMargin).toDouble()
            val oy = (ny * contactMargin).toDouble()
            val oz = (nz * contactMargin).toDouble()
            val sax = va.x.toDouble() + ox; val say = va.y.toDouble() + oy; val saz = va.z.toDouble() + oz
            val sbx = vb.x.toDouble() + ox; val sby = vb.y.toDouble() + oy; val sbz = vb.z.toDouble() + oz
            val scx = vc.x.toDouble() + ox; val scy = vc.y.toDouble() + oy; val scz = vc.z.toDouble() + oz
            add(
                Triangle(
                    id = nextId++,
                    a = va.clone(),
                    ab = ab,
                    ac = ac,
                    normalY = ny,
                    surfAx = sax, surfAy = say, surfAz = saz,
                    surfBx = sbx, surfBy = sby, surfBz = sbz,
                    surfCx = scx, surfCy = scy, surfCz = scz,
                    surfMinY = minOf(say, sby, scy),
                    surfMaxY = maxOf(say, sby, scy),
                ),
            )
        }
    }
    private val cells = HashMap<Long, MutableList<Triangle>>()
    private val wide = arrayListOf<Triangle>()
    private val seenStamps = IntArray(triangles.size)
    private var nextSeenStamp = 1
    private val features by lazy { TrackedTerrainFeatures(vertices, indices) }

    val isUniformFlat: Boolean
    val uniformFlatY: Double
    val flatMinX: Double
    val flatMaxX: Double
    val flatMinZ: Double
    val flatMaxZ: Double
    private class PhysicalRidge(
        val id: TrackedEdgeIdentity,
        val ax: Double, val ay: Double, val az: Double,
        val bx: Double, val by: Double, val bz: Double,
        val minX: Double, val maxX: Double,
        val minY: Double, val maxY: Double,
        val minZ: Double, val maxZ: Double,
    )
    private val physicalConvexRidges: List<PhysicalRidge> by lazy {
        features.convexRidges.map { ridge ->
            // The networked belt follows the geometric crease. The narrowphase
            // tolerance applies to contact distances only.
            val ax = ridge.a.x.toDouble()
            val ay = ridge.a.y.toDouble()
            val az = ridge.a.z.toDouble()
            val bx = ridge.b.x.toDouble()
            val by = ridge.b.y.toDouble()
            val bz = ridge.b.z.toDouble()
            PhysicalRidge(
                ridge.id,
                ax, ay, az, bx, by, bz,
                min(ax, bx), max(ax, bx),
                min(ay, by), max(ay, by),
                min(az, bz), max(az, bz),
            )
        }
    }
    fun prepareFeatures() { physicalConvexRidges }

    /**
     * Visit every real convex terrain ridge segment (ramp crest, step lip, narrow wall/pane top)
     * whose AABB overlaps [bounds], at the original mesh coordinates.
     *
     * Coplanar flat-floor block seams, internal planar-ramp diagonals and concave valley
     * edges are excluded by construction, so flat ground and smooth ramps emit zero crests.
     */
    fun forEachConvexRidgeEdge(
        bounds: AABB,
        visitor: (ax: Double, ay: Double, az: Double, bx: Double, by: Double, bz: Double, id: TrackedEdgeIdentity) -> Unit,
    ) {
        for (ridge in physicalConvexRidges) {
            if (ridge.maxX < bounds.minX || ridge.minX > bounds.maxX) continue
            if (ridge.maxY < bounds.minY || ridge.minY > bounds.maxY) continue
            if (ridge.maxZ < bounds.minZ || ridge.minZ > bounds.maxZ) continue
            visitor(ridge.ax, ridge.ay, ridge.az, ridge.bx, ridge.by, ridge.bz, ridge.id)
        }
    }

    /**
     * True when world point `(x, y, z)` lies within [tolerance] metres of any genuine
     * convex terrain ridge segment (ramp crest, un-ramped step lip, narrow pane/fence edge).
     *
     * Used to distinguish real protruding ridges from internal coplanar mesh seams so
     * Bullet's GJK edge normals on flat ground or planar ramps never create ghost curbs.
     */
    fun isNearConvexRidge(x: Double, y: Double, z: Double, tolerance: Double): Boolean {
        val tolSq = tolerance * tolerance
        for (ridge in physicalConvexRidges) {
            if (x < ridge.minX - tolerance || x > ridge.maxX + tolerance) continue
            if (y < ridge.minY - tolerance || y > ridge.maxY + tolerance) continue
            if (z < ridge.minZ - tolerance || z > ridge.maxZ + tolerance) continue
            val abx = ridge.bx - ridge.ax
            val aby = ridge.by - ridge.ay
            val abz = ridge.bz - ridge.az
            val lenSq = abx * abx + aby * aby + abz * abz
            val t = if (lenSq > 1.0e-12) {
                (((x - ridge.ax) * abx + (y - ridge.ay) * aby + (z - ridge.az) * abz) / lenSq).coerceIn(0.0, 1.0)
            } else {
                0.0
            }
            val dx = x - (ridge.ax + abx * t)
            val dy = y - (ridge.ay + aby * t)
            val dz = z - (ridge.az + abz * t)
            if (dx * dx + dy * dy + dz * dz <= tolSq) return true
        }
        return false
    }

    /**
     * Checks whether a nearly-vertical wall contact leads onto a low step (<= [maxStepHeightM], e.g.
     * a 0.5 m stair tread or half-slab) with clear headroom [minHeadroomM] above it, rather than
     * a full-height wall. Physics-thread safe and allocation-free.
     */
    fun lowStepTopY(
        contactX: Double,
        contactY: Double,
        contactZ: Double,
        intoWallX: Double,
        intoWallZ: Double,
        wheelBottomY: Double,
        maxStepHeightM: Double = MAX_LOW_STEP_HEIGHT_M,
        minHeadroomM: Double = MIN_STEP_HEADROOM_M,
    ): Double? {
        val norm = hypot(intoWallX, intoWallZ)
        if (norm < 1.0e-6) return null
        val ix = intoWallX / norm
        val iz = intoWallZ / norm

        for (probe in LOW_STEP_PROBE_DISTANCES) {
            val px = contactX + ix * probe
            val pz = contactZ + iz * probe
            var candidateTop = Double.POSITIVE_INFINITY
            var blocked = false

            fun inspectTriangle(t: Triangle) {
                if (abs(t.normalY) < HORIZONTAL_NORMAL_MIN_Y) return
                val ay = heightAtHorizontalPoint(t, px, pz) ?: return
                if (t.normalY > 0f &&
                    ay > wheelBottomY + STEP_MIN_RISE_M &&
                    ay <= wheelBottomY + maxStepHeightM + HEIGHT_EPS &&
                    ay >= contactY - STEP_BELOW_CONTACT_TOL_M &&
                    ay < candidateTop
                ) {
                    candidateTop = ay
                }
            }

            wide.forEach(::inspectTriangle)
            cells[key(floor(px).toInt(), floor(pz).toInt())]?.forEach(::inspectTriangle)
            if (!candidateTop.isFinite()) continue

            fun checkHeadroom(t: Triangle) {
                if (blocked || abs(t.normalY) < HORIZONTAL_NORMAL_MIN_Y) return
                val ay = heightAtHorizontalPoint(t, px, pz) ?: return
                if (ay > candidateTop + STEP_MIN_RISE_M && ay < candidateTop + minHeadroomM) {
                    blocked = true
                }
            }

            wide.forEach(::checkHeadroom)
            cells[key(floor(px).toInt(), floor(pz).toInt())]?.forEach(::checkHeadroom)
            if (!blocked) return candidateTop
        }
        return null
    }

    /**
     * Zero-allocation O(1) spatial-grid lookahead along horizontal travel direction `(fwdX, fwdZ)`.
     * Returns the maximum positive ground grade `Δy / dist` found within 1.2..4.5 m ahead of the
     * vehicle's current support height `baseGroundY` (excluding overhead ceilings/bridges).
     *
     * Used by [com.atsuishio.superbwarfare.physics.GroundDynamicsControl] to distinguish an
     * intermediate short landing on a multi-tier ramp (rising terrain continues ahead) from a
     * true final crest (flat/descending ahead).
     */
    fun aheadTerrainRise(
        originX: Double,
        baseGroundY: Double,
        originZ: Double,
        fwdX: Double,
        fwdZ: Double,
    ): Double {
        if (isUniformFlat) return 0.0
        val len = hypot(fwdX, fwdZ)
        if (len < 1.0e-5) return 0.0
        val dx = fwdX / len
        val dz = fwdZ / len
        // Compare ground ahead of the front axle (1.5 m) against farther lookahead (3.0..4.5 m),
        // rather than against hull-center ground below the ramp, so a single-step crest (flat
        // beyond the lip) reports 0.0 while a multi-tier ramp with 1-block landings reports >0.30.
        val nearDist = 1.5
        val nearX = originX + dx * nearDist
        val nearZ = originZ + dz * nearDist
        val nearY = supportHeightAt(nearX, nearZ, baseGroundY - 1.2, baseGroundY + 2.2)
            ?: supportHeightAt(originX, originZ, baseGroundY - 1.2, baseGroundY + 1.6)
            ?: baseGroundY
        var maxRiseGrade = 0.0
        for (dist in AHEAD_RISE_PROBE_DISTANCES) {
            val span = dist - nearDist
            if (span <= 0.5) continue
            val px = originX + dx * dist
            val pz = originZ + dz * dist
            val h = supportHeightAt(px, pz, nearY - 1.0, nearY + 2.8) ?: continue
            val deltaY = h - nearY
            if (deltaY > AHEAD_RISE_MIN_DELTA_Y) {
                val grade = deltaY / span
                if (grade > maxRiseGrade) maxRiseGrade = grade
            }
        }
        return maxRiseGrade.coerceIn(0.0, 1.0)
    }

    /**
     * Zero-allocation O(1) check whether a ramp or step drop/rise lies within 1.5..4.4 m
     * along travel direction `(dirX, dirZ)` (works for both forward uphill approach and
     * reverse downhill transition off a narrow landing).
     */
    fun hasNearbyGradeChange(
        originX: Double,
        baseGroundY: Double,
        originZ: Double,
        dirX: Double,
        dirZ: Double,
    ): Boolean {
        if (isUniformFlat) return false
        val len = hypot(dirX, dirZ)
        if (len < 1.0e-5) return false
        val dx = dirX / len
        val dz = dirZ / len
        val nearY = supportHeightAt(originX + dx * 1.5, originZ + dz * 1.5, baseGroundY - 1.5, baseGroundY + 2.2)
            ?: supportHeightAt(originX, originZ, baseGroundY - 1.5, baseGroundY + 1.6)
            ?: return false
        for (dist in AHEAD_RISE_PROBE_DISTANCES) {
            if (dist - 1.5 <= 0.5) continue
            val h = supportHeightAt(originX + dx * dist, originZ + dz * dist, nearY - 2.5, nearY + 2.8) ?: continue
            if (abs(h - nearY) > AHEAD_RISE_MIN_DELTA_Y) return true
        }
        return false
    }

    fun supportHeightAt(px: Double, pz: Double, minY: Double, maxY: Double, includeRamps: Boolean = true): Double? {
        var best = Double.NEGATIVE_INFINITY
        fun inspect(t: Triangle) {
            if (t.normalY < 0.40f) return
            if (!includeRamps && rampTriangles?.get(t.id) == true) return
            if (t.surfMaxY < minY || t.surfMinY > maxY) return
            val h = heightAtHorizontalPoint(t, px, pz) ?: return
            if (h in minY..maxY && h > best) best = h
        }
        for (t in wide) inspect(t)
        val bucket = cells[key(floor(px).toInt(), floor(pz).toInt())]
        if (bucket != null) {
            for (t in bucket) inspect(t)
        }
        return if (best.isFinite()) best else null
    }

    private fun heightAtHorizontalPoint(t: Triangle, px: Double, pz: Double): Double? {
        val ax = t.surfAx; val az = t.surfAz
        val v0x = t.surfCx - ax; val v0z = t.surfCz - az
        val v1x = t.surfBx - ax; val v1z = t.surfBz - az
        val v2x = px - ax; val v2z = pz - az
        val dot00 = v0x * v0x + v0z * v0z
        val dot01 = v0x * v1x + v0z * v1z
        val dot02 = v0x * v2x + v0z * v2z
        val dot11 = v1x * v1x + v1z * v1z
        val dot12 = v1x * v2x + v1z * v2z
        val denom = dot00 * dot11 - dot01 * dot01
        if (abs(denom) < 1.0e-12) return null
        val inv = 1.0 / denom
        val u = (dot11 * dot02 - dot01 * dot12) * inv
        val v = (dot00 * dot12 - dot01 * dot02) * inv
        if (u < -BARYCENTRIC_EPS || v < -BARYCENTRIC_EPS || u + v > 1.0 + BARYCENTRIC_EPS) return null
        return t.surfAy + (t.surfCy - t.surfAy) * u + (t.surfBy - t.surfAy) * v
    }

    /**
     * Visit every upward-facing physical contact-surface triangle whose horizontal
     * spatial cell overlaps [bounds] and whose vertical span intersects `[bounds.minY, bounds.maxY]`.
     *
     * Each visited triangle's coordinates already include the outward [contactMargin]
     * offset that Bullet adds to its `MeshCollisionShape`.
     */
    fun forEachUpwardSurfaceTriangle(
        bounds: AABB,
        minNormalY: Float = 0.1f,
        visitor: (
            ax: Double, ay: Double, az: Double,
            bx: Double, by: Double, bz: Double,
            cx: Double, cy: Double, cz: Double,
        ) -> Unit,
    ) {
        var stamp = ++nextSeenStamp
        if (stamp <= 0) {
            seenStamps.fill(0)
            nextSeenStamp = 1
            stamp = 1
        }
        fun visit(t: Triangle) {
            if (t.normalY < minNormalY) return
            if (t.surfMaxY < bounds.minY || t.surfMinY > bounds.maxY) return
            if (seenStamps[t.id] == stamp) return
            seenStamps[t.id] = stamp
            visitor(t.surfAx, t.surfAy, t.surfAz, t.surfBx, t.surfBy, t.surfBz, t.surfCx, t.surfCy, t.surfCz)
        }
        for (t in wide) visit(t)
        val x0 = floor(bounds.minX).toInt()
        val x1 = floor(bounds.maxX).toInt()
        val z0 = floor(bounds.minZ).toInt()
        val z1 = floor(bounds.maxZ).toInt()
        for (x in x0..x1) {
            for (z in z0..z1) {
                val bucket = cells[key(x, z)] ?: continue
                for (t in bucket) visit(t)
            }
        }
    }

    init {
        var upwardCount = 0
        var allFlatCoplanar = triangles.isNotEmpty()
        var refFlatY = Double.NaN
        var minFX = Double.POSITIVE_INFINITY
        var maxFX = Double.NEGATIVE_INFINITY
        var minFZ = Double.POSITIVE_INFINITY
        var maxFZ = Double.NEGATIVE_INFINITY
        var maxAnySurfY = Double.NEGATIVE_INFINITY
        var totalFlatArea = 0.0

        for (triangle in triangles) {
            val a = triangle.a; val b = a.add(triangle.ab); val c = a.add(triangle.ac)
            val x0 = floor(minOf(a.x, b.x, c.x)).toInt(); val x1 = floor(maxOf(a.x, b.x, c.x)).toInt()
            val z0 = floor(minOf(a.z, b.z, c.z)).toInt(); val z1 = floor(maxOf(a.z, b.z, c.z)).toInt()
            // Large native fixture floors need not occupy thousands of bins.
            if ((x1.toLong() - x0 + 1) * (z1.toLong() - z0 + 1) > 256) wide += triangle
            else for (x in x0..x1) for (z in z0..z1) cells.getOrPut(key(x, z)) { arrayListOf() }.add(triangle)

            if (triangle.surfMaxY > maxAnySurfY) maxAnySurfY = triangle.surfMaxY
            if (triangle.normalY >= 0.1f) {
                upwardCount++
                if (triangle.normalY < 0.9999f) {
                    allFlatCoplanar = false
                } else {
                    if (refFlatY.isNaN()) {
                        refFlatY = triangle.surfAy
                    } else if (abs(triangle.surfAy - refFlatY) > 1.0e-3 ||
                        abs(triangle.surfBy - refFlatY) > 1.0e-3 ||
                        abs(triangle.surfCy - refFlatY) > 1.0e-3
                    ) {
                        allFlatCoplanar = false
                    }
                    minFX = minOf(minFX, triangle.surfAx, triangle.surfBx, triangle.surfCx)
                    maxFX = maxOf(maxFX, triangle.surfAx, triangle.surfBx, triangle.surfCx)
                    minFZ = minOf(minFZ, triangle.surfAz, triangle.surfBz, triangle.surfCz)
                    maxFZ = maxOf(maxFZ, triangle.surfAz, triangle.surfBz, triangle.surfCz)
                    val abx = triangle.surfBx - triangle.surfAx
                    val abz = triangle.surfBz - triangle.surfAz
                    val acx = triangle.surfCx - triangle.surfAx
                    val acz = triangle.surfCz - triangle.surfAz
                    totalFlatArea += 0.5 * abs(abx * acz - abz * acx)
                }
            }
        }
        val expectedRectArea = if (maxFX > minFX && maxFZ > minFZ) (maxFX - minFX) * (maxFZ - minFZ) else -1.0
        val areaClosedRect = expectedRectArea > 0.0 && abs(totalFlatArea - expectedRectArea) <= max(0.05, expectedRectArea * 1.0e-4)
        val flatCandidate = allFlatCoplanar && areaClosedRect && upwardCount > 0 && !refFlatY.isNaN() &&
            maxAnySurfY <= refFlatY + 1.0e-3 && physicalConvexRidges.isEmpty()
        isUniformFlat = flatCandidate
        uniformFlatY = if (flatCandidate) refFlatY else Double.NaN
        flatMinX = if (flatCandidate) minFX else Double.POSITIVE_INFINITY
        flatMaxX = if (flatCandidate) maxFX else Double.NEGATIVE_INFINITY
        flatMinZ = if (flatCandidate) minFZ else Double.POSITIVE_INFINITY
        flatMaxZ = if (flatCandidate) maxFZ else Double.NEGATIVE_INFINITY
    }

    fun ray(from: Vector3f, to: Vector3f): Float? {
        val direction = to.subtract(from)
        var nearest = Float.POSITIVE_INFINITY
        fun test(t: Triangle) {
            val p = direction.cross(t.ac, Vector3f())
            val determinant = t.ab.dot(p)
            if (abs(determinant) < 1e-9f) return
            val offset = from.subtract(t.a)
            val u = offset.dot(p) / determinant
            if (u < -1e-5f || u > 1.00001f) return
            val q = offset.cross(t.ab, Vector3f())
            val v = direction.dot(q) / determinant
            if (v < -1e-5f || u + v > 1.00001f) return
            val fraction = t.ac.dot(q) / determinant
            if (fraction in 0f..1f) nearest = min(nearest, fraction)
        }
        wide.forEach(::test)
        val x0 = floor(min(from.x, to.x)).toInt(); val x1 = floor(max(from.x, to.x)).toInt()
        val z0 = floor(min(from.z, to.z)).toInt(); val z1 = floor(max(from.z, to.z)).toInt()
        for (x in x0..x1) for (z in z0..z1) cells[key(x, z)]?.forEach(::test)
        return nearest.takeIf { it.isFinite() }
    }

    data class Corner(val point: Vector3f, val clearance: Float, val terrainPoint: Vector3f,
                      val edgeId: TrackedEdgeIdentity? = null, val station: Double = 0.0,
                       val convex: Boolean = true, val coveredWidth: Float = 0f,
                       val edgeDirection: Vector3f? = null, val collisionRadius: Float = 0f) {
        fun stationPlane(up: Vector3f): TrackedTerrainStation.Plane? =
            edgeDirection?.let { TrackedTerrainStation.fromEdge(terrainPoint, it, up) }
    }

    /** All real crest and foot edges. Eligibility and ownership are separate. */
    fun corners(a: Vector3f, b: Vector3f, normal: Vector3f, axle: Vector3f,
                halfWidth: Float, halfThickness: Float): List<Corner> =
        features.crossings(a, b, normal, axle, halfWidth, halfThickness + contactMargin).map {
            Corner(it.point.add(normal.mult(halfThickness + contactMargin)), it.clearance, it.point,
                 it.edge.id, it.station.toDouble(), it.convex, it.coveredWidth, it.edge.b.subtract(it.edge.a).normalize(), contactMargin)
        }
    private data class SectionPoint(val x: Float, val s: Float, val h: Float)

    /** Intersect installed triangles with the belt's actual centre plane. Like
     * Lifted-edge elimination: the upper hull discards interior and
     * collinear mesh vertices. Only a real supporting terrain corner can locate
     * the physical fold; a plateau keeps its previous corner until another
     * exceeds its support height by the contact band. No collider is added. */
    fun corner(a: Vector3f, b: Vector3f, normal: Vector3f, axle: Vector3f,
               halfWidth: Float, halfThickness: Float, previous: Vector3f? = null): Corner? {
        val delta = b.subtract(a)
        val length = delta.length()
        if (length < .1f) return null
        val along = delta.mult(1f / length)
        val points = ArrayList<SectionPoint>()
        val seen = HashSet<Triangle>()
        fun collect(t: Triangle) {
            if (!seen.add(t)) return
            val face = t.ab.cross(t.ac, Vector3f()).normalize()
            val cosine = abs(face.dot(normal))
            if (cosine < .2f) return // walls do not provide upward belt support
            // Detect topology on the terrain itself. Offsetting every triangle
            // by its own normal first creates fake corners at mesh diagonals.
            val offset = halfThickness + contactMargin
            var polygon = listOf(t.a, t.a.add(t.ab), t.a.add(t.ac)).map { world ->
                val d = world.subtract(a)
                SectionPoint(d.dot(axle), d.dot(along), d.dot(normal) + offset)
            }
            fun clip(value: (SectionPoint) -> Float) {
                if (polygon.isEmpty()) return
                val output = ArrayList<SectionPoint>()
                var previous = polygon.last(); var pv = value(previous)
                for (current in polygon) {
                    val cv = value(current)
                    if ((pv >= 0f) != (cv >= 0f)) {
                        val u = pv / (pv - cv)
                        output += SectionPoint(previous.x + (current.x - previous.x) * u,
                            previous.s + (current.s - previous.s) * u,
                            previous.h + (current.h - previous.h) * u)
                    }
                    if (cv >= 0f) output += current
                    previous = current; pv = cv
                }
                polygon = output
            }
            // Intersect the actual belt centre plane. Projecting an arbitrary
            // width-edge vertex onto it moves a real world corner when the
            // chassis rolls/yaws, even on a constant-Z terrain ridge.
            clip { it.x }; clip { -it.x }
            clip { it.s }; clip { length - it.s }
            clip { it.h + 1f }; clip { .5f - it.h }
            points += polygon
        }
        wide.forEach(::collect)
        val radiusX = abs(axle.x) * halfWidth + abs(normal.x)
        val radiusZ = abs(axle.z) * halfWidth + abs(normal.z)
        for (x in floor(min(a.x, b.x) - radiusX).toInt()..floor(max(a.x, b.x) + radiusX).toInt())
            for (z in floor(min(a.z, b.z) - radiusZ).toInt()..floor(max(a.z, b.z) + radiusZ).toInt())
                cells[key(x, z)]?.forEach(::collect)
        if (points.isEmpty()) return null
        // Common plane intrusion caused by settling is handled by contact, not
        // by folding the interval. Only height above the endpoint support chord
        // requires a kink.
        val left = points.filter { it.s < .001f }.maxOfOrNull { it.h } ?: points.minBy { it.s }.h
        val right = points.filter { it.s > length - .001f }.maxOfOrNull { it.h } ?: points.maxBy { it.s }.h
        val baseline = (right - left) / length
        fun height(p: SectionPoint) = p.h - left - baseline * p.s
        val hull = ArrayList<SectionPoint>()
        for (p in points.sortedWith(compareBy<SectionPoint> { it.s }.thenByDescending { it.h })) {
            if (hull.isNotEmpty() && abs(p.s - hull.last().s) < 1e-5f) continue
            while (hull.size >= 2) {
                val u = hull[hull.lastIndex - 1]; val v = hull.last()
                val cross = (v.s - u.s) * (p.h - v.h) - (v.h - u.h) * (p.s - v.s)
                if (cross < -1e-6f) break
                hull.removeAt(hull.lastIndex)
            }
            hull += p
        }
        val candidates = hull.filter { it.s > .001f && it.s < length - .001f }
        if (candidates.isEmpty()) return null
        val rise = candidates.maxOf(::height)
        if (rise < .001f) return null
        val clearance = points.maxOf { it.h }
        var apex = candidates.maxBy(::height)
        if (previous != null) {
            val d = previous.subtract(a)
            val s = d.dot(along)
            val h = d.dot(normal) + halfThickness + contactMargin
            val retained = candidates.minBy { (it.s - s).pow(2) + (it.h - h).pow(2) }
            if (abs(retained.s - s) < .01f && abs(retained.h - h) < .01f &&
                rise - height(retained) < .003f) apex = retained
        }
        val s = apex.s.coerceIn(.001f, length - .001f)
        val terrainPoint = a.add(along.mult(s)).addLocal(normal.mult(apex.h - halfThickness - contactMargin))
        // Preserve the unoffset terrain point for corner identity independently
        // of the centre-line thickness offset as the wheel chord tilts.
        val point = terrainPoint.add(normal.mult(halfThickness + contactMargin))
        return Corner(point, clearance, terrainPoint)
    }

    private fun key(x: Int, z: Int): Long = (x.toLong() shl 32) xor (z.toLong() and 0xffffffffL)

    companion object {
        const val MAX_LOW_STEP_HEIGHT_M = 0.55
        private const val MIN_STEP_HEADROOM_M = 0.65
        private const val HORIZONTAL_NORMAL_MIN_Y = 0.85f
        private const val STEP_MIN_RISE_M = 0.04
        private const val STEP_BELOW_CONTACT_TOL_M = 0.12
        private const val HEIGHT_EPS = 1.0e-3
        private const val BARYCENTRIC_EPS = 1.0e-4
        private val LOW_STEP_PROBE_DISTANCES = doubleArrayOf(0.08, 0.28)
        private val AHEAD_RISE_PROBE_DISTANCES = doubleArrayOf(1.2, 2.2, 3.2, 4.4)
        private const val AHEAD_RISE_MIN_DELTA_Y = 0.22

        fun of(plan: TerrainMeshPlan): TrackedTerrainSurface = TrackedTerrainSurface(
            List(plan.vertices.size / 3) { index ->
                val offset = index * 3
                Vector3f(
                    (plan.originX + plan.vertices[offset]).toFloat(),
                    (plan.originY + plan.vertices[offset + 1]).toFloat(),
                    (plan.originZ + plan.vertices[offset + 2]).toFloat(),
                )
            }, plan.indices, TrackedTerrainMeshProxyRuntime.MESH_MARGIN, plan.rampTriangles)
    }
}
