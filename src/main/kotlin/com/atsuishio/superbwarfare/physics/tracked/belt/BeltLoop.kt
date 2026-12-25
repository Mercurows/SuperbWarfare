package com.atsuishio.superbwarfare.physics.tracked.belt

import com.atsuishio.superbwarfare.physics.tracked.render.TrackedBeltPath
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.min
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.tan

/**
 * Static description of one side's animated belt loop in the belt plane.
 *
 * The loop is traversed front guide -> lower run (anchors front to rear) ->
 * rear guide -> upper run (supports rear to front) -> front guide. The road
 * wheel anchors are the authored reference-cube centres: the belt centre line
 * directly below each wheel at the rest pose. They move with the wheel's real
 * suspension travel; guides and supports are fixed to the hull.
 *
 * Around a road wheel the belt either wraps the wheel's centre-line circle
 * (centre = anchor + [anchorWrapRadius] up) when it bends around the wheel, or
 * touches only the anchor when the wheel is pushed up into the belt. Both
 * coincide when the run is straight, so the length stays continuous.
 *
 * @property frontGuide front end pulley (centre-line radius).
 * @property rearGuide rear end pulley (centre-line radius).
 * @property anchors bind-pose anchors, front to rear.
 * @property anchorWrapRadius belt centre-line radius around a road wheel (`R + t/2`).
 * @property supports upper-run support points on the belt centre line.
 * @property linkCount visible shoes on this side; their pitch is constant.
 * @property restSagM visual sag of the longest upper span at the bind pose.
 * @property maxSagM visual sag limit of any upper span.
 * @property sagSamples straight pieces drawn per sagging upper span.
 */
class BeltLoopSpec(
    val frontGuide: BeltCircle,
    val rearGuide: BeltCircle,
    anchors: List<BeltPoint>,
    val anchorWrapRadius: Double,
    supports: List<BeltPoint>,
    val linkCount: Int,
    val restSagM: Double,
    val maxSagM: Double,
    val sagSamples: Int = 8,
    /** Explicit belt length `L0`, used on the client when [anchors] are already at the live pose. */
    private val fixedBeltLengthM: Double? = null,
) {
    val anchors: List<BeltPoint> = anchors.toList()

    /** Supports ordered along the upper run, rear to front. */
    val supports: List<BeltPoint> = supports.sortedBy { it.z }

    init {
        require(this.anchors.size >= 2) { "belt loop needs at least two anchors, was ${this.anchors.size}" }
        require(this.anchors.all { it.isFinite() }) { "belt anchors must be finite" }
        require(this.anchors.zipWithNext().all { (front, rear) -> front.z > rear.z }) {
            "belt anchors must be ordered front to rear"
        }
        require(frontGuide.center.z > rearGuide.center.z) { "front guide must be ahead of the rear guide" }
        require(anchorWrapRadius > 0.0 && anchorWrapRadius.isFinite()) { "anchor wrap radius must be positive" }
        require(linkCount > 0) { "link count must be positive, was $linkCount" }
        require(restSagM >= 0.0 && restSagM.isFinite()) { "rest sag must be non-negative, was $restSagM" }
        require(maxSagM >= restSagM && maxSagM.isFinite()) { "max sag must not be below rest sag" }
        require(sagSamples >= 2) { "sag needs at least two samples per span" }
    }

    /** Contactable spans: front incline, one per adjacent anchor pair, rear incline. */
    val spanCount: Int get() = anchors.size + 1

    /** Precomputed static upper-run geometry (fixed to hull, independent of wheel droops and terrain). */
    internal val staticUpperPoints: List<BeltPoint> by lazy { BeltLoopSolver.computeUpperPoints(this) }
    internal val staticUpperChords: List<Pair<BeltPoint, BeltPoint>> by lazy { staticUpperPoints.zipWithNext() }
    internal val staticUpperLength: Double by lazy {
        var sum = 0.0
        for (i in 0 until staticUpperPoints.lastIndex) {
            sum += staticUpperPoints[i].distanceTo(staticUpperPoints[i + 1])
        }
        sum
    }
    internal val staticSupportVertices: List<BeltVertex> by lazy {
        val pts = staticUpperPoints
        if (pts.size <= 2) emptyList() else List(pts.size - 2) { idx ->
            val i = idx + 1
            val grad = ((pts[i] - pts[i - 1]).unitOrNull() ?: BeltPoint.ZERO) -
                ((pts[i + 1] - pts[i]).unitOrNull() ?: BeltPoint.ZERO)
            BeltVertex(BeltVertexKind.SUPPORT, idx, pts[i], grad)
        }
    }
    internal val staticFrontUpperInDir: BeltPoint by lazy {
        val pts = staticUpperPoints
        (pts.last() - pts[pts.size - 2]).unitOrNull() ?: BeltPoint.ZERO
    }
    internal val staticRearUpperOutDir: BeltPoint by lazy {
        val pts = staticUpperPoints
        (pts[1] - pts[0]).unitOrNull() ?: BeltPoint.ZERO
    }

    /** Taut loop length at the bind pose without terrain, metres. */
    val restTautLength: Double by lazy { BeltLoopSolver.taut(this, DoubleArray(anchors.size), BeltObstacles.NONE).length }

    /**
     * Extra length held as upper-run sag at the bind pose, metres.
     *
     * Spans sag under one shared tension, so span sag grows with the square of
     * its length; [restSagM] belongs to the longest span.
     */
    val restSlack: Double by lazy {
        val spans = staticUpperChords
        val longest = spans.maxOfOrNull { it.first.distanceTo(it.second) } ?: return@lazy 0.0
        if (longest <= 0.0 || restSagM == 0.0) return@lazy 0.0
        val scale = restSagM / (longest * longest)
        spans.sumOf { (from, to) ->
            BeltSag.extraLength(from, to, scale * from.distanceSquared(to), sagSamples)
        }
    }

    /** Physical belt length `L0`: rest taut length plus rest slack, metres. */
    val beltLength: Double by lazy { fixedBeltLengthM ?: (restTautLength + restSlack) }

    /** Constant shoe pitch, metres. */
    val pitch: Double get() = beltLength / linkCount
}

