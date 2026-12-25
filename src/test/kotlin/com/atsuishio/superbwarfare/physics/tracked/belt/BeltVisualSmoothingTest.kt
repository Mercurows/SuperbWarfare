package com.atsuishio.superbwarfare.physics.tracked.belt

import kotlin.math.abs
import kotlin.math.hypot
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class BeltVisualSmoothingTest {
    private val spec = BeltLoopSpec(
        frontGuide = BeltCircle(BeltPoint(.55, 1.8), .27),
        rearGuide = BeltCircle(BeltPoint(.55, -1.8), .27),
        anchors = listOf(BeltPoint(0.0, .8), BeltPoint(0.0, -.8)),
        anchorWrapRadius = .32, supports = emptyList(), linkCount = 48,
        restSagM = 0.0, maxSagM = 0.0,
    )

    private fun solve(vararg crests: BeltPoint) = BeltLoopSolver.taut(spec, DoubleArray(2),
        BeltObstacles(listOf(emptyList(), crests.toList(), emptyList())))

    @Test fun raisedEndWheelAtStepNeverAddsAFullRevolution() {
        val three = BeltLoopSpec(spec.frontGuide, spec.rearGuide,
            listOf(spec.anchors.first(), BeltPoint(0.0, 0.0), spec.anchors.last()),
            spec.anchorWrapRadius, emptyList(), 48, 0.0, 0.0)
        // At 14 cm lift the old final pass left a 358 degree arc on the first wheel.
        for (front in listOf(true, false)) {
            val crest = BeltPoint(.58, if (front) .40 else -.40)
            val obstacles = BeltObstacles(List(three.spanCount) {
                if (it == (if (front) 1 else 2)) listOf(crest) else emptyList()
            })
            for (cm in 0..40) {
                val droops = DoubleArray(3)
                droops[if (front) 0 else 2] = -cm * .01
                val loop = BeltLoopSolver.taut(three, droops, obstacles)
                for (i in loop.wrapped.indices) {
                    val entry = loop.spans[i].end
                    val exit = loop.spans[i + 1].start
                    if (loop.wrapped[i]) {
                        val pulley = loop.pulleys[i + 1]
                        val arc = BeltLoopSolver.clockwiseSweep(BeltCircle(pulley.center, pulley.radius), entry, exit)
                        assertTrue(arc <= Math.PI, "front=$front lift=$cm wheel=$i arc=$arc")
                    } else assertEquals(entry, exit)
                }
                val path = BeltVisualBuilder.build(loop)!!.path
                assertTrue(path.length <= loop.length + 1e-8)
                assertTrue(loop.length < three.restTautLength + 1.0)
            }
        }
    }

    @Test fun stairEdgeSpreadsHeadingChangeAcrossSeveralShoes() {
        val loop = BeltVisualBuilder.build(solve(BeltPoint(.26, .04), BeltPoint(.26, -.04)))!!
        val path = loop.path
        val pitch = loop.pitch
        var oldPeak = 0.0
        var peak = 0.0
        for (i in 0..2000) {
            val s = path.length * i / 2000
            val p = path.at(s)
            if (abs(p.z) > .45 || p.y > .5) continue
            val shoe = path.plateAt(s, pitch)
            assertTrue(hypot(shoe.y - p.y, shoe.z - p.z) <= .075001)
            val a = path.at(s - pitch)
            val b = path.at(s + pitch)
            val dot = ((p.y - a.y) * (b.y - p.y) + (p.z - a.z) * (b.z - p.z)) /
                (hypot(p.y - a.y, p.z - a.z) * hypot(b.y - p.y, b.z - p.z))
            oldPeak = maxOf(oldPeak, 1 - dot)
            val left = path.plateAt(s - pitch / 2, pitch)
            val right = path.plateAt(s + pitch / 2, pitch)
            peak = maxOf(peak, 1 - left.tangentY * right.tangentY - left.tangentZ * right.tangentZ)
        }
        assertTrue(peak < oldPeak * .55, "peak=$peak old=$oldPeak")
    }

    @Test fun roundedCrestKeepsPhysicalCornerAndLimitsVisualInset() {
        val crest = BeltPoint(.29, 0.0)
        val taut = solve(crest)
        val path = BeltVisualBuilder.build(taut)!!.path
        assertEquals(crest, taut.crests.single().point)
        var peak = Double.NEGATIVE_INFINITY
        var previous = path.at(0.0)
        for (i in 1..8000) {
            val p = path.at(i * path.length / 8000)
            if (abs(p.z) < .5 && p.y < .5) {
                peak = maxOf(peak, p.y)
                assertTrue(p.tangentY * previous.tangentY + p.tangentZ * previous.tangentZ > .9999)
                assertTrue(hypot(p.y - previous.y, p.z - previous.z) <= path.length / 8000 + 1e-8)
            }
            previous = p
        }
        assertTrue(crest.y - peak in .01.. .05001, "peak=$peak")
    }

    @Test fun closelySpacedCornersKeepPlateHeadingsContinuousAcrossTheLoop() {
        val loop = BeltVisualBuilder.build(solve(BeltPoint(.26, .04), BeltPoint(.26, -.04)))!!
        val path = loop.path
        var previous = path.plateAt(0.0, loop.pitch)
        for (i in 1..4000) {
            val p = path.plateAt(path.length * i / 4000, loop.pitch)
            assertEquals(1.0, hypot(p.tangentY, p.tangentZ), 1e-8)
            assertTrue(p.tangentY * previous.tangentY + p.tangentZ * previous.tangentZ > .999)
            previous = p
        }
    }

    @Test fun flatLowerRunRetainsItsPositionAndLength() {
        val flat = solve()
        val visual = BeltVisualBuilder.build(flat)!!
        assertEquals(flat.length, visual.path.length, 1e-7)
        val sample = (0..1000).map { visual.path.plateAt(it * visual.path.length / 1000, visual.pitch) }
            .first { abs(it.z) < .3 && it.y < .1 }
        assertEquals(0.0, sample.y, 1e-8)
        assertEquals(-1.0, sample.tangentZ, 1e-8)
    }
}
