package com.atsuishio.superbwarfare.physics.tracked

import com.jme3.math.Vector3f
import kotlin.math.*

/**
 * Welded face adjacency on the installed mesh, before native tile ownership.
 * Collinear triangle edges are split at all incident vertices, including
 * T-junctions. Coplanar diagonals never become terrain corners. Identity uses
 * the supporting line and adjacent planes, not triangle order or native ids.
 */
internal class TrackedTerrainFeatures(vertices: List<Vector3f>, indices: IntArray) {
    data class Plane(val x: Long, val y: Long, val z: Long, val distance: Long)
    data class Line(val x: Long, val y: Long, val z: Long, val mx: Long, val my: Long, val mz: Long)
    data class Extent(val x: Long, val y: Long, val z: Long)
    data class EdgeId(val line: Line, val faces: List<Plane>, val start: Extent, val end: Extent) : TrackedEdgeIdentity {
        override fun continues(other: TrackedEdgeIdentity): Boolean = other is EdgeId && continues(other)

        /** Sampling-window clipping can change extents without changing the connected ridge. */
        fun continues(other: EdgeId): Boolean {
            if (line != other.line || faces != other.faces) return false
            fun station(p: Extent) = p.x.toDouble() * line.x + p.y.toDouble() * line.y + p.z.toDouble() * line.z
            val a = station(start); val b = station(end)
            val c = station(other.start); val d = station(other.end)
            return minOf(maxOf(a, b), maxOf(c, d)) > maxOf(minOf(a, b), minOf(c, d))
        }
    }
    data class Edge(val id: EdgeId, val a: Vector3f, val b: Vector3f, val normals: List<Vector3f>,
                    val facePoints: List<Vector3f>)
    data class Crossing(val edge: Edge, val point: Vector3f, val station: Float, val clearance: Float,
                        val convex: Boolean, val coveredWidth: Float)
    /**
     * One real convex terrain ridge segment (ramp crest, step lip, narrow wall/pane top),
     * already excluding all coplanar flat seams, internal ramp diagonals and concave valleys.
     * Coordinates are mesh-local world vertices prior to outward [contactMargin] offset.
     */
    data class ConvexRidge(
        val a: Vector3f,
        val b: Vector3f,
        val offsetNormal: Vector3f,
        val id: EdgeId,
    )
    private data class Incident(val a: Vector3f, val b: Vector3f, val normal: Vector3f, val plane: Plane,
                                val third: Vector3f, val outwardNormal: Vector3f)
    private val edges: List<Edge>
    internal val convexRidges: List<ConvexRidge>

