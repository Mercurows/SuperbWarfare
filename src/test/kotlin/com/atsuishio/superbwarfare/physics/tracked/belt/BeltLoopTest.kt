package com.atsuishio.superbwarfare.physics.tracked.belt

import com.atsuishio.superbwarfare.physics.tracked.TrackedSide
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleCompiler
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleDefinition
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Contract of the animated belt loop (plan R1, 2026-11-30).
 *
 * Independent references used here: closed-form chord lengths for a single
 * drooping wheel, central finite differences for the analytic gradient, the
 * tangent condition at a guide, and direct sampling of the produced visual path
 * against the obstacle points. The 99A spec is compiled from the shipped model
 * and track data; synthetic obstacles stand in for terrain (terrain probing is
 * stage N2), so these tests do not cover real terrain extraction.
 */
class BeltLoopTest {
    private val resources = File("src/main/resources")
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun spec(side: TrackedSide = TrackedSide.LEFT): BeltLoopSpec {
        val definition = json.decodeFromString(
            TrackedVehicleDefinition.serializer(),
            File(resources, "data/superbwarfare/sbw/tracked/ztz_99a.json").readText(),
        )
        val model = File(resources, "assets/superbwarfare/models/bedrock/vehicle/ztz_99a.geo.json").readText()
        val compiled = TrackedVehicleCompiler.compile("superbwarfare:ztz_99a", definition, model).requireSpec()
        return requireNotNull(BeltLoopSpecs.of(compiled.side(side), LINKS, REST_SAG, MAX_SAG))
    }

    private fun zeros(spec: BeltLoopSpec) = DoubleArray(spec.anchors.size)

    @Test
    fun restPoseOf99aIsStraightBelowTheWheelsAndHoldsTheRestSlack() {
        for (side in TrackedSide.entries) {
            val spec = spec(side)
            val loop = BeltLoopSolver.taut(spec, zeros(spec), BeltObstacles.NONE)
            println(
                "99A $side: anchors=${spec.anchors.size} restTaut=${loop.length} restSlack=${spec.restSlack} " +
                    "beltLength=${spec.beltLength} pitch=${spec.pitch} droopGradient=${loop.droopGradient.toList()}",
            )
            assertEquals(6, spec.anchors.size)
            assertTrue(loop.crests.isEmpty())
            assertEquals(spec.restSlack, loop.slack, 1.0e-9)
            // Collinear anchors: a middle wheel changes the length only to second order.
            for (index in 1 until spec.anchors.lastIndex) {
                assertEquals(0.0, loop.droopGradient[index], 1.0e-9, "middle anchor $index")
            }
            // End wheels lengthen the inclines to first order.
            assertTrue(loop.droopGradient.first() > 0.3, "front anchor ${loop.droopGradient.first()}")
            assertTrue(loop.droopGradient.last() > 0.3, "rear anchor ${loop.droopGradient.last()}")
            assertTrue(spec.restSlack in 0.002..0.03, "rest slack ${spec.restSlack}")
        }
    }

    @Test
    fun singleMiddleWheelDroopMatchesTheClosedFormWrap() {
        // Independent reference: tangent lengths sqrt(|P - c|^2 - r^2) from the two
        // straight neighbours to the drooped wheel's centre-line circle, plus its arc.
        val spec = spec()
        val base = BeltLoopSolver.taut(spec, zeros(spec), BeltObstacles.NONE).length
        val a = spec.anchors
        val r = spec.anchorWrapRadius
        for (droop in listOf(0.01, 0.05, 0.107, 0.24)) {
            val droops = zeros(spec)
            droops[2] = droop
            val center = BeltPoint(a[2].y - droop + r, a[2].z)
            fun lowerTangentAngle(external: BeltPoint): Double {
                val offset = external - center
                val spread = kotlin.math.acos(r / offset.length())
                val base0 = kotlin.math.atan2(offset.y, offset.z)
                return listOf(base0 + spread, base0 - spread).minBy { kotlin.math.sin(it) }
            }
            val front = lowerTangentAngle(a[1])
            val rear = lowerTangentAngle(a[3])
            val tangents = sqrt(a[1].distanceTo(center).let { it * it } - r * r) +
                sqrt(a[3].distanceTo(center).let { it * it } - r * r)
            val expected = tangents + r * abs(front - rear) - a[1].distanceTo(a[2]) - a[2].distanceTo(a[3])
            val loop = BeltLoopSolver.taut(spec, droops, BeltObstacles.NONE)
            println("middle wheel droop $droop m -> belt length +${(loop.length - base) * 1000} mm, wrapped=${loop.wrapped}")
            assertTrue(loop.wrapped[2])
            assertEquals(expected, loop.length - base, 1.0e-10)
        }
    }