private fun BeltPoint.distanceSquared(other: BeltPoint): Double {
    val dy = y - other.y
    val dz = z - other.z
    return dy * dy + dz * dz
}

/**
 * Terrain points that press on the contactable spans in the current pose.
 *
 * Index 0 is the front incline, `i + 1` the span between anchors `i` and
 * `i + 1`, and the last index the rear incline. Points are belt centre-line
 * positions in the belt plane (terrain already offset by half a thickness plus
 * contact margin).
 */
class BeltObstacles(private val spans: List<List<BeltPoint>>) {
    fun span(index: Int): List<BeltPoint> = spans.getOrNull(index) ?: emptyList()

    companion object {
        val NONE = BeltObstacles(emptyList())
    }
}

/** Vertex roles in the taut loop. Crests are terrain points fixed in the world. */
enum class BeltVertexKind { FRONT_GUIDE, ANCHOR, CREST, REAR_GUIDE, SUPPORT }

/**
 * One loop vertex with the length gradient `dL/dp = t_in - t_out`.
 *
 * For a pulley the [point] is its centre: moving a pulley changes the two tangent
 * lengths and the wrap arc, and the arc change cancels, so the same formula holds
 * as for a point. A road wheel's [point] is its circle centre when the belt wraps
 * it and its anchor otherwise; both move with the droop. [index] is the anchor,
 * support or contactable-span index; 0 for guides.
 */
data class BeltVertex(
    val kind: BeltVertexKind,
    val index: Int,
    val point: BeltPoint,
    val gradient: BeltPoint,
)

/** Terrain crest on the taut belt. [station] is in [0, 1] along its span chord. */
data class BeltCrest(val span: Int, val point: BeltPoint, val station: Double, val depth: Double)

/** Pulley in the lower chain; a zero [radius] is a point contact. */
internal class BeltPulley(val kind: BeltVertexKind, val index: Int, val center: BeltPoint, val radius: Double)

