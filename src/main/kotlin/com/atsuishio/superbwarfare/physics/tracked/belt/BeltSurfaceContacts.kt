package com.atsuishio.superbwarfare.physics.tracked.belt

import com.atsuishio.superbwarfare.physics.tracked.TrackedContactDrive
import com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainSurface
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.math.sqrt
import kotlin.math.abs

/** Support on the exposed straight belt between two pulley tangencies, in world metres. */
internal data class BeltSurfaceContact(
    val span: Int,
    val station: Double,
    val point: Vec3,
    val normal: Vec3,
    val gap: Double,
    /** Fraction of the straight run's exposed area covered by this plane. */
    val coverage: Double,
)

/** Read-only overlap of the animated path with the installed terrain. */
internal class BeltSurfaceContacts {
    private class Run(
        val index: Int, val along: Vec3, val inward: Vec3, val midpoint: Vec3,
        val length: Double, val first: Double, val lower: Double, val upper: Double, val level: Double,
    )

    private val runs = ArrayList<Run>()
    private val clipped = ArrayList<Vec3>(8)
    private val scratch = ArrayList<Vec3>(8)
    private val strip = ArrayList<Vec3>(8)
    private val contacts = ArrayList<BeltSurfaceContact>()

    fun collect(
        surface: TrackedTerrainSurface, bounds: AABB, loop: BeltTautLoop,
        base: Vec3, axle: Vec3, up: Vec3, forward: Vec3,
        planeX: Double, halfWidth: Double, halfThickness: Double, tolerance: Double,
    ): List<BeltSurfaceContact> {
        contacts.clear()
        val origin = base.add(axle.scale(planeX))
        val centre = origin.dot(axle)
        // A span's frame and wheel exclusion distances are shared by all terrain triangles.
        runs.clear()
        for ((index, span) in loop.spans.withIndex()) {
            if (span.crests.isNotEmpty()) continue
            val chord = span.end - span.start
            val length = chord.length()
            val lower = sqrt(2.0 * loop.pulleys[index].radius * tolerance)
            val upper = length - sqrt(2.0 * loop.pulleys[index + 1].radius * tolerance)
            if (upper <= lower) continue
            val dir = chord.unitOrNull() ?: continue
            val along = up.scale(dir.y).add(forward.scale(dir.z))
            val inward = up.scale(-dir.z).add(forward.scale(dir.y))
            val start = origin.add(up.scale(span.start.y)).add(forward.scale(span.start.z))
                .subtract(inward.scale(halfThickness))
            val first = start.dot(along)
            runs.add(Run(index, along, inward, start.add(along.scale(length * 0.5)),
                length, first, first + lower, first + upper, start.dot(inward)))
        }
        if (runs.isEmpty()) return contacts
        surface.forEachUpwardSurfaceTriangle(bounds, TrackedContactDrive.MIN_SUPPORT_NORMAL_Y.toFloat()) {
                ax, ay, az, bx, by, bz, cx, cy, cz ->
            val a = Vec3(ax, ay, az)
            val b = Vec3(bx, by, bz)
            val c = Vec3(cx, cy, cz)
            val normal = b.subtract(a).cross(c.subtract(a)).normalize()
            if (normal.dot(up) <= 0.0) return@forEachUpwardSurfaceTriangle
            clipped.clear()
            clipped.add(a)
            clipped.add(b)
            clipped.add(c)
            clip(clipped, scratch, axle, centre - halfWidth, 1.0)
            clip(scratch, strip, axle, centre + halfWidth, -1.0)
            if (strip.size < 3) return@forEachUpwardSurfaceTriangle
            for (run in runs) {
                val inward = run.inward
                val alignment = normal.dot(inward)
                if (alignment <= 0.0) continue
                clip(strip, scratch, run.along, run.lower, 1.0)
                clip(scratch, clipped, run.along, run.upper, -1.0)
                if (clipped.size < 3) continue
                val level = run.level
                clip(clipped, scratch, inward, level - tolerance, 1.0)
                if (scratch.size < 3) continue
                // Only the skin touching the straight run can support it. Deeper
                // intrusions belong to the deflected belt and its tension rows.
                val upperSkin = level + tolerance + surface.contactMargin * alignment
                clip(scratch, clipped, inward, upperSkin, -1.0)
                if (clipped.size < 3) continue
                val midpoint = run.midpoint
                val patch = measure(clipped, normal, midpoint) ?: continue
                val point = patch.point
                val gap = (level - point.dot(inward)) * alignment
                val station = ((point.dot(run.along) - run.first) / run.length).coerceIn(0.0, 1.0)
                val index = run.index
                val exposedArea = (run.upper - run.lower) * 2.0 * halfWidth
                val coverage = (patch.area * alignment / exposedArea).coerceIn(0.0, 1.0)
                val candidate = BeltSurfaceContact(index, station, point, normal, gap, coverage)
                val match = contacts.indexOfFirst { it.span == index && it.normal.dot(normal) > 0.99999 &&
                    abs(it.point.subtract(point).dot(normal)) < 1e-5 }
                if (match >= 0) {
                    // Retain a point on the polygon. Averaging disjoint patches can put it in a hole.
                    val previous = contacts[match]
                    val closest = if (point.distanceToSqr(midpoint) < previous.point.distanceToSqr(midpoint)) candidate else previous
                    contacts[match] = closest.copy(coverage = minOf(1.0, previous.coverage + coverage))
                } else {
                    val sameSpan = contacts.filter { it.span == index }
                    if (sameSpan.size < 2) contacts.add(candidate)
                    else {
                        val shallow = sameSpan.maxBy { it.gap }
                        if (gap < shallow.gap) contacts[contacts.indexOf(shallow)] = candidate
                    }
                }
            }
        }
        return contacts
    }

    private class Patch(val point: Vec3, val area: Double)

    /** Project onto the convex patch, keeping the same lever arm across coplanar triangle seams. */
    private fun measure(polygon: List<Vec3>, normal: Vec3, centre: Vec3): Patch? {
        var a = polygon.last()
        val projected = centre.add(normal.scale(a.subtract(centre).dot(normal)))
        var nearest = projected
        var best = Double.POSITIVE_INFINITY
        var twiceArea = 0.0
        for (b in polygon) {
            val edge = b.subtract(a)
            val offset = projected.subtract(a)
            val signedArea = edge.cross(offset).dot(normal)
            twiceArea += signedArea
            if (signedArea < -1e-12) {
                val candidate = a.add(edge.scale((offset.dot(edge) / edge.lengthSqr()).coerceIn(0.0, 1.0)))
                val distance = candidate.distanceToSqr(projected)
                if (distance < best) {
                    best = distance
                    nearest = candidate
                }
            }
            a = b
        }
        return if (twiceArea > 1e-12) Patch(nearest, twiceArea * 0.5) else null
    }

    private fun clip(input: List<Vec3>, output: MutableList<Vec3>, axis: Vec3, limit: Double, sign: Double) {
        output.clear()
        var previous = input.lastOrNull() ?: return
        var distance = (previous.dot(axis) - limit) * sign
        for (current in input) {
            val next = (current.dot(axis) - limit) * sign
            if ((distance < 0.0) != (next < 0.0)) output.add(previous.lerp(current, distance / (distance - next)))
            if (next >= 0.0) output.add(current)
            previous = current
            distance = next
        }
    }
}
