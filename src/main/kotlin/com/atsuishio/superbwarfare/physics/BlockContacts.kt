package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.physics.terrain.terrainFaceBlock
import com.jme3.math.Vector3f
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.Vec3

/** Solid terrain may stop a hull before its game-side boxes overlap the block. */
internal class BlockContacts {
    @Volatile var enabled = false
        private set
    private var pending = HashMap<BlockPos, Double>()
    var current: Map<BlockPos, Double> = emptyMap()
        private set

    // Physics thread. Keep world reads and mutations on the server thread.
    fun observe(velocity: Vec3, normal: Vector3f, point: Vector3f) =
        observe(velocity, normal, terrainFaceBlock(point, normal))

    fun observe(velocity: Vec3, normal: Vector3f, pos: BlockPos) {
        val speed = -(velocity.x * normal.x + velocity.y * normal.y + velocity.z * normal.z) /
                VehiclePhysicsUnits.TICKS_PER_SECOND
        if (!speed.isFinite() || speed < 0.1 || normal.y >= 0.7f && speed <= 0.4) return
        synchronized(this) {
            if (enabled && speed > (pending[pos] ?: 0.0)) pending[pos] = speed
        }
    }

    @Synchronized
    fun beginTick(collect: Boolean) {
        enabled = collect
        current = if (collect && pending.isNotEmpty()) pending.also { pending = HashMap() } else emptyMap()
        if (!collect) pending.clear()
    }
}
