package com.atsuishio.superbwarfare.physics.tracked

import net.minecraft.world.phys.Vec3
import kotlin.math.abs

/** Convert a sampled height envelope into triangles anchored on collision edges.
 * The footprint of a vertex fan must survive each collapse, including at a hole or deck edge.
 * All coordinates here are world metres in double precision, before tile conversion.
 */
internal class SupportedRampMesh(
    private val maxGrade: Double,
    private val support: (Vec3) -> Double?,
) {
    private class Knot(val point: Vec3, val floor: Double?) {
        val faces = ArrayList<Face>(6)
        val pinned = floor == point.y
    }

    private class Face(val a: Knot, val b: Knot, val c: Knot) {
        fun next(vertex: Knot) = when (vertex) {
            a -> b
            b -> c
            else -> a
        }
    }

    private val knots = LinkedHashMap<Vec3, Knot>()

    private fun knot(point: Vec3) = knots.getOrPut(point) { Knot(point, support(point)) }

    fun triangle(a: Vec3, b: Vec3, c: Vec3) = connect(knot(a), knot(b), knot(c))

    private fun connect(a: Knot, b: Knot, c: Knot) {
        if (a === b || b === c || c === a || areaY(a.point, b.point, c.point) <= 1e-10) return
        val face = Face(a, b, c)
        a.faces.add(face)
        b.faces.add(face)
        c.faces.add(face)
    }

    fun emit(emitTriangle: (Vec3, Vec3, Vec3) -> Unit) {
        val free = knots.values.filterNot { it.pinned }
        // Remove redundant subdivisions before changing any crease. Otherwise
        // the first collapsed corner can distort all remaining sides of a pit.
        for (exact in listOf(true, false)) for (vertex in free) {
            if (vertex.faces.isEmpty()) continue
            val neighbours = LinkedHashSet<Knot>()
            var area = 0.0
            for (face in vertex.faces) {
                val b = face.next(vertex)
                val c = face.next(b)
                neighbours.add(b)
                neighbours.add(c)
                area += areaY(vertex.point, b.point, c.point)
            }
            var best = Double.POSITIVE_INFINITY
            var target: Knot? = null
            for (other in neighbours) {
                val point = vertex.point
                val dx = other.point.x - point.x
                val dy = other.point.y - point.y
                val dz = other.point.z - point.z
                var straight = false
                for (opposite in neighbours) {
                    val bx = opposite.point.x - point.x
                    val by = opposite.point.y - point.y
                    val bz = opposite.point.z - point.z
                    if (bx * dx + by * dy + bz * dz < 0.0) {
                        val cx = by * dz - bz * dy
                        val cy = bz * dx - bx * dz
                        val cz = bx * dy - by * dx
                        if (cx * cx + cy * cy + cz * cz < 1e-14) {
                            straight = true
                            break
                        }
                    }
                }
                val change = cost(vertex, other, area)
                if (exact && change > 1e-9) continue
                val error = change + when {
                    !straight -> 100.0
                    dy == 0.0 -> 1.0
                    dx != 0.0 && dz != 0.0 -> 0.1
                    else -> 0.0
                }
                if (error < best) {
                    best = error
                    target = other
                }
            }
            if (exact && target == null) continue
            // At a turn on the outside boundary, moving horizontally changes
            // the footprint. Keep the corner on its original supported floor.
            if (target == null && vertex.floor != null) {
                target = knot(Vec3(vertex.point.x, vertex.floor, vertex.point.z))
            }
            for (face in vertex.faces) {
                val b = face.next(vertex)
                val c = face.next(b)
                b.faces.remove(face)
                c.faces.remove(face)
                if (target != null) connect(target, b, c)
            }
            vertex.faces.clear()
        }
        for (vertex in knots.values) for (face in vertex.faces) {
            if (face.a === vertex) emitTriangle(vertex.point, face.b.point, face.c.point)
        }
    }

    /** Twice the signed horizontal area, with upward winding positive. */
    private fun areaY(a: Vec3, b: Vec3, c: Vec3) =
        (b.z - a.z) * (c.x - a.x) - (b.x - a.x) * (c.z - a.z)

    private fun cost(vertex: Knot, target: Knot, area: Double): Double {
        val a = target.point
        var covered = 0.0
        var error = 0.0
        for (face in vertex.faces) {
            val next = face.next(vertex)
            val last = face.next(next)
            if (next === target || last === target) continue
            val b = next.point
            val c = last.point
            val projected = areaY(a, b, c)
            if (projected < -1e-10) return Double.POSITIVE_INFINITY
            if (projected <= 1e-10) {
                val ux = b.x - a.x; val uy = b.y - a.y; val uz = b.z - a.z
                val vx = c.x - a.x; val vy = c.y - a.y; val vz = c.z - a.z
                val cx = uy * vz - uz * vy
                val cy = uz * vx - ux * vz
                val cz = ux * vy - uy * vx
                if (cx * cx + cy * cy + cz * cz > 1e-12) return Double.POSITIVE_INFINITY
                continue
            }
            val nx = (b.y - a.y) * (c.z - a.z) - (b.z - a.z) * (c.y - a.y)
            val nz = (b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x)
            if (nx * nx + nz * nz > (maxGrade * maxGrade + 1e-6) * projected * projected) {
                return Double.POSITIVE_INFINITY
            }
            val p = vertex.point
            val y = a.y - ((p.x - a.x) * nx + (p.z - a.z) * nz) / projected
            error += abs(y - p.y) * projected
            covered += projected
        }
        if (abs(covered - area) > 1e-8) return Double.POSITIVE_INFINITY
        return error
    }
}
