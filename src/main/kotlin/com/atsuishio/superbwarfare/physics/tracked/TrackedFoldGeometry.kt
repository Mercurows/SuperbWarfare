package com.atsuishio.superbwarfare.physics.tracked

import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.sqrt

/** Exact two-line target geometry, kept separate from native state changes. */
internal object TrackedFoldGeometry {
    enum class Failure { DEGENERATE_INTERVAL, NON_PLANAR, OUTSIDE_INTERVAL, LENGTH_LIMIT, ANGLE_LIMIT }
    data class Span(val a: Vec3, val fold: Vec3, val b: Vec3, val firstLength: Double,
                    val secondLength: Double, val firstDirection: Vec3, val secondDirection: Vec3)
    data class Result(val span: Span? = null, val failure: Failure? = null)

    /** Fixed outer endpoints and the material director of one installed wheel interval, in world metres. */
    class Section(val start: Vec3, val end: Vec3, director: Vec3) {
        private val chord = end.subtract(start)
        val length = chord.length()
        private val along = chord.scale(1.0 / length)
        private val axis = director.scale(1.0 / director.length())
        private val projectedChord = chord.subtract(axis.scale(chord.dot(axis)))
        private val transverseLength = projectedChord.length()
        private val transverseAlong = projectedChord.scale(1.0 / transverseLength)
        private val normal = axis.cross(transverseAlong)

        /** Centre plane through both endpoints, also when the director is oblique to the chord. */
        val planeNormal = along.cross(normal)

        init {
            require(length.isFinite() && length > 0.0 && transverseLength.isFinite() && transverseLength > 0.0)
        }

        fun station(point: Vec3) = point.subtract(start).dot(along)

        fun center(crease: TrackedArticulationLayout.Crease): Vec3 =
            start.add(chord.scale(crease.fraction)).add(normal.scale(crease.heightM))

        /** Put the actual lower shared face through a terrain edge using Core's material section convention. */
        fun miter(point: Vec3, halfHeight: Double, halfWidth: Double): TrackedArticulationLayout.Crease? {
            val relative = point.subtract(start)
            val widthAtPoint = relative.dot(axis)
            val projected = relative.subtract(axis.scale(widthAtPoint))
            val upperSign = if (normal.y >= 0.0) 1.0 else -1.0
            val first = tangentNormal(projected.scale(-1.0), halfHeight, upperSign) ?: return null
            val second = tangentNormal(projectedChord.subtract(projected), halfHeight, -upperSign) ?: return null
            // Core SpanFrame uses the same denominator for the shared section face.
            val offset = TrackedTangentGeometry.intersectionOffset(first, second, halfHeight, 1e-12) ?: return null
            val center = projected.add(offset)
            val fraction = center.dot(transverseAlong) / transverseLength
            val widthAtSeam = widthAtPoint - chord.dot(axis) * fraction
            if (!(fraction > 0.0 && fraction < 1.0 && abs(widthAtSeam) <= halfWidth)) return null
            return TrackedArticulationLayout.Crease(fraction, center.dot(normal))
        }

        // The fixed endpoint lies on the tangent line to the half-thickness circle at the ground point.
        private fun tangentNormal(endpointFromGround: Vec3, radius: Double, turnSign: Double): Vec3? {
            val distance = endpointFromGround.length()
            if (!(distance > radius)) return null
            val direction = endpointFromGround.scale(1.0 / distance)
            val radial = radius / distance
            val transverse = sqrt((1.0 - radial) * (1.0 + radial))
            return direction.scale(radial).add(direction.cross(axis).scale(turnSign * transverse))
        }
    }

    fun solve(a: Vec3, b: Vec3, corner: Vec3?, axle: Vec3, forwardEndIsB: Boolean,
              maxFirst: Double, maxSecond: Double, maxFoldAngle: Double): Result {
        val delta = b.subtract(a)
        val length = delta.length()
        if (!length.isFinite() || length < 1e-6 || axle.lengthSqr() < 1e-12)
            return Result(failure = Failure.DEGENERATE_INTERVAL)
        val along = delta.scale(1 / length)
        val fold = corner ?: if (forwardEndIsB) b else a
        val relative = fold.subtract(a)
        if (!fold.x.isFinite() || !fold.y.isFinite() || !fold.z.isFinite() ||
            kotlin.math.abs(relative.dot(axle.normalize())) > .005)
            return Result(failure = Failure.NON_PLANAR)
        val station = relative.dot(along)
        if (station < -1e-6 || station > length + 1e-6) return Result(failure = Failure.OUTSIDE_INTERVAL)
        val first = fold.subtract(a); val second = b.subtract(fold)
        val l1 = first.length(); val l2 = second.length()
        if (l1 > maxFirst || l2 > maxSecond) return Result(failure = Failure.LENGTH_LIMIT)
        val d1 = if (l1 > 1e-9) first.scale(1 / l1) else along
        val d2 = if (l2 > 1e-9) second.scale(1 / l2) else along
        if (acos(d1.dot(d2).coerceIn(-1.0, 1.0)) > maxFoldAngle)
            return Result(failure = Failure.ANGLE_LIMIT)
        return Result(Span(a, fold, b, l1, l2, d1, d2))
    }

    /**
     * A pivot jump changes endpoint geometry even when it leaves body poses
     * untouched. Measure the actual old-direction mismatch before authorizing
     * any native handoff; switching corner ownership alone cannot pass it.
     */
    fun fixedDirectionGap(a: Vec3, b: Vec3, firstDirection: Vec3, secondDirection: Vec3,
                          along: Vec3, station: Double): Double {
        val d1 = firstDirection.dot(along); val d2 = secondDirection.dot(along)
        if (kotlin.math.abs(d1) < 1e-8 || kotlin.math.abs(d2) < 1e-8) return Double.POSITIVE_INFINITY
        val p = a.add(firstDirection.scale(station / d1))
        val q = b.add(secondDirection.scale((station - b.subtract(a).dot(along)) / d2))
        return p.distanceTo(q)
    }
}
