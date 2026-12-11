package com.atsuishio.superbwarfare.entity.vehicle.utils

import org.joml.Quaterniond
import org.joml.Vector3d
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Continuous SAT sweep of a crawling AABB against a stationary OBB; no Minecraft bootstrap required. */
object VehicleCrawlSpace {
    /** Match the upward sweep path while leaving grounded downward gravity to vanilla terrain. */
    fun clippedMovement(movement: Vector3d, fraction: Double): Vector3d = Vector3d(
        movement.x * fraction, if (movement.y > 0.0) movement.y * fraction else movement.y, movement.z * fraction
    )

    /**
     * Safe fraction of a horizontal move. Tests all 15 separating axes, so thin/rotated parts cannot
     * be skipped even by a large move. An already overlapping box is left to penetration/crush
     * handling: this guard must neither grant crush immunity nor prevent backing out.
     */
    data class Obstacle(val center: Vector3d, val half: Vector3d, val rotation: Quaterniond)
    private data class Hit(val fraction: Double, val normal: Vector3d)

    fun safeFraction(
        boxCenter: Vector3d, boxHalf: Vector3d, movement: Vector3d,
        obbCenter: Vector3d, obbHalf: Vector3d, rotation: Quaterniond,
    ): Double = sweep(boxCenter, boxHalf, movement, obbCenter, obbHalf, rotation)?.fraction ?: 1.0

    /** Advance to contact, then re-sweep the tangential remainder against ALL parts. */
    fun slideMovement(boxCenter: Vector3d, boxHalf: Vector3d, movement: Vector3d, obstacles: List<Obstacle>): Vector3d {
        val position = Vector3d(boxCenter)
        val result = Vector3d()
        val remaining = Vector3d(movement.x, max(0.0, movement.y), movement.z)
        repeat(8) {
            if (remaining.lengthSquared() < 1.0e-20) return Vector3d(result.x, result.y + min(0.0, movement.y), result.z)
            var nearest: Hit? = null
            for (obstacle in obstacles) {
                val hit = sweep(position, boxHalf, remaining, obstacle.center, obstacle.half, obstacle.rotation) ?: continue
                if (nearest == null || hit.fraction < nearest.fraction) nearest = hit
            }
            val hit = nearest
            if (hit == null) {
                result.add(remaining)
                return Vector3d(result.x, result.y + min(0.0, movement.y), result.z)
            }
            val advance = Vector3d(remaining).mul(hit.fraction)
            position.add(advance)
            result.add(advance)
            remaining.mul(1.0 - hit.fraction)
            val normal = hit.normal
            // A ceiling must not redirect a jump upwards/into a different unchecked trajectory.
            if (normal.y < -1.0e-8 && remaining.y > 0.0) remaining.y = 0.0
            val inward = remaining.dot(normal)
            val horizontalNormal = normal.x * normal.x + normal.z * normal.z
            if (inward < 0.0 && horizontalNormal > 1.0e-12) {
                // Horizontal projection avoids pushing a grounded crawler down into the terrain.
                remaining.x -= normal.x * inward / horizontalNormal
                remaining.z -= normal.z * inward / horizontalNormal
            } else if (inward < 0.0) {
                remaining.y = 0.0
            }
        }
        // Conservative iteration cap for corners/compound hulls: never accept an untested remainder.
        return Vector3d(result.x, result.y + min(0.0, movement.y), result.z)
    }

    private fun sweep(
        boxCenter: Vector3d, boxHalf: Vector3d, movement: Vector3d,
        obbCenter: Vector3d, obbHalf: Vector3d, rotation: Quaterniond,
    ): Hit? {
        val worldAxes = arrayOf(Vector3d(1.0, 0.0, 0.0), Vector3d(0.0, 1.0, 0.0), Vector3d(0.0, 0.0, 1.0))
        val obbAxes = worldAxes.map { rotation.transform(Vector3d(it)) }
        val axes = worldAxes.toMutableList()
        axes.addAll(obbAxes)
        for (a in worldAxes) for (b in obbAxes) axes.add(Vector3d(a).cross(b))
        val offset = Vector3d(boxCenter).sub(obbCenter)
        var enter = Double.NEGATIVE_INFINITY
        var exit = Double.POSITIVE_INFINITY
        var overlapping = true
        var contactNormal = Vector3d()
        for (axis in axes) {
            if (axis.lengthSquared() < 1.0e-16) continue
            val radius = abs(axis.x) * boxHalf.x + abs(axis.y) * boxHalf.y + abs(axis.z) * boxHalf.z +
                    abs(axis.dot(obbAxes[0])) * obbHalf.x + abs(axis.dot(obbAxes[1])) * obbHalf.y +
                    abs(axis.dot(obbAxes[2])) * obbHalf.z
            val distance = axis.dot(offset)
            val speed = axis.dot(movement)
            if (abs(distance) >= radius) overlapping = false
            if (abs(speed) < 1.0e-12) {
                if (abs(distance) >= radius) return null
                continue
            }
            val t1 = (-radius - distance) / speed
            val t2 = (radius - distance) / speed
            val axisEnter = min(t1, t2)
            if (axisEnter > enter) {
                enter = axisEnter
                contactNormal = Vector3d(axis).normalize().mul(if (speed > 0.0) -1.0 else 1.0)
            }
            exit = min(exit, max(t1, t2))
            if (enter >= exit) return null
        }
        if (overlapping || exit <= 0.0 || enter >= 1.0) return null
        // Leave a small world-space gap, independent of the requested movement length.
        return Hit((max(0.0, enter) - 1.0e-4 / max(movement.length(), 1.0e-12)).coerceIn(0.0, 1.0), contactNormal)
    }
}