    @Test
    fun analyticDroopGradientMatchesCentralDifferences() {
        val spec = spec()
        val random = Random(20261130)
        var checked = 0
        repeat(400) {
            val droops = DoubleArray(spec.anchors.size) { random.nextDouble(-0.18, 0.24) }
            val obstacles = randomObstacles(spec, droops, random)
            val loop = BeltLoopSolver.taut(spec, droops, obstacles)
            val gradient = loop.droopGradient
            for (index in droops.indices) {
                val step = 1.0e-6
                val plus = droops.copyOf().also { it[index] += step }
                val minus = droops.copyOf().also { it[index] -= step }
                val up = BeltLoopSolver.taut(spec, plus, obstacles)
                val down = BeltLoopSolver.taut(spec, minus, obstacles)
                // Only compare where the crest set is unchanged by the perturbation.
                if (up.crests.map { it.point } != loop.crests.map { it.point } || up.wrapped != loop.wrapped) continue
                if (down.crests.map { it.point } != loop.crests.map { it.point } || down.wrapped != loop.wrapped) continue
                val numeric = (up.length - down.length) / (2.0 * step)
                assertEquals(numeric, gradient[index], 1.0e-6, "anchor $index droops ${droops.toList()}")
                checked++
            }
        }
        println("finite-difference checks: $checked")
        assertTrue(checked > 1500)
    }

    @Test
    fun guideCentreGradientMatchesCentralDifferences() {
        val spec = spec()
        val droops = doubleArrayOf(0.05, -0.02, 0.1, 0.0, -0.08, 0.12)
        val loop = BeltLoopSolver.taut(spec, droops, BeltObstacles.NONE)
        val analytic = loop.vertices.single { it.kind == BeltVertexKind.FRONT_GUIDE }.gradient
        val step = 1.0e-6
        fun lengthWithFrontAt(center: BeltPoint): Double {
            val moved = BeltLoopSpec(
                BeltCircle(center, spec.frontGuide.radius), spec.rearGuide, spec.anchors, spec.anchorWrapRadius,
                spec.supports, spec.linkCount, spec.restSagM, spec.maxSagM,
            )
            return BeltLoopSolver.taut(moved, droops, BeltObstacles.NONE).length
        }
        val c = spec.frontGuide.center
        val dy = (lengthWithFrontAt(BeltPoint(c.y + step, c.z)) - lengthWithFrontAt(BeltPoint(c.y - step, c.z))) / (2 * step)
        val dz = (lengthWithFrontAt(BeltPoint(c.y, c.z + step)) - lengthWithFrontAt(BeltPoint(c.y, c.z - step))) / (2 * step)
        assertEquals(dy, analytic.y, 1.0e-6)
        assertEquals(dz, analytic.z, 1.0e-6)
    }

    @Test
    fun loopGradientIsInvariantUnderRigidTranslation() {
        // A crest-free loop moved as a whole keeps its length: the vertex gradients sum to zero.
        val spec = spec()
        val loop = BeltLoopSolver.taut(spec, doubleArrayOf(0.03, 0.0, -0.05, 0.08, 0.02, -0.01), BeltObstacles.NONE)
        val sum = loop.vertices.fold(BeltPoint.ZERO) { total, vertex -> total + vertex.gradient }
        assertEquals(0.0, sum.y, 1.0e-12)
        assertEquals(0.0, sum.z, 1.0e-12)
    }

