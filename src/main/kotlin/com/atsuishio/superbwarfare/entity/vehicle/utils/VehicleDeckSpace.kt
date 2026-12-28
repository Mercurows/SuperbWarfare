package com.atsuishio.superbwarfare.entity.vehicle.utils

import org.joml.Quaterniond
import org.joml.Vector3d
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** Player AABB swept against a stationary snapshot of vehicle parts. All paths use the full body. */
object VehicleDeckSpace {
    data class Obstacle(val center: Vector3d, val half: Vector3d, val rotation: Quaterniond, val index: Int = -1)
    private const val EPS = 1e-7
    private const val SKIN = 0.025
    // cos(45°), with tolerance for hull rotations originating in float quaternions.
    private const val WALKABLE = 0.7071067811865476 - EPS
    // At the 45° cutoff the horizontal and vertical normal components are equal.
    internal const val RECOVERY_REACH = SKIN / WALKABLE
    internal const val CARRY_REACH_FACTOR = 2.0 / WALKABLE
    private val world = arrayOf(Vector3d(1.0, 0.0, 0.0), Vector3d(0.0, 1.0, 0.0), Vector3d(0.0, 0.0, 1.0))

    // Minkowski sum: a point is inside iff it is inside every one of the 15 SAT slabs.
    private data class Slab(val axis: Vector3d, val radius: Double)
    private class Part(val center: Vector3d, val slabs: List<Slab>, val obstacle: Obstacle)
    private class Hit(val time: Double, val normal: Vector3d, val obstacle: Obstacle)

    private fun parts(half: Vector3d, obstacles: List<Obstacle>) = obstacles.map { box ->
        val axes = world.map { box.rotation.transform(Vector3d(it)) }
        val slabs = ArrayList<Slab>(15)
        fun add(n: Vector3d) {
            if (n.lengthSquared() < 1e-16) return
            n.normalize()
            val radius = abs(n.x) * half.x + abs(n.y) * half.y + abs(n.z) * half.z +
                abs(n.dot(axes[0])) * box.half.x + abs(n.dot(axes[1])) * box.half.y + abs(n.dot(axes[2])) * box.half.z
            slabs.add(Slab(n, radius))
        }
        for (n in world) add(Vector3d(n))
        for (n in axes) add(Vector3d(n))
        for (a in world) for (b in axes) add(Vector3d(a).cross(b))
        Part(box.center, slabs, box)
    }

    // An updated hull pose can put the walker just inside a rail before movement starts.
    // Find the nearest way out, not the face the velocity ray entered in the past.
    private fun penetration(offset: Vector3d, part: Part): Vector3d? {
        var depth = Double.POSITIVE_INFINITY
        var nearest: Vector3d? = null
        var sign = 1.0
        for ((axis, radius) in part.slabs) {
            val d = axis.dot(offset)
            val gap = radius - abs(d)
            if (gap <= EPS) return null
            if (gap < depth) {
                depth = gap
                nearest = axis
                sign = if (d < 0.0) -1.0 else 1.0
            }
        }
        return nearest?.let { Vector3d(it).mul(sign * depth) }
    }

    private fun sweep(pos: Vector3d, delta: Vector3d, parts: List<Part>, probe: Boolean = false): Hit? {
        var first: Hit? = null
        val offset = Vector3d()
        part@ for (part in parts) {
            offset.set(pos).sub(part.center)
            var enter = Double.NEGATIVE_INFINITY
            var exit = Double.POSITIVE_INFINITY
            var normal: Vector3d? = null
            var sign = 1.0
            var inside = true
            for ((axis, radius) in part.slabs) {
                val d = axis.dot(offset)
                val v = axis.dot(delta)
                if (abs(d) >= radius - EPS) {
                    inside = false
                    // A touching face is free for tangent motion and for backing out.
                    if (if (d >= 0.0) v >= -1e-12 else v <= 1e-12) continue@part
                }
                if (abs(v) < 1e-12) continue
                val a = (-radius - d) / v
                val b = (radius - d) / v
                val near = min(a, b)
                if (near > enter) {
                    enter = near
                    normal = axis
                    sign = if (v < 0.0) 1.0 else -1.0
                }
                exit = min(exit, max(a, b))
                if (enter >= exit || exit <= 0.0 || enter >= 1.0) continue@part
            }
            if (inside) {
                // Support probes need a real crossing. For actual motion allow sliding and
                // escape, but never treat an intersecting wall as empty for the entire tick.
                if (probe) continue
                val outward = penetration(offset, part)?.normalize() ?: continue
                if (outward.dot(delta) < -1e-12) return Hit(0.0, outward, part.obstacle)
                continue
            }
            if (normal == null) continue
            val time = max(0.0, enter)
            // A flat landing at the foot of a slope must win a simultaneous gravity hit.
            if (first == null || time < first.time ||
                (time == first.time && normal.y * sign >= WALKABLE && first.normal.y < WALKABLE)) {
                first = Hit(time, Vector3d(normal).mul(sign), part.obstacle)
            }
        }
        return first
    }

