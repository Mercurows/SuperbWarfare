package com.atsuishio.superbwarfare.physics.tracked

import net.minecraft.world.phys.Vec3
import kotlin.math.abs

/** Common cut through a real joined endpoint, independent of a zero half's
 * dormant orientation. Only opt-in native fixtures consume these derivatives. */
internal object TrackedJunctionPlane {
    data class Surface(val direction: Vec3, val length: Double)
    data class Normal(val direction: Vec3, val previous: TrackedTangentGeometry.CenterJacobian,
                      val next: TrackedTangentGeometry.CenterJacobian) {
        fun rate(previousAngular: Vec3, nextAngular: Vec3): Vec3 =
            previous.velocity(previousAngular).add(next.velocity(nextAngular))

        /** A normal's spin about itself has no geometric effect. Convert the
         * virtual plane-rotation torque to reactions on both physical surfaces. */
        fun reaction(torque: Vec3): Pair<Vec3, Vec3> {
            val normalImpulse = torque.cross(direction)
            return previous.reaction(normalImpulse) to next.reaction(normalImpulse)
        }
    }

    fun between(previous: Vec3, next: Vec3): Normal {
        fun valid(v: Vec3) = v.x.isFinite() && v.y.isFinite() && v.z.isFinite() && abs(v.lengthSqr() - 1) < 1e-4
        require(valid(previous) && valid(next)) { "unit installed surface directions required" }
        // Bullet's float rotation matrix supplies near-unit axes. Normalize at
        // this double-precision geometry boundary before differentiating spin.
        val a = previous.normalize(); val b = next.normalize()
        val sum = a.add(b)
        val length = sum.length()
        require(length > 1e-6) { "opposing surfaces have no finite common cut" }
        val normal = sum.scale(1 / length)
        val axes = listOf(Vec3(1.0, 0.0, 0.0), Vec3(0.0, 1.0, 0.0), Vec3(0.0, 0.0, 1.0))
        fun derivative(direction: Vec3) = axes.map { axis ->
            val rate = axis.cross(direction)
            rate.subtract(normal.scale(normal.dot(rate))).scale(1 / length)
        }.let { TrackedTangentGeometry.CenterJacobian(it[0], it[1], it[2]) }
        return Normal(normal, derivative(a), derivative(b))
    }

    /** The same two live neighbours define the cut for every coincident zero
     * half. End-of-run wraps need their own fixed animation boundary. */
    fun at(surfaces: List<Surface>, junction: Int): Normal {
        require(junction in 1 until surfaces.size)
        require(surfaces.all { it.length.isFinite() && it.length >= 0 })
        val previous = (junction - 1 downTo 0).firstOrNull { surfaces[it].length > 0 }
        val next = (junction until surfaces.size).firstOrNull { surfaces[it].length > 0 }
        require(previous != null && next != null) { "a dynamic join requires two live neighbouring surfaces" }
        return between(surfaces[previous].direction, surfaces[next].direction)
    }
}