/** Straight pieces of one contactable span: [start] on its first pulley, crests, [end] on the next pulley. */
internal class BeltSpan(val start: BeltPoint, val crests: List<BeltPoint>, val end: BeltPoint) {
    val points: List<BeltPoint> by lazy(LazyThreadSafetyMode.NONE) {
        if (crests.isEmpty()) listOf(start, end) else buildList(crests.size + 2) {
            add(start)
            addAll(crests)
            add(end)
        }
    }

    /** Direction of the first non-degenerate piece. */
    fun firstDirection(): BeltPoint {
        if (crests.isEmpty()) return (end - start).unitOrNull() ?: BeltPoint.ZERO
        (crests[0] - start).unitOrNull()?.let { return it }
        for (i in 1 until crests.size) (crests[i] - crests[i - 1]).unitOrNull()?.let { return it }
        return (end - crests.last()).unitOrNull() ?: BeltPoint.ZERO
    }

    /** Direction of the last non-degenerate piece. */
    fun lastDirection(): BeltPoint {
        if (crests.isEmpty()) return (end - start).unitOrNull() ?: BeltPoint.ZERO
        (end - crests.last()).unitOrNull()?.let { return it }
        for (i in crests.lastIndex downTo 1) (crests[i] - crests[i - 1]).unitOrNull()?.let { return it }
        return (crests[0] - start).unitOrNull() ?: BeltPoint.ZERO
    }

    fun pieceLengthSum(): Double {
        if (crests.isEmpty()) return start.distanceTo(end)
        var sum = start.distanceTo(crests[0])
        for (i in 1 until crests.size) sum += crests[i - 1].distanceTo(crests[i])
        sum += crests.last().distanceTo(end)
        return sum
    }
}

/**
 * Taut loop for one pose: the shortest closed belt over guides, road wheels,
 * supports and terrain crests, with its length and length gradient.
 */
class BeltTautLoop internal constructor(
    val spec: BeltLoopSpec,
    internal val pulleys: List<BeltPulley>,
    internal val spans: List<BeltSpan>,
    /** True where the belt wraps a road wheel's circle; false where it only touches the anchor. */
    val wrapped: List<Boolean>,
    val frontGuideTop: BeltPoint,
    val rearGuideTop: BeltPoint,
    val length: Double,
    val vertices: List<BeltVertex>,
    val crests: List<BeltCrest>,
    /** Upper chords rear to front: rear guide top, supports, front guide top. */
    val upperChords: List<Pair<BeltPoint, BeltPoint>>,
) {
    /** Lower run points from the front guide tangent to the rear guide tangent, without arcs. */
    val lowerChain: List<BeltPoint>
        get() {
            val result = ArrayList<BeltPoint>()
            for (span in spans) {
                for (point in span.points) {
                    if (result.isEmpty() || result.last() != point) result += point
                }
            }
            return result
        }

    /** `dL/ds_i` for each anchor's droop `s_i` (positive down), dimensionless. */
    val droopGradient: DoubleArray = DoubleArray(spec.anchors.size).also { result ->
        for (vertex in vertices) {
            if (vertex.kind == BeltVertexKind.ANCHOR) result[vertex.index] = -vertex.gradient.y
        }
    }

    /** Length still held as slack, metres; negative when the belt is stretched. */
    val slack: Double get() = spec.beltLength - length
}

/** Builds [BeltTautLoop] values; pure, safe on any thread. */
object BeltLoopSolver {
    private const val SPAN_ITERATIONS = 6
    private const val WRAP_PASSES = 4