    init {
        val lines = linkedMapOf<Line, MutableList<Incident>>()
        for (i in indices.indices step 3) {
            val points = List(3) { vertices[indices[i + it]] }
            val rawNormal = points[1].subtract(points[0]).cross(points[2].subtract(points[0]), Vector3f())
            if (rawNormal.lengthSquared() < 1e-12f) continue
            rawNormal.divideLocal(rawNormal.length())
            val outward = rawNormal.clone()
            val normal = rawNormal.clone()
            // Plane identity is winding independent. Upward normals also make
            // fixtures with reversed top-face winding describe the same surface.
            canonical(normal)
            val plane = Plane(q(normal.x), q(normal.y), q(normal.z), q(normal.dot(points[0])))
            for (j in 0..2) {
                val a = points[j]; val b = points[(j + 1) % 3]
                val direction = b.subtract(a)
                if (direction.lengthSquared() < 1e-12f) continue
                direction.divideLocal(direction.length())
                canonical(direction)
                val moment = a.cross(direction, Vector3f())
                val line = Line(q(direction.x), q(direction.y), q(direction.z), q(moment.x), q(moment.y), q(moment.z))
                lines.getOrPut(line) { arrayListOf() }.add(Incident(a, b, normal, plane, points[(j + 2) % 3], outward))
            }
        }
        val convexPieces = ArrayList<Pair<Pair<Line, List<Plane>>, ConvexRidge>>()
        val pieces = buildList {
            for ((line, incident) in lines) {
                // A span on one plane cannot contribute a ridge. Planar terrain
                // accounts for most of the lines, including internal diagonals.
                val plane = incident.first().plane
                if (incident.size < 2 || incident.all { it.plane == plane }) continue
                val direction = incident.first().b.subtract(incident.first().a).normalize()
                canonical(direction)
                val points = incident.flatMap { listOf(it.a, it.b) }.sortedBy { it.dot(direction) }
                    .distinctBy { q(it.dot(direction)) }
                for ((a, b) in points.zipWithNext()) {
                    val middle = a.add(b).multLocal(.5f).dot(direction)
                    val faces = incident.filter {
                        val u = it.a.dot(direction); val v = it.b.dot(direction)
                        middle > min(u, v) - 1e-5f && middle < max(u, v) + 1e-5f
                    }.distinctBy { it.plane }.sortedWith(compareBy({ it.plane.x }, { it.plane.y }, { it.plane.z }, { it.plane.distance }))
                    if (faces.size < 2 || faces.none { it.normal.y > .2f }) continue
                    if (faces.all { abs(it.normal.dot(faces.first().normal)) > .99999f }) continue
                    val id = EdgeId(line, faces.map { it.plane }, extent(a), extent(b))
                    add(Edge(id, a.clone(), b.clone(), faces.map { it.normal.clone() }, faces.map { it.third.clone() }))
                    convexOffsetNormal(a, direction, faces)?.let { offsetN ->
                        convexPieces += (line to faces.map { it.plane }) to ConvexRidge(a.clone(), b.clone(), offsetN, id)
                    }
                }
            }
        }
        // Re-triangulating a face may split one ridge into many collinear
        // pieces. Merge only touching pieces with the same adjacent planes;
        // disconnected ridges on the same infinite line retain distinct ids.
        edges = buildList {
            for (group in pieces.groupBy { it.id.line to it.id.faces }.values) {
                val direction = group.first().b.subtract(group.first().a).normalize()
                var merged: Edge? = null
                for (piece in group.sortedBy { it.a.dot(direction) }) {
                    val old = merged
                    if (old != null && old.b.distance(piece.a) < .0002f) {
                        merged = old.copy(id = old.id.copy(end = piece.id.end), b = piece.b,
                            facePoints = old.facePoints)
                    } else {
                        if (old != null) add(old)
                        merged = piece
                    }
                }
                merged?.let { add(it) }
            }
        }
        convexRidges = buildList {
            for (group in convexPieces.groupBy { it.first }.values) {
                val first = group.first().second
                val direction = first.b.subtract(first.a).normalize()
                var merged: ConvexRidge? = null
                for ((_, piece) in group.sortedBy { it.second.a.dot(direction) }) {
                    val old = merged
                    if (old != null && old.b.distance(piece.a) < .0002f) {
                        merged = old.copy(b = piece.b, id = old.id.copy(end = piece.id.end))
                    } else {
                        if (old != null) add(old)
                        merged = piece
                    }
                }
                merged?.let { add(it) }
            }
        }
    }

    /**
     * Return the outward normal of the highest supporting face if [faces] form a true
     * protruding convex ridge (every other face bends behind that face's plane), or
     * `null` for concave valleys (ramp feet, wall bases) and ceiling undersides.
     */
    private fun convexOffsetNormal(anchor: Vector3f, edgeDir: Vector3f, faces: List<Incident>): Vector3f? {
        val upward = faces.filter { it.outwardNormal.y > 0.1f }.sortedByDescending { it.outwardNormal.y }
        if (upward.isEmpty()) return null
        for (top in upward) {
            var anyStrictlyBehind = false
            var anyInFront = false
            for (other in faces) {
                if (other === top) continue
                val perp = other.third.subtract(anchor)
                perp.subtractLocal(edgeDir.mult(perp.dot(edgeDir)))
                val len = perp.length()
                if (len < 1e-6f) continue
                val projection = top.outwardNormal.dot(perp) / len
                if (projection > 1e-4f) {
                    anyInFront = true
                    break
                }
                if (projection < -1e-4f) {
                    anyStrictlyBehind = true
                }
            }
            if (!anyInFront && anyStrictlyBehind) {
                return top.outwardNormal.clone()
            }
        }
        return null
    }

