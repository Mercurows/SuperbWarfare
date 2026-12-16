package com.atsuishio.superbwarfare.physics.tracked

import cn.solarmoon.spark_core.physics.SuspensionRowSpec
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

/** The native path must carry the same signed force law without an explicit second spring. */
class TrackedFixedSuspensionTest {
    private val row = SuspensionRowSpec(
        stationMassKg = 1000f, travelUpM = .18f, travelDownM = .24f,
        stiffnessNPerM = 200000f, compressionDampingNsPerM = 25000f, reboundDampingNsPerM = 15000f,
        maxForceN = 80000f, bumpStopStart = .85f, bumpStopExponent = 2f)

    @Test
    fun coefficientsPreserveSignedCapBumpAndAsymmetricDamping() {
        for (travel in listOf(-.3f, -.24f, -.1f, 0f, .1f, .16f, .18f, .2f)) {
            for (rate in listOf(-8f, -1f, 0f, 1f, 8f)) {
                val c = TrackedSuspensionSprings.coefficients(row, travel, rate)
                val force = c.stiffness * travel + c.damping * rate
                assertEquals(TrackedSuspensionSprings.fullForce(row, travel, rate), force, .02f)
                assertTrue(kotlin.math.abs(force) <= row.maxForceN + .02f)
                assertTrue(c.stiffness >= 0 && c.damping >= 0)
                assertTrue(kotlin.math.abs(c.damping * rate) <= row.maxForceN + .02f)
            }
        }
        assertEquals(25000f, TrackedSuspensionSprings.coefficients(row, .05f, .1f).damping)
        assertEquals(15000f, TrackedSuspensionSprings.coefficients(row, .05f, -.1f).damping)
        assertTrue(TrackedSuspensionSprings.coefficients(row, .18f, 0f).stiffness > row.stiffnessNPerM)
    }

    @Test
    fun nativeSuspensionImpulseRespectsTheForceCapInBothDirections() {
        cn.solarmoon.spark_core.physics.NativePhysicsLoader.load()
        val cappedRow = row.copy(maxForceN = 1000f)
        for (travel in listOf(-.1f, .1f)) for (rate in listOf(-8f, 8f)) {
            val space = com.jme3.bullet.PhysicsSpace(com.jme3.bullet.PhysicsSpace.BroadphaseType.DBVT)
            space.setGravity(com.jme3.math.Vector3f.ZERO)
            val shape = com.jme3.bullet.collision.shapes.BoxCollisionShape(.1f)
            val a = com.jme3.bullet.objects.PhysicsRigidBody(shape, 1000f)
            val b = com.jme3.bullet.objects.PhysicsRigidBody(shape, 1000f)
            a.setCollideWithGroups(0); b.setCollideWithGroups(0)
            b.setPhysicsLocation(com.jme3.math.Vector3f(0f, travel, 0f))
            b.setLinearVelocity(com.jme3.math.Vector3f(0f, rate, 0f))
            val joint = com.jme3.bullet.joints.New6Dof(a, b, com.jme3.math.Vector3f(), com.jme3.math.Vector3f(),
                com.jme3.math.Matrix3f(), com.jme3.math.Matrix3f(), com.jme3.bullet.RotationOrder.XYZ)
            try {
                for (axis in 0..5) cn.solarmoon.spark_core.physics.body.PhysicsJoints.free(joint, axis)
                TrackedSuspensionSprings.configure(joint, cappedRow)
                TrackedSuspensionSprings.update(joint, cappedRow, travel, rate)
                space.addCollisionObject(a); space.addCollisionObject(b); space.addJoint(joint)
                val dt = 1f / 120f
                space.update(dt, 0, false, true, false)
                val measured = a.getLinearVelocity(null).y * a.mass / dt
                val requested = TrackedSuspensionSprings.fullForce(cappedRow, travel, rate)
                assertTrue(kotlin.math.abs(measured) <= cappedRow.maxForceN + .1f, "native force $measured exceeds cap")
                assertTrue(measured * requested > 0f, "native force $measured must follow requested sign $requested")
                assertEquals(0f, a.getLinearVelocity(null).y + b.getLinearVelocity(null).y - rate, 1e-5f)
            } finally {
                space.removeJoint(joint); joint.destroy(); space.destroy()
            }
        }
    }
}