    /** Sweep in the target's axes. The normal points from the striking part to the target. */
    internal fun impactSweep(start: Vector3d, end: Vector3d, half: Vector3d, part: Obstacle): Pair<Double, Vector3d>? {
        val hit = sweep(start, Vector3d(end).sub(start), parts(half, listOf(part))) ?: return null
        return hit.time to hit.normal
    }

    private fun floor(pos: Vector3d, depth: Double, parts: List<Part>): Double? {
        val down = Vector3d(0.0, -depth - EPS, 0.0)
        val hit = sweep(pos, down, parts, probe = true) ?: return null
        return if (hit.normal.y >= WALKABLE) -down.y * hit.time else null
    }

    fun supported(center: Vector3d, half: Vector3d, obstacles: List<Obstacle>, tolerance: Double) =
        supportingObstacle(center, half, obstacles, tolerance) != null

    internal fun supportingObstacle(center: Vector3d, half: Vector3d, obstacles: List<Obstacle>, tolerance: Double): Obstacle? {
        if (obstacles.isEmpty()) return null
        val down = Vector3d(0.0, -max(0.0, tolerance) - SKIN - EPS, 0.0)
        val hit = sweep(Vector3d(center).add(0.0, SKIN, 0.0), down, parts(half, obstacles), probe = true)
        return hit?.takeIf { it.normal.y >= WALKABLE }?.obstacle
    }

    fun supportOffset(center: Vector3d, half: Vector3d, obstacles: List<Obstacle>, margin: Double): Double? {
        val distance = floor(Vector3d(center).add(0.0, margin, 0.0), 2 * margin, parts(half, obstacles)) ?: return null
        return margin - distance
    }

    /** Preserve walking speed on gentle slopes, but project falling motion onto steep faces. */
    private fun slide(start: Vector3d, delta: Vector3d, parts: List<Part>): Vector3d {
        val pos = Vector3d(start)
        val rest = Vector3d(delta)
        var ceiling = false
        repeat(12) {
            if (rest.lengthSquared() < 1e-22) return pos
            val hit = sweep(pos, rest, parts) ?: return pos.add(rest)
            pos.fma(hit.time, rest)
            rest.mul(1.0 - hit.time)
            val n = hit.normal
            val horizontal = n.x * rest.x + n.z * rest.z
            if (n.y >= WALKABLE && (!ceiling || horizontal >= 0.0)) {
                rest.y = -horizontal / n.y
            } else {
                if (n.y < -EPS && rest.y > 0.0) {
                    ceiling = true
                    rest.y = 0.0
                }
                val lengthSq = n.x * n.x + n.z * n.z
                // Discard uphill input first: pressing into a steep face must not turn
                // horizontal movement into a climb or cancel gravity.
                if (horizontal < 0.0 && lengthSq > 1e-14) {
                    rest.x -= n.x * horizontal / lengthSq
                    rest.z -= n.z * horizontal / lengthSq
                }
                if (n.y > EPS && rest.y < 0.0) {
                    if (n.y < WALKABLE) {
                        // Keep the component parallel to the plane. Sweep the resulting
                        // downslope path again so a ledge, rail or floor can stop it.
                        rest.fma(-min(0.0, n.dot(rest)), n)
                    } else rest.y = 0.0
                }
            }
        }
        return pos // Do not accept an untested remainder in a corner.
    }

    // A world-aligned footprint can widen in the hull frame during a turn. The sole
    // remains supported even when a corner is already inside a rail, so check both.
    internal fun carryOffset(center: Vector3d, half: Vector3d, obstacles: List<Obstacle>, margin: Double): Vector3d? {
        val parts = parts(half, obstacles)
        fun rise(p: Vector3d): Double? {
            val down = floor(Vector3d(p).add(0.0, margin, 0.0), 2 * margin, parts) ?: return null
            return margin - down
        }
        val pos = Vector3d(center).add(0.0, rise(center) ?: return null, 0.0)
        recoverWalls(pos, parts, margin, CARRY_REACH_FACTOR * margin)
        if (pos.x != center.x || pos.z != center.z) {
            pos.y = center.y
            pos.y += rise(pos) ?: return null
        }
        return pos.sub(center)
    }

