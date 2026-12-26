package com.atsuishio.superbwarfare.compat.movingplatform

import net.minecraft.core.BlockPos
import net.minecraft.world.entity.Entity
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import java.util.function.Predicate
import com.atsuishio.superbwarfare.compat.valkyrienskies.ValkyrienSkiesCompat as Platform

/**
 * Shared call sites across Minecraft versions. Only this adapter selects the branch's implementation.
 * Positions include translation, directions do not. Unmanaged inputs pass through unchanged.
 */
object MovingPlatformCompat {
    internal fun initialize() = Platform.initialize()

    fun toWorldSpace(level: Level, pos: Vec3): Vec3 = Platform.toWorldSpace(level, pos)

    fun toWorldSpace(entity: Entity): Vec3 = Platform.toWorldSpace(entity)

    /** Transform an interpolated point using the entity's platform. */
    fun toWorldPos(pos: Vec3, entity: Entity): Vec3 = Platform.toWorldPos(pos, entity)

    fun toWorldDirection(level: Level, pos: Vec3, direction: Vec3): Vec3 =
        Platform.toWorldDirection(level, pos, direction)

    fun toWorldDirection(entity: Entity, direction: Vec3): Vec3 = Platform.toWorldDirection(entity, direction)

    /** Degrees, or null if no platform owns the position or entity. */
    fun platformYaw(level: Level, pos: Vec3): Double? = Platform.getShipYaw(level, pos)

    fun platformYaw(entity: Entity): Float? = Platform.getShipYaw(entity)

    /** Nearest platform block hit in world coordinates. Vanilla hit selection stays with the caller. */
    fun rayTraceBlocks(
        level: Level, from: Vec3, to: Vec3, ignore: Predicate<BlockState>
    ): Pair<Vec3, BlockPos>? = Platform.rayTraceShipBlocks(level, from, to, ignore)

    fun interface BlockTransformCache {
        /** Null leaves the original world block in use. */
        fun toLocalBlock(worldPos: BlockPos): BlockPos?
    }

    fun blockTransforms(level: Level, bounds: AABB): BlockTransformCache =
        Platform.ShipTransformCache.create(level, bounds)
}
