package com.atsuishio.superbwarfare.physics.tracked.render

import com.atsuishio.superbwarfare.physics.tracked.TrackedBeltRenderSegment
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Visible belt envelope shared with the physical wheel order.
 *
 * This closed-loop belt construction builds tangents, directed wrap arcs, and a
 * zero sweep when a wheel is collinear or lifted out of the envelope. It does
 * not read Bullet. A near-zero wrap must not become a full turn; that is what
 * made plates orbit the road wheels.
 *
 * Coordinates accepted and returned here are chassis Y/Z. Internally the loop
 * uses model Z (`-chassis Z`) for the closed-loop solver.
 */
internal object TrackedBeltPath {
    private const val TWO_PI = PI * 2.0
    private const val FULL_TURN_SLACK = 1.0e-6

    data class Wheel(
        val y: Double,
        val z: Double,
        val radius: Double,
        val outside: Boolean,
    )

    data class Sample(
        val y: Double,
        val z: Double,
        val tangentY: Double,
        val tangentZ: Double,
    )

    /**
     * Template binding from belt plate calibration.
     *
     * [along] and [normal] are metres in the model loop. [angle] is the template's
     * rest tangent angle. [distance] is the rest arc length nearest the template pivot.
     */
    data class Seat(
        val along: Double,
        val normal: Double,
        val angle: Double,
        val distance: Double,
    )

    /** Chassis position and baker `rotationX` for one inserted plate. */
    data class LinkPose(
        val y: Double,
        val z: Double,
        val rotationX: Float,
    )

    class Path internal constructor(
        val length: Double,
        private val pieces: List<Piece>,
        private val lowerStart: Double = 0.0,
        private val lowerEnd: Double = 0.0,
    ) {
        fun at(distance: Double): Sample {
            if (pieces.isEmpty() || length <= 1.0e-6) return Sample(0.0, 0.0, 0.0, 1.0)
            val value = wrap(distance, length)
            return sample(pieces[pieceIndex(value)], value)
        }

        private fun sample(piece: Piece, value: Double): Sample {
            val u = value - piece.s0
            return if (piece.arc) {
                val angle = if (piece.c > 0.0) piece.d + piece.e * u / piece.c else piece.d
                val modelZ = piece.a + piece.c * cos(angle)
                val modelY = piece.b + piece.c * sin(angle)
                Sample(
                    y = modelY,
                    z = -modelZ,
                    tangentY = piece.e * cos(angle),
                    tangentZ = piece.e * sin(angle),
                )
            } else {
                Sample(
                    y = piece.b + piece.d * u,
                    z = -(piece.a + piece.c * u),
                    tangentY = piece.d,
                    tangentZ = -piece.c,
                )
            }
        }

        /** A rigid shoe spans a chord. Its heading changes gradually as either end enters a bend. */
        fun plateAt(distance: Double, pitch: Double): Sample {
            if (pieces.isEmpty() || pitch <= 1e-6 || pitch >= length) return at(distance)
            val value = wrap(distance, length)
            val index = pieceIndex(value)
            val center = sample(pieces[index], value)
            val half = pitch * 0.5
            // Filter across wheel wraps as well as crests. Short tangents between them
            // leave too little room to round each bend independently.
            val step = minOf(pitch * 1.1, 0.18)
            val reach = minOf(value - lowerStart, lowerEnd - value)
            val radius = minOf(reach, 2.5 * step)
            val extent = max(half, radius)
            // On a single straight or circular arc the midpoint tangent already matches the chord.
            if ((!pieces[index].arc || radius <= half) && value - extent >= pieces[index].s0 &&
                value + extent <= (pieces.getOrNull(index + 1)?.s0 ?: length)) {
                return center
            }
            if (radius > half) {
                val u = ((reach - half) / step).coerceAtMost(1.0)
                val blend = u * u * (3.0 - 2.0 * u)
                val base = if (blend == 1.0) center else chord(value, half, center)
                return smoothPlate(value, base, radius / 2.5, blend)
            }
            return chord(value, half, center)
        }

        private fun chord(value: Double, half: Double, center: Sample): Sample {
            val start = at(value - half)
            val end = at(value + half)
            val dy = end.y - start.y
            val dz = end.z - start.z
            val size = hypot(dy, dz)
            if (size <= 1e-9) return center
            return Sample(center.y, center.z, dy / size, dz / size)
        }

        private fun smoothPlate(s: Double, center: Sample, step: Double, blend: Double): Sample {
            // Binomial average of five adjacent chords. Use their midpoints for
            // placement and their vectors for heading, with no angle wrapping.
            val a = at(s - 2.5 * step)
            val b = at(s - 1.5 * step)
            val c = at(s - 0.5 * step)
            val d = at(s + 0.5 * step)
            val e = at(s + 1.5 * step)
            val f = at(s + 2.5 * step)
            val dy = (a.y + f.y + 5 * (b.y + e.y) + 10 * (c.y + d.y)) / 32 - center.y
            val dz = (a.z + f.z + 5 * (b.z + e.z) + 10 * (c.z + d.z)) / 32 - center.z
            val ty = f.y - a.y + 3 * (e.y - b.y) + 2 * (d.y - c.y)
            val tz = f.z - a.z + 3 * (e.z - b.z) + 2 * (d.z - c.z)
            val norm = hypot(ty, tz)
            if (norm <= 1e-9) return center
            val scale = blend * 0.075 / max(0.075, hypot(dy, dz))
            val y = center.tangentY * (1 - blend) + blend * ty / norm
            val z = center.tangentZ * (1 - blend) + blend * tz / norm
            val size = hypot(y, z)
            if (size <= 1e-9) return center
            return Sample(center.y + dy * scale, center.z + dz * scale, y / size, z / size)
        }

        private fun pieceIndex(value: Double): Int {
            var low = 0
            var high = pieces.lastIndex
            while (low < high) {
                val mid = (low + high + 1) ushr 1
                if (pieces[mid].s0 <= value) low = mid else high = mid - 1
            }
            return low
        }
    }

