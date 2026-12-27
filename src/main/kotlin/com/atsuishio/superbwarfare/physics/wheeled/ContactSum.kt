package com.atsuishio.superbwarfare.physics.wheeled

import com.atsuishio.superbwarfare.physics.DeckMotion
import net.minecraft.world.phys.Vec3

/**
 * Accumulates surface twists at a common nearby origin, so a spinning deck can
 * be evaluated at either the tyre row or chassis centre. Static contacts count
 * in the divisor.
 *
 * Extracted from the removed `WheeledTreeRuntime` so the pure deck kinematics
 * (and `DeckMotionTest`) survive the M0 runtime deletion unchanged.
 */
internal class ContactSum {
    var impulseNs = 0.0
    var deckImpulseNs = 0.0
    var normalX = 0.0
    var normalY = 0.0
    var normalZ = 0.0
    var origin: Vec3? = null
    var velocitySum = Vec3.ZERO
    var omegaSum = Vec3.ZERO

    fun add(normal: Vec3, impulse: Double, point: Vec3, deck: DeckMotion?) {
        impulseNs += impulse
        normalX += normal.x * impulse
        normalY += normal.y * impulse
        normalZ += normal.z * impulse
        if (deck != null) {
            deckImpulseNs += impulse
            val reference = origin ?: point.also { origin = it }
            velocitySum = velocitySum.add(deck.velocityAt(reference).scale(impulse))
            omegaSum = omegaSum.add(deck.omega.scale(impulse))
        }
    }

    fun take(other: ContactSum) {
        deckImpulseNs = other.deckImpulseNs
        impulseNs = other.impulseNs
        normalX = other.normalX
        normalY = other.normalY
        normalZ = other.normalZ
        origin = other.origin
        velocitySum = other.velocitySum
        omegaSum = other.omegaSum
        other.clear()
    }

    fun clear() {
        deckImpulseNs = 0.0
        impulseNs = 0.0
        normalX = 0.0
        normalY = 0.0
        normalZ = 0.0
        origin = null
        velocitySum = Vec3.ZERO
        omegaSum = Vec3.ZERO
    }

    fun normal(): Vec3? {
        if (impulseNs <= 0.0) return null
        val sum = Vec3(normalX, normalY, normalZ)
        return if (sum.lengthSqr() > 1.0e-12) sum.normalize() else null
    }

    fun weightedVelocity(point: Vec3): Vec3 {
        val reference = origin ?: return Vec3.ZERO
        return velocitySum.add(omegaSum.cross(point.subtract(reference)))
    }
}
