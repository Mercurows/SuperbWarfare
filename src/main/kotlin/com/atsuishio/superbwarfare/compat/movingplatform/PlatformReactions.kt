package com.atsuishio.superbwarfare.compat.movingplatform

import net.minecraft.world.phys.Vec3

internal data class ShipImpulse(val linear: Vec3, val angular: Vec3) {
    operator fun plus(other: ShipImpulse) = ShipImpulse(linear.add(other.linear), angular.add(other.angular))
    val finite get() = linear.lengthSqr().isFinite() && angular.lengthSqr().isFinite()
}

/** Spark owns the current substep. VS consumes complete substeps once, at its own tick rate. */
internal class PlatformReactions {
    private val step = HashMap<PlatformKey, ShipImpulse>()
    private val pending = HashMap<PlatformKey, ShipImpulse>()
    private var active = emptySet<PlatformKey>()
    private var age = 0

    fun add(key: PlatformKey, arm: Vec3, vehicleImpulse: Vec3) {
        // The solved normal impulse already includes the supported share of m*g*dt.
        val impulse = vehicleImpulse.scale(-1.0)
        val value = ShipImpulse(impulse, arm.cross(impulse))
        if (value.finite) step.merge(key, value, ShipImpulse::plus)
    }

    @Synchronized
    fun publish() {
        for ((key, impulse) in step) {
            if (key in active) pending.merge(key, impulse, ShipImpulse::plus)
        }
        step.clear()
    }

    @Synchronized
    fun retain(keys: Set<PlatformKey>) {
        active = keys
        pending.keys.retainAll(keys)
        // Don't replay a backlog after the VS simulation has been paused.
        if (pending.isEmpty()) age = 0
        else if (++age > 4) {
            pending.clear()
            age = 0
        }
    }

    @Synchronized
    fun drain(dimension: String): Map<PlatformKey, ShipImpulse> {
        if (pending.isEmpty()) return emptyMap()
        val result = pending.filterKeys { it.dimension == dimension }
        if (result.isEmpty()) return emptyMap()
        pending.keys.removeAll(result.keys)
        age = 0
        return result
    }

    @Synchronized
    fun clear() {
        step.clear()
        pending.clear()
    }
}