    /**
     * Solve the closed envelope.
     *
     * [Wheel.radius] is the wheel collision radius. [thickness] is the belt
     * thickness. Adding half the thickness inside the loop places the centre
     * line at `R + thickness / 2`.
     */
    fun solve(wheels: List<Wheel>, thickness: Double): Path? {
        if (wheels.size < 2 || thickness < 0.0 || !thickness.isFinite()) return null
        if (wheels.any { it.radius < 0.0 || !it.radius.isFinite() || !it.y.isFinite() || !it.z.isFinite() }) return null
        val count = wheels.size
        val radius = DoubleArray(count) { wheels[it].radius + 0.5 * thickness }
        if (radius.any { it <= 1.0e-6 }) return null
        val sigma = orientation(wheels)
        val side = DoubleArray(count) { index -> if (wheels[index].outside) sigma else -sigma }
        val theta = DoubleArray(count)
        val span = DoubleArray(count)
        for (index in wheels.indices) {
            if (!tangent(wheels, radius, side, index, (index + 1) % count, theta, span)) return null
        }
        val kinked = BooleanArray(count)
        val kinkY = DoubleArray(count)
        val kinkZ = DoubleArray(count)
        val cut = DoubleArray(count)
        if (count > 2) {
            for (index in wheels.indices) {
                val previous = (index + count - 1) % count
                val next = (index + 1) % count
                if (!lifted(wheels, radius, side, index, previous, next)) continue
                kink(wheels, radius, side, theta, index, previous, kinkY, kinkZ, cut)
                kinked[index] = true
            }
        }
        val pieces = ArrayList<Piece>(count * 2)
        var distance = 0.0
        for (index in wheels.indices) {
            val incoming = theta[(index + count - 1) % count]
            val outgoing = theta[index]
            val sign = side[index]
            var sweep = if (kinked[index]) 0.0 else normalize(sign * (outgoing - incoming))
            if (sweep > TWO_PI - FULL_TURN_SLACK) sweep = 0.0
            val start = incoming - sign * PI / 2.0
            val end = outgoing - sign * PI / 2.0
            val arcRadius = if (kinked[index]) 0.0 else radius[index]
            val centerZ = if (kinked[index]) kinkZ[index] else -wheels[index].z
            val centerY = if (kinked[index]) kinkY[index] else wheels[index].y
            pieces += Piece(true, distance, centerZ, centerY, arcRadius, start, sign)
            distance += arcRadius * sweep
            val run = max(0.0, span[index] - cut[index] - cut[(index + 1) % count])
            pieces += Piece(
                false,
                distance,
                centerZ + arcRadius * cos(end),
                centerY + arcRadius * sin(end),
                cos(outgoing),
                sin(outgoing),
                0.0,
            )
            distance += run
        }
        if (!distance.isFinite() || distance <= 1.0e-4) return null
        return Path(distance, pieces)
    }

