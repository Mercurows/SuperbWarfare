package com.atsuishio.superbwarfare.physics.wheeled

import com.atsuishio.superbwarfare.physics.DeckMotion
import com.simsilica.mathd.Vec3d

/** 物理线程把各支撑面的速度平移到同一个参考点，按求解后的法向冲量加权。静止地面也计入分母。 */
internal class ContactSum {
    var impulseNs = 0.0
        private set
    var deckImpulseNs = 0.0
        private set
    private var vehicleImpulseNs = 0.0
    private val origin = Vec3d()
    private val linear = Vec3d()
    private val angular = Vec3d()

    /** 只有压在另一辆载具上的载荷份额享受额外的停车抓地力。 */
    val parkingGrip get() = if (vehicleImpulseNs > 0.0)
        BASE_GRIP + (DeckMotion.GRIP - BASE_GRIP) * vehicleImpulseNs / impulseNs else BASE_GRIP

    fun add(impulse: Double, deck: DeckMotion?) {
        impulseNs += impulse
        if (deck == null) return
        if (deckImpulseNs == 0.0) origin.set(deck.center)
        deckImpulseNs += impulse
        if (deck.fromVehicle) vehicleImpulseNs += impulse
        val x = origin.x - deck.center.x
        val y = origin.y - deck.center.y
        val z = origin.z - deck.center.z
        val velocity = deck.velocity
        val omega = deck.omega
        linear.x += (velocity.x + omega.y * z - omega.z * y) * impulse
        linear.y += (velocity.y + omega.z * x - omega.x * z) * impulse
        linear.z += (velocity.z + omega.x * y - omega.y * x) * impulse
        angular.x += omega.x * impulse
        angular.y += omega.y * impulse
        angular.z += omega.z * impulse
    }

    fun clear() {
        impulseNs = 0.0
        deckImpulseNs = 0.0
        vehicleImpulseNs = 0.0
        linear.set(0.0, 0.0, 0.0)
        angular.set(0.0, 0.0, 0.0)
    }

    /** 物理线程返回指定世界点的加权支撑速度，单位为米/秒，原地写回传入向量。 */
    fun velocityAt(point: Vec3d): Vec3d {
        if (deckImpulseNs <= 0.0) return point.set(0.0, 0.0, 0.0)
        val x = point.x - origin.x
        val y = point.y - origin.y
        val z = point.z - origin.z
        val scale = 1.0 / impulseNs
        return point.set((linear.x + angular.y * z - angular.z * y) * scale,
            (linear.y + angular.z * x - angular.x * z) * scale,
            (linear.z + angular.x * y - angular.y * x) * scale)
    }

    fun subtractAngular(result: Vec3d): Vec3d {
        if (deckImpulseNs <= 0.0) return result
        val scale = 1.0 / impulseNs
        return result.set(result.x - angular.x * scale, result.y - angular.y * scale, result.z - angular.z * scale)
    }

    companion object {
        const val BASE_GRIP = 1.65
    }
}
