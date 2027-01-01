package com.atsuishio.superbwarfare.physics

import cn.solarmoon.spark_core.physics.platform.PlatformFrame
import com.jme3.bullet.objects.PhysicsRigidBody
import com.simsilica.mathd.Vec3d
import net.minecraft.world.phys.Vec3

/** 物理线程在一次求解后分发中复用。相邻接触点来自同一刚体时只读一次 Bullet。 */
internal class DeckMotion {
    val center = Vec3d()
    val velocity = Vec3d()
    val omega = Vec3d()
    private var carrier: PhysicsRigidBody? = null
    val fromVehicle get() = carrier != null

    fun read(body: PhysicsRigidBody): DeckMotion {
        if (carrier !== body) {
            body.getPhysicsLocationDp(center)
            body.getLinearVelocityDp(velocity)
            body.getAngularVelocityDp(omega)
            carrier = body
        }
        return this
    }

    fun read(frame: PlatformFrame) = set(frame.worldPivot, frame.velocity, frame.angularVelocity)

    fun set(pivot: Vec3, linear: Vec3, angular: Vec3): DeckMotion {
        carrier = null
        center.set(pivot.x, pivot.y, pivot.z)
        velocity.set(linear.x, linear.y, linear.z)
        omega.set(angular.x, angular.y, angular.z)
        return this
    }

    /** 物理线程计算接触点的世界速度（米/秒），结果写入 store。 */
    fun velocityAt(point: Vec3d, store: Vec3d): Vec3d {
        val x = point.x - center.x
        val y = point.y - center.y
        val z = point.z - center.z
        return store.set(velocity.x + omega.y * z - omega.z * y,
            velocity.y + omega.z * x - omega.x * z,
            velocity.z + omega.x * y - omega.y * x)
    }

    fun clear() {
        carrier = null
    }

    companion object {
        /**
         * A wet hull's ground material must not determine the grip on its deck.
         * The result never weakens a surface that already has higher grip.
         */
        const val GRIP = 3.5

        fun isSupport(normalY: Float) = normalY >= 0.65f
        fun supportFriction(combined: Float) = maxOf(GRIP.toFloat(), combined)
    }
}
