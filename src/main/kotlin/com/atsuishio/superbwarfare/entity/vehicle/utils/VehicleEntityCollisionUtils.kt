package com.atsuishio.superbwarfare.entity.vehicle.utils

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.Pose
import net.minecraft.world.entity.player.Player
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.joml.Vector3d

/**
 * 载具 OBB 对玩家姿势空间的影响。
 *
 * OBB 模式载具（[VehicleEntity.enableAABB] 为 false）不是原版可碰撞实体，所以原版
 * `Player#updatePlayerPose` 的「站不下就蹲下/匍匐」回退看不到它们的 OBB。这里把载具 OBB 作为
 * 姿势占位物提供给 [EntityMixin]，并在推挤前主动尝试收缩玩家姿势，避免把玩家向下压进地面。
 */
object VehicleEntityCollisionUtils {
    /** 姿势回退顺序，与原版一致：先蹲下，蹲不下再匍匐。 */
    private val FIT_POSES = listOf(Pose.CROUCHING, Pose.SWIMMING)
    private const val SEARCH_INFLATE = 2.0

    /** 玩家在 [poseBox] 姿势下是否会被附近 OBB 载具占位（供 `Entity#canEnterPose` 使用）。 */
    @JvmStatic
    fun blocksPlayerPose(player: Player, poseBox: AABB): Boolean {
        val vehicles = player.level().getEntitiesOfClass(
            VehicleEntity::class.java,
            poseBox.inflate(SEARCH_INFLATE)
        )
        for (vehicle in vehicles) {
            if (!isPoseBlocker(vehicle, player)) continue
            if (VehicleObbSpace.intersectsPoseBlocker(vehicle.getOBBs(), poseBox, VehicleObbSpace.POSE_CLEARANCE)) return true
        }
        return false
    }

    /**
     * 若玩家当前姿势被 [vehicle] 的 OBB 占住，尝试按原版顺序改成蹲下/匍匐。
     *
     * @return 是否成功换成更矮的姿势（调用方随后可重新检查碰撞）
     */
    @JvmStatic
    fun tryFitPlayerUnderVehicle(vehicle: VehicleEntity, player: Player): Boolean {
        if (!isPoseBlocker(vehicle, player)) return false
        if (player.isPassenger || player.isSpectator || player.isDeadOrDying) return false
        val obbs = vehicle.getOBBs()
        if (!VehicleObbSpace.intersectsPoseBlocker(obbs, player.boundingBox, VehicleObbSpace.POSE_CLEARANCE)) return false
        for (pose in FIT_POSES) {
            val candidate = player.getDimensions(pose).makeBoundingBox(player.position()).deflate(1.0e-7)
            // 方块/原版可碰撞实体仍要允许该姿势；只忽略本载具的 OBB（上面已单独检查）
            if (!player.level().noCollision(player, candidate)) continue
            if (VehicleObbSpace.intersectsPoseBlocker(obbs, candidate, VehicleObbSpace.POSE_CLEARANCE)) continue
            player.setPose(pose)
            player.refreshDimensions()
            return true
        }
        return false
    }

    /**
     * Clip the actual requested move before it commits a position, not a stale tick velocity.
     * Only new entry is blocked; existing penetration still reaches the vehicle's crush handler.
     * No pinning: gravity, backing out and subsequent safe moves remain possible.
     */
    @JvmStatic
    fun clipPlayerCrawlMovement(player: Player, movement: Vec3): Vec3 {
        if (player.noPhysics || player.isPassenger || player.isSpectator || player.isDeadOrDying) return movement
        // Server packets may otherwise overwrite a move() cancelled by a full crush pin.
        // Partial pressure is handled once by MOVEMENT_SPEED, never rescaled per packet.
        if (VehicleCrushUtils.response(player).pinned) return Vec3.ZERO
        if (!player.onGround() || movement.horizontalDistanceSqr() < 1.0e-12) return movement
        val bounds = player.boundingBox
        val height = player.getDimensions(Pose.SWIMMING).height.toDouble()
        val probe = AABB(bounds.minX, bounds.minY, bounds.minZ, bounds.maxX, bounds.minY + height, bounds.maxZ)
            .deflate(1.0e-4)
        val center = Vector3d((probe.minX + probe.maxX) * 0.5, (probe.minY + probe.maxY) * 0.5, (probe.minZ + probe.maxZ) * 0.5)
        val half = Vector3d(probe.xsize * 0.5, probe.ysize * 0.5, probe.zsize * 0.5)
        val obstacles = mutableListOf<VehicleCrawlSpace.Obstacle>()
        val search = probe.expandTowards(movement).inflate(SEARCH_INFLATE)
        for (vehicle in player.level().getEntitiesOfClass(VehicleEntity::class.java, search)) {
            if (!isPoseBlocker(vehicle, player)) continue
            for (obb in vehicle.getOBBs()) {
                if (!VehicleObbSpace.isPoseBlocking(obb)) continue
                obstacles.add(VehicleCrawlSpace.Obstacle(obb.center, obb.extents, obb.rotation))
            }
        }
        if (obstacles.isEmpty()) return movement
        val clipped = VehicleCrawlSpace.slideMovement(center, half, Vector3d(movement.x, movement.y, movement.z), obstacles)
        val slide = Vec3(clipped.x, clipped.y, clipped.z)
        if (slide.distanceToSqr(movement) < 1.0e-20) return movement
        // A rotated face can redirect motion into terrain that vanilla did not check on its
        // original path. If that happens, conservatively retain only the original safe approach.
        val terrain = Entity.collideBoundingBox(player, slide, bounds, player.level(),
            player.level().getEntityCollisions(player, bounds.expandTowards(slide)))
        if (kotlin.math.abs(terrain.x - slide.x) > 1.0e-8 || kotlin.math.abs(terrain.z - slide.z) > 1.0e-8 ||
            terrain.y + 1.0e-8 < slide.y && slide.y > 0.0) {
            val sweep = Vector3d(movement.x, movement.y.coerceAtLeast(0.0), movement.z)
            var fraction = 1.0
            for (obstacle in obstacles) fraction = kotlin.math.min(fraction, VehicleCrawlSpace.safeFraction(
                center, half, sweep, obstacle.center, obstacle.half, obstacle.rotation))
            val approach = VehicleCrawlSpace.clippedMovement(Vector3d(movement.x, movement.y, movement.z), fraction)
            return Vec3(approach.x, approach.y, approach.z)
        }
        return slide
    }

    private fun isPoseBlocker(vehicle: VehicleEntity, player: Player): Boolean {
        if (vehicle === player.vehicle) return false
        if (!vehicle.isAlive || vehicle.isRemoved || vehicle.noPhysics) return false
        // AABB 载具已经是原版可碰撞实体，原版姿势回退本身就会处理
        if (vehicle.enableAABB()) return false
        if (vehicle.getPassengers().contains(player)) return false
        return true
    }
}
