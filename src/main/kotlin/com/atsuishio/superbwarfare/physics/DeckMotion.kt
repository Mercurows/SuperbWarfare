package com.atsuishio.superbwarfare.physics

import net.minecraft.world.phys.Vec3

/**
 * Pure kinematic snapshot of a moving deck at the velocity-sampling point.
 *
 * The previous Bullet contact hooks lived in this file. They referenced the
 * removed Spark Core 1.x multibody events and are not part of M0. The velocity
 * blend and grip rules are retained because they are implementation-independent
 * and are covered by `DeckMotionTest`.
 *
 * MIGRATION-TODO(CORE-12): attach the equivalent native contact hooks when the
 * ship/deck runtime is reintroduced in B5.
 */
internal class DeckMotion(val center: Vec3, val velocity: Vec3, val omega: Vec3) {
    fun velocityAt(point: Vec3): Vec3 = velocity.add(omega.cross(point.subtract(center)))

    companion object {
        /**
         * A wet hull's ground material must not determine the grip on its deck.
         * The result never weakens a surface that already has higher grip.
         */
        fun grip(mu: Double, share: Double): Double =
            mu + (1.35 - mu).coerceAtLeast(0.0) * share
    }
}
