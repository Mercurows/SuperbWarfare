package com.atsuishio.superbwarfare.physics.tracked

import net.minecraft.world.phys.Vec3
import kotlin.math.*

/** A single straight plate with mitred ends; a join never adds another collision span. */
internal object TrackedPlateProfile {
    /** Copy installed collision vertices, including native shape scaling. */
    fun vertices(shape: com.jme3.bullet.collision.shapes.CollisionShape): List<Vec3> {
        val scale = shape.getScale(null)
        return when (shape) {
            is com.jme3.bullet.collision.shapes.EmptyShape -> emptyList()
            is com.jme3.bullet.collision.shapes.HullCollisionShape -> shape.copyHullVertices().toList().chunked(3)
                .map { Vec3((it[0] * scale.x).toDouble(), (it[1] * scale.y).toDouble(), (it[2] * scale.z).toDouble()) }
            is com.jme3.bullet.collision.shapes.BoxCollisionShape -> {
                val half = shape.getHalfExtents(null).multLocal(scale)
                vertices(half.x.toDouble(), half.y.toDouble(), half.z * 2.0, 0.0, 0.0)
            }
            else -> error("not a straight tracked plate: $shape")
        }
    }

    fun shear(direction: Vec3, neighbor: Vec3): Double {
        val cut = direction.add(neighbor).normalize()
        val normal = Vec3(0.0, direction.z, -direction.y)
        val along = cut.dot(direction)
        return if (along > 1e-6) -cut.dot(normal) / along else 0.0
    }

    fun vertices(halfWidth: Double, halfThickness: Double, length: Double,
                 startShear: Double, endShear: Double): List<Vec3> = (0..7).map { i ->
        val y = (if (i and 2 == 0) -1 else 1) * halfThickness
        val end = i and 4 != 0
        Vec3((if (i and 1 == 0) -1 else 1) * halfWidth, y,
            (if (end) length / 2 else -length / 2) + y * (if (end) endShear else startShear))
    }

    /** Distance in the wheel plane to an actual convex shape's copied vertices. */
    fun distance(point: Vec3, vertices: List<Vec3>): Double {
        val points = vertices.map { it.y to it.z }.distinct()
        val cy = points.map { it.first }.average(); val cz = points.map { it.second }.average()
        val ordered = points.sortedBy { atan2(it.second - cz, it.first - cy) }
        var sign = 0.0
        var inside = true
        var distance = Double.POSITIVE_INFINITY
        for ((a, b) in ordered.zipWithNext() + listOf(ordered.last() to ordered.first())) {
            val dy = b.first - a.first; val dz = b.second - a.second
            val py = point.y - a.first; val pz = point.z - a.second
            val cross = dy * pz - dz * py
            if (abs(cross) > 1e-10) {
                if (sign == 0.0) sign = cross else if (sign * cross < 0) inside = false
            }
            val u = ((py * dy + pz * dz) / (dy * dy + dz * dz)).coerceIn(0.0, 1.0)
            distance = min(distance, hypot(py - dy * u, pz - dz * u))
        }
        return if (inside) 0.0 else distance
    }
}
