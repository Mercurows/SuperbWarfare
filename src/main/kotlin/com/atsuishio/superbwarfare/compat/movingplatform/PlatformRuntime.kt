package com.atsuishio.superbwarfare.compat.movingplatform

import cn.solarmoon.spark_core.event.NeedsCollisionEvent
import cn.solarmoon.spark_core.event.PhysicsLevelTickEvent
import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import cn.solarmoon.spark_core.util.PPhase
import com.atsuishio.superbwarfare.compat.valkyrienskies.VSBindings
import com.atsuishio.superbwarfare.compat.valkyrienskies.VSPlatformSource
import com.atsuishio.superbwarfare.physics.VehicleBody
import com.jme3.bullet.objects.PhysicsRigidBody
import com.mojang.logging.LogUtils
import net.minecraft.server.level.ServerLevel
import net.minecraftforge.event.TickEvent
import net.minecraftforge.event.level.BlockEvent
import net.minecraftforge.event.level.LevelEvent
import net.minecraftforge.eventbus.api.EventPriority
import net.minecraftforge.eventbus.api.SubscribeEvent
import java.util.concurrent.ConcurrentHashMap

internal class PlatformRuntime(private val api: VSBindings) {
    val worlds = ConcurrentHashMap<ServerLevel, PlatformWorld>()
    val supports = ConcurrentHashMap<PhysicsRigidBody, BodySupport>()
    val managers = ConcurrentHashMap<PhysicsRigidBody, PlatformWorld>()
    private var warned = false

    fun attach(level: ServerLevel, physics: PhysicsLevel, session: VehicleBody, parts: List<PhysicsRigidBody>, radius: Double) {
        if (!physics.world.isOverlapFilterEnabled) {
            if (!warned) LogUtils.getLogger().warn("No Spark pair filter, disabling moving platform proxies")
            warned = true
            return
        }
        val manager = worlds.computeIfAbsent(level) { PlatformWorld(physics, VSPlatformSource(level, api)) }
        if (manager.physics === physics) manager.attach(session, parts, radius)
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    fun filter(event: NeedsCollisionEvent) {
        val a = event.pcoA
        val b = event.pcoB
        val proxy = a as? DeckBody ?: b as? DeckBody ?: return
        if (!proxy.manager.accepts(if (proxy === a) b else a)) event.shouldCollide = false
    }

    @SubscribeEvent
    fun beforeSolve(event: PhysicsLevelTickEvent.Pre) {
        val level = event.level.mcLevel as? ServerLevel ?: return
        val manager = worlds[level] ?: return
        if (manager.physics === event.level) manager.beforeSolve()
    }

    @SubscribeEvent
    fun tick(event: TickEvent.LevelTickEvent) {
        if (event.phase != TickEvent.Phase.END) return
        val level = event.level as? ServerLevel ?: return
        worlds[level]?.collect(level.gameTime)
    }

    @SubscribeEvent
    fun block(event: BlockEvent) {
        val level = event.level as? ServerLevel ?: return
        if (level.server.isSameThread) worlds[level]?.dirty(event.pos)
    }

    @SubscribeEvent
    fun unload(event: LevelEvent.Unload) {
        val level = event.level as? ServerLevel ?: return
        val manager = worlds.remove(level) ?: return
        val physics = manager.physics
        managers.entries.removeIf { (body, owner) ->
            if (owner !== manager) false else {
                supports.remove(body)
                true
            }
        }
        if (!physics.isTaskOfficeClosed) physics.submitImmediateTask(PPhase.ALL) { manager.close() }
    }
}