    /**
     * Close an open, planar material run from the front guide to the rear guide.
     * The installed segments supply the lower path, including any terrain fold.
     * Both guide arcs and the upper common tangent are visual pieces.
     */
    fun closeLowerRun(
        segments: List<TrackedBeltRenderSegment>,
        front: Wheel,
        rear: Wheel,
        thickness: Double,
    ): Path? {
        if (segments.isEmpty() || front.z == rear.z) return null
        val guides = listOf(rear, front)
        val radii = DoubleArray(guides.size) { guides[it].radius + thickness * 0.5 }
        if (radii.any { !it.isFinite() || it <= 0.0 }) return null

        // Traversing the top towards decreasing/increasing model Z puts the
        // guide centres to the left/right of the tangent on the model Z/Y plane.
        val winding = if (front.z > rear.z) 1.0 else -1.0
        val tangentAngles = DoubleArray(guides.size)
        val tangentLengths = DoubleArray(guides.size)
        val sides = DoubleArray(guides.size) { winding }
        if (!tangent(guides, radii, sides, 0, 1, tangentAngles, tangentLengths)) return null
        val topAngle = tangentAngles[0]
        val topRadial = topAngle - winding * PI / 2

        val pieces = ArrayList<Piece>(segments.size + 3)
        var distance = 0.0
        for (segment in segments) {
            if (segment.length <= 0.0) continue
            val start = segment.point(-segment.length / 2)
            val end = segment.point(segment.length / 2)
            val length = hypot(end.y - start.y, end.z - start.z)
            if (length <= 0.0) continue
            pieces += Piece(false, distance, -start.z, start.y,
                (start.z - end.z) / length, (end.y - start.y) / length, 0.0)
            distance += length
        }
        if (pieces.isEmpty()) return null

        fun addGuideArc(wheel: Wheel, radius: Double, start: Double, end: Double) {
            val sweep = normalize(winding * (end - start))
            if (sweep == 0.0 || sweep > TWO_PI - FULL_TURN_SLACK) return
            pieces += Piece(true, distance, -wheel.z, wheel.y, radius, start, winding)
            distance += radius * sweep
        }

        val last = segments.last()
        val rearPin = last.point(last.length / 2)
        val rearRadial = atan2(rearPin.y - rear.y, rear.z - rearPin.z)
        addGuideArc(rear, radii[0], rearRadial, topRadial)
        pieces += Piece(false, distance, -rear.z + radii[0] * cos(topRadial),
            rear.y + radii[0] * sin(topRadial), cos(topAngle), sin(topAngle), 0.0)
        distance += tangentLengths[0]
        val first = segments.first()
        val frontPin = first.point(-first.length / 2)
        val frontRadial = atan2(frontPin.y - front.y, front.z - frontPin.z)
        addGuideArc(front, radii[1], topRadial, frontRadial)
        return Path(distance, pieces)
    }

    /**
     * Closed path through belt pins, chassis Y/Z, in loop order.
     *
     * This is the physical belt itself: the visible plates are laid on the same
     * polyline the dynamic belt bodies form, so a fold in the physics is a fold
     * on screen. [reference] fixes the travel direction to the wheel envelope's,
     * so plates keep their template orientation.
     */
    fun polyline(y: List<Double>, z: List<Double>, reference: Path? = null): Path? {
        val count = minOf(y.size, z.size)
        if (count < 3) return null
        if ((0 until count).any { !y[it].isFinite() || !z[it].isFinite() }) return null
        var ys = y.take(count)
        var zs = z.take(count)
        if (reference != null && signedArea(reference) * polygonArea(ys, zs) < 0.0) {
            ys = ys.reversed()
            zs = zs.reversed()
        }
        val pieces = ArrayList<Piece>(count)
        var distance = 0.0
        for (index in 0 until count) {
            val next = (index + 1) % count
            val modelZ = -zs[index]
            val modelNextZ = -zs[next]
            val length = hypot(modelNextZ - modelZ, ys[next] - ys[index])
            if (length <= 1.0e-6) continue
            pieces += Piece(
                arc = false,
                s0 = distance,
                a = modelZ,
                b = ys[index],
                c = (modelNextZ - modelZ) / length,
                d = (ys[next] - ys[index]) / length,
                e = 0.0,
            )
            distance += length
        }
        if (pieces.size < 3 || distance <= 1.0e-4) return null
        return Path(distance, pieces)
    }

