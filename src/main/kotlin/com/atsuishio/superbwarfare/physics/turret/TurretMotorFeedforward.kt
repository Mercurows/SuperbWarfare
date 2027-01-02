package com.atsuishio.superbwarfare.physics.turret

import com.jme3.bullet.joints.motors.MotorParam
import com.jme3.bullet.joints.motors.RotationMotor
import com.jme3.bullet.objects.PhysicsRigidBody
import com.simsilica.mathd.Quatd
import com.simsilica.mathd.Vec3d
import kotlin.math.abs
import kotlin.math.pow

/**
 * Supply the commanded motion on the moving side of a hinge before Bullet solves it.
 * The native servo still holds the joint against gravity, contact and recoil. Never
 * subtract measured body motion: that would also cancel external impulses.
 */
internal class TurretMotorFeedforward(
    private val motor: RotationMotor,
    private val localAxis: Vec3d,
    private val localPivot: Vec3d,
    private val inertia: Double,
    bodies: List<PhysicsRigidBody>,
) {
    private class Part(val body: PhysicsRigidBody) {
        val previousTangent = Vec3d()
    }

    private val parts = bodies.map(::Part)
    private var rate = 0.0
    private val previousOmega = Vec3d()
    private val omega = Vec3d()
    private val pivot = Vec3d()
    private val offset = Vec3d()
    private val velocity = Vec3d()

    fun reset() {
        if (rate == 0.0) return
        rate = 0.0
        previousOmega.set(0.0, 0.0, 0.0)
        for (part in parts) part.previousTangent.set(0.0, 0.0, 0.0)
    }

    /** Native Spring2 angles and targets have the opposite sign to the physical rotation. */
    fun step(
        nativeAngle: Float, torque: Float, erp: Float, dt: Double,
        center: Vec3d, rotation: Quatd, linearDamping: Float, angularDamping: Float,
    ) {
        val error = TurretStabilizerMath.wrapAngleRad(nativeAngle.toDouble() - motor.get(MotorParam.ServoTarget))
        val limit = motor.get(MotorParam.TargetVelocity).toDouble()
        // Velocity setters activate Bullet bodies. Leave sub-milliradian/s corrections
        // to the native servo so numerical noise cannot keep the assembly awake.
        val speed = (error * erp / dt).coerceIn(-limit, limit)
        val requested = if (abs(speed) < 0.001) 0.0 else speed
        val maxChange = torque * dt / inertia
        val change = (requested - rate).coerceIn(-maxChange, maxChange)
        // Spend the same motor torque budget only once, including during braking.
        motor.set(MotorParam.MaxMotorForce, (torque - abs(change) * inertia / dt).coerceAtLeast(0.0).toFloat())
        if (rate == 0.0 && requested == 0.0) return
        rate = if (abs(requested - rate) <= maxChange) requested else rate + change
        rotation.mult(localAxis, omega).multLocal(rate)
        rotation.mult(localPivot, pivot).addLocal(center)

        // Bullet damps velocities before solving. Compensate only our own contribution.
        val angularScale = (1.0 - angularDamping).pow(-dt)
        val linearScale = (1.0 - linearDamping).pow(-dt)
        for (part in parts) {
            val body = part.body
            body.getAngularVelocityDp(velocity).subtractLocal(previousOmega)
            velocity.addLocal(omega.x * angularScale, omega.y * angularScale, omega.z * angularScale)
            body.setAngularVelocityDp(velocity)

            // The COM of an off-centre gun must also follow v = omega x (COM - pivot).
            body.getPhysicsLocationDp(offset).subtractLocal(pivot)
            val tangent = part.previousTangent
            body.getLinearVelocityDp(velocity).subtractLocal(tangent)
            tangent.set(
                omega.y * offset.z - omega.z * offset.y,
                omega.z * offset.x - omega.x * offset.z,
                omega.x * offset.y - omega.y * offset.x,
            )
            velocity.addLocal(tangent.x * linearScale, tangent.y * linearScale, tangent.z * linearScale)
            body.setLinearVelocityDp(velocity)
        }
        previousOmega.set(omega)
    }
}
