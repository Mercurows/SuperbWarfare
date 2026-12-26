package com.atsuishio.superbwarfare.compat.movingplatform

import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import cn.solarmoon.spark_core.util.PPhase
import com.atsuishio.superbwarfare.physics.VehicleBody
import com.jme3.bullet.objects.PhysicsRigidBody
import net.minecraft.server.level.ServerLevel
import java.util.concurrent.ConcurrentHashMap

/** Shared platform state. Branch providers supply the level-specific hooks. */
abstract class PlatformRuntime {
    internal val worlds = ConcurrentHashMap<ServerLevel, PlatformWorld>()
    internal val supports = ConcurrentHashMap<PhysicsRigidBody, BodySupport>()
    internal val managers = ConcurrentHashMap<PhysicsRigidBody, PlatformWorld>()

    /** Last server snapshot for an active world. No native objects escape this query. */
    fun frame(level: ServerLevel, key: PlatformKey): PlatformFrame? = worlds[level]?.frame(key)

    internal abstract fun terrainReady(level: ServerLevel, physics: PhysicsLevel, session: VehicleBody, radius: Double): Boolean
    internal abstract fun attach(level: ServerLevel, physics: PhysicsLevel, session: VehicleBody, parts: List<PhysicsRigidBody>, radius: Double)

    internal fun retire(level: ServerLevel, manager: PlatformWorld) {
        if (manager.empty) worlds.computeIfPresent(level) { _, active ->
            active.takeUnless { it === manager && it.empty }
        }
    }

    internal fun shutdown(manager: PlatformWorld) {
        manager.stop()
        managers.entries.removeIf { (body, owner) ->
            if (owner !== manager) false else {
                supports.remove(body)
                true
            }
        }
        val physics = manager.physics
        if (!physics.isTaskOfficeClosed) physics.submitImmediateTask(PPhase.ALL) { manager.close() }
    }
}
