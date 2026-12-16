package com.atsuishio.superbwarfare.physics.air

import cn.solarmoon.spark_core.physics.PhysicsHost
import cn.solarmoon.spark_core.physics.body.ContactSnapshot
import com.atsuishio.superbwarfare.physics.VehicleImpact
import net.minecraft.world.phys.Vec3
import java.util.Queue
import kotlin.math.max

/** Physics-thread only. Publish whole contact groups after the solve, never half a manifold. */
internal class AirImpactAccumulator(private val massKg: Double) {
    private class Group(val owner: PhysicsHost?, val first: ContactSnapshot) {
        var impulseNs = 0.0
        var closingMps = 0.0
        var sweptMps = 0.0
    }

    private val groups = ArrayList<Group>(4)

    fun contact(owner: PhysicsHost?, sample: ContactSnapshot) {
        if (!sample.normalImpulse.isFinite() || sample.normalImpulse <= 0f || !sample.closingSpeed.isFinite()) return
        val group = groupFor(owner, sample)
        group.impulseNs += sample.normalImpulse
        group.closingMps = max(group.closingMps, sample.closingSpeed)
    }

    fun sweptTerrain(normal: Vec3, closingMps: Double, point: Vec3) {
        val sample = ContactSnapshot(point, normal, Vec3.ZERO, closingMps, 0f)
        val group = groupFor(null, sample)
        group.sweptMps = max(group.sweptMps, closingMps)
    }

    private fun groupFor(owner: PhysicsHost?, sample: ContactSnapshot): Group {
        // Adjacent ground tiles share an impact. Keep wall and ground reactions independent.
        for (group in groups) {
            if (group.owner === owner && group.first.normal.dot(sample.normal) >= 0.95) return group
        }
        return Group(owner, sample).also(groups::add)
    }

    fun finishStep(output: Queue<VehicleImpact>) {
        for (group in groups) {
            // The sweep describes the same approach as the subsequent solver contacts.
            val impulse = max(group.impulseNs, massKg * group.sweptMps)
            val closing = max(group.closingMps, group.sweptMps)
            if (impulse <= massKg * 0.05 || closing <= 0.0) continue
            val contact = group.first.copy(
                closingSpeed = closing,
                normalImpulse = impulse.toFloat(),
                impulse = group.first.normal.scale(impulse),
            )
            output.add(VehicleImpact(group.owner, contact))
        }
        groups.clear()
    }
}
