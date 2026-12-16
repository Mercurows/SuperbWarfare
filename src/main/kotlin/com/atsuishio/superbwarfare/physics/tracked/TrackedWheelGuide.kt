package com.atsuishio.superbwarfare.physics.tracked

import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Vector3f
import kotlin.math.abs
import kotlin.math.sign

/** Centre-guide rows. Only lateral drift and excessive separation are opposed;
 * circulation, wheel spin and suspension travel remain physical freedoms.
 * Each row applies its two impulses at the same world point, conserving momentum.
 */
internal object TrackedWheelGuide {
    const val LATERAL_CLEARANCE_M = 0.006f
    const val LIFT_CLEARANCE_M = 0.020f

    fun constrain(link: PhysicsRigidBody, wheel: PhysicsRigidBody, axle: Vector3f,
                  radial: Vector3f, seatM: Float, dt: Float, retainRadially: Boolean = true,
                  constrainLaterally: Boolean = true) {
        if (dt <= 0f || radial.lengthSquared() < 1e-8f) return
        val linkCenter = link.getPhysicsLocation(null)
        val wheelCenter = wheel.getPhysicsLocation(null)
        val lateral = linkCenter.subtract(wheelCenter).dot(axle)
        val normal = radial.normalize()
        val point = wheelCenter.add(normal.mult(seatM))
        val lateralError = (abs(lateral) - LATERAL_CLEARANCE_M).coerceAtLeast(0f) * sign(lateral)
        // A guide tooth constrains the shoe's lateral translation. Applying this
        // row on the wheel rim instead adds a roll lever to the shoe and can
        // rotate it instead of bringing its centre back between the wheel discs.
        val lateralRate = velocity(link, Vector3f()).subtract(
            velocity(wheel, linkCenter.subtract(wheelCenter))).dot(axle)
        if (constrainLaterally && (lateralError != 0f || abs(lateral + lateralRate * dt) > LATERAL_CLEARANCE_M))
            row(link, wheel, linkCenter, axle, lateralError, dt, 200_000f)
        val lift = radial.length() - seatM - LIFT_CLEARANCE_M
        if (retainRadially && lift > 0f) row(link, wheel, point, normal, lift, dt, 120_000f, pullOnly = true)
    }

    private fun velocity(body: PhysicsRigidBody, offset: Vector3f): Vector3f =
        if (body.isStatic) Vector3f() else body.getLinearVelocity(null)
            .add(body.getAngularVelocity(null).cross(offset))

    private fun inverseMass(body: PhysicsRigidBody, offset: Vector3f, axis: Vector3f): Float =
        if (!body.isDynamic) 0f else 1f / body.mass + axis.dot(
            body.getInverseInertiaWorld(null).mult(offset.cross(axis), Vector3f()).cross(offset))

    private fun row(a: PhysicsRigidBody, b: PhysicsRigidBody, point: Vector3f, axis: Vector3f,
                    error: Float, dt: Float, maxForce: Float, pullOnly: Boolean = false) {
        val ra = point.subtract(a.getPhysicsLocation(null))
        val rb = point.subtract(b.getPhysicsLocation(null))
        val inverse = inverseMass(a, ra, axis) + inverseMass(b, rb, axis)
        if (inverse <= 0f) return
        val rate = velocity(a, ra).subtract(velocity(b, rb)).dot(axis)
        val bias = (0.25f * error / dt).coerceIn(-1.5f, 1.5f)
        var impulse = (-(rate + bias) / inverse).coerceIn(-maxForce * dt, maxForce * dt)
        if (pullOnly) impulse = impulse.coerceAtMost(0f)
        val value = axis.mult(impulse)
        a.applyImpulse(value, ra)
        if (b.isDynamic) b.applyImpulse(value.negate(), rb)
    }
}