    /** Signed area of a sampled path in model Z/Y; the sign is the travel direction. */
    private fun signedArea(path: Path): Double {
        val samples = 64
        val ys = ArrayList<Double>(samples)
        val zs = ArrayList<Double>(samples)
        for (index in 0 until samples) {
            val sample = path.at(path.length * index / samples)
            ys += sample.y
            zs += sample.z
        }
        return polygonArea(ys, zs)
    }

    /** Shoelace area in model Z (= -chassis Z) and Y. */
    private fun polygonArea(ys: List<Double>, zs: List<Double>): Double {
        var area = 0.0
        for (index in ys.indices) {
            val next = (index + 1) % ys.size
            area += (-zs[index]) * ys[next] - (-zs[next]) * ys[index]
        }
        return area * 0.5
    }

    fun visibleCount(restLength: Double, visiblePitch: Double): Int {
        if (!restLength.isFinite() || restLength <= 0.0 || !visiblePitch.isFinite() || visiblePitch <= 1.0e-4) return 0
        return max(1, ceil(restLength / visiblePitch - 0.001).toInt())
    }

    /**
     * Bind the template pivot to the rest envelope.
     *
     * [pivotY]/[pivotZ] are chassis coordinates. [forwardY]/[forwardZ] are the
     * template's model-space +Z after its authored rotation.
     */
    fun calibrate(
        path: Path,
        pivotY: Double,
        pivotZ: Double,
        forwardY: Double,
        forwardZ: Double,
    ): Seat {
        val distance = nearest(path, pivotY, pivotZ)
        val sample = path.at(distance)
        val pointY = sample.y
        val pointZ = -sample.z
        val tangentY = sample.tangentY
        val tangentZ = -sample.tangentZ
        var alignedY = forwardY
        var alignedZ = forwardZ
        val length = hypot(alignedY, alignedZ)
        if (length > 1.0e-9) {
            alignedY /= length
            alignedZ /= length
        } else {
            alignedY = 0.0
            alignedZ = 1.0
        }
        if (alignedZ * tangentZ + alignedY * tangentY < 0.0) {
            alignedY = -alignedY
            alignedZ = -alignedZ
        }
        val deltaZ = -pivotZ - pointZ
        val deltaY = pivotY - pointY
        return Seat(
            // linkPose applies offsets in the sampled tangent frame, not in
            // the authored template frame. Keep rotation calibration separate.
            along = deltaZ * tangentZ + deltaY * tangentY,
            normal = -deltaZ * tangentY + deltaY * tangentZ,
            angle = atan2(alignedY, alignedZ),
            distance = distance,
        )
    }

    /** Single belt link pose, converted back to chassis coordinates. */
    fun linkPose(sample: Sample, along: Double, normal: Double, angle: Double): LinkPose {
        val tangentY = sample.tangentY
        val tangentZ = -sample.tangentZ
        val y = sample.y + along * tangentY + normal * tangentZ
        val z = -sample.z + along * tangentZ - normal * tangentY
        return LinkPose(y, -z, (-(atan2(tangentY, tangentZ) - angle)).toFloat())
    }

    internal data class Piece(
        val arc: Boolean,
        val s0: Double,
        val a: Double,
        val b: Double,
        val c: Double,
        val d: Double,
        val e: Double,
    )

    private fun orientation(wheels: List<Wheel>): Double {
        var area = 0.0
        for (index in wheels.indices) {
            val current = wheels[index]
            val next = wheels[(index + 1) % wheels.size]
            val z = -current.z
            val nextZ = -next.z
            area += z * next.y - nextZ * current.y
        }
        return if (area < 0.0) -1.0 else 1.0
    }

