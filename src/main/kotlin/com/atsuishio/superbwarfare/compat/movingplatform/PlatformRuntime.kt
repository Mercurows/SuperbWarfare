package com.atsuishio.superbwarfare.compat.movingplatform

import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import com.atsuishio.superbwarfare.physics.VehicleBody
import com.jme3.bullet.objects.PhysicsRigidBody
import net.minecraft.server.level.ServerLevel
import java.util.concurrent.ConcurrentHashMap

/** Shared platform state. A future Aeronautics provider supplies the level-specific hooks. */
internal abstract class PlatformRuntime {
    val worlds = ConcurrentHashMap<ServerLevel, PlatformWorld>()
    val supports = ConcurrentHashMap<PhysicsRigidBody, BodySupport>()
    val managers = ConcurrentHashMap<PhysicsRigidBody, PlatformWorld>()

    abstract fun terrainReady(level: ServerLevel, physics: PhysicsLevel, session: VehicleBody, radius: Double): Boolean
    abstract fun attach(level: ServerLevel, physics: PhysicsLevel, session: VehicleBody, parts: List<PhysicsRigidBody>, radius: Double)

    fun retire(level: ServerLevel, manager: PlatformWorld) {
        if (manager.empty) worlds.computeIfPresent(level) { _, active ->
            active.takeUnless { it === manager && it.empty }
        }
    }
}
