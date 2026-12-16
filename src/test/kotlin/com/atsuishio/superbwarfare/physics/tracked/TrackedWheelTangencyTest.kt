package com.atsuishio.superbwarfare.physics.tracked

import net.minecraft.world.phys.Vec3
import org.joml.Quaterniond
import org.joml.Vector3d
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class TrackedWheelTangencyTest {
    @Test fun actualTwoTangentIntersectionKeepsTheWheelRadiusAndReturnsBothOrientationReactions() {
        val center = Vec3(1.3, .8, -2.0)
        val a = Vec3(0.0, .97, -.2).normalize(); val b = Vec3(0.0, .98, .12).normalize()
        val radius = .58; val impulse = Vec3(3.0, 17.0, -9.0)
        val junction = TrackedWheelTangency.between(center, radius, a, b)
        for (normal in listOf(a, b)) assertEquals(radius, center.subtract(junction.point).dot(normal), 1e-12)
        val h = 1e-6; val gradients = junction.reaction(impulse)
        for (axis in listOf(Vec3(1.0, 0.0, 0.0), Vec3(0.0, 1.0, 0.0), Vec3(0.0, 0.0, 1.0))) {
            fun turn(v: Vec3, sign: Double): Vec3 = Quaterniond().rotationAxis(sign * h, axis.x, axis.y, axis.z)
                .transform(Vector3d(v.x, v.y, v.z)).let { Vec3(it.x, it.y, it.z) }
            for (first in listOf(true, false)) {
                fun moved(sign: Double) = TrackedWheelTangency.between(center, radius,
                    if (first) turn(a, sign) else a, if (first) b else turn(b, sign)).point
                val work = moved(1.0).subtract(moved(-1.0)).scale(1 / (2 * h)).dot(impulse)
                assertEquals(work, (if (first) gradients.first else gradients.second).dot(axis), 1e-7)
            }
        }
        assertTrue(gradients.first.add(gradients.second).distanceTo(junction.point.subtract(center).cross(impulse)) < 1e-12,
            "captured wheel plus material torques conserve angular momentum without static terrain reactions")
    }
}
