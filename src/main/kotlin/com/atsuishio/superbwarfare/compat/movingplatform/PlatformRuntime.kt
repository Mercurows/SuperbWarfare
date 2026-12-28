package com.atsuishio.superbwarfare.compat.movingplatform

import cn.solarmoon.spark_core.event.NeedsCollisionEvent
import cn.solarmoon.spark_core.event.PhysicsLevelTickEvent
import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import cn.solarmoon.spark_core.util.PPhase
import com.atsuishio.superbwarfare.compat.valkyrienskies.VSBindings
import com.atsuishio.superbwarfare.compat.valkyrienskies.VSPlatformSource
import com.atsuishio.superbwarfare.compat.valkyrienskies.VSReactions
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.physics.VehicleBody
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import com.jme3.bullet.objects.PhysicsRigidBody
import com.mojang.logging.LogUtils
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.phys.AABB
import net.minecraftforge.event.TickEvent
import net.minecraftforge.event.entity.EntityJoinLevelEvent
import net.minecraftforge.event.level.BlockEvent
import net.minecraftforge.event.level.LevelEvent
import net.minecraftforge.eventbus.api.EventPriority
import net.minecraftforge.eventbus.api.SubscribeEvent
import org.joml.Quaterniond
import org.joml.Vector3d
import java.util.concurrent.ConcurrentHashMap

internal class PlatformRuntime(private val api: VSBindings) {
    val worlds = ConcurrentHashMap<ServerLevel, PlatformWorld>()
    val supports = ConcurrentHashMap<PhysicsRigidBody, BodySupport>()
    val managers = ConcurrentHashMap<PhysicsRigidBody, PlatformWorld>()
    private var warned = false
    private val reactions by lazy {
        try {
            VSReactions(worlds.values).register()
        } catch (error: LinkageError) {
            LogUtils.getLogger().warn("VS vehicle forces unavailable", error)
        } catch (error: Exception) {
            LogUtils.getLogger().warn("VS vehicle forces unavailable", error)
        }
    }

    // A container can place its vehicle at a shipyard block. Convert before section
    // indexing and before the physics session and OBBs capture their initial pose.
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    fun join(event: EntityJoinLevelEvent) {
        val vehicle = event.entity as? VehicleEntity ?: return
        val level = event.level as? ServerLevel ?: return
        val ship = api.managing(level, vehicle.blockX shr 4, vehicle.blockZ shr 4) ?: return
        if (!VehiclePhysics.supportsPhysics(vehicle)) return
        val matrix = api.toWorld(ship) ?: return
        val point = matrix.transformPosition(Vector3d(vehicle.x, vehicle.y, vehicle.z))
        val angles = matrix.getUnnormalizedRotation(Quaterniond()).normalize()
            .rotateYXZ(Math.toRadians(-vehicle.yRot.toDouble()), Math.toRadians(vehicle.xRot.toDouble()),
                Math.toRadians(vehicle.roll.toDouble())).getEulerAnglesYXZ(Vector3d())
        if (!point.isFinite || !angles.isFinite) return
        val yaw = Math.toDegrees(-angles.y).toFloat()
        val pitch = Math.toDegrees(angles.x).toFloat()
        vehicle.moveTo(point.x, point.y, point.z, yaw, pitch)
        vehicle.serverYaw = yaw
        vehicle.serverPitch = pitch
        vehicle.roll = Math.toDegrees(angles.z).toFloat()
        vehicle.prevRoll = vehicle.roll
    }

    fun terrainReady(level: ServerLevel, physics: PhysicsLevel, session: VehicleBody, radius: Double): Boolean {
        val pos = session.currentSample.position
        val bounds = AABB(pos, pos).inflate(radius + 4.0)
        if (api.intersecting(level, bounds)?.iterator()?.hasNext() != true) return true
        var ready = false
        worlds.compute(level) { _, existing ->
            val manager = existing ?: PlatformWorld(physics, VSPlatformSource(level, api))
            ready = manager.prepare(session, bounds, level.gameTime)
            manager
        }
        return ready
    }

    fun retire(level: ServerLevel, manager: PlatformWorld) {
        if (manager.empty) worlds.computeIfPresent(level) { _, active ->
            active.takeUnless { it === manager && it.empty }
        }
    }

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
        if (manager.physics === event.level) {
            manager.beforeSolve()
            retire(level, manager)
        }
    }

    @SubscribeEvent
    fun tick(event: TickEvent.LevelTickEvent) {
        if (event.phase != TickEvent.Phase.END) return
        val level = event.level as? ServerLevel ?: return
        val manager = worlds[level] ?: return
        reactions
        manager.collect(level.gameTime)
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