    /**
     * Solve the taut loop.
     *
     * [droops] are anchor displacements along chassis `-y` from the rest pose in
     * metres (the prismatic suspension coordinates mapped to "down positive").
     */
    fun taut(spec: BeltLoopSpec, droops: DoubleArray, obstacles: BeltObstacles): BeltTautLoop {
        require(droops.size == spec.anchors.size) { "expected ${spec.anchors.size} droops, was ${droops.size}" }
        val anchors = spec.anchors.mapIndexed { index, rest -> BeltPoint(rest.y - droops[index], rest.z) }
        val wrapRadius = spec.anchorWrapRadius

        // Decide per road wheel whether the belt wraps its circle (it bends around the
        // wheel) or touches only the anchor (the wheel pushes up into the belt).
        // Front and rear road wheels meet the inclines, so starting them wrapped avoids
        // an extra pass on the common pose.
        val wrapped = BooleanArray(anchors.size)
        wrapped[0] = true
        wrapped[anchors.lastIndex] = true
        var pulleys = pulleysFor(spec, anchors, wrapped, wrapRadius)
        var spans = solveSpans(pulleys, obstacles)
        // A crest can enter or leave a span when its end changes from a point to
        // a pulley. After the normal passes, only remove invalid wraps. Re-solving
        // the tangents can expose a bad wrap on a neighbour, so check again until
        // stable. Each cleanup pass removes at least one wheel or terminates.
        var pass = 0
        while (true) {
            var changed = false
            for (index in anchors.indices) {
                if (!wrapped[index]) {
                    if (pass >= WRAP_PASSES) continue
                    val incoming = spans[index].lastDirection()
                    val outgoing = spans[index + 1].firstDirection()
                    // A right turn in the clockwise loop is a bend around the wheel.
                    if (incoming.rightNormal().dot(outgoing) > WRAP_EPSILON) {
                        wrapped[index] = true
                        changed = true
                    }
                } else {
                    val circle = BeltCircle(pulleys[index + 1].center, wrapRadius)
                    if (clockwiseSweep(circle, spans[index].end, spans[index + 1].start) > PI) {
                        wrapped[index] = false
                        changed = true
                    }
                }
            }
            if (!changed) break
            pass++
            pulleys = pulleysFor(spec, anchors, wrapped, wrapRadius)
            spans = solveSpans(pulleys, obstacles)
        }

        // Upper run: rear guide -> supports -> front guide, all fixed to the hull (precomputed on spec).
        val upperPoints = spec.staticUpperPoints
        val upperChords = spec.staticUpperChords

        var length = spec.staticUpperLength
        length += clockwiseSweep(spec.frontGuide, upperPoints.last(), spans.first().start) * spec.frontGuide.radius
        length += clockwiseSweep(spec.rearGuide, spans.last().end, upperPoints.first()) * spec.rearGuide.radius
        for (index in anchors.indices) {
            if (!wrapped[index]) continue
            val circle = BeltCircle(pulleys[index + 1].center, wrapRadius)
            length += clockwiseSweep(circle, spans[index].end, spans[index + 1].start) * wrapRadius
        }
        for (span in spans) {
            length += span.pieceLengthSum()
        }

        val crests = if (obstacles === BeltObstacles.NONE) emptyList() else ArrayList<BeltCrest>()
        val vertices = ArrayList<BeltVertex>(anchors.size + upperPoints.size + 4)
        if (obstacles !== BeltObstacles.NONE) {
            val mutableCrests = crests as ArrayList<BeltCrest>
            for ((spanIndex, span) in spans.withIndex()) {
                if (span.crests.isEmpty()) continue
                val chord = span.end - span.start
                val chordLength = chord.length()
                val along = chord.unitOrNull()
                val points = span.points
                for (crestIndex in span.crests.indices) {
                    val position = crestIndex + 1
                    val point = points[position]
                    val gradient = direction(points[position - 1], point) - direction(point, points[position + 1])
                    vertices += BeltVertex(BeltVertexKind.CREST, spanIndex, point, gradient)
                    val relative = point - span.start
                    val station = if (along == null || chordLength <= 0.0) 0.0 else relative.dot(along) / chordLength
                    val depth = if (along == null) 0.0 else relative.dot(along.rightNormal())
                    mutableCrests += BeltCrest(spanIndex, point, station.coerceIn(0.0, 1.0), depth)
                }
            }
        }
        for (index in anchors.indices) {
            val gradient = spans[index].lastDirection() - spans[index + 1].firstDirection()
            vertices += BeltVertex(BeltVertexKind.ANCHOR, index, pulleys[index + 1].center, gradient)
        }
        val frontGradient = spec.staticFrontUpperInDir - spans.first().firstDirection()
        vertices += BeltVertex(BeltVertexKind.FRONT_GUIDE, 0, spec.frontGuide.center, frontGradient)
        val rearGradient = spans.last().lastDirection() - spec.staticRearUpperOutDir
        vertices += BeltVertex(BeltVertexKind.REAR_GUIDE, 0, spec.rearGuide.center, rearGradient)
        vertices.addAll(spec.staticSupportVertices)

        val wrappedList = List(wrapped.size) { wrapped[it] }
        return BeltTautLoop(
            spec = spec,
            pulleys = pulleys,
            spans = spans,
            wrapped = wrappedList,
            frontGuideTop = upperPoints.last(),
            rearGuideTop = upperPoints.first(),
            length = length,
            vertices = vertices,
            crests = crests,
            upperChords = upperChords,
        )
    }

