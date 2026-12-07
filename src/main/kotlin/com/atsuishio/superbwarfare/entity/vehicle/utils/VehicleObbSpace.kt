package com.atsuishio.superbwarfare.entity.vehicle.utils

import com.atsuishio.superbwarfare.tools.OBB
import net.minecraft.world.phys.AABB

/**
 * 载具 OBB 与「实体可占用空间」的纯几何查询。
 *
 * 供原版姿势回退（`Entity#canEnterPose`，见 `EntityMixin`）与实体推挤逻辑
 * （[VehicleMotionUtils.handleEntityObbCollision]）共用，保证两处对「哪些 OBB 占空间」的判断一致。
 */
object VehicleObbSpace {
    /**
     * 姿势占位判定的容差（格）：小于该穿透量不算「站不下」。
     *
     * 用于避免玩家站在载具顶面（支撑逻辑只留下 0.02 余量）或轻微擦碰时被误判成需要蹲下/匍匐。
     */
    const val POSE_CLEARANCE = 0.05

    /**
     * 参与实体占位判定的 OBB。
     *
     * `COLLISION` 是载具对世界碰撞用的物理外壳，`INTERACTIVE` 是交互区域，两者都不应阻挡实体或
     * 影响玩家姿势（与原有实体推挤逻辑保持一致）。
     */
    @JvmStatic
    fun isPoseBlocking(obb: OBB): Boolean {
        return obb.part != OBB.Part.COLLISION && obb.part != OBB.Part.INTERACTIVE
    }

    /** [box] 是否与任意占位 OBB 相交。 */
    @JvmStatic
    fun intersectsPoseBlocker(obbs: Iterable<OBB>, box: AABB): Boolean {
        for (obb in obbs) {
            if (isPoseBlocking(obb) && OBB.isColliding(obb, box)) {
                return true
            }
        }
        return false
    }

    /** [box] 缩小 [margin] 后是否与任意占位 OBB 相交（用于姿势占位判定）。 */
    @JvmStatic
    fun intersectsPoseBlocker(obbs: Iterable<OBB>, box: AABB, margin: Double): Boolean {
        if (margin <= 0.0) return intersectsPoseBlocker(obbs, box)
        val test = box.deflate(margin, margin, margin)
        if (test.xsize < 1.0e-7 || test.ysize < 1.0e-7 || test.zsize < 1.0e-7) return false
        return intersectsPoseBlocker(obbs, test)
    }

    /**
     * 实体水平位置 (x, z) 是否位于 OBB 的水平投影范围内（用 OBB 的世界 AABB 近似）。
     *
     * 用于区分「在车底被压住」和「在车侧贴着车身」：只有水平中心进入车底投影才会触发碾压/压住。
     */
    @JvmStatic
    fun horizontallyContains(obb: OBB, x: Double, z: Double): Boolean {
        val box = OBB.getWorldAABB(obb)
        return x >= box.minX && x <= box.maxX && z >= box.minZ && z <= box.maxZ
    }

    /** 供不依赖 Minecraft 类路径的回归测试使用的原始坐标重载。 */
    @JvmStatic
    fun intersectsPoseBlocker(
        obbs: Iterable<OBB>,
        minX: Double,
        minY: Double,
        minZ: Double,
        maxX: Double,
        maxY: Double,
        maxZ: Double,
    ): Boolean {
        if (maxX - minX < 1.0e-7 || maxY - minY < 1.0e-7 || maxZ - minZ < 1.0e-7) return false
        return intersectsPoseBlocker(obbs, AABB(minX, minY, minZ, maxX, maxY, maxZ))
    }
}