    private fun recoverWalls(start: Vector3d, parts: List<Part>, maxDepth: Double, reach: Double) {
        val offset = Vector3d()
        var budget = reach
        for (part in parts) {
            val correction = penetration(offset.set(start).sub(part.center), part) ?: continue
            val depth = correction.length()
            if (depth > maxDepth || abs(correction.y) >= WALKABLE * depth) continue
            correction.y = 0.0
            correction.mul(depth * depth / correction.lengthSquared())
            val distance = correction.length()
            if (distance <= budget && sweep(start, correction, parts) == null) {
                start.add(correction)
                budget -= distance
            }
        }
    }

    private fun step(pos: Vector3d, delta: Vector3d, height: Double, parts: List<Part>): Vector3d? {
        val up = Vector3d(0.0, height, 0.0)
        val lift = height * (sweep(pos, up, parts)?.time ?: 1.0)
        if (lift <= EPS) return null
        val raised = Vector3d(pos).add(0.0, lift, 0.0)
        // The full step height may hit a low overhang ahead. Probe the landing surface, then
        // sweep at just the required elevation. A probe inside a ceiling never grants clearance.
        val dropToTop = floor(Vector3d(raised).add(delta), lift, parts)
        if (dropToTop != null && dropToTop < lift - EPS) {
            val low = Vector3d(raised).sub(0.0, dropToTop, 0.0)
            if (sweep(low, delta, parts) == null) return low.add(delta)
        }
        val next = slide(raised, delta, parts)
        val drop = floor(next, next.y - pos.y, parts) ?: return null
        next.y -= drop
        return next.takeIf { it.y > pos.y + EPS && it.y <= pos.y + height + EPS }
    }

    fun move(center: Vector3d, half: Vector3d, movement: Vector3d, obstacles: List<Obstacle>,
             stepHeight: Double, grounded: Boolean): Vector3d {
        if (obstacles.isEmpty()) return Vector3d(movement)
        val parts = parts(half, obstacles)
        // Recover a shallow floor overlap from network rounding or a moving deck. Never push
        // through a ceiling; deep overlap remains the responsibility of crush handling.
        val start = Vector3d(center)
        val gap = floor(Vector3d(center).add(0.0, SKIN, 0.0), SKIN, parts)
        if (gap != null && gap < SKIN - EPS) {
            val up = Vector3d(0.0, SKIN - gap, 0.0)
            if (sweep(center, up, parts) == null) start.add(up)
            else if (movement.y < 0.0) return Vector3d()
        }
        // Floor support does not imply side clearance. Restore shallow wall contacts even
        // while grounded, without lifting the walker or pushing through the opposite wall.
        recoverWalls(start, parts, SKIN, RECOVERY_REACH)
        val horizontal = Math.hypot(movement.x, movement.z)
        // No snapping or automatic stepping during a jump or free fall.
        if (!grounded || movement.y > 0.0 || horizontal < EPS) return slide(start, movement, parts).sub(center)

        // Short ground probes follow changes of slope at crests. Every segment is still swept,
        // including vertical step clearance, so even a very thin part cannot be skipped.
        val count = ceil(horizontal / 0.2).toInt().coerceIn(1, 64)
        val delta = Vector3d(movement.x / count, 0.0, movement.z / count)
        val height = max(0.0, stepHeight)
        var pos = start
        var onDeck = floor(pos, 1e-4, parts) != null
        repeat(count) {
            val descent = if (onDeck) max(height, horizontal / count * 1.34) else 0.0
            val down = if (onDeck) floor(Vector3d(pos).add(delta), descent, parts) else null
            val motion = if (down != null && down > EPS) Vector3d(delta).sub(0.0, down, 0.0) else delta
            var next = slide(pos, motion, parts)
            fun progress(p: Vector3d) = (p.x - pos.x) * delta.x + (p.z - pos.z) * delta.z
            if (height > EPS && progress(next) < delta.lengthSquared() - 1e-12) {
                val stepped = step(pos, delta, height, parts)
                if (stepped != null && progress(stepped) > progress(next) + 1e-12) next = stepped
            }
            val drop = floor(next, descent + max(0.0, next.y - pos.y), parts)
            if (drop != null) next.y -= drop
            onDeck = drop != null
            pos = next
        }
        if (!onDeck && movement.y < 0.0) pos = slide(pos, Vector3d(0.0, movement.y, 0.0), parts)
        return pos.sub(center)
    }
}
