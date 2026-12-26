package com.atsuishio.superbwarfare.compat.aeronautics

import com.atsuishio.superbwarfare.compat.CompatHolder
import com.atsuishio.superbwarfare.compat.movingplatform.PlatformKey
import com.atsuishio.superbwarfare.compat.movingplatform.PlatformWorld
import com.atsuishio.superbwarfare.compat.movingplatform.Rotation
import com.atsuishio.superbwarfare.compat.movingplatform.ShipImpulse
import com.atsuishio.superbwarfare.config.server.VehicleConfig
import com.mojang.logging.LogUtils
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer
import dev.ryanhcode.sable.physics.impl.rapier.RapierPhysicsPipeline
import dev.ryanhcode.sable.sublevel.ServerSubLevel
import dev.ryanhcode.sable.sublevel.system.SubLevelPhysicsSystem
import net.minecraft.world.phys.Vec3
import net.neoforged.fml.ModList
import org.joml.Vector3d

/** Owned by a single server world. Only Sable Pre may resolve a handle and apply a batch. */
class SableReactions {
    private var failed = false
    private var enabled = false
    private var dropped = 0L
    private var applied = 0L
    private val diagnostics = java.lang.Boolean.getBoolean("sbw.platform.diagnostics")
    private val version by lazy {
        ModList.get().getModContainerById(CompatHolder.SABLE).orElseThrow().modInfo.version.toString()
    }

    internal fun consume(system: SubLevelPhysicsSystem, world: PlatformWorld, validStep: Boolean) {
        val level = system.level
        val dimension = level.dimension().location().toString()
        val source = world.source as SablePlatformSource
        val requested = validStep && !failed && VehicleConfig.SABLE_PLATFORMS.get() && VehicleConfig.SABLE_REACTIONS.get()
        if (!requested || !enabled) {
            enabled = requested
            world.reactions.retain(emptySet())
            return
        }
        val batch = world.reactions.drain(dimension)
        if (batch.isEmpty()) return
        val start = System.nanoTime()
        for ((key, impulse) in batch) {
            try {
                if (failed || !impulse.finite || !apply(system, source, key, impulse)) dropped++ else applied++
            } catch (error: LinkageError) {
                disable(key, error)
            } catch (error: Exception) {
                disable(key, error)
            }
        }
        if (diagnostics && level.gameTime % 20 == 0L) {
            LogUtils.getLogger().info("Sable {} applied={} dropped={} batch={} writeNs={}",
                dimension, applied, dropped, batch.size, System.nanoTime() - start)
        }
    }

    private fun apply(system: SubLevelPhysicsSystem, source: SablePlatformSource,
                      key: PlatformKey, impulse: ShipImpulse): Boolean {
        if (version != "1.2.2" || system.pipeline !is RapierPhysicsPipeline ||
            !System.getProperty("os.name").startsWith("Windows") || System.getProperty("os.arch") != "amd64") {
            failed = true
            LogUtils.getLogger().warn("Uncalibrated Sable {} backend {}, disabling vehicle impulses", version, system.pipeline)
            return false
        }
        val uuid = source.identity.owner(key) ?: return false
        val level = system.level
        val ship = SubLevelContainer.getContainer(level)?.getSubLevel(uuid) as? ServerSubLevel ?: return false
        if (ship.level !== level || ship.isRemoved || !source.identity.matches(key, ship)) return false
        val frame = source.frame(uuid) ?: return false
        val pose = ship.logicalPose()
        if (frame.paused || !pose.rigid() || frame.localPivot != pose.rotationPoint().minecraft()) return false
        val center = ship.massTracker.centerOfMass ?: return false
        if (center.distanceSquared(pose.rotationPoint()) > 1e-10) return false
        val current = pose.frame(key, frame.sequence, source.simulationSeconds, false, Vec3.ZERO, Vec3.ZERO) ?: return false
        if (!current.continuousFrom(frame)) return false
        val handle = system.getPhysicsHandle(ship) ?: return false
        if (!handle.isValid) return false
        val local = toLocal(current.rotation, impulse)
        handle.applyLinearAndAngularImpulse(local.linear.vector(), local.angular.vector())
        return true
    }

    private fun disable(key: PlatformKey, error: Throwable) {
        failed = true
        LogUtils.getLogger().warn("Disabled Sable {} feedback on {} dropped={}", version, key, ++dropped, error)
    }

    private fun Vec3.vector() = Vector3d(x, y, z)

    companion object {
        /** Rapier 1.2.2 accepts integrated impulses in body axes about the center of mass. */
        @JvmStatic
        fun toLocal(rotation: Rotation, world: ShipImpulse) =
            ShipImpulse(rotation.inverse(world.linear), rotation.inverse(world.angular))
    }
}