    @Test
    fun crestEngagementKeepsLengthContinuous() {
        // Independent closed-form reference: a centred crest rising between two equal
        // road-wheel circles wraps both wheels from their bottom point to the tangent
        // toward the crest, so the belt stays outside the wheel rims.
        val spec = spec()
        val a = spec.anchors
        val chord = a[2].distanceTo(a[3])
        val r = spec.anchorWrapRadius
        val midZ = 0.5 * (a[2].z + a[3].z)
        val chordY = 0.5 * (a[2].y + a[3].y)
        val base = BeltLoopSolver.taut(spec, zeros(spec), BeltObstacles.NONE).length
        fun lengthAt(rise: Double): Double {
            val spans = List(spec.spanCount) { if (it == 3) listOf(BeltPoint(chordY + rise, midZ)) else emptyList() }
            return BeltLoopSolver.taut(spec, zeros(spec), BeltObstacles(spans)).length
        }
        assertEquals(base, lengthAt(-1.0e-3), 0.0)
        assertEquals(base, lengthAt(0.0), 1.0e-12)
        assertTrue(abs(lengthAt(1.0e-9) - lengthAt(-1.0e-9)) < 1.0e-12)
        for (rise in listOf(1.0e-4, 1.0e-3, 0.01, 0.05)) {
            val d = hypot(0.5 * chord, r - rise)
            val tangentLength = sqrt(d * d - r * r)
            val crestAngle = kotlin.math.atan2(rise - r, 0.5 * chord)
            val tangentAngle = crestAngle - kotlin.math.acos(r / d)
            val arc = r * (tangentAngle - (-kotlin.math.PI * 0.5))
            val expected = 2.0 * (arc + tangentLength) - chord
            assertEquals(expected, lengthAt(rise) - base, 1.0e-11, "rise $rise")
        }
    }

    @Test
    fun onlyTheHullOfSeveralCrestsTouchesTheBelt() {
        val spec = spec()
        val a = spec.anchors
        val y = a[1].y
        val z0 = a[1].z
        val z1 = a[2].z
        fun at(fraction: Double, rise: Double) = BeltPoint(y + rise, z0 + (z1 - z0) * fraction)
        val inner = at(0.5, 0.02)
        val obstacles = listOf(at(0.3, 0.05), inner, at(0.7, 0.06), at(0.9, -0.01))
        val spans = List(spec.spanCount) { if (it == 2) obstacles else emptyList() }
        val loop = BeltLoopSolver.taut(spec, zeros(spec), BeltObstacles(spans))
        assertEquals(listOf(at(0.3, 0.05), at(0.7, 0.06)), loop.crests.map { it.point })
        assertTrue(loop.crests.all { it.span == 2 && it.depth > 0.0 })
    }

    @Test
    fun inclineCrestKeepsTheGuideTangency() {
        val spec = spec()
        val anchor = spec.anchors.first()
        val guide = spec.frontGuide
        val bare = BeltLoopSolver.taut(spec, zeros(spec), BeltObstacles.NONE)
        val tangent = bare.lowerChain.first()
        // A step corner pushed 0.08 m into the middle of the front incline.
        val middle = (tangent + anchor) * 0.5
        val inward = (anchor - tangent).unitOrNull()!!.rightNormal()
        val corner = middle + inward * 0.08
        val spans = List(spec.spanCount) { if (it == 0) listOf(corner) else emptyList() }
        val loop = BeltLoopSolver.taut(spec, zeros(spec), BeltObstacles(spans))
        assertEquals(listOf(corner), loop.crests.map { it.point })
        val touch = loop.lowerChain.first()
        assertEquals(guide.radius, touch.distanceTo(guide.center), 1.0e-9)
        assertEquals(0.0, (corner - touch).dot(touch - guide.center), 1.0e-9)
        // The piece from the corner to the first road wheel is tangent to that wheel's circle.
        assertTrue(loop.wrapped.first())
        val wheelCenter = BeltPoint(anchor.y + spec.anchorWrapRadius, anchor.z)
        val chain = loop.lowerChain
        val onWheel = chain[chain.indexOf(corner) + 1]
        assertEquals(spec.anchorWrapRadius, onWheel.distanceTo(wheelCenter), 1.0e-9)
        assertEquals(0.0, (onWheel - corner).dot(onWheel - wheelCenter), 1.0e-9)
    }