    private fun tangent(
        wheels: List<Wheel>,
        radius: DoubleArray,
        side: DoubleArray,
        from: Int,
        to: Int,
        theta: DoubleArray,
        span: DoubleArray,
    ): Boolean {
        val dz = -wheels[to].z - (-wheels[from].z)
        val dy = wheels[to].y - wheels[from].y
        val length = hypot(dz, dy)
        val delta = side[to] * radius[to] - side[from] * radius[from]
        val tolerance = 1.0e-9 * max(1.0, length)
        if (length <= tolerance || abs(delta) > length + tolerance) return false
        theta[from] = atan2(dy, dz) - asin(clamp(delta / length))
        span[from] = sqrt(max(0.0, length * length - delta * delta))
        return true
    }

    private fun lifted(
        wheels: List<Wheel>,
        radius: DoubleArray,
        side: DoubleArray,
        index: Int,
        previous: Int,
        next: Int,
    ): Boolean {
        if (previous == next) return false
        val rho = side[previous] * radius[previous]
        val dz = -wheels[next].z - (-wheels[previous].z)
        val dy = wheels[next].y - wheels[previous].y
        val length = hypot(dz, dy)
        val delta = side[next] * radius[next] - rho
        val tolerance = 1.0e-9 * max(1.0, length)
        if (length <= tolerance || abs(delta) > length + tolerance) return false
        val angle = atan2(dy, dz) - asin(clamp(delta / length))
        val normalZ = -sin(angle)
        val normalY = cos(angle)
        val pointZ = -wheels[previous].z - rho * normalZ
        val pointY = wheels[previous].y - rho * normalY
        val offset = (-wheels[index].z - pointZ) * normalZ + (wheels[index].y - pointY) * normalY
        return side[index] * offset > radius[index] + 1.0e-9 * max(1.0, abs(offset))
    }

    private fun kink(
        wheels: List<Wheel>,
        radius: DoubleArray,
        side: DoubleArray,
        theta: DoubleArray,
        index: Int,
        previous: Int,
        kinkY: DoubleArray,
        kinkZ: DoubleArray,
        cut: DoubleArray,
    ) {
        val incoming = theta[previous]
        val turn = Math.IEEEremainder(theta[index] - incoming, TWO_PI)
        val angle = incoming + 0.5 * turn - side[index] * PI / 2.0
        val reach = radius[index] / cos(0.5 * turn)
        kinkZ[index] = -wheels[index].z + reach * cos(angle)
        kinkY[index] = wheels[index].y + reach * sin(angle)
        cut[index] = radius[index] * tan(0.5 * abs(turn))
    }

    private fun nearest(path: Path, y: Double, z: Double): Double {
        val length = path.length
        var best = 0.0
        var bestDistance = Double.POSITIVE_INFINITY
        val samples = 2048
        for (index in 0 until samples) {
            val distance = length * index / samples
            val sample = path.at(distance)
            val error = (sample.y - y) * (sample.y - y) + (sample.z - z) * (sample.z - z)
            if (error < bestDistance) {
                bestDistance = error
                best = distance
            }
        }
        var low = best - length / samples
        var high = best + length / samples
        repeat(60) {
            val left = low + (high - low) / 3.0
            val right = high - (high - low) / 3.0
            val leftSample = path.at(left)
            val rightSample = path.at(right)
            val leftError = (leftSample.y - y) * (leftSample.y - y) + (leftSample.z - z) * (leftSample.z - z)
            val rightError = (rightSample.y - y) * (rightSample.y - y) + (rightSample.z - z) * (rightSample.z - z)
            if (leftError < rightError) high = right else low = left
        }
        return wrap(0.5 * (low + high), length)
    }

    private fun wrap(value: Double, cycle: Double): Double {
        if (cycle <= 0.0 || !value.isFinite()) return 0.0
        var result = value % cycle
        if (result < 0.0) result += cycle
        if (result >= cycle) result -= cycle
        return result
    }

    private fun normalize(angle: Double): Double {
        var result = angle % TWO_PI
        if (result < 0.0) result += TWO_PI
        return result
    }

    private fun clamp(value: Double): Double = value.coerceIn(-1.0, 1.0)

    private fun asin(value: Double): Double = kotlin.math.asin(value)
}