    private fun pulleysFor(spec: BeltLoopSpec, anchors: List<BeltPoint>, wrapped: BooleanArray, wrapRadius: Double): List<BeltPulley> {
        val result = ArrayList<BeltPulley>(anchors.size + 2)
        result += BeltPulley(BeltVertexKind.FRONT_GUIDE, 0, spec.frontGuide.center, spec.frontGuide.radius)
        for ((index, anchor) in anchors.withIndex()) {
            result += if (wrapped[index]) {
                BeltPulley(BeltVertexKind.ANCHOR, index, BeltPoint(anchor.y + wrapRadius, anchor.z), wrapRadius)
            } else {
                BeltPulley(BeltVertexKind.ANCHOR, index, anchor, 0.0)
            }
        }
        result += BeltPulley(BeltVertexKind.REAR_GUIDE, 0, spec.rearGuide.center, spec.rearGuide.radius)
        return result
    }

    private fun solveSpans(pulleys: List<BeltPulley>, obstacles: BeltObstacles): List<BeltSpan> =
        (0 until pulleys.lastIndex).map { index -> span(pulleys[index], pulleys[index + 1], obstacles.span(index)) }

    /**
     * Tight straight pieces between two pulleys over the span's obstacles.
     *
     * The tangent points depend on the outermost crests and the crest set depends
     * on the tangent points; a few fixed-point passes settle both because a crest
     * only moves a tangent point towards itself.
     */
    private fun span(from: BeltPulley, to: BeltPulley, obstacles: List<BeltPoint>): BeltSpan {
        var ends = tangent(from.center, from.radius, to.center, to.radius)
        if (obstacles.isEmpty()) return BeltSpan(ends.first, emptyList(), ends.second)
        // Points inside either end pulley have no exterior tangent; rigid wheel collision owns them.
        val exterior = obstacles.filter { point ->
            point.isFinite() &&
                (from.radius <= 0.0 || point.distanceTo(from.center) > from.radius * (1.0 + 1.0e-9)) &&
                (to.radius <= 0.0 || point.distanceTo(to.center) > to.radius * (1.0 + 1.0e-9))
        }
        if (exterior.isEmpty()) return BeltSpan(ends.first, emptyList(), ends.second)
        var crests = emptyList<BeltPoint>()
        repeat(SPAN_ITERATIONS) {
            crests = TautString.lift(ends.first, ends.second, exterior)
            val next = if (crests.isEmpty()) {
                tangent(from.center, from.radius, to.center, to.radius)
            } else {
                tangent(from.center, from.radius, crests.first(), 0.0).first to
                    tangent(crests.last(), 0.0, to.center, to.radius).second
            }
            if (next == ends) return BeltSpan(ends.first, crests, ends.second)
            ends = next
        }
        return BeltSpan(ends.first, crests, ends.second)
    }