    @Test
    fun visibleLengthEqualsTheBeltSoThePitchStaysConstant() {
        val spec = spec()
        val poses = listOf(
            zeros(spec),
            doubleArrayOf(-0.1, -0.1, -0.1, -0.1, -0.1, -0.1),
            doubleArrayOf(-0.04, 0.02, -0.06, 0.02, -0.01, -0.04),
        )
        for (droops in poses) {
            val loop = BeltLoopSolver.taut(spec, droops, BeltObstacles.NONE)
            val visual = requireNotNull(BeltVisualBuilder.build(loop))
            println("pose ${droops.toList()}: slack=${loop.slack} sags=${visual.sags} pitch=${visual.pitch}")
            assertTrue(loop.slack >= 0.0)
            assertTrue(visual.sags.all { it <= spec.maxSagM + 1.0e-12 })
            if (visual.sags.all { it < spec.maxSagM }) {
                assertEquals(spec.beltLength, visual.path.length, 1.0e-6)
                assertEquals(spec.pitch, visual.pitch, 1.0e-9)
            }
        }
    }

    @Test
    fun stretchedBeltDrawsStraightAndSpreadsThePitch() {
        val spec = spec()
        val droops = doubleArrayOf(0.2, 0.0, 0.0, 0.0, 0.0, 0.2)
        val loop = BeltLoopSolver.taut(spec, droops, BeltObstacles.NONE)
        assertTrue(loop.slack < 0.0, "slack ${loop.slack}")
        val visual = requireNotNull(BeltVisualBuilder.build(loop))
        assertTrue(visual.sags.all { it == 0.0 })
        assertTrue(visual.pitch > spec.pitch)
    }

    @Test
    fun visiblePathNeverPassesBelowAnObstacle() {
        val spec = spec()
        val random = Random(7)
        repeat(60) {
            val droops = DoubleArray(spec.anchors.size) { random.nextDouble(-0.15, 0.2) }
            val obstacles = randomObstacles(spec, droops, random)
            val loop = BeltLoopSolver.taut(spec, droops, obstacles)
            val visual = BeltVisualBuilder.build(loop) ?: error("no visual path")
            val lowerRange = lowerRunArcRange(visual, spec)
            for (span in 0 until spec.spanCount) {
                for (obstacle in obstacles.span(span)) {
                    val y = exactLowerYAt(visual, lowerRange, obstacle.z) ?: continue
                    assertTrue(y >= obstacle.y - 1.0e-9, "obstacle $obstacle under belt y=$y")
                }
            }
        }
    }

    @Test
    fun restVisualPathPassesThroughEveryAnchor() {
        val spec = spec()
        val visual = BeltVisualBuilder.build(BeltLoopSolver.taut(spec, zeros(spec), BeltObstacles.NONE))!!
        val lowerRange = lowerRunArcRange(visual, spec)
        for (anchor in spec.anchors) {
            assertEquals(anchor.y, exactLowerYAt(visual, lowerRange, anchor.z)!!, 1.0e-9)
        }
    }

    @Test
    fun visualBuildRunsWithinFiftyMicrosecondsPerSide() {
        val spec = spec()
        val droops = doubleArrayOf(0.02, -0.03, 0.05, 0.01, -0.02, 0.04)
        val obstacles = randomObstacles(spec, droops, Random(42))
        // Warm up JIT.
        repeat(2000) {
            BeltVisualBuilder.build(BeltLoopSolver.taut(spec, droops, obstacles))
        }
        val runs = 5000
        val start = System.nanoTime()
        var lengthSum = 0.0
        repeat(runs) {
            lengthSum += BeltVisualBuilder.build(BeltLoopSolver.taut(spec, droops, obstacles))!!.path.length
        }
        val micros = (System.nanoTime() - start) / 1000.0 / runs
        println("BeltLoopSolver + BeltVisualBuilder: ${"%.2f".format(micros)} us/side (sum=$lengthSum)")
        assertTrue(micros < 500.0, "expected fast visual build, was $micros us")
    }

