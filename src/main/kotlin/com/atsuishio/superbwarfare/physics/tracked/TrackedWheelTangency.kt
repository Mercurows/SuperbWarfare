package com.atsuishio.superbwarfare.physics.tracked

import net.minecraft.world.phys.Vec3

/** Intersection of the two actual material tangents around one circular wheel.
 * The wheel centre and both material orientations receive the capture reaction. */
internal object TrackedWheelTangency {
    data class Junction(val point: Vec3, private val radius: Double, private val first: Vec3, private val second: Vec3) {
        fun reaction(impulse: Vec3): Pair<Vec3, Vec3> {
            val denominator = 1 + first.dot(second)
            val common = radius * impulse.dot(first.add(second)) / (denominator * denominator)
            val base = impulse.scale(-radius / denominator)
            return first.cross(base.add(second.scale(common))) to second.cross(base.add(first.scale(common)))
        }
    }

    fun between(center: Vec3, radius: Double, firstNormal: Vec3, secondNormal: Vec3): Junction {
        val a = firstNormal.normalize(); val b = secondNormal.normalize()
        require(radius > 0 && 1 + a.dot(b) > 1e-4) { "Opposing tangents have no finite wheel capture" }
        return Junction(center.subtract(a.add(b).scale(radius / (1 + a.dot(b)))), radius, a, b)
    }
}