    /**
     * Outer tangent from circle (p, rp) to circle (q, rq), both on the loop
     * interior (right) side of the travel direction; zero radii are points.
     * Returns the two tangent points. Falls back to the centres when one circle
     * contains the other (no outer tangent exists).
     */
    /**
     * Algebraic outer tangent from circle (p, rp) to circle (q, rq), both on the loop
     * interior (right) side of the travel direction; zero radii are points.
     * Avoids `atan2`, `acos`, `sin`, `cos` and array allocations via direct vector rotation.
     */
    internal fun tangent(p: BeltPoint, rp: Double, q: BeltPoint, rq: Double): Pair<BeltPoint, BeltPoint> {
        val dy = q.y - p.y
        val dz = q.z - p.z
        val distSq = dy * dy + dz * dz
        if (distSq <= 1.0e-24) return p to q
        val distance = kotlin.math.sqrt(distSq)
        val dr = rp - rq
        val cosine = dr / distance
        if (abs(cosine) > 1.0) return p to q
        val invDist = 1.0 / distance
        // Unit vector along p -> q in (y, z): u = (sin(base), cos(base)) = (uy, uz)
        val uy = dy * invDist
        val uz = dz * invDist
        val sine = if (dr == 0.0) 1.0 else kotlin.math.sqrt((1.0 - cosine * cosine).coerceAtLeast(0.0))

        // angle1 = base + spread => sin(base+spread) = uy*cos + uz*sin, cos(base+spread) = uz*cos - uy*sin
        // angle2 = base - spread => sin(base-spread) = uy*cos - uz*sin, cos(base-spread) = uz*cos + uy*sin
        var bestStart = p
        var bestEnd = q
        var bestScore = Double.NEGATIVE_INFINITY

        for (branch in 0..1) {
            val s = if (branch == 0) sine else -sine
            val ny = uy * cosine + uz * s
            val nz = uz * cosine - uy * s
            val startY = p.y + ny * rp
            val startZ = p.z + nz * rp
            val endY = q.y + ny * rq
            val endZ = q.z + nz * rq
            val tdy = endY - startY
            val tdz = endZ - startZ
            val tLenSq = tdy * tdy + tdz * tdz
            val ty: Double
            val tz: Double
            if (tLenSq > 1.0e-24) {
                val invT = 1.0 / kotlin.math.sqrt(tLenSq)
                ty = tdy * invT
                tz = tdz * invT
            } else {
                ty = uy
                tz = uz
            }
            // rightNormal of (ty, tz) is (-tz, ty); -rightNormal is (tz, -ty)
            val score = ny * tz - nz * ty
            if (score > bestScore) {
                bestScore = score
                bestStart = BeltPoint(startY, startZ)
                bestEnd = BeltPoint(endY, endZ)
            }
        }
        return if (bestScore.isFinite()) bestStart to bestEnd else (p to q)
    }

    internal fun computeUpperPoints(spec: BeltLoopSpec): List<BeltPoint> {
        val front = spec.frontGuide
        val rear = spec.rearGuide
        if (spec.supports.isEmpty()) {
            val (rearTop, frontTop) = tangent(rear.center, rear.radius, front.center, front.radius)
            return listOf(rearTop, frontTop)
        }
        val rearTop = tangent(rear.center, rear.radius, spec.supports.first(), 0.0).first
        val frontTop = tangent(spec.supports.last(), 0.0, front.center, front.radius).second
        return listOf(rearTop) + spec.supports + listOf(frontTop)
    }

    private fun direction(from: BeltPoint, to: BeltPoint): BeltPoint = (to - from).unitOrNull() ?: BeltPoint.ZERO

    /** Clockwise sweep (loop direction) from [from] to [to] around [circle], radians in [0, 2pi). */
    internal fun clockwiseSweep(circle: BeltCircle, from: BeltPoint, to: BeltPoint): Double {
        var sweep = circle.angleOf(from) - circle.angleOf(to)
        while (sweep < 0.0) sweep += 2.0 * PI
        while (sweep >= 2.0 * PI) sweep -= 2.0 * PI
        // Tangent points that coincide up to rounding are no wrap, not a full turn.
        if (sweep > 2.0 * PI - 1.0e-9) sweep = 0.0
        return sweep
    }

    private const val WRAP_EPSILON = 1.0e-12
}

/** Parabolic sag of one upper span, sampled as straight pieces. */
internal object BeltSag {
    /**
     * Sampled polyline length minus chord length for a span from [from] to [to]
     * sagging vertically by [sag] metres at mid-span. Uses the exact same vertices
     * that [BeltVisualBuilder] draws so visible length matches [BeltLoopSpec.beltLength]
     * even on sloped spans between guides and return supports.
     */
    fun extraLength(from: BeltPoint, to: BeltPoint, sag: Double, samples: Int): Double {
        val dy = to.y - from.y
        val dz = to.z - from.z
        val chord = hypot(dy, dz)
        if (chord <= 0.0 || sag <= 0.0) return 0.0
        val stepZ = dz / samples
        var length = 0.0
        var previousY = from.y
        val inverseSamples = 1.0 / samples
        for (index in 1..samples) {
            val u = index * inverseSamples
            val currentY = from.y + dy * u - 4.0 * sag * u * (1.0 - u)
            length += hypot(currentY - previousY, stepZ)
            previousY = currentY
        }
        return length - chord
    }

