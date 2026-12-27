package com.atsuishio.superbwarfare.physics.tracked.render

import com.atsuishio.superbwarfare.physics.tracked.TrackedBeltRenderSegment
import com.atsuishio.superbwarfare.physics.tracked.TrackedWheelRenderPose
import org.joml.Quaterniond
import org.joml.Vector3d
import kotlin.math.*

/** The raw spans remain authoritative. Only the two end road-wheel junctions
 * receive smooth tangent arcs; terrain folds and open solver gaps stay raw. */
internal class RigidBeltPath(val segments: List<TrackedBeltRenderSegment>,
                             wheels: List<TrackedWheelRenderPose> = emptyList(), thickness: Double = 0.0) {
    private data class Arc(val start: Vector3d, val center: Vector3d, val axis: Vector3d,
                           val rotation: Quaterniond, val angle: Double, val radius: Double,
                            val trim: Double, val previous: Int, val next: Int)
    private val arcs = buildMap<Int, Arc> {
        val roads = wheels.filter { it.suspended }
        if (roads.size < 2) return@buildMap
        val material = segments.indices.filter { segments[it].length > 0.0 }
        for ((i, next) in material.zipWithNext()) {
            val a = segments[i]; val b = segments[next]
            if (!(a.id == "span_0_0" && b.id in listOf("span_1_0", "span_2_0") ||
                    a.id in listOf("span_9_0", "span_10_0") && b.id == "span_11_0")) continue
            val end = a.point(a.length / 2); val begin = b.point(-b.length / 2)
            val wheel = roads.minBy { Vector3d(it.x, it.y, it.z).distanceSquared(end) }
            // Never turn a disconnected physical pin into a rendered bridge.
            if (end.distance(begin) > .001) continue
            if ((i until next).any { at -> segments[at].point(segments[at].length / 2)
                    .distance(segments[at + 1].point(-segments[at + 1].length / 2)) > .001 }) continue
            val u = a.rotation().transform(Vector3d(0.0, 0.0, 1.0))
            val v = b.rotation().transform(Vector3d(0.0, 0.0, 1.0))
            val cross = Vector3d(u).cross(v)
            val angle = atan2(cross.length(), u.dot(v))
            if (angle < 1e-4 || angle > PI / 2) continue
            val axis = cross.normalize()
            // Intersect the two solved tangent lines. No endpoint averaging.
            val distance = Vector3d(begin).sub(end).cross(v).dot(axis) / sin(angle)
            val pin = Vector3d(end).fma(distance, u)
            val radius = min(wheel.radius + thickness / 2,
                min(a.length, b.length) * .4 / tan(angle / 2))
            val trim = radius * tan(angle / 2)
            val start = Vector3d(pin).fma(-trim, u)
            val normal = Vector3d(axis).cross(u)
            put(i, Arc(start, Vector3d(start).fma(radius, normal), axis, a.rotation(), angle, radius, trim, i, next))
        }
    }
    private val starts = segments.indices.map { i -> arcs.values.firstOrNull { it.next == i }?.trim ?: 0.0 }
    private val ends = segments.indices.map { i -> arcs[i]?.trim ?: 0.0 }
    val length: Double = segments.indices.sumOf { segments[it].length - starts[it] - ends[it] } +
        arcs.values.sumOf { it.radius * it.angle }

    data class Sample(val segment: TrackedBeltRenderSegment, val along: Double) {
        fun position(seatAlong: Double, seatNormal: Double): Vector3d =
            segment.rotation().transform(Vector3d(0.0, -seatNormal, along + seatAlong))
                .add(segment.x, segment.y, segment.z)
    }

    fun at(distance: Double): Sample {
        require(segments.isNotEmpty() && length > 0.0)
        var s = ((distance % length) + length) % length
        for ((i, segment) in segments.withIndex()) {
            val straight = segment.length - starts[i] - ends[i]
            if (s < straight) return Sample(segment, s + starts[i] - segment.length * 0.5)
            s -= straight
            val arc = arcs[i] ?: continue
            if (s < arc.radius * arc.angle) {
                val turn = Quaterniond().fromAxisAngleRad(arc.axis, s / arc.radius)
                val p = turn.transform(Vector3d(arc.start).sub(arc.center)).add(arc.center)
                val q = turn.mul(Quaterniond(arc.rotation))
                return Sample(segment.copy(id = "wheel_arc_${arc.previous}", x = p.x, y = p.y, z = p.z,
                    qx = q.x, qy = q.y, qz = q.z, qw = q.w), 0.0)
            }
            s -= arc.radius * arc.angle
        }
        return Sample(segments.last(), segments.last().length * 0.5)
    }
}
