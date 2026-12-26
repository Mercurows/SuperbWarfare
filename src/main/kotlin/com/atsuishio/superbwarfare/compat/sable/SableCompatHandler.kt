package com.atsuishio.superbwarfare.compat.sable

import com.atsuishio.superbwarfare.compat.CompatHolder
import com.atsuishio.superbwarfare.compat.aeronautics.AeronauticsCompat
import com.atsuishio.superbwarfare.entity.projectile.IAdvancedHitDetection
import com.atsuishio.superbwarfare.tools.CustomExplosion
import net.minecraft.world.entity.Entity
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.ExplosionDamageCalculator
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import net.neoforged.fml.ModList
import java.util.function.Predicate

object SableCompatHandler {

    class MuzzleLightFrame(val eye: Vec3, val muzzle: Vec3, val direction: Vec3)

    @JvmStatic
    fun hasMod() = ModList.get().isLoaded(CompatHolder.SABLE)

    @JvmStatic
    fun muzzleLightFrame(holder: Entity, eye: Vec3, muzzle: Vec3, direction: Vec3): MuzzleLightFrame? {
        if (!hasMod()) return null
        return SableQueries.muzzleLightFrame(holder, eye, muzzle, direction)
    }

    @JvmStatic
    fun muzzleLightPointToWorld(holder: Entity, point: Vec3): Vec3? {
        if (!hasMod()) return null
        return SableQueries.muzzleLightPointToWorld(holder, point)
    }

    @JvmStatic
    fun muzzleLightDirectionToWorld(holder: Entity, direction: Vec3): Vec3? {
        if (!hasMod()) return null
        return SableQueries.muzzleLightDirectionToWorld(holder, direction)
    }

    @JvmStatic
    fun collectSubLevelBlockCollisions(level: Level, worldSearchBox: AABB, targetList: MutableList<AABB>) {
        if (!hasMod()) return
        SableQueries.collectSubLevelBlockCollisions(level, worldSearchBox, targetList)
    }

    @JvmStatic
    fun rayTraceBlocksWithSable(
        world: Level,
        context: ClipContext,
        ignorePredicate: Predicate<BlockState>
    ): BlockHitResult {
        val vanilla = IAdvancedHitDetection.rayTraceVanillaBlocks(world, context, ignorePredicate)
        val hit = AeronauticsCompat.rayTraceBlocks(world, context.from, context.to, ignorePredicate) ?: return vanilla
        return if (vanilla.type == HitResult.Type.MISS ||
            context.from.distanceToSqr(hit.location) < context.from.distanceToSqr(vanilla.location)) hit else vanilla
    }

    @JvmStatic
    fun processExplosionOnSubLevels(
        world: Level,
        center: Vec3,
        radius: Float,
        damage: Float,
        explosion: CustomExplosion,
        damageCalculator: ExplosionDamageCalculator,
        blockDestructionRadius: Float?,
        spherical: Boolean,
        dropBlocks: Boolean
    ) {
        if (!hasMod()) return
        SableQueries.processExplosionOnSubLevels(world, center, radius, damage, explosion, damageCalculator, blockDestructionRadius, spherical, dropBlocks)
    }

    @JvmStatic
    fun isOnSubLevelGround(level: Level, testObbAabb: AABB): Boolean {
        if (!hasMod()) return false
        return SableQueries.isOnSubLevelGround(level, testObbAabb)
    }
}