    /** Downward offset at fraction [u] of a span with mid-span sag [sag]. */
    fun sagOffset(u: Double, sag: Double): Double = 4.0 * sag * u * (1.0 - u)
}

/**
 * Visible belt for one pose: the taut loop with the remaining length hung as
 * upper-run sag, so the visible length equals the belt length whenever the sag
 * limit allows. The shoe pitch is then exactly [BeltLoopSpec.pitch]; otherwise
 * it scales uniformly with the visible length.
 */
internal class BeltVisualLoop(
    val path: TrackedBeltPath.Path,
    val sags: List<Double>,
    val pitch: Double,
)

internal object BeltVisualBuilder {
    private const val SAG_BISECTION_STEPS = 52
    private const val MAX_CORNER_INSET_M = 0.05

    fun build(loop: BeltTautLoop): BeltVisualLoop? {
        val spec = loop.spec
        val pieces = PieceList()
        val spans = loop.spans

        // Front guide arc, lower spans with road-wheel wraps, rear guide arc.
        pieces.arc(spec.frontGuide, loop.frontGuideTop, spans.first().start)
        val lowerStart = pieces.length
        // A lifted road wheel is a point on the same run. Only actual wraps split it.
        val run = ArrayList<BeltPoint>()
        for ((index, span) in spans.withIndex()) {
            if (run.isEmpty()) run.add(span.start)
            run.addAll(span.crests)
            run.add(span.end)
            if (index == spans.lastIndex || loop.wrapped[index]) {
                pieces.lowerRun(run, spec.pitch)
                run.clear()
                if (index < spans.lastIndex) {
                    val pulley = loop.pulleys[index + 1]
                    pieces.arc(BeltCircle(pulley.center, pulley.radius), span.end, spans[index + 1].start)
                }
            }
        }
        val lowerEnd = pieces.length
        pieces.arc(spec.rearGuide, spans.last().end, loop.rearGuideTop)

        // Upper run: sag under one shared tension parameter, limited per span.
        val chords = loop.upperChords.map { it.first.distanceTo(it.second) }
        val baseLength = pieces.length + chords.sum()
        val sags = sagFor(loop.upperChords, chords, spec.beltLength - baseLength, spec)
        for ((index, chord) in loop.upperChords.withIndex()) {
            pieces.sagSpan(chord.first, chord.second, sags[index], spec.sagSamples)
        }
        val length = pieces.length
        if (!length.isFinite() || length <= 1.0e-4) return null
        val path = TrackedBeltPath.Path(length, pieces.pieces, lowerStart, lowerEnd)
        return BeltVisualLoop(path, sags, length / spec.linkCount)
    }

    /** Sag per span for [extra] metres of slack; zeros when the belt is taut or stretched. */
    private fun sagFor(
        upperChords: List<Pair<BeltPoint, BeltPoint>>,
        chords: List<Double>,
        extra: Double,
        spec: BeltLoopSpec,
    ): List<Double> {
        if (extra <= 0.0 || chords.isEmpty()) return List(chords.size) { 0.0 }
        val count = chords.size
        val sq = DoubleArray(count) { chords[it] * chords[it] }
        var shortestSq = Double.POSITIVE_INFINITY
        for (value in sq) {
            if (value > 0.0 && value < shortestSq) shortestSq = value
        }
        if (!shortestSq.isFinite()) return List(count) { 0.0 }
        fun extraAt(scale: Double): Double {
            var total = 0.0
            for (index in 0 until count) {
                val sag = min(spec.maxSagM, scale * sq[index])
                val pair = upperChords[index]
                total += BeltSag.extraLength(pair.first, pair.second, sag, spec.sagSamples)
            }
            return total
        }
        // At this scale even the shortest span reaches the limit: every span is saturated.
        val high = spec.maxSagM / shortestSq
        if (extraAt(high) <= extra) return List(count) { min(spec.maxSagM, high * sq[it]) }
        var low = 0.0
        var upper = high
        repeat(SAG_BISECTION_STEPS) {
            val middle = 0.5 * (low + upper)
            if (extraAt(middle) < extra) low = middle else upper = middle
        }
        val solved = 0.5 * (low + upper)
        return List(count) { min(spec.maxSagM, solved * sq[it]) }
    }