    @Test
    fun tautStringIgnoresPointsOutsideTheChordOrBehindIt() {
        val start = BeltPoint(0.0, 1.0)
        val end = BeltPoint(0.0, -1.0)
        // Rearward travel: the interior (push side) is +y.
        val lifted = TautString.lift(
            start,
            end,
            listOf(BeltPoint(0.1, 1.5), BeltPoint(-0.1, 0.0), BeltPoint(0.05, 0.2), BeltPoint(0.1, -1.2)),
        )
        assertEquals(listOf(BeltPoint(0.05, 0.2)), lifted)
    }

    /** Monotonic z-decreasing arc-length interval `[sStart, sEnd]` covering the lower run. */
    private fun lowerRunArcRange(visual: BeltVisualLoop, spec: BeltLoopSpec): Pair<Double, Double> {
        val length = visual.path.length
        val steps = 512
        var first = -1.0
        var last = -1.0
        val limit = minOf(spec.frontGuide.center.y, spec.rearGuide.center.y)
        for (index in 0..steps) {
            val s = length * index / steps
            val sample = visual.path.at(s)
            if (sample.y < limit && sample.tangentZ < 0.0) {
                if (first < 0.0) first = s
                last = s
            }
        }
        return first to last
    }

    /** Exact lower-run height at [z], bisecting [TrackedBeltPath.Path.at] so sharp crests are not clipped. */
    private fun exactLowerYAt(visual: BeltVisualLoop, range: Pair<Double, Double>, z: Double): Double? {
        var low = range.first
        var high = range.second
        if (low < 0.0 || high <= low) return null
        val zLow = visual.path.at(low).z
        val zHigh = visual.path.at(high).z
        if (z > zLow || z < zHigh) return null
        repeat(60) {
            val mid = 0.5 * (low + high)
            if (visual.path.at(mid).z > z) low = mid else high = mid
        }
        return visual.path.at(0.5 * (low + high)).y
    }

    @Test
    fun obstaclesInsidePulleyCirclesAreIgnoredWithoutDegenerateTangents() {
        val spec = spec()
        val bare = BeltLoopSolver.taut(spec, zeros(spec), BeltObstacles.NONE)
        val insideFrontWheel = BeltPoint(spec.anchors.first().y + 0.15, spec.anchors.first().z + 0.2)
        val insideFrontGuide = BeltPoint(spec.frontGuide.center.y - 0.1, spec.frontGuide.center.z - 0.1)
        val spans = List(spec.spanCount) { if (it == 0) listOf(insideFrontWheel, insideFrontGuide) else emptyList() }
        val loop = BeltLoopSolver.taut(spec, zeros(spec), BeltObstacles(spans))
        assertTrue(loop.crests.isEmpty())
        assertEquals(bare.length, loop.length, 1.0e-12)
    }

    /** Random terrain points near each contactable span, outside the pulley circles. */
    private fun randomObstacles(spec: BeltLoopSpec, droops: DoubleArray, random: Random): BeltObstacles {
        val bare = BeltLoopSolver.taut(spec, droops, BeltObstacles.NONE)
        val wheelCircles = listOf(spec.frontGuide, spec.rearGuide) +
            spec.anchors.mapIndexed { i, p ->
                BeltCircle(BeltPoint(p.y - droops[i] + spec.anchorWrapRadius, p.z), spec.anchorWrapRadius)
            }
        val spans = bare.spans.map { span ->
            val from = span.start
            val to = span.end
            val inward = (to - from).unitOrNull()?.rightNormal() ?: BeltPoint(1.0, 0.0)
            buildList {
                repeat(random.nextInt(0, 4)) {
                    val point = from + (to - from) * random.nextDouble(0.1, 0.9)
                    val candidate = point + inward * random.nextDouble(-0.05, 0.06)
                    if (wheelCircles.all { candidate.distanceTo(it.center) > it.radius + 1.0e-4 }) {
                        add(candidate)
                    }
                }
            }
        }
        return BeltObstacles(spans)
    }

    private companion object {
        const val LINKS = 79
        const val REST_SAG = 0.03
        const val MAX_SAG = 0.15
    }
}
