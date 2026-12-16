package com.atsuishio.superbwarfare.physics.tracked

import cn.solarmoon.spark_core.physics.NativePhysicsLoader
import com.jme3.bullet.PhysicsSpace
import com.jme3.bullet.RotationOrder
import com.jme3.bullet.collision.shapes.BoxCollisionShape
import com.jme3.bullet.joints.New6Dof
import com.jme3.bullet.joints.motors.MotorParam
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Matrix3f
import com.jme3.math.Vector3f
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class TrackedBeltSolverNativeTest {
    init { NativePhysicsLoader.load() }

    @Test fun lockedRowActuallyUsesSharedErpAndLastOwnerRestoresTheWorld() {
        val space = PhysicsSpace(PhysicsSpace.BroadphaseType.DBVT)
        val a = PhysicsRigidBody(BoxCollisionShape(.1f), 0f)
        val b = PhysicsRigidBody(BoxCollisionShape(.1f), 1f)
        var joint: New6Dof? = null
        val first = Any(); val second = Any()
        try {
            space.setGravity(Vector3f.ZERO)
            space.solverInfo.setJointErp(.2f)
            a.setCollideWithGroups(0); b.setCollideWithGroups(0)
            space.addCollisionObject(a); space.addCollisionObject(b)
            val pin = New6Dof(a, b, Vector3f.ZERO, Vector3f.ZERO,
                Matrix3f.IDENTITY, Matrix3f.IDENTITY, RotationOrder.XYZ)
            joint = pin
            for (axis in 0..5) {
                pin.set(MotorParam.LowerLimit, axis, 0f)
                pin.set(MotorParam.UpperLimit, axis, 0f)
                pin.set(MotorParam.StopErp, axis, .8f)
            }
            space.addJoint(pin)
            fun remainingError(): Float {
                b.setPhysicsLocation(Vector3f(0f, 1f, 0f))
                b.setLinearVelocity(Vector3f.ZERO)
                b.activate(true)
                space.update(1f / 240, 0)
                return b.getPhysicsLocation(null).y
            }
            assertEquals(.8f, remainingError(), 1e-5f, "motor ERP readback alone does not control a locked row")
            TrackedBeltSolver.acquire(space, first)
            TrackedBeltSolver.acquire(space, first)
            TrackedBeltSolver.acquire(space, second)
            assertEquals(.5f, remainingError(), 1e-5f, "continuous solver request must affect actual error correction")
            TrackedBeltSolver.release(space, first)
            assertEquals(.5f, space.solverInfo.jointErp())
            TrackedBeltSolver.release(space, first)
            assertEquals(.5f, space.solverInfo.jointErp())
            TrackedBeltSolver.release(space, second)
            assertEquals(.2f, space.solverInfo.jointErp())
            assertEquals(.8f, remainingError(), 1e-5f)
        } finally {
            TrackedBeltSolver.release(space, first); TrackedBeltSolver.release(space, second)
            joint?.let { space.removeJoint(it); it.destroy() }
            space.destroy()
        }
    }
}