    /**
     * Collects [TrackedBeltPath.Piece] values in model coordinates (model Z is
     * chassis `-z`), which is what [TrackedBeltPath.Path.at] samples.
     */
    private class PieceList {
        val pieces = ArrayList<TrackedBeltPath.Piece>()
        var length = 0.0

        /** Round inward kinks only on the visible path. Wheel tangents and physical contacts stay fixed. */
        fun lowerRun(points: List<BeltPoint>, pitch: Double) {
            var cursor = points.first()
            for (i in 1 until points.lastIndex) {
                val corner = points[i]
                val before = corner - points[i - 1]
                val after = points[i + 1] - corner
                val incoming = before.unitOrNull() ?: continue
                val outgoing = after.unitOrNull() ?: continue
                val normal = incoming.rightNormal()
                val bend = atan2(-normal.dot(outgoing), incoming.dot(outgoing))
                if (bend < 1e-4 || bend >= PI - 1e-4) {
                    line(cursor, corner)
                    cursor = corner
                    continue
                }
                // The midpoint cuts inside the vertex by trim * tan(bend / 4).
                // Adjacent fillets can each consume at most half of their shared straight.
                val available = min(before.length() * (if (i == 1) 0.95 else 0.5),
                    after.length() * (if (i == points.lastIndex - 1) 0.95 else 0.5))
                val trim = min(available, min(1.75 * pitch, MAX_CORNER_INSET_M / tan(bend * 0.25)))
                val radius = trim / tan(bend * 0.5)
                val entry = corner - incoming * trim
                val center = entry - normal * radius
                line(cursor, entry)
                // Opposite sweep to the convex wraps around the road wheels.
                pieces += TrackedBeltPath.Piece(
                    arc = true, s0 = length, a = -center.z, b = center.y, c = radius,
                    d = atan2(normal.y, -normal.z), e = -1.0,
                )
                length += radius * bend
                cursor = corner + outgoing * trim
            }
            line(cursor, points.last())
        }

        fun line(from: BeltPoint, to: BeltPoint) {
            val size = from.distanceTo(to)
            if (size <= 1.0e-9) return
            pieces += TrackedBeltPath.Piece(
                arc = false,
                s0 = length,
                a = -from.z,
                b = from.y,
                c = -(to.z - from.z) / size,
                d = (to.y - from.y) / size,
                e = 0.0,
            )
            length += size
        }

        /** Arc in loop direction: clockwise in chassis y/z, counter-clockwise in model Z/Y. */
        fun arc(circle: BeltCircle, from: BeltPoint, to: BeltPoint) {
            val sweep = BeltLoopSolver.clockwiseSweep(circle, from, to)
            if (sweep <= 1.0e-12) return
            val center = circle.center
            val startAngle = atan2(from.y - center.y, -from.z + center.z)
            pieces += TrackedBeltPath.Piece(
                arc = true,
                s0 = length,
                a = -center.z,
                b = center.y,
                c = circle.radius,
                d = startAngle,
                e = 1.0,
            )
            length += circle.radius * sweep
        }

        fun sagSpan(from: BeltPoint, to: BeltPoint, sag: Double, samples: Int) {
            if (sag <= 0.0) {
                line(from, to)
                return
            }
            var previous = from
            for (index in 1..samples) {
                val u = index.toDouble() / samples
                val chordPoint = from + (to - from) * u
                val point = BeltPoint(chordPoint.y - BeltSag.sagOffset(u, sag), chordPoint.z)
                line(previous, point)
                previous = point
            }
        }
    }
}
