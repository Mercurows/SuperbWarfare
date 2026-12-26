package com.atsuishio.superbwarfare.compat.aeronautics

import cn.solarmoon.spark_core.api.physicsLevelOrNull
import cn.solarmoon.spark_core.event.NeedsCollisionEvent
import cn.solarmoon.spark_core.event.PhysicsLevelTickEvent
import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import com.atsuishio.superbwarfare.compat.movingplatform.DeckBody
import com.atsuishio.superbwarfare.compat.movingplatform.PlatformRuntime
import com.atsuishio.superbwarfare.compat.movingplatform.PlatformWorld
import com.atsuishio.superbwarfare.compat.sable.SableQueries
import com.atsuishio.superbwarfare.config.server.VehicleConfig
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.physics.VehicleBody
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import com.jme3.bullet.objects.PhysicsRigidBody
import com.mojang.logging.LogUtils
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer
import dev.ryanhcode.sable.api.sublevel.SubLevelObserver
import dev.ryanhcode.sable.neoforge.event.ForgeSablePrePhysicsTickEvent
import dev.ryanhcode.sable.sublevel.SubLevel
import dev.ryanhcode.sable.sublevel.storage.SubLevelRemovalReason
import dev.ryanhcode.sable.sublevel.system.SubLevelPhysicsSystem
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.phys.AABB
import net.neoforged.bus.api.EventPriority
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent
import net.neoforged.neoforge.event.level.BlockEvent
import net.neoforged.neoforge.event.level.LevelEvent
import net.neoforged.neoforge.event.tick.LevelTickEvent
import org.joml.Quaterniond
import org.joml.Vector3d

class SablePlatformRuntime : PlatformRuntime() {
    private val observed = java.util.WeakHashMap<SubLevelContainer, Boolean>()
    private val observer = object : SubLevelObserver {
        override fun onSubLevelRemoved(subLevel: SubLevel, reason: SubLevelRemovalReason) {
            val level = subLevel.level as? ServerLevel ?: return
            if (!level.server.isSameThread) return
            val manager = worlds[level] ?: return
            val source = manager.source as SablePlatformSource
            val key = source.frame(subLevel.uniqueId)?.key ?: return
            if (source.identity.matches(key, subLevel)) {
                source.identity.remove(subLevel.uniqueId)
                manager.invalidate(key)
            }
        }
    }

    private var warned = false

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    fun join(event: EntityJoinLevelEvent) {
        val vehicle = event.entity as? VehicleEntity ?: return
        val level = event.level as? ServerLevel ?: return
        if (!VehicleConfig.SABLE_PLATFORMS.get() || !VehiclePhysics.supportsPhysics(vehicle)) return
        val pose = SableQueries.pose(level, vehicle.position()) ?: return
        val point = pose.transformPosition(Vector3d(vehicle.x, vehicle.y, vehicle.z))
        val angles = Quaterniond(pose.orientation()).normalize()
            .rotateYXZ(Math.toRadians(-vehicle.yRot.toDouble()), Math.toRadians(vehicle.xRot.toDouble()),
                Math.toRadians(vehicle.roll.toDouble())).getEulerAnglesYXZ(Vector3d())
        if (!point.isFinite || !angles.isFinite) return
        val yaw = Math.toDegrees(-angles.y).toFloat()
        val pitch = Math.toDegrees(angles.x).toFloat()
        vehicle.moveTo(point.x, point.y, point.z, yaw, pitch)
        vehicle.yRotO = yaw
        vehicle.xRotO = pitch
        vehicle.serverYaw = yaw
        vehicle.serverPitch = pitch
        vehicle.roll = Math.toDegrees(angles.z).toFloat()
        vehicle.prevRoll = vehicle.roll
    }

    private fun available(physics: PhysicsLevel): Boolean {
        if (!VehicleConfig.SABLE_PLATFORMS.get() || physics.isTaskOfficeClosed) return false
        if (physics.world.isOverlapFilterEnabled) return true
        if (!warned) LogUtils.getLogger().warn("No Spark pair filter, disabling moving platform proxies")
        warned = true
        return false
    }

    private fun manager(level: ServerLevel, physics: PhysicsLevel, action: (PlatformWorld) -> Unit) {
        worlds.compute(level) { _, old ->
            if (physics.isTaskOfficeClosed || level.physicsLevelOrNull !== physics) return@compute old
            val current = if (old?.physics === physics) old else {
                if (old != null) shutdown(old)
                PlatformWorld(physics, SablePlatformSource(level))
            }
            action(current)
            current
        }
    }

    override fun terrainReady(level: ServerLevel, physics: PhysicsLevel, session: VehicleBody, radius: Double): Boolean {
        if (!available(physics) || SubLevelPhysicsSystem.get(level) == null) return true
        val pos = session.currentSample.position
        val bounds = AABB(pos, pos).inflate(radius + 4.0)
        if (level.platforms(bounds).none()) return true
        var ready = true
        manager(level, physics) { ready = it.prepare(session, bounds, level.gameTime) }
        return ready
    }

    override fun attach(level: ServerLevel, physics: PhysicsLevel, session: VehicleBody,
                        parts: List<PhysicsRigidBody>, radius: Double) {
        if (available(physics)) manager(level, physics) { it.attach(session, parts, radius) }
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
    fun tick(event: LevelTickEvent.Post) {
        val level = event.level as? ServerLevel ?: return
        val manager = worlds[level] ?: return
        if (!level.server.isSameThread) return
        if (!VehicleConfig.SABLE_PLATFORMS.get() || manager.physics !== level.physicsLevelOrNull ||
            manager.physics.isTaskOfficeClosed || manager.empty) {
            if (worlds.remove(level, manager)) shutdown(manager)
            return
        }
        val container = SubLevelContainer.getContainer(level)
        if (container != null && observed.put(container, true) == null) container.addObserver(observer)
        manager.collect(level.gameTime)
    }

    @SubscribeEvent
    fun prePhysics(event: ForgeSablePrePhysicsTickEvent) {
        val system = event.physicsSystem
        val level = system.level
        val manager = worlds[level] ?: return
        if (!level.server.isSameThread || manager.physics !== level.physicsLevelOrNull) return
        val valid = event.timeStep.isFinite() && event.timeStep > 0 && !system.paused
        val source = manager.source as SablePlatformSource
        if (valid) source.advance(event.timeStep)
        source.reactions.consume(system, manager, valid)
    }

    @SubscribeEvent
    fun placed(event: BlockEvent.EntityPlaceEvent) = dirty(event)

    @SubscribeEvent
    fun broken(event: BlockEvent.BreakEvent) = dirty(event)

    @SubscribeEvent
    fun neighbor(event: BlockEvent.NeighborNotifyEvent) = dirty(event)

    private fun dirty(event: BlockEvent) {
        val level = event.level as? ServerLevel ?: return
        if (level.server.isSameThread) worlds[level]?.dirty(event.pos)
    }

    @SubscribeEvent
    fun unload(event: LevelEvent.Unload) {
        val level = event.level as? ServerLevel ?: return
        worlds.remove(level)?.let(::shutdown)
    }
}
