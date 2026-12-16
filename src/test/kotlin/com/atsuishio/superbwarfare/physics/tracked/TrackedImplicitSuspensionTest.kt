package com.atsuishio.superbwarfare.physics.tracked

import cn.solarmoon.spark_core.physics.NativePhysicsLoader
import cn.solarmoon.spark_core.physics.constraint.NativeConstraintRows
import com.jme3.bullet.PhysicsSoftSpace
import com.jme3.bullet.PhysicsSpace
import com.jme3.bullet.collision.shapes.BoxCollisionShape
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Vector3f
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.math.pow

class TrackedImplicitSuspensionTest {
    init { NativePhysicsLoader.load() }
    private val station = CompiledSuspension(.18, .24, 2.2, 200_000.0, 12_000.0, 20_000.0,
        70_000.0, .7, 2.0, Vec3(0.0, 1.0, 0.0), 1000.0, .04905)

    @Test fun authoredBumpPotentialAndAsymmetricDampingHaveTheSameForceAndStaticLoad() {
        for (q in listOf(-.2, -.05, .04905, .13, .16, .179)) {
            val epsilon = 1e-7
            val derivative = (TrackedImplicitSuspension.energy(station, q + epsilon) -
                TrackedImplicitSuspension.energy(station, q - epsilon)) / (2 * epsilon)
            val bump = ((q - .18 * .7) / (.18 * .3)).coerceIn(0.0, 1.0)
            val force = 200_000 * q + 34_000 * bump.pow(2)
            assertEquals(force, derivative, .001)
            for (rate in listOf(-.2, .2)) {
                val row = TrackedImplicitSuspension.row(station, q, rate, 1.0 / 240)
                val impulse = (row.targetMps - rate) / row.compliance
                val tangent = 200_000 + if (q > .126) 68_000 * bump / .054 else 0.0
                val damping = if (rate > 0) 12_000 else 20_000
                assertEquals(-(force + (damping + tangent / 240) * rate) / 240, impulse, .002)
            }
        }
        val row = TrackedImplicitSuspension.row(station, station.staticCompressionM, 0.0, 1.0 / 240)
        assertEquals(1000 * 9.81 / 240, (-row.targetMps / row.compliance).toDouble(), 1e-4)
    }

    @Test fun installedRowsRespectBothMechanicalStopsAndSpringForceCapWithRealLeverArms() {
        for (velocity in listOf(-12f, 12f)) {
            val space = PhysicsSoftSpace(PhysicsSpace.BroadphaseType.DBVT)
            space.setGravity(Vector3f()); space.solverInfo.setNumIterations(20)
            try {
                val hull = PhysicsRigidBody(BoxCollisionShape(1f), 1000f)
                val wheel = PhysicsRigidBody(BoxCollisionShape(.2f), 100f)
                val initialTravel = if (velocity > 0) .179f else -.239f
                hull.setCollideWithGroups(0); wheel.setCollideWithGroups(0)
                hull.setEnableSleep(false); wheel.setEnableSleep(false)
                wheel.setPhysicsLocation(Vector3f(1f, initialTravel, 1f)); wheel.setLinearVelocity(Vector3f(0f, velocity, 0f))
                space.addCollisionObject(hull); space.addCollisionObject(wheel)
                NativeConstraintRows(space, listOf(hull, wheel)).use { rows ->
                    rows.setEqualityBlock(true); rows.setProjectedBounds(true)
                    val spring = TrackedImplicitSuspension.row(station, initialTravel.toDouble(), velocity.toDouble(), DT.toDouble())
                    val coefficients = FloatArray(36)
                    for (r in 0..2) { // actual J: (-Y, Y x lever), (+Y,0)
                        coefficients[r * 12 + 1] = -1f; coefficients[r * 12 + 3] = 1f
                        coefficients[r * 12 + 5] = -1f; coefficients[r * 12 + 7] = 1f
                    }
                    rows.update(coefficients, floatArrayOf(spring.targetMps, -spring.maxImpulseNs, spring.maxImpulseNs,
                        ((-station.travelDown - initialTravel) / DT).toFloat(), 0f, Float.MAX_VALUE,
                        ((station.travelUp - initialTravel) / DT).toFloat(), -Float.MAX_VALUE, 0f))
                    rows.setCompliance(floatArrayOf(spring.compliance, 0f, 0f))
                    val before = hull.kineticEnergy() + wheel.kineticEnergy() + TrackedImplicitSuspension.energy(station, initialTravel.toDouble())
                    space.update(DT, 0)
                    val impulses = rows.impulses()
                    assertTrue(abs(impulses[12]) <= spring.maxImpulseNs + 1e-5f)
                    assertTrue(if (velocity > 0) impulses[14] < 0f else impulses[13] > 0f, "real stop must engage")
                    val rate = wheel.getLinearVelocity(null).subtract(hull.getLinearVelocity(null))
                        .subtractLocal(hull.getAngularVelocity(null).cross(Vector3f(1f, initialTravel, 1f))).y
                    val predicted = initialTravel + DT * rate
                    assertTrue(predicted >= -station.travelDown - 1e-6 && predicted <= station.travelUp + 1e-6)
                    val after = hull.kineticEnergy() + wheel.kineticEnergy() + TrackedImplicitSuspension.energy(station, predicted.toDouble())
                    assertTrue(after <= before + .001)
                    assertEquals(0L, rows.blockStats()[1]); assertTrue(abs(rows.preciseWork()[4]) < .001)
                    assertTrue(rows.momentumAudit().take(3).all { it < .001 })
                }
            } finally { space.destroy() }
        }
    }

    companion object { private const val DT = 1f / 240 }
}