    /** Exact edge/centre-plane intersection; width is checked against the real edge. */
    fun crossings(a: Vector3f, b: Vector3f, normal: Vector3f, axle: Vector3f,
                  halfWidth: Float, offset: Float): List<Crossing> {
        val length = a.distance(b)
        if (length < .1f) return emptyList()
        val along = b.subtract(a).multLocal(1f / length)
        return edges.mapNotNull { edge ->
            val u = edge.a.subtract(a).dot(axle); val v = edge.b.subtract(a).dot(axle)
            if (min(u, v) > halfWidth || max(u, v) < -halfWidth || abs(v - u) < 1e-7f) return@mapNotNull null
            val fraction = -u / (v - u)
            if (fraction !in -1e-5f..1.00001f) return@mapNotNull null
            val point = edge.a.add(edge.b.subtract(edge.a).multLocal(fraction))
            val relative = point.subtract(a)
            val station = relative.dot(along)
            val h = relative.dot(normal) + offset
            // Both tangent stations are valid, including an exactly zero half.
            // Release on the first query after the edge actually leaves.
            if (station < 0f || station > length || h !in -1f.. .5f) return@mapNotNull null
            val supporting = edge.normals.filter { abs(it.dot(normal)) >= .2f }
            if (supporting.size < 2) return@mapNotNull null
            // Each adjacent plane predicts its height to the left and right.
            // At a crest the upper visible profile is their lower envelope;
            // at a foot it is their upper envelope. Test the actual mesh faces
            // using their incident side, not a hull of unrelated highest points.
            val convex = isConvex(edge, point, along, normal)
            val coverage = (min(halfWidth, max(u, v)) - max(-halfWidth, min(u, v))).coerceAtLeast(0f)
            Crossing(edge, point, station, h, convex, coverage)
        }.distinctBy { it.edge.id }.sortedBy { it.station }
    }

    private fun isConvex(edge: Edge, point: Vector3f, along: Vector3f, up: Vector3f): Boolean {
        // For a convex ridge the face reached in +along faces back toward
        // -along; its plane has the smaller +along height slope. Reconstruct
        // sidedness from the original face's third vertices retained below.
        val direction = edge.b.subtract(edge.a).normalize()
        // Project out edge-parallel displacement. Triangle diagonals and
        // retriangulation may move third vertices arbitrarily along a ridge;
        // that cannot change which side of the ridge a face occupies.
        val sides = edge.facePoints.zip(edge.normals).map { (third, n) ->
            val inward = third.subtract(point)
            inward.subtractLocal(direction.mult(inward.dot(direction))) to n
        }
        val left = sides.filter { it.first.dot(along) < -1e-5f }
        val right = sides.filter { it.first.dot(along) > 1e-5f }
        fun slope(n: Vector3f): Float? = n.dot(up).takeIf { abs(it) > .2f }?.let { -n.dot(along) / it }
        val l = left.mapNotNull { slope(it.second) }.maxOrNull() ?: return false
        val r = right.mapNotNull { slope(it.second) }.minOrNull() ?: return false
        return l - r > 1e-4f
    }

    private fun canonical(v: Vector3f) {
        val sign = when {
            abs(v.y) > 1e-6f -> v.y
            abs(v.x) > 1e-6f -> v.x
            else -> v.z
        }
        if (sign < 0f) v.negateLocal()
    }
    private fun q(v: Float): Long = (v.toDouble() * 10_000).roundToLong()
    private fun extent(v: Vector3f) = Extent(q(v.x), q(v.y), q(v.z))
}
