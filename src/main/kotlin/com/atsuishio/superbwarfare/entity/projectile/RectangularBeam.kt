package com.atsuishio.superbwarfare.entity.projectile

import com.atsuishio.superbwarfare.tools.OBB
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.joml.Quaterniond
import org.joml.Vector3d
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** A flat-ended rectangular section translated along a finite segment. Dimensions are full sizes. */
object RectangularBeam {
    private const val EPS = 1e-9
    private val axes = arrayOf(Vec3(1.0, 0.0, 0.0), Vec3(0.0, 1.0, 0.0), Vec3(0.0, 0.0, 1.0))

    fun intersect(
        bounds: AABB, start: Vec3, end: Vec3, up: Vec3, width: Double, height: Double, rotation: Double
    ): LaserBeamEntity.BeamIntersection? = trace(bounds, start, end, up, width, height, rotation, null)

    fun intersect(
        bounds: OBB, start: Vec3, end: Vec3, up: Vec3, width: Double, height: Double, rotation: Double
    ): LaserBeamEntity.BeamIntersection? {
        val e = bounds.extents
        return trace(AABB(-e.x, -e.y, -e.z, e.x, e.y, e.z), start, end, up, width, height, rotation, bounds)
    }

    private fun trace(
        box: AABB, start: Vec3, end: Vec3, up: Vec3, width: Double, height: Double, rotation: Double, obb: OBB?
    ): LaserBeamEntity.BeamIntersection? {
        val delta = end.subtract(start)
        val length = delta.length()
        if (!length.isFinite() || length <= EPS || !rotation.isFinite() ||
            !width.isFinite() || !height.isFinite() || width < 0.0 || height < 0.0) return null

        // Match VehicleLaserGeometry in world space, including its vertical fallback before OBB conversion.
        val forward = delta.scale(1.0 / length)
        var side = forward.cross(up)
        if (!side.lengthSqr().isFinite() || side.lengthSqr() < 1e-8) {
            side = forward.cross(if (abs(forward.y) < 0.9) axes[1] else axes[0])
        }
        val x = side.normalize()
        val y = x.cross(forward)
        val roll = Math.toRadians(rotation)
        val right = x.scale(cos(roll)).add(y.scale(sin(roll)))
        val vertical = y.scale(cos(roll)).subtract(x.scale(sin(roll)))
        val inverse = obb?.let { Quaterniond(it.rotation).invert() }
        fun local(v: Vec3): Vec3 {
            if (inverse == null) return v
            val rotated = Vector3d(v.x, v.y, v.z).rotate(inverse)
            return Vec3(rotated.x, rotated.y, rotated.z)
        }
        val origin = if (obb == null) start else local(start.subtract(obb.center.x, obb.center.y, obb.center.z))
        val f = local(forward)
        val u = local(right)
        val v = local(vertical)
        val halfU = width * 0.5
        val halfV = height * 0.5
        val center = box.center
        val offset = center.subtract(origin)
        val extent = Vec3(box.maxX - center.x, box.maxY - center.y, box.maxZ - center.z)
        var enter = 0.0
        var exit = length

        // Swept SAT: the rectangle has two edge directions and one face normal.
        fun overlap(axis: Vec3): Boolean {
            val norm = axis.lengthSqr()
            if (norm < 1e-26) return true
            val n = axis.scale(1.0 / sqrt(norm))
            val radius = abs(n.x) * extent.x + abs(n.y) * extent.y + abs(n.z) * extent.z +
                abs(n.dot(u)) * halfU + abs(n.dot(v)) * halfV
            val distance = n.dot(offset)
            val speed = n.dot(f)
            if (abs(speed) < 1e-14) return abs(distance) <= radius + EPS
            val a = (distance - radius) / speed
            val b = (distance + radius) / speed
            enter = maxOf(enter, minOf(a, b))
            exit = minOf(exit, maxOf(a, b))
            return enter <= exit + EPS
        }
        if (!overlap(f)) return null
        for (axis in axes) {
            if (!overlap(axis) || !overlap(axis.cross(u)) || !overlap(axis.cross(v))) return null
        }
        val t = enter.coerceIn(0.0, length)
        val axisPoint = start.add(forward.scale(t))
        val relative = offset.subtract(f.scale(t))
        val contact = contact(relative, extent, u.scale(halfU), v.scale(halfV)) ?: return null
        // Reconstruct from section coordinates to avoid a world-space round trip through the OBB.
        return LaserBeamEntity.BeamIntersection(axisPoint,
            axisPoint.add(right.scale(contact.dot(u))).add(vertical.scale(contact.dot(v))))
    }

    /** Clip the entry section against all six box faces. Clamping the axis to the box alone can
     * produce a point outside a rolled section, giving incorrect cover and head-height tests. */
    private fun contact(center: Vec3, extent: Vec3, u: Vec3, v: Vec3): Vec3? {
        if (abs(center.x) <= extent.x && abs(center.y) <= extent.y && abs(center.z) <= extent.z) return Vec3.ZERO
        var polygon = arrayListOf(u.add(v), v.subtract(u), u.add(v).scale(-1.0), u.subtract(v))
        var scratch = ArrayList<Vec3>(10)
        for (axis in axes) {
            for (sign in -1..1 step 2) {
                val normal = axis.scale(sign.toDouble())
                val limit = center.dot(normal) + extent.dot(axis)
                var previous = polygon.last()
                var d0 = previous.dot(normal) - limit
                for (point in polygon) {
                    val d1 = point.dot(normal) - limit
                    if ((d0 <= EPS) != (d1 <= EPS)) {
                        scratch.add(previous.lerp(point, (d0 / (d0 - d1)).coerceIn(0.0, 1.0)))
                    }
                    if (d1 <= EPS) scratch.add(point)
                    previous = point
                    d0 = d1
                }
                if (scratch.isEmpty()) return null
                val swap = polygon
                polygon = scratch
                scratch = swap
                scratch.clear()
            }
        }
        // Choose the closest point to the axis, including degenerate edge/vertex contacts.
        var best = polygon.last()
        var previous = best
        for (point in polygon) {
            val edge = point.subtract(previous)
            val sq = edge.lengthSqr()
            val candidate = if (sq < EPS * EPS) point else
                previous.add(edge.scale((-previous.dot(edge) / sq).coerceIn(0.0, 1.0)))
            if (candidate.lengthSqr() < best.lengthSqr()) best = candidate
            previous = point
        }
        return best
    }
}
