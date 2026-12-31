package com.atsuishio.superbwarfare.entity.vehicle.fastrope

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleDismountUtils
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleEntityCollisionUtils
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.tags.BlockTags
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.Pose
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import net.minecraft.world.phys.shapes.Shapes

object FastRopePath {
    const val EPS = 0.0001

    fun box(rider: LivingEntity, point: Vec3): AABB = rider.getLocalBoundsForPose(Pose.STANDING).move(point)

    // 载具与乘客同步移动
    fun blocked(source: VehicleEntity, area: AABB, sourceArea: AABB = area): Boolean =
        VehicleDismountUtils.intersectsVehicleBody(source, sourceArea) ||
                VehicleEntityCollisionUtils.nearby(source, area).any {
                    it !== source && VehicleDismountUtils.intersectsVehicleBody(it, area)
                }

    // 用站姿碰撞箱裁剪整条路径，防止中心射线漏掉屋檐和半砖
    fun floor(rider: LivingEntity, source: VehicleEntity, point: Vec3, depth: Double): Double? {
        val level = rider.level()
        val box = box(rider, point)
        val column = box.expandTowards(0.0, -depth - EPS, 0.0)
        if (!level.worldBorder.isWithinBounds(column) ||
            !level.hasChunksAt(
                BlockPos.containing(column.minX, column.minY, column.minZ),
                BlockPos.containing(column.maxX, column.maxY, column.maxZ)
            )
        ) return null
        if (level.getBlockCollisions(rider, box).iterator().hasNext()) return null
        val distance = -Shapes.collide(Direction.Axis.Y, box, level.getBlockCollisions(rider, column), -depth - EPS)
        if (distance > depth + EPS / 2 || distance < 0) return null
        val path = box.expandTowards(0.0, -distance, 0.0)
        if (blocked(source, path) || level.containsAnyLiquid(path.deflate(EPS))) return null
        val foot = point.subtract(0.0, distance, 0.0)
        val below = BlockPos.containing(foot.x, foot.y - EPS, foot.z)
        val state = level.getBlockState(below)
        if (state.`is`(Blocks.MAGMA_BLOCK) || state.`is`(Blocks.CACTUS) ||
            state.`is`(Blocks.CAMPFIRE) || state.`is`(Blocks.SOUL_CAMPFIRE) ||
            level.getBlockState(BlockPos.containing(foot)).`is`(BlockTags.FIRE)
        ) return null
        val support = AABB(foot.x - EPS, foot.y - EPS, foot.z - EPS, foot.x + EPS, foot.y, foot.z + EPS)
        if (!level.getBlockCollisions(rider, support).iterator().hasNext()) return null
        return distance
    }
}
