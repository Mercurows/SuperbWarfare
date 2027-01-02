package com.atsuishio.superbwarfare.physics.turret

import com.jme3.bullet.PhysicsSpace
import com.jme3.bullet.RotationOrder
import com.jme3.bullet.collision.shapes.BoxCollisionShape
import com.jme3.bullet.joints.New6Dof
import com.jme3.bullet.joints.motors.MotorParam
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Matrix3f
import com.jme3.math.Vector3f
import com.simsilica.mathd.Quatd
import com.simsilica.mathd.Vec3d
import kotlin.math.abs
import kotlin.math.atan2

/** Standalone Bullet probe. Pass the absolute path to the double-precision native library. */
fun main(args: Array<String>) {
    System.load(args.single())
    verifyTurretReaction()
}

internal fun verifyTurretReaction() {
    for (axis in 0..1) {
        val original = slew(axis, true)
        val compensated = slew(axis, false)
        println("axis=$axis hull rotation (rad): original=$original compensated=$compensated")
        check(original > 0.01 && compensated < original * 0.05)
    }
}

private fun slew(axis: Int, reaction: Boolean): Double {
    val space = PhysicsSpace(PhysicsSpace.BroadphaseType.DBVT)
    space.setGravity(Vector3f())
    val hull = PhysicsRigidBody(BoxCollisionShape(Vector3f(1.6f, .6f, 3f)), 40000f)
    val turret = PhysicsRigidBody(BoxCollisionShape(Vector3f(1.4f, .5f, 2f)), 20000f)
    turret.setPhysicsLocation(Vector3f(0f, 0f, .3f))
    turret.setDamping(.05f, .2f)
    space.add(hull)
    space.add(turret)
    val joint = New6Dof(hull, turret, Vector3f(), Vector3f(0f, 0f, -.3f),
        Matrix3f(), Matrix3f(), if (axis == 1) RotationOrder.YXZ else RotationOrder.XYZ)
    hull.setSleepingThresholds(.05f, .05f)
    turret.setSleepingThresholds(.05f, .05f)
    joint.setCollisionBetweenLinkedBodies(false)
    for (i in 0..5) {
        joint.set(MotorParam.LowerLimit, i, if (i == axis + 3) 1f else 0f)
        joint.set(MotorParam.UpperLimit, i, if (i == axis + 3) -1f else 0f)
    }
    space.addJoint(joint)
    val motor = joint.getRotationMotor(axis)
    val torque = 2400000f
    motor.set(MotorParam.MaxMotorForce, torque)
    motor.set(MotorParam.TargetVelocity, 1.9f)
    motor.setMotorEnabled(true)
    motor.setServoEnabled(true)
    val inertia = 1.0 / turret.getInverseInertiaLocal(Vector3f()).get(axis) + .3 * .3 * turret.mass
    val drive = TurretMotorFeedforward(motor, if (axis == 1) Vec3d(0.0, 1.0, 0.0) else Vec3d(1.0, 0.0, 0.0),
        Vec3d(0.0, 0.0, -.3), inertia, listOf(turret))
    fun angle(body: PhysicsRigidBody): Double {
        val q = body.getPhysicsRotationDp(Quatd())
        return 2 * atan2(if (axis == 1) q.y else q.x, q.w)
    }
    fun advance() {
        if (!reaction && turret.isActive) drive.step((angle(hull) - angle(turret)).toFloat(), torque, space.solverInfo.jointErp(),
            .01, turret.getPhysicsLocationDp(Vec3d()), turret.getPhysicsRotationDp(Quatd()), .05f, .2f)
        space.update(.01f, 0)
    }
    var peak = 0.0
    repeat(320) { step ->
        val target = if (step < 130) .8f else -.4f
        motor.set(MotorParam.ServoTarget, -target)
        advance()
        peak = maxOf(peak, abs(angle(hull)))
        if (step == 129 || step == 319) check(abs(angle(turret) - angle(hull) - target) < .001)
    }
    repeat(400) { advance() }
    check(!turret.isActive && !hull.isActive) { "Idle mount did not sleep" }
    // A firing impulse on the gun must still transfer momentum to the hull.
    hull.activate()
    turret.applyCentralImpulse(Vector3f(0f, 0f, -6000f))
    advance()
    val hullSpeed = hull.getLinearVelocity(Vector3f()).z
    val gunSpeed = turret.getLinearVelocity(Vector3f()).z
    check(hullSpeed < -.05f && abs(40000 * hullSpeed + 20000 * gunSpeed + 6000) < 10)
    space.destroy()
    return peak
}
