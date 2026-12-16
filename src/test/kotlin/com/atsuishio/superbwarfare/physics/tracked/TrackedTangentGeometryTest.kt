package com.atsuishio.superbwarfare.physics.tracked

import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class TrackedTangentGeometryTest {
    @Test fun unequalRadiiAndWheelTravelProduceACommonTangentNotTwoRadialFeet() {
        val a = TrackedTangentGeometry.Circle(Vec3(0.0, .2, -1.0), .58)
        val b = TrackedTangentGeometry.Circle(Vec3(0.0, .45, .3), .61)
        val span = TrackedTangentGeometry.tangent(a, b)
        for ((circle, pin) in listOf(a to span.start, b to span.end)) {
            assertEquals(circle.radius, pin.distanceTo(circle.center), 1e-9)
            assertEquals(0.0, pin.subtract(circle.center).dot(span.direction), 1e-9)
            assertTrue(pin.y < circle.center.y)
        }
        assertTrue(kotlin.math.abs(span.start.z - a.center.z) > .01)
    }

    @Test fun everyWheelJunctionLiesOnBothAdjacentTangentLines() {
        val circles = listOf(.4 to -3.0, 0.0 to -1.8, .15 to -.6, -.1 to .6, 0.0 to 1.8, .4 to 3.0)
            .map { (y, z) -> TrackedTangentGeometry.Circle(Vec3(0.0, y, z), .58) }
        val layout = TrackedTangentGeometry.lower(circles)
        for ((i, span) in layout.spans.withIndex()) {
            val tangent = TrackedTangentGeometry.tangent(circles[i], circles[i + 1])
            assertTrue(span.direction.dot(tangent.direction) > 1 - 1e-9)
            for (point in listOf(span.start, span.end))
                assertTrue(point.subtract(tangent.start).cross(tangent.direction).length() < 1e-9)
        }
        for ((a, b) in layout.spans.zipWithNext()) assertEquals(a.end, b.start)
    }

    @Test fun almostCollinearTangentsKeepTheExactSharedCircleJunctionWithoutABranchJump() {
        val radius = .58
        for (height in listOf(-1e-5, -1e-8, -1e-11, 0.0, 1e-11, 1e-8, 1e-5)) {
            val circles = listOf(-2.0, -1.0, 0.0, 1.0, 2.0).mapIndexed { i, z ->
                TrackedTangentGeometry.Circle(Vec3(0.0, if (i == 2) height else 0.0, z), radius)
            }
            val layout = TrackedTangentGeometry.lower(circles)
            for ((j, point) in layout.junctions.withIndex()) {
                val i = j + 1
                for (edge in listOf(i - 1, i)) {
                    val tangent = TrackedTangentGeometry.tangent(circles[edge], circles[edge + 1])
                    assertTrue(point.subtract(tangent.start).cross(tangent.direction).length() < 1e-12,
                        "junction must lie on both actual tangent lines at height=$height")
                }
                assertTrue(point.distanceTo(Vec3(0.0, -radius, circles[i].center.z)) < 2 * kotlin.math.abs(height) + 1e-12)
            }
        }
    }

    @Test fun movingJunctionDerivativesMatchEveryParticipatingWheelInBothOrders() {
        val circles = listOf(-2.5 to .2, -1.3 to -.1, -.2 to .15, .9 to .05, 2.1 to .4)
            .mapIndexed { i, (z, y) -> TrackedTangentGeometry.Circle(Vec3(.9, y, z), .52 + i * .015) }
        for (order in listOf(circles, circles.reversed())) {
            val jacobians = TrackedTangentGeometry.junctionJacobians(order)
            val h = 1e-5
            for (wheel in order.indices) for (axis in listOf(Vec3(1.0, 0.0, 0.0), Vec3(0.0, 1.0, 0.0), Vec3(0.0, 0.0, 1.0))) {
                fun shift(sign: Double) = order.mapIndexed { i, c ->
                    if (i == wheel) c.copy(center = c.center.add(axis.scale(sign * h))) else c
                }
                val plus = TrackedTangentGeometry.lower(shift(1.0)).junctions
                val minus = TrackedTangentGeometry.lower(shift(-1.0)).junctions
                for (j in jacobians.indices) {
                    val numeric = plus[j].subtract(minus[j]).scale(1 / (2 * h))
                    assertTrue(numeric.distanceTo(jacobians[j][wheel].velocity(axis)) < 2e-9,
                        "junction=$j wheel=$wheel axis=$axis numeric=$numeric analytic=${jacobians[j][wheel]}")
                }
            }
        }
    }

    @Test fun tangentReactionDistributesVirtualWorkToAllThreeWheelsWithoutInventingMomentum() {
        val circles = listOf(.1, -.08, .17, 0.0, .2).mapIndexed { i, y ->
            TrackedTangentGeometry.Circle(Vec3(0.0, y, i * 1.1), .58)
        }
        val rates = circles.indices.map { Vec3(.1 * it, .03 * (it - 2), -.07 * it) }
        val impulse = Vec3(3.0, 17.0, -9.0)
        val jacobians = TrackedTangentGeometry.junctionJacobians(circles)
        val direct = TrackedTangentGeometry.junctionRates(circles, rates)
        for ((j, row) in jacobians.withIndex()) {
            val velocity = row.indices.fold(Vec3.ZERO) { sum, wheel -> sum.add(row[wheel].velocity(rates[wheel])) }
            assertTrue(velocity.distanceTo(direct[j]) < 1e-12)
            val reactions = row.map { it.reaction(impulse) }
            assertEquals(impulse.dot(velocity), reactions.indices.sumOf { reactions[it].dot(rates[it]) }, 1e-12)
            assertTrue(reactions.fold(Vec3.ZERO, Vec3::add).distanceTo(impulse) < 1e-12)
            assertTrue(reactions[j].length() > 1e-3 && reactions[j + 2].length() > 1e-3,
                "neighbouring wheel motion participates in the shared tangent junction")
            for (i in circles.indices.filter { it !in j..j + 2 }) assertEquals(Vec3.ZERO, reactions[i])
        }
    }
}
