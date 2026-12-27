package com.atsuishio.superbwarfare.entity.vehicle.utils

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.Pose
import net.minecraft.world.entity.vehicle.DismountHelper
import net.minecraft.world.level.Level
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

private const val SEARCH_STEP = 0.5
private const val SEARCH_DIRECTIONS = 24

/**
 * 载具下车位置安全检查与附近落点搜索。
 *
 * 翻车后，模型骨骼定位的下车点可能已经陷进地形或被车体压住，直接传送会让乘客卡进方块、
 * 与车体碰撞甚至受到碾压伤害。这里先用原下车点精确尝试，失败后在附近按由近到远的环形
 * 采样寻找同时满足以下条件的落点：
 * - 乘客对应姿势的碰撞箱不与方块/世界边界相交；
 * - 乘客碰撞箱不与任何载具车体 OBB（AABB 载具则为包围盒）相交；
 * - 优先选择脚下有有效地面的位置。
 */
object VehicleDismountUtils {
    private const val MIN_SEARCH_RADIUS = 2.0
    private const val MAX_SEARCH_RADIUS = 16.0
    private const val SEARCH_MARGIN = 1.5
    private const val VERTICAL_PADDING = 2.0

    data class Placement(val position: Vec3, val pose: Pose)

    /**
     * @param vehicle 要下车的载具
     * @param passenger 要下车的乘客
     * @param preferred 优先尝试的下车点
     * @param exactPreferred 为 true 时优先接受与 [preferred] 完全相同的安全落点；
     *        为 false 时先尝试 [preferred] 所在位置的地面带，避免返回悬空坐标
     */
    @JvmStatic
    @JvmOverloads
    fun findSafePlacement(
        vehicle: VehicleEntity,
        passenger: LivingEntity,
        preferred: Vec3?,
        exactPreferred: Boolean = true,
    ): Placement? {
        val level = vehicle.level()
        val poses = passenger.dismountPoses.ifEmpty { listOf(passenger.pose) }
        val safePreferred = preferred?.takeIf(::isFinite)

        if (exactPreferred && safePreferred != null) {
            val blockers = collectBlockers(vehicle, safePreferred)
            tryAt(level, passenger, poses, blockers, safePreferred)?.let { return it }
        }

        val centers = ArrayList<Vec3>(2)
        if (safePreferred != null) centers += safePreferred
        val vehicleCenter = vehicle.position()
        if (centers.none { it.distanceToSqr(vehicleCenter) < 1.0e-8 }) centers += vehicleCenter

        for (center in centers) {
            val blockers = collectBlockers(vehicle, center)
            searchAround(level, passenger, poses, blockers, vehicle, center)?.let { return it }
        }
        return null
    }

    private fun searchAround(
        level: Level,
        passenger: LivingEntity,
        poses: List<Pose>,
        blockers: List<VehicleEntity>,
        vehicle: VehicleEntity,
        center: Vec3,
    ): Placement? = searchFallbackPlacement(
        center = center,
        radius = searchRadius(vehicle, center),
        range = verticalRange(vehicle, center),
        floorAt = { x, z, range, referenceY -> floorCandidates(level, x, z, range, referenceY) },
        tryAt = { pos -> tryAt(level, passenger, poses, blockers, pos) },
    )

    private fun tryAt(
        level: Level,
        passenger: LivingEntity,
        poses: List<Pose>,
        blockers: List<VehicleEntity>,
        pos: Vec3,
    ): Placement? {
        if (!isFinite(pos)) return null
        for (pose in poses) {
            if (!DismountHelper.canDismountTo(level, pos, passenger, pose)) continue
            val box = passenger.getLocalBoundsForPose(pose).move(pos)
            if (blockers.any { intersectsVehicleBody(it, box) }) continue
            return Placement(pos, pose)
        }
        return null
    }

    private fun intersectsVehicleBody(vehicle: VehicleEntity, box: AABB): Boolean {
        if (!vehicle.isAlive || vehicle.isRemoved || vehicle.noPhysics) return false
        val obbs = vehicle.getOBBs()
        if (vehicle.enableAABB() || obbs.isEmpty()) {
            return vehicle.boundingBox.intersects(box)
        }
        return VehicleObbSpace.intersectsPoseBlocker(obbs, box)
    }

