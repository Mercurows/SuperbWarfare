package com.atsuishio.superbwarfare.client.renderer.special

import com.atsuishio.superbwarfare.tools.OBB
import dev.ryanhcode.sable.companion.SableCompanion
import dev.ryanhcode.sable.companion.math.Pose3dc
import dev.ryanhcode.sable.sublevel.ClientSubLevel
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.Entity
import net.minecraft.world.level.Level
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.joml.Quaterniond
import org.joml.Vector3d
import kotlin.math.abs

/** 客户端只借用 Sable 的插值姿态和持枪者跟随的子世界。 */
internal object SableClient {
    fun bounds(level: Level, pos: BlockPos, bounds: AABB): OBB? {
        val owner = SableCompanion.INSTANCE.getContaining(level, pos) as? ClientSubLevel ?: return null
        if (owner.isRemoved || owner.level !== level) return null
        val pose = owner.renderPose(Minecraft.getInstance().timer.getGameTimeDeltaPartialTick(true))
        if (!pose.rotationPoint().isFinite || !pose.position().isFinite ||
            pose.scale().distanceSquared(1.0, 1.0, 1.0) > 1e-12 || abs(pose.orientation().lengthSquared() - 1.0) > 1e-6) return null
        val center = pose.transformPosition(bounds.center)
        return OBB(Vector3d(center.x, center.y, center.z),
            Vector3d(bounds.xsize, bounds.ysize, bounds.zsize).mul(.5),
            Quaterniond(pose.orientation()).normalize(), OBB.Part.EMPTY)
    }

    class MuzzleLightFrame(val eye: Vec3, val muzzle: Vec3, val direction: Vec3, private val pose: Pose3dc) {
        fun toWorld(point: Vec3): Vec3 = pose.transformPosition(point)
    }

    /** 枪口到持枪者眼睛的合理上限。 */
    private const val MAX_MUZZLE_DISTANCE = 32.0

    /**
     * 把枪口、眼睛和视线换算到 sublevel 的 plot 空间，供结构内部的方块碰撞检测使用。
     *
     * 实体/相机位于逻辑世界空间，而 sublevel 的方块位于 plot 空间。枪口采样点可能来自
     * 任一空间（第三人称模型矩阵、服务端同步等来源不同），这里按“离眼睛更近”判定实际空间；
     * 两个候选都远离眼睛时返回 null，让调用方回退到安全的默认路径。
     */
    @JvmStatic
    fun muzzleLightFrame(holder: Entity, eye: Vec3, muzzle: Vec3, direction: Vec3): MuzzleLightFrame? {
        val subLevel = SableCompanion.INSTANCE.getTrackingOrVehicleSubLevel(holder) ?: return null
        val pose = subLevel.logicalPose() ?: return null

        val eyePlot = pose.transformPositionInverse(eye)
        val muzzleAsLogical = pose.transformPositionInverse(muzzle)
        val plotMuzzle = if (muzzleAsLogical.distanceToSqr(eyePlot) <= muzzle.distanceToSqr(eyePlot)) {
            muzzleAsLogical
        } else {
            muzzle
        }
        if (plotMuzzle.distanceToSqr(eyePlot) > MAX_MUZZLE_DISTANCE * MAX_MUZZLE_DISTANCE) return null

        val plotDirection = pose.transformNormalInverse(direction)
        if (plotDirection.lengthSqr() < 1.0E-8) return null
        return MuzzleLightFrame(eyePlot, plotMuzzle, plotDirection.normalize(), pose)
    }
}
