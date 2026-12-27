package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.data.gun.FireActionInfo
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Quaternion
import com.jme3.math.Vector3f
import com.simsilica.mathd.Vec3d
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import kotlin.math.PI
import kotlin.math.min

internal class VehicleGrip(
    private val tuning: FireActionInfo.Physics,
    private val localAnchor: Vec3,
    private val rotation: Quaternionf?,
    initial: Vec3,
) {
    @Volatile var target = initial
    private var cursor = initial
    private val frequency = 2 * PI * tuning.frequencyHz
    private val damping = 2 * tuning.dampingRatio * frequency
    private val location = Vec3d()
    private val orientation = Quaternion()
    private val scratch = Vector3f()

    fun pullAcceleration(error: Vec3, velocity: Vec3, linear: Vec3, angular: Vec3, arm: Vec3): Vec3 {
        val speed = linear.add(angular.cross(arm))
        val acceleration = error.scale(frequency * frequency).add(velocity.subtract(speed).scale(damping))
            .limited(tuning.maxAcceleration)
        if (linear.lengthSqr() < tuning.maxSpeed * tuning.maxSpeed || acceleration.dot(linear) <= 0) return acceleration
        return acceleration.subtract(linear.scale(acceleration.dot(linear) / linear.lengthSqr()))
    }

    fun rotationCorrection(q: Quaternionf, angular: Vec3): Vec3? {
        val desired = rotation ?: return null
        val delta = Quaternionf(desired).mul(q.conjugate(Quaternionf()))
        if (delta.w < 0f) delta.mul(-1f)
        val axis = Vec3(delta.x.toDouble(), delta.y.toDouble(), delta.z.toDouble())
        return axis.scale(2 * frequency * frequency).subtract(angular.scale(damping)).limited(25.0)
    }

    fun step(hull: PhysicsRigidBody, mass: Double, dt: Double) {
        val goal = target
        val velocity = goal.subtract(cursor).scale(20.0).limited(tuning.maxSpeed)
        cursor = cursor.add(velocity.scale(dt))
        hull.getPhysicsLocationDp(location)
        val q = hull.getPhysicsRotation(orientation).joml().normalize()
        val arm = q.rotate(localAnchor)
        val error = cursor.subtract(location.x, location.y, location.z).subtract(arm)
        val linear = hull.getLinearVelocity(scratch).minecraft()
        val angular = hull.getAngularVelocity(scratch).minecraft()
        val pull = pullAcceleration(error, velocity, linear, angular, arm).scale(mass)
        val lift = hull.getGravity(scratch).minecraft().scale(-mass * tuning.gravityCompensation)
        val scale = min(1.0, tuning.maxForce / (pull.length() + lift.length()).coerceAtLeast(1e-6))
        if (!pull.finite() || !lift.finite() || !arm.finite()) return
        hull.applyCentralForce(lift.add(pull).scale(scale).bullet())
        if (localAnchor != Vec3.ZERO) hull.applyTorque(arm.cross(pull).scale(scale).bullet())

        val angularAcceleration = rotationCorrection(q, angular) ?: return
        val local = q.conjugate(Quaternionf()).rotate(angularAcceleration)
        val inverse = hull.getInverseInertiaLocal(scratch)
        val torque = Vec3(
            if (inverse.x > 0) local.x / inverse.x else 0.0,
            if (inverse.y > 0) local.y / inverse.y else 0.0,
            if (inverse.z > 0) local.z / inverse.z else 0.0,
        )
        if (torque.finite()) hull.applyTorque(q.rotate(torque).bullet())
    }
}
