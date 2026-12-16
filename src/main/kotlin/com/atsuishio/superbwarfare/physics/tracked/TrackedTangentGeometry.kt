package com.atsuishio.superbwarfare.physics.tracked

import net.minecraft.world.phys.Vec3
import kotlin.math.*

/** Lower common tangents in the non-spinning chassis plane. */
internal object TrackedTangentGeometry {
    data class Circle(val center: Vec3, val radius: Double)
    data class Span(val start: Vec3, val end: Vec3) {
        val direction: Vec3 get() = end.subtract(start).normalize()
    }
    data class Layout(val spans: List<Span>, val junctions: List<Vec3>)

    private fun normal(a: Circle, b: Circle): Vec3 {
        val delta = b.center.subtract(a.center)
        val d = hypot(delta.y, delta.z)
        require(d > abs(a.radius - b.radius) + 1e-8) { "no lower common tangent" }
        val uy = delta.y / d; val uz = delta.z / d
        val k = (a.radius - b.radius) / d
        val c = sqrt(1 - k * k)
        val sign = if (uz >= 0) 1.0 else -1.0
        return Vec3(0.0, k * uy - c * uz * sign, k * uz + c * uy * sign)
    }

    fun tangent(a: Circle, b: Circle): Span {
        val n = normal(a, b)
        return Span(a.center.add(n.scale(a.radius)), b.center.add(n.scale(b.radius)))
    }

    /** Adjacent tangents share one junction below the wheel, without inserting a third plate. */
    fun lower(circles: List<Circle>): Layout {
        require(circles.size >= 4)
        val normals = circles.zipWithNext { a, b -> normal(a, b) }
        val junctions = (1 until circles.lastIndex).map { i ->
            // Intersection of two tangents to the same circle. Unlike a
            // line/line cross-product quotient this stays conditioned when
            // suspension travel makes the adjacent tangents nearly collinear.
            val offset = requireNotNull(intersectionOffset(normals[i - 1], normals[i], circles[i].radius, 1e-10)) {
                "opposing wheel tangents have no finite junction"
            }
            circles[i].center.add(offset)
        }
        val pins = listOf(circles.first().center.add(normals.first().scale(circles.first().radius))) +
            junctions + circles.last().center.add(normals.last().scale(circles.last().radius))
        return Layout(pins.zipWithNext { a, b -> Span(a, b) }, junctions)
    }

    /** Offset from the circle centre to the intersection of two lines tangent at the given unit normals. */
    fun intersectionOffset(first: Vec3, second: Vec3, radius: Double, minimumDenominator: Double): Vec3? {
        val denominator = 1.0 + first.dot(second)
        return if (denominator > minimumDenominator) first.add(second).scale(radius / denominator) else null
    }

    /** Analytic directional derivative with fixed radii, in the non-spinning chassis plane. */
    fun junctionRates(circles: List<Circle>, centerRates: List<Vec3>): List<Vec3> {
        require(circles.size >= 4 && centerRates.size == circles.size)
        val normals = circles.zipWithNext { a, b -> normal(a, b) }
        val rates = normalRates(circles, centerRates)
        return (1 until circles.lastIndex).map { i ->
            val a = normals[i - 1]; val b = normals[i]
            val da = rates[i - 1]; val db = rates[i]
            val denominator = 1 + a.dot(b)
            require(denominator > 1e-10) { "opposing wheel tangents have no finite junction" }
            val denominatorRate = da.dot(b) + a.dot(db)
            centerRates[i].add(da.add(db).scale(circles[i].radius / denominator))
                .subtract(a.add(b).scale(circles[i].radius * denominatorRate / (denominator * denominator)))
        }
    }

    private fun normalRates(circles: List<Circle>, centerRates: List<Vec3>): List<Vec3> =
        (0 until circles.lastIndex).map { i ->
            val delta = circles[i + 1].center.subtract(circles[i].center)
            val rate = centerRates[i + 1].subtract(centerRates[i])
            val d = hypot(delta.y, delta.z)
            val u = Vec3(0.0, delta.y / d, delta.z / d)
            val dRate = u.dot(rate)
            val uRate = Vec3(0.0, rate.y, rate.z).subtract(u.scale(dRate)).scale(1 / d)
            val k = (circles[i].radius - circles[i + 1].radius) / d
            val kRate = -k * dRate / d
            val c = sqrt(1 - k * k)
            val cRate = -k * kRate / c
            val sign = if (delta.z >= 0) 1.0 else -1.0
            fun turn(v: Vec3) = Vec3(0.0, -v.z * sign, v.y * sign)
            u.scale(kRate).add(uRate.scale(k)).add(turn(u).scale(cRate)).add(turn(uRate).scale(c))
        }

    /** All real pins, including the guide tangent endpoints used by a single
     * front/rear incline. Only the opt-in mechanism consumes these new rows. */
    fun pinRates(circles: List<Circle>, centerRates: List<Vec3>): List<Vec3> {
        require(circles.size >= 4 && centerRates.size == circles.size)
        val normals = normalRates(circles, centerRates)
        return listOf(centerRates.first().add(normals.first().scale(circles.first().radius))) +
            junctionRates(circles, centerRates) +
            centerRates.last().add(normals.last().scale(circles.last().radius))
    }

    /** Columns of d(junction)/d(wheel centre). These transmit the paired reaction to every participant. */
    data class CenterJacobian(val x: Vec3, val y: Vec3, val z: Vec3) {
        fun velocity(rate: Vec3): Vec3 = x.scale(rate.x).add(y.scale(rate.y)).add(z.scale(rate.z))
        fun reaction(impulse: Vec3): Vec3 = Vec3(x.dot(impulse), y.dot(impulse), z.dot(impulse))
    }

    fun junctionJacobians(circles: List<Circle>): List<List<CenterJacobian>> {
        val zero = List(circles.size) { Vec3.ZERO }
        val columns = circles.indices.map { wheel ->
            listOf(Vec3(1.0, 0.0, 0.0), Vec3(0.0, 1.0, 0.0), Vec3(0.0, 0.0, 1.0)).map { axis ->
                junctionRates(circles, zero.mapIndexed { i, v -> if (i == wheel) axis else v })
            }
        }
        return (1 until circles.lastIndex).map { junction ->
            columns.map { CenterJacobian(it[0][junction - 1], it[1][junction - 1], it[2][junction - 1]) }
        }
    }

    fun pinJacobians(circles: List<Circle>): List<List<CenterJacobian>> {
        val zero = List(circles.size) { Vec3.ZERO }
        val columns = circles.indices.map { wheel ->
            listOf(Vec3(1.0, 0.0, 0.0), Vec3(0.0, 1.0, 0.0), Vec3(0.0, 0.0, 1.0)).map { axis ->
                pinRates(circles, zero.mapIndexed { i, v -> if (i == wheel) axis else v })
            }
        }
        return circles.indices.map { pin -> columns.map { CenterJacobian(it[0][pin], it[1][pin], it[2][pin]) } }
    }
}
