package com.atsuishio.superbwarfare.physics.tracked

import net.minecraft.world.phys.Vec3
import org.joml.Quaterniond
import org.joml.Vector3d
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class TrackedTangentKinematicsTest {
    private val origin = Vec3(13.0, 7.0, -4.0)
    private val rotation = Quaterniond().rotateXYZ(.13, -.4, .21)
    private val axes = listOf(Vec3(1.0, 0.0, 0.0), Vec3(0.0, 1.0, 0.0), Vec3(0.0, 0.0, 1.0))
    private val wheels = listOf(.2, -.1, .13, -.04, .3).mapIndexed { i, y ->
        val p = rotation.transform(Vector3d(.9, y, i * 1.1 - 2.2))
        TrackedTangentGeometry.Circle(origin.add(p.x, p.y, p.z), .55 + i * .01)
    }

    @Test fun worldJacobianMatchesIndependentChassisRotationAndEachWheelTranslation() {
        val evaluated = TrackedTangentKinematics.evaluate(origin, rotation, wheels)
        val h = 1e-5
        for (axis in axes) {
            for (wheel in wheels.indices) {
                fun shifted(sign: Double) = wheels.mapIndexed { i, c ->
                    if (i == wheel) c.copy(center = c.center.add(axis.scale(sign * h))) else c
                }
                val plus = TrackedTangentKinematics.evaluate(origin, rotation, shifted(1.0))
                val minus = TrackedTangentKinematics.evaluate(origin, rotation, shifted(-1.0))
                for (j in evaluated.indices) {
                    val numeric = plus[j].point.subtract(minus[j].point).scale(1 / (2 * h))
                    assertTrue(numeric.distanceTo(evaluated[j].wheels[wheel].linear.velocity(axis)) < 5e-9)
                }
            }
            fun turned(sign: Double) = Quaterniond().rotationAxis(sign * h, axis.x, axis.y, axis.z).mul(rotation)
            val plus = TrackedTangentKinematics.evaluate(origin, turned(1.0), wheels)
            val minus = TrackedTangentKinematics.evaluate(origin, turned(-1.0), wheels)
            val movedPlus = TrackedTangentKinematics.evaluate(origin.add(axis.scale(h)), rotation, wheels)
            val movedMinus = TrackedTangentKinematics.evaluate(origin.subtract(axis.scale(h)), rotation, wheels)
            for (j in evaluated.indices) {
                val numeric = plus[j].point.subtract(minus[j].point).scale(1 / (2 * h))
                assertTrue(numeric.distanceTo(evaluated[j].chassis.angular.velocity(axis)) < 5e-9,
                    "frame rotation participates even with fixed world wheel centres")
                val numericLinear = movedPlus[j].point.subtract(movedMinus[j].point).scale(1 / (2 * h))
                assertTrue(numericLinear.distanceTo(evaluated[j].chassis.linear.velocity(axis)) < 5e-9)
            }
        }
    }

    @Test fun rigidAssemblyMotionAndItsReactionConserveLinearAngularMomentumAndVirtualWork() {
        val velocity = Vec3(.3, -.1, .2)
        val omega = Vec3(.07, -.04, .11)
        val impulse = Vec3(3.0, 17.0, -9.0)
        val rates = wheels.map { velocity.add(omega.cross(it.center.subtract(origin))) }
        val evaluated = TrackedTangentKinematics.evaluate(origin, rotation, wheels)
        for (junction in evaluated) {
            val actual = junction.wheels.indices.fold(junction.chassis.velocity(velocity, omega)) { sum, i ->
                sum.add(junction.wheels[i].velocity(rates[i], Vec3.ZERO))
            }
            assertTrue(actual.distanceTo(velocity.add(omega.cross(junction.point.subtract(origin)))) < 1e-12)
            val chassis = junction.chassis.reaction(impulse)
            val wheelReactions = junction.wheels.map { it.reaction(impulse) }
            val momentum = wheelReactions.fold(chassis.first) { sum, reaction -> sum.add(reaction.first) }
            val angular = wheelReactions.indices.fold(chassis.second) { sum, i ->
                sum.add(wheels[i].center.subtract(origin).cross(wheelReactions[i].first)).add(wheelReactions[i].second)
            }
            assertTrue(momentum.distanceTo(impulse) < 1e-12)
            assertTrue(angular.distanceTo(junction.point.subtract(origin).cross(impulse)) < 1e-11)
            val work = chassis.first.dot(velocity) + chassis.second.dot(omega) +
                wheelReactions.indices.sumOf { wheelReactions[it].first.dot(rates[it]) }
            assertEquals(impulse.dot(actual), work, 1e-12)
        }
    }

    @Test fun guidePinsAndEveryRoadJoinDifferentiateAllWheelCentresAndTheChassisFrame() {
        val evaluated = TrackedTangentKinematics.evaluatePins(origin, rotation, wheels)
        val road = TrackedTangentKinematics.evaluate(origin, rotation, wheels)
        assertEquals(wheels.size, evaluated.size)
        road.indices.forEach { assertEquals(road[it], evaluated[it + 1]) }
        val h = 1e-5
        for (axis in axes) for (body in -2 until wheels.size) {
            fun value(sign: Double): List<TrackedTangentKinematics.Junction> {
                val q = if (body == -1) Quaterniond().rotationAxis(sign * h, axis.x, axis.y, axis.z).mul(rotation) else rotation
                val o = if (body == -2) origin.add(axis.scale(sign * h)) else origin
                val c = wheels.mapIndexed { i, wheel -> if (i == body) wheel.copy(center = wheel.center.add(axis.scale(sign * h))) else wheel }
                return TrackedTangentKinematics.evaluatePins(o, q, c)
            }
            val positive = value(1.0); val negative = value(-1.0)
            for (pin in evaluated.indices) {
                val numeric = positive[pin].point.subtract(negative[pin].point).scale(1 / (2 * h))
                val row = when (body) {
                    -2 -> evaluated[pin].chassis.linear
                    -1 -> evaluated[pin].chassis.angular
                    else -> evaluated[pin].wheels[body].linear
                }
                assertTrue(numeric.distanceTo(row.velocity(axis)) < 5e-9, "guide/road pin $pin body $body")
            }
        }
    }

    @Test fun aRealSupportedCornerUsesBothWheelTangentsAndReturnsTheirActualDerivatives() {
        val q = Quaterniond()
        val circles = listOf(TrackedTangentGeometry.Circle(Vec3(0.0, .8, -2.0), .4),
            TrackedTangentGeometry.Circle(Vec3(0.0, .6, -1.0), .55),
            TrackedTangentGeometry.Circle(Vec3(0.0, .6, 1.0), .55),
            TrackedTangentGeometry.Circle(Vec3(0.0, .8, 2.0), .4))
        val corner = Vec3(0.0, .18, -.3)
        val pins = TrackedTangentKinematics.evaluateSupportedPins(Vec3.ZERO, q, circles, mapOf(1 to corner))
        for (wheel in 1..2) {
            val delta = corner.subtract(pins[wheel].point)
            val u = circles[wheel].center.subtract(pins[wheel].point).dot(delta) / delta.lengthSqr()
            val closest = pins[wheel].point.add(delta.scale(u))
            assertEquals(circles[wheel].radius, closest.distanceTo(circles[wheel].center), 1e-10)
        }
        val h = 1e-5
        for (wheel in circles.indices) for (axis in axes) {
            fun moved(sign: Double) = TrackedTangentKinematics.evaluateSupportedPins(Vec3.ZERO, q,
                circles.mapIndexed { i, c -> if (i == wheel) c.copy(center = c.center.add(axis.scale(sign * h))) else c }, mapOf(1 to corner))
            val plus = moved(1.0); val minus = moved(-1.0)
            for (pin in pins.indices) assertTrue(plus[pin].point.subtract(minus[pin].point).scale(1 / (2 * h))
                .distanceTo(pins[pin].wheels[wheel].linear.velocity(axis)) < 5e-9)
        }
        assertEquals(pins.size, circles.size, "terrain nodes do not add material bodies")
    }
}
