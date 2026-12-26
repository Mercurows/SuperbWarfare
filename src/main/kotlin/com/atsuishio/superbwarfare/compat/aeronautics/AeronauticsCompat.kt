package com.atsuishio.superbwarfare.compat.aeronautics

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.compat.movingplatform.MovingPlatformCompat.MuzzleLightFrame
import com.atsuishio.superbwarfare.compat.movingplatform.PlatformFrame
import com.atsuishio.superbwarfare.compat.movingplatform.PlatformRuntime
import com.atsuishio.superbwarfare.compat.sable.SableCompatHandler
import com.atsuishio.superbwarfare.compat.sable.SableQueries
import com.atsuishio.superbwarfare.tools.CustomExplosion
import com.atsuishio.superbwarfare.tools.OBB
import com.mojang.logging.LogUtils
import dev.ryanhcode.sable.companion.SableCompanion
import dev.ryanhcode.sable.sublevel.system.SubLevelPhysicsSystem
import net.minecraft.core.BlockPos
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.entity.Entity
import net.minecraft.world.level.ExplosionDamageCalculator
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.Vec3
import net.neoforged.neoforge.common.NeoForge
import java.util.*
import java.util.function.Predicate

object AeronauticsCompat {
    @Volatile
    private var active: SablePlatformRuntime? = null

    @JvmStatic
    fun runtime(): PlatformRuntime? = active

    @JvmStatic
    fun isAvailable() = active != null

    /** Returns a detached snapshot for a currently sampled deck. Call on the server thread. */
    @JvmStatic
    fun frame(level: ServerLevel, uuid: UUID): PlatformFrame? {
        if (!level.server.isSameThread) return null
        val source = active?.worlds?.get(level)?.source as? SablePlatformSource ?: return null
        return source.frame(uuid)
    }

    @JvmStatic
    fun platformId(level: Level, pos: BlockPos): UUID? =
        if (isAvailable()) SableQueries.owner(level, pos)?.uniqueId else null

    @JvmStatic
    fun toWorldPos(level: Level, anchor: Vec3, point: Vec3): Vec3 =
        if (isAvailable()) SableQueries.pose(level, anchor)?.transformPosition(point) ?: point else point

    @JvmStatic
    fun toWorldDirection(level: Level, anchor: Vec3, direction: Vec3): Vec3 =
        if (isAvailable()) SableQueries.pose(level, anchor)?.transformNormal(direction) ?: direction else direction

    @JvmStatic
    fun platformYaw(level: Level, pos: Vec3): Double? =
        if (isAvailable()) SableQueries.pose(level, pos)?.heading() else null

    @JvmStatic
    fun renderBlockBounds(level: Level, pos: BlockPos, bounds: AABB): OBB? =
        if (isAvailable() && level.isClientSide) SablePreview.bounds(level, pos, bounds) else null

    /** World hit point and normal, plot block position. Does not trace vanilla terrain. */
    @JvmStatic
    @JvmOverloads
    fun rayTraceBlocks(level: Level, from: Vec3, to: Vec3, ignore: Predicate<BlockState> = Predicate { false }): BlockHitResult? =
        if (isAvailable()) SableQueries.rayTracePlatforms(level, from, to, ignore) else null

    @JvmStatic
    fun muzzleLightFrame(holder: Entity, eye: Vec3, muzzle: Vec3, direction: Vec3): MuzzleLightFrame? {
        if (!isAvailable()) return null
        val frame = SableCompatHandler.muzzleLightFrame(holder, eye, muzzle, direction) ?: return null
        return MuzzleLightFrame(frame.eye, frame.muzzle, frame.direction)
    }

    @JvmStatic
    fun muzzleLightPointToWorld(holder: Entity, point: Vec3): Vec3? =
        if (!isAvailable()) null else SableCompatHandler.muzzleLightPointToWorld(holder, point)

    @JvmStatic
    fun muzzleLightDirectionToWorld(holder: Entity, direction: Vec3): Vec3? =
        if (!isAvailable()) null else SableCompatHandler.muzzleLightDirectionToWorld(holder, direction)

    @JvmStatic
    fun queueExplosion(
        level: ServerLevel, center: Vec3, radius: Float, damage: Float, explosion: CustomExplosion,
        damageCalculator: ExplosionDamageCalculator, blockDestructionRadius: Float?, spherical: Boolean, dropBlocks: Boolean
    ) {
        if (!isAvailable()) return
        Mod.queueServerWork(1) {
            if (!level.server.isStopped) {
                SableCompatHandler.processExplosionOnSubLevels(
                    level, center, radius, damage, explosion, damageCalculator, blockDestructionRadius, spherical, dropBlocks
                )
            }
        }
    }

    internal fun initialize(): PlatformRuntime? {
        if (!SableCompatHandler.hasMod()) return null
        return try {
            SableCompanion.INSTANCE
            SubLevelPhysicsSystem::class.java.getMethod("get", Level::class.java)
            SablePlatformRuntime().also {
                NeoForge.EVENT_BUS.register(it)
                active = it
            }
        } catch (error: LinkageError) {
            unavailable(error)
        } catch (error: Exception) {
            unavailable(error)
        }
    }

    private fun unavailable(error: Throwable): PlatformRuntime? {
        LogUtils.getLogger().warn("Sable platform bindings unavailable", error)
        return null
    }
}