    private fun collectBlockers(vehicle: VehicleEntity, center: Vec3): List<VehicleEntity> {
        val radius = searchRadius(vehicle, center)
        val vertical = max(8.0, radius)
        val area = AABB(
            center.x - radius - 2.0,
            center.y - vertical,
            center.z - radius - 2.0,
            center.x + radius + 2.0,
            center.y + vertical,
            center.z + radius + 2.0,
        )
        val result = LinkedHashSet<VehicleEntity>()
        result += vehicle
        for (other in VehicleEntityCollisionUtils.nearby(vehicle, area)) {
            if (other.isAlive && !other.isRemoved && !other.noPhysics) result += other
        }
        return result.toList()
    }

    private fun searchRadius(vehicle: VehicleEntity, center: Vec3): Double {
        val bounds = vehicle.getCombinedAABB()
        val reach = maxOf(
            abs(center.x - bounds.minX),
            abs(center.x - bounds.maxX),
            abs(center.z - bounds.minZ),
            abs(center.z - bounds.maxZ),
        ) + SEARCH_MARGIN
        return reach.coerceIn(MIN_SEARCH_RADIUS, MAX_SEARCH_RADIUS)
    }

    private fun verticalRange(vehicle: VehicleEntity, center: Vec3): IntRange {
        val bounds = vehicle.getCombinedAABB()
        val low = minOf(center.y, bounds.minY, vehicle.y) - VERTICAL_PADDING
        val high = maxOf(center.y, bounds.maxY, vehicle.y) + VERTICAL_PADDING
        return Mth.floor(low)..Mth.ceil(high).toInt()
    }

    private fun floorCandidates(
        level: Level,
        x: Double,
        z: Double,
        range: IntRange,
        referenceY: Double,
    ): List<Vec3> {
        val blockX = Mth.floor(x)
        val blockZ = Mth.floor(z)
        val heights = ArrayList<Double>(4)
        for (blockY in range) {
            val floorHeight = level.getBlockFloorHeight(BlockPos(blockX, blockY, blockZ))
            if (!DismountHelper.isBlockFloorValid(floorHeight)) continue
            val y = blockY + floorHeight
            // 不把水下地面当作优先落点；水域场景保留原始高度回退。
            if (level.isWaterAt(BlockPos(blockX, Mth.floor(y + 0.05), blockZ))) continue
            if (heights.none { abs(it - y) < 1.0e-4 }) heights += y
        }
        if (heights.isEmpty()) return emptyList()
        heights.sortBy { abs(it - referenceY) }
        return heights.map { Vec3(x, it, z) }
    }

    private fun isFinite(pos: Vec3): Boolean =
        pos.x.isFinite() && pos.y.isFinite() && pos.z.isFinite()
}

/**
 * 在 [center] 周围按由近到远的顺序搜索落点，便于不依赖完整世界对象的回归测试。
 *
 * 每列候选先尝试 [floorAt] 给出的有效地面的高度，没有地面时才尝试 [center] 的原始高度。
 */
internal fun searchFallbackPlacement(
    center: Vec3,
    radius: Double,
    range: IntRange,
    floorAt: (x: Double, z: Double, range: IntRange, referenceY: Double) -> List<Vec3>,
    tryAt: (Vec3) -> VehicleDismountUtils.Placement?,
): VehicleDismountUtils.Placement? {
    val centerFloors = floorAt(center.x, center.z, range, center.y)
    for (pos in centerFloors) {
        tryAt(pos)?.let { return it }
    }
    if (centerFloors.isEmpty()) {
        tryAt(center)?.let { return it }
    }

    val rings = ceil(radius / SEARCH_STEP).toInt()
    val angleStep = 2.0 * PI / SEARCH_DIRECTIONS
    for (ring in 1..rings) {
        val distance = ring * SEARCH_STEP
        for (direction in 0 until SEARCH_DIRECTIONS) {
            val angle = angleStep * direction
            val x = center.x + cos(angle) * distance
            val z = center.z + sin(angle) * distance
            val floors = floorAt(x, z, range, center.y)
            for (pos in floors) {
                tryAt(pos)?.let { return it }
            }
            if (floors.isEmpty()) {
                tryAt(Vec3(x, center.y, z))?.let { return it }
            }
        }
    }
    return null
}
