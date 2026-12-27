package com.atsuishio.superbwarfare.compat.movingplatform

import cn.solarmoon.spark_core.physics.body.PhysicsBodyEvent
import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import com.atsuishio.superbwarfare.physics.VehicleBody
import com.atsuishio.superbwarfare.physics.terrain.GroundContactDecision
import com.atsuishio.superbwarfare.physics.terrain.SupportBottomQuery
import com.atsuishio.superbwarfare.tools.OBB
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Vector3f
import com.simsilica.mathd.Vec3d
import net.minecraft.core.BlockPos
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.entity.Entity
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import net.minecraftforge.common.MinecraftForge
import org.joml.Quaterniond
import org.joml.Vector3d
import java.util.function.Predicate

/**
 * Shared call sites across Minecraft versions. Only this adapter selects the branch's implementation.
 * Positions include translation, directions do not. Unmanaged inputs pass through unchanged.
 */
object MovingPlatformCompat {
    internal fun initialize() = Unit

    fun toWorldSpace(level: Level, pos: Vec3): Vec3 = pos

    fun toWorldSpace(entity: Entity): Vec3 = entity.position()

    /** Transform an interpolated point using the entity's platform. */
    fun toWorldPos(pos: Vec3, entity: Entity): Vec3 = pos

    fun toWorldDirection(level: Level, pos: Vec3, direction: Vec3): Vec3 =
        direction

    fun toWorldDirection(entity: Entity, direction: Vec3): Vec3 = direction

    /** Degrees, or null if no platform owns the position or entity. */
    fun platformYaw(level: Level, pos: Vec3): Double? = null

    fun platformYaw(entity: Entity): Float? = null

    /** Nearest platform block hit in world coordinates. Vanilla hit selection stays with the caller. */
    fun rayTraceBlocks(
        level: Level, from: Vec3, to: Vec3, ignore: Predicate<BlockState>
    ): Pair<Vec3, BlockPos>? = null

    fun interface BlockTransformCache {
        /** Null leaves the original world block in use. */
        fun toLocalBlock(worldPos: BlockPos): BlockPos?
    }

    fun blockTransforms(level: Level, bounds: AABB): BlockTransformCache =
        BlockTransformCache { null }
}
