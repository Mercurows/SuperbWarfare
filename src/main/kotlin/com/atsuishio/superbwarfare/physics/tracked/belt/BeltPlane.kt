package com.atsuishio.superbwarfare.physics.tracked.belt

import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Point or vector in one side's belt plane, metres.
 *
 * Coordinates are the chassis frame projected onto the belt centre plane:
 * [y] is chassis up and [z] is chassis forward. All belt-loop geometry in this
 * package uses this plane so that the server constraint and the client renderer
 * evaluate exactly the same numbers.
 */
data class BeltPoint(val y: Double, val z: Double) {
    operator fun plus(other: BeltPoint): BeltPoint = BeltPoint(y + other.y, z + other.z)

    operator fun minus(other: BeltPoint): BeltPoint = BeltPoint(y - other.y, z - other.z)

    operator fun times(scale: Double): BeltPoint = BeltPoint(y * scale, z * scale)

    fun dot(other: BeltPoint): Double = y * other.y + z * other.z

    fun length(): Double = hypot(y, z)

    fun distanceTo(other: BeltPoint): Double = hypot(y - other.y, z - other.z)

    /** Unit vector, or `null` when this vector is shorter than [epsilon] metres. */
    fun unitOrNull(epsilon: Double = 1.0e-12): BeltPoint? {
        val size = length()
        if (size <= epsilon || !size.isFinite()) return null
        return BeltPoint(y / size, z / size)
    }

    /**
     * Normal to the right of this travel direction.
     *
     * The loop runs clockwise when drawn with forward to the right and up to the
     * top (front guide, bottom run towards the rear, rear guide, top run
     * forwards). Its interior is therefore always on the right of the travel
     * direction: for a rearward bottom run (`z = -1`) the right normal is `+y`.
     */
    fun rightNormal(): BeltPoint = BeltPoint(y = -z, z = y)

    fun isFinite(): Boolean = y.isFinite() && z.isFinite()

    companion object {
        val ZERO = BeltPoint(0.0, 0.0)
    }
}

/**
 * Pulley wrapped by the belt centre line.
 *
 * [radius] is the centre-line radius in metres, i.e. the wheel collision radius
 * plus half the belt thickness, not the bare wheel radius.
 */
data class BeltCircle(val center: BeltPoint, val radius: Double) {
    init {
        require(center.isFinite()) { "belt circle centre must be finite, was $center" }
        require(radius > 0.0 && radius.isFinite()) { "belt circle radius must be positive, was $radius" }
    }

    /** Angle of [point] around the centre, `atan2(dy, dz)`, radians. */
    fun angleOf(point: BeltPoint): Double = atan2(point.y - center.y, point.z - center.z)

    fun pointAt(angle: Double): BeltPoint = BeltPoint(center.y + radius * sin(angle), center.z + radius * cos(angle))

    /**
     * Tangent point on this circle for a straight belt piece that connects it to
     * [external], with the circle on the interior (right) side of the travel.
     *
     * [leaving] is true when the belt travels from the circle to [external], and
     * false when it travels from [external] onto the circle. Returns `null` when
     * [external] lies inside the circle, where no tangent exists.
     */
    fun tangentPoint(external: BeltPoint, leaving: Boolean): BeltPoint? {
        val offset = external - center
        val distance = offset.length()
        if (distance <= radius * (1.0 + 1.0e-12)) return null
        val base = atan2(offset.y, offset.z)
        val half = acos(radius / distance)
        for (candidate in listOf(pointAt(base + half), pointAt(base - half))) {
            val travel = if (leaving) external - candidate else candidate - external
            val direction = travel.unitOrNull() ?: continue
            val side = direction.rightNormal().dot(center - candidate)
            if (side > 0.0) return candidate
        }
        return null
    }
}

/**
 * Shortest string between two fixed points that does not cross a set of point
 * obstacles pressing into it from one side.
 *
 * The belt between two consecutive contact points is straight unless terrain
 * pushes it into the loop. The tight shape is then the upper convex hull of the
 * obstacles in the chord frame: every obstacle on the hull becomes a belt vertex
 * and every other obstacle stays on or behind the belt. A point exactly on the
 * chord adds a vertex with a zero bend, so the length and its derivatives stay
 * continuous when a crest starts or stops touching the belt.
 */
object TautString {
    /**
     * Interior hull vertices between [start] and [end], in travel order.
     *
     * Obstacles are belt centre-line positions, i.e. terrain points already moved
     * half a belt thickness (plus contact margin) away from the terrain. An
     * obstacle counts when its projection lies strictly between the endpoints and
     * it lies on the side [pushSign] of the chord: `+1` pushes towards the loop
     * interior (terrain under a run), `-1` towards the exterior.
     */
    fun lift(start: BeltPoint, end: BeltPoint, obstacles: List<BeltPoint>, pushSign: Double = 1.0): List<BeltPoint> {
        if (obstacles.isEmpty()) return emptyList()
        val chord = end - start
        val length = chord.length()
        val along = chord.unitOrNull() ?: return emptyList()
        val across = along.rightNormal() * pushSign

        // Chord frame: x along the chord in metres, w towards the push side.
        val candidates = ArrayList<Projected>(obstacles.size)
        for (point in obstacles) {
            if (!point.isFinite()) continue
            val relative = point - start
            val x = relative.dot(along)
            if (x <= 0.0 || x >= length) continue
            val w = relative.dot(across)
            if (w <= 0.0) continue
            candidates += Projected(x, w, point)
        }
        if (candidates.isEmpty()) return emptyList()
        candidates.sortBy { it.x }

        // Andrew's monotone chain, upper hull in (x, w). The endpoints have w = 0.
        val hull = ArrayList<Projected>(candidates.size + 2)
        hull += Projected(0.0, 0.0, start)
        for (candidate in candidates) {
            while (hull.size >= 2 && turn(hull[hull.size - 2], hull[hull.size - 1], candidate) >= 0.0) {
                hull.removeAt(hull.size - 1)
            }
            hull += candidate
        }
        val tail = Projected(length, 0.0, end)
        while (hull.size >= 2 && turn(hull[hull.size - 2], hull[hull.size - 1], tail) >= 0.0) {
            hull.removeAt(hull.size - 1)
        }
        hull += tail
        return hull.subList(1, hull.size - 1).map { it.point }
    }

    private data class Projected(val x: Double, val w: Double, val point: BeltPoint)

    /** Cross product of `a -> b` and `b -> c`; non-negative means `b` is not above the hull. */
    private fun turn(a: Projected, b: Projected, c: Projected): Double =
        (b.x - a.x) * (c.w - a.w) - (b.w - a.w) * (c.x - a.x)
}

internal fun sqrtNonNegative(value: Double): Double = if (value <= 0.0) 0.0 else sqrt(value)
