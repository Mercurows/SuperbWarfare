package com.atsuishio.superbwarfare.physics

import cn.solarmoon.spark_core.physics.body.CollisionGroups
import cn.solarmoon.spark_core.physics.body.PhysicsBodyEvent
import cn.solarmoon.spark_core.physics.body.onBodyEvent
import cn.solarmoon.spark_core.physics.body.onCollideProcessed
import com.jme3.bullet.collision.ManifoldPoints
import com.jme3.bullet.collision.PhysicsCollisionObject
import com.jme3.bullet.objects.MultiBodyCollider
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Vector3f
import net.minecraft.world.phys.Vec3
import kotlin.math.abs

/** One physics-substep snapshot. Contact points and the base COM are in Bullet world metres. */
internal class DeckMotion(val center: Vec3, val velocity: Vec3, val omega: Vec3) {
    fun velocityAt(point: Vec3): Vec3 = velocity.add(omega.cross(point.subtract(center)))

    companion object {
        private fun Vector3f.vec() = Vec3(x.toDouble(), y.toDouble(), z.toDouble())

        fun isHull(other: PhysicsCollisionObject): Boolean = other.collisionGroup == CollisionGroups.CHASSIS &&
            (other is PhysicsRigidBody || (other is MultiBodyCollider && other.multiBody.baseCollider === other))

        // A wet ship hull's ground material must not determine the grip on its deck.
        fun grip(mu: Double, share: Double): Double = mu + (1.35 - mu).coerceAtLeast(0.0) * share

        fun sample(other: PhysicsCollisionObject): DeckMotion? {
            if (!isHull(other)) return null
            val scratch = Vector3f()
            return when (other) {
                is MultiBodyCollider -> {
                    val tree = other.multiBody
                    DeckMotion(tree.baseLocation(scratch).vec(), tree.baseVelocity(scratch).vec(),
                        tree.baseAngularVelocity(scratch).vec())
                }
                is PhysicsRigidBody -> DeckMotion(other.getPhysicsLocation(scratch).vec(),
                    other.getLinearVelocity(scratch).vec(), other.getAngularVelocity(scratch).vec())
                else -> null
            }
        }

        // Native two-body friction already uses relative point velocities. Override the
        // material product only for load-bearing hull pairs (including helicopter skids),
        // or conventional rigid wheels, never custom tyre rows or terrain seams.
        fun attachHull(hull: PhysicsCollisionObject) {
            hull.onBodyEvent<PhysicsBodyEvent.ConceivedContact> { event ->
                if (isHull(event.other)) prepareContact(event.selfPoint.nativePointId())
            }
            hull.onCollideProcessed { event ->
                if (isHull(event.other)) prepareContact(event.selfPoint.nativePointId())
            }
        }

        fun prepareContact(point: Long) {
            val normal = Vector3f()
            ManifoldPoints.getNormalWorldOnB(point, normal)
            if (abs(normal.y) < 0.7071067f) return
            ManifoldPoints.setCombinedRestitution(point, 0f)
            ManifoldPoints.setCombinedFriction(point, maxOf(1.35f, ManifoldPoints.getCombinedFriction(point)))
            // Torsional friction is capped by normal impulse times this effective radius.
            ManifoldPoints.setCombinedSpinningFriction(point, 0.45f)
        }
    }
}
