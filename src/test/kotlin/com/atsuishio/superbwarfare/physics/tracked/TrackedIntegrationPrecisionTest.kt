package com.atsuishio.superbwarfare.physics.tracked

import cn.solarmoon.spark_core.physics.NativePhysicsLoader
import cn.solarmoon.spark_core.physics.constraint.NativeConstraintRows
import com.jme3.bullet.PhysicsSoftSpace
import com.jme3.bullet.PhysicsSpace
import com.jme3.bullet.collision.shapes.BoxCollisionShape
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Vector3f
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import kotlin.math.abs

/** Isolates actual shipped Bullet integration from mechanisms, contacts and JNI
 * feedback. The original vehicle work gate still applies to the actual state. */
class TrackedIntegrationPrecisionTest {
    init { NativePhysicsLoader.load() }

    @ParameterizedTest(name = "actual gravity integration at {0} Hz")
    @ValueSource(ints = [240, 60])
    fun isolatedVehicleMassGravityStepRetainsTheOriginalWorkGate(hz: Int) {
        val space = PhysicsSoftSpace(PhysicsSpace.BroadphaseType.DBVT)
        try {
            val body = PhysicsRigidBody(BoxCollisionShape(.5f), 55000f)
            body.setPhysicsLocation(Vector3f(0f, 20f, 0f))
            body.setLinearVelocity(Vector3f(0f, -1.3f, 0f))
            body.setEnableSleep(false)
            body.setDamping(0f, 0f)
            body.setCollideWithGroups(0)
            space.addCollisionObject(body)
            val dt = 1f / hz
            val initial = NativeConstraintRows.bodyState(body)
            val before = initial[8]
            val gravity = initial[18]
            val mass = 1.0 / initial[13]
            space.update(dt, 0)
            val after = NativeConstraintRows.bodyState(body)[8]
            val impulse = mass * gravity * dt.toDouble()
            val delta = .5 * mass * (after.toDouble() * after - before.toDouble() * before)
            val work = impulse * (before.toDouble() + after) * .5
            val residual = delta - work
            val floatAddition = before.toFloat() + gravity.toFloat() * dt
            println("isolated_gravity_precision hz=$hz mass=$mass dt=$dt gravity=$gravity before=$before after=$after " +
                "floatAddition=$floatAddition deltaJ=$delta externalWorkJ=$work residualJ=$residual")
            assertTrue(space.jointList.isEmpty() && space.listManifoldIds().isEmpty(), "baseline must contain neither constraints nor contacts")
            assertEquals(before + gravity * dt.toDouble(), after, 1e-7, "actual native readback must track the uniform external-force integration")
            assertTrue(abs(residual) < .001, "actual no-contact integration must retain the original .001 J work gate: residual=$residual")
        } finally { space.destroy() }
    }
}
