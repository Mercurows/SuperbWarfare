package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.compat.movingplatform.MovingPlatformCompat
import com.atsuishio.superbwarfare.physics.wheeled.ContactSum
import com.jme3.bullet.objects.PhysicsRigidBody
import com.simsilica.mathd.Vec3d
import net.minecraft.world.phys.Vec3

/** Rigid surface motion about the supporting body's centre of mass. */
internal class DeckMotion(val center: Vec3, val velocity: Vec3, val omega: Vec3) {
    fun velocityAt(point: Vec3): Vec3 = velocity.add(omega.cross(point.subtract(center)))

    companion object {
        /**
         * A wet hull's ground material must not determine the grip on its deck.
         * The result never weakens a surface that already has higher grip.
         */
        const val GRIP = 3.5

        fun isSupport(normalY: Float) = normalY >= 0.65f
        fun supportFriction(combined: Float) = maxOf(GRIP.toFloat(), combined)
    }
}

/** Gather load during collision processing, publish once for the next drive step. */
internal class VehicleDeckSupport {
    private val pending = ContactSum()
    private val solved = ContactSum()
    private val scratch = Vec3d()

    private fun Vec3d.snapshot() = Vec3(x, y, z)

    fun observe(impulse: Double, carrier: PhysicsRigidBody?) {
        if (impulse <= 0.0 || !impulse.isFinite()) return
        val deck = carrier?.let {
            DeckMotion(it.getPhysicsLocationDp(scratch).snapshot(), it.getLinearVelocityDp(scratch).snapshot(),
                it.getAngularVelocityDp(scratch).snapshot())
        }
        add(impulse, deck)
    }

    internal fun add(impulse: Double, deck: DeckMotion?) {
        pending.add(Vec3.ZERO, impulse, deck?.center ?: Vec3.ZERO, deck)
    }

    fun finishStep() = solved.take(pending)

    // Share the brake budget by normal load when only one axle has reached the deck.
    val parkingGrip: Double get() = if (solved.deckImpulseNs > 0.0)
        1.65 + (DeckMotion.GRIP - 1.65) * solved.deckImpulseNs / solved.impulseNs else 1.65

    internal fun velocityAt(point: Vec3): Vec3 = if (solved.deckImpulseNs > 0.0)
        solved.weightedVelocity(point).scale(1.0 / solved.impulseNs) else Vec3.ZERO

    fun relativeLinear(body: PhysicsRigidBody, result: Vec3d): Vec3d {
        MovingPlatformCompat.relativeLinear(body, result)
        if (solved.deckImpulseNs <= 0.0) return result
        val v = velocityAt(body.getPhysicsLocationDp(scratch).snapshot())
        return result.set(result.x - v.x, result.y - v.y, result.z - v.z)
    }

    fun relativeAngular(body: PhysicsRigidBody, result: Vec3d): Vec3d {
        MovingPlatformCompat.relativeAngular(body, result)
        if (solved.deckImpulseNs <= 0.0) return result
        val w = solved.omegaSum.scale(1.0 / solved.impulseNs)
        return result.set(result.x - w.x, result.y - w.y, result.z - w.z)
    }
}
