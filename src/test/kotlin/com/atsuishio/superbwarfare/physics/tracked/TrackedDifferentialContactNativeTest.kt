package com.atsuishio.superbwarfare.physics.tracked

import cn.solarmoon.spark_core.physics.NativePhysicsLoader
import com.jme3.bullet.PhysicsSpace
import com.jme3.bullet.SolverMode
import com.jme3.bullet.collision.ContactPointFlag
import com.jme3.bullet.collision.ManifoldPoints
import com.jme3.bullet.collision.PhysicsCollisionObject
import com.jme3.bullet.collision.shapes.BoxCollisionShape
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Vector3f
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.math.sqrt

/** Isolates contact friction from the articulated belt and its suspension. */
class TrackedDifferentialContactNativeTest {
    init { NativePhysicsLoader.load() }

    @Test
    fun aSharedFrictionBudgetDoesNotKeepTheLongHullLaterallyLockedWhileDriving() {
        val fixed = run(slipAligned = false)
        val aligned = run(slipAligned = true)
        println("differential friction fixed=$fixed slipAligned=$aligned")
        assertTrue(aligned < -0.1, "opposite contact targets must yaw the hull: $aligned")
        assertTrue(abs(aligned) > abs(fixed), "lateral capacity must share the sliding budget: $fixed / $aligned")
    }

    private fun run(slipAligned: Boolean): Double {
        val space = DriveSpace(slipAligned)
        try {
            space.setGravity(Vector3f(0f, -9.81f, 0f))
            space.solverInfo.setMode(SolverMode.SIMD or SolverMode.WarmStart or SolverMode.CacheFriendly or
                SolverMode.CacheDirection or SolverMode.NoVelocityDependent or SolverMode.Use2Directions)
            space.solverInfo.setNumIterations(60)
            val floor = PhysicsRigidBody(BoxCollisionShape(100f, 0.5f, 100f), 0f)
            floor.setPhysicsLocation(Vector3f(0f, -0.5f, 0f))
            val hull = PhysicsRigidBody(BoxCollisionShape(1.8f, 0.1f, 3f), 55_000f)
            hull.setPhysicsLocation(Vector3f(0f, 0.105f, 0f))
            hull.setSleepingThresholds(0f, 0f)
            space.hull = hull
            space.addCollisionObject(floor)
            space.addCollisionObject(hull)
            repeat(180) { space.update(1f / 120f, 0, false, true, false) }
            space.driving = true
            fun yaw(): Double {
                val q = hull.getPhysicsRotation(null)
                return kotlin.math.atan2(2.0 * (q.w * q.y + q.z * q.x),
                    1.0 - 2.0 * (q.y * q.y + q.x * q.x))
            }
            var previous = yaw()
            var turned = 0.0
            repeat(600) {
                space.update(1f / 120f, 0, false, true, false)
                val now = yaw()
                var delta = now - previous
                while (delta > Math.PI) delta -= 2.0 * Math.PI
                while (delta < -Math.PI) delta += 2.0 * Math.PI
                turned += delta
                previous = now
            }
            return turned
        } finally { space.destroy() }
    }

    private class DriveSpace(val slipAligned: Boolean) : PhysicsSpace(BroadphaseType.DBVT) {
        lateinit var hull: PhysicsRigidBody
        var driving = false
        override fun onContactConceived(point: Long, manifold: Long, a: PhysicsCollisionObject, b: PhysicsCollisionObject): Boolean {
            configure(point, a); return true
        }
        override fun onContactProcessed(a: PhysicsCollisionObject, b: PhysicsCollisionObject, point: Long) = configure(point, a)

        private fun configure(point: Long, a: PhysicsCollisionObject) {
            if (!driving) return
            val hullIsA = a === hull
            val p = Vector3f()
            if (hullIsA) ManifoldPoints.getPositionWorldOnA(point, p) else ManifoldPoints.getPositionWorldOnB(point, p)
            val r = p.subtract(hull.getPhysicsLocation(null))
            val local = hull.getPhysicsRotation(null).inverse().toRotationMatrix().mult(r, Vector3f())
            val forward = hull.getPhysicsRotation(null).toRotationMatrix().mult(Vector3f(0f, 0f, 1f), Vector3f())
            val target = forward.mult(if (local.x > 0f) 2f else -2f)
            val velocity = hull.getLinearVelocity(null).add(hull.getAngularVelocity(null).cross(r))
            val normal = Vector3f(); ManifoldPoints.getNormalWorldOnB(point, normal); normal.normalize()
            val dir1: Vector3f
            val dir2: Vector3f
            if (slipAligned) {
                fun Vector3f.vec() = Vec3(x.toDouble(), y.toDouble(), z.toDouble())
                val speed = if (local.x > 0f) 2.0 else -2.0
                val frame = TrackedContactDrive.slidingFrame(normal.vec(), forward.vec(), speed, velocity.vec())!!
                dir1 = Vector3f(frame.dir1.x.toFloat(), frame.dir1.y.toFloat(), frame.dir1.z.toFloat())
                dir2 = Vector3f(frame.dir2.x.toFloat(), frame.dir2.y.toFloat(), frame.dir2.z.toFloat())
            } else {
                dir1 = forward
                dir2 = normal.cross(forward).normalize()
            }
            val sign = if (hullIsA) 1f else -1f
            ManifoldPoints.setCombinedFriction(point, (0.8 / sqrt(2.0)).toFloat())
            TrackedContactDrive.setFrictionFrame(point, ContactFrame(
                Vec3(dir1.x.toDouble(), dir1.y.toDouble(), dir1.z.toDouble()),
                Vec3(dir2.x.toDouble(), dir2.y.toDouble(), dir2.z.toDouble()),
            ))
            ManifoldPoints.setContactMotion1(point, target.dot(dir1) * sign)
            ManifoldPoints.setContactMotion2(point, target.dot(dir2) * sign)
            ManifoldPoints.setFlags(point, ManifoldPoints.getFlags(point) or ContactPointFlag.LATERAL_FRICTION)
        }
    }
}
