package com.atsuishio.superbwarfare.physics.water

import net.minecraft.core.BlockPos
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import org.joml.Vector3f
import kotlin.math.floor

/**
 * 主线程水面高度采样工具：为船舰的 5 个局部浮力采样点读取当前 Minecraft 流体液面绝对高度。
 *
 * 仅在主游戏线程调用，将结果写入 [ShipControlInput.waterSurfaceY] 纯值数组后再交给 60 Hz 物理线程使用，
 * 绝不跨线程访问 [Level]。
 */
internal object WaterSurfaceSampler {
    fun sampleAll(
        level: Level,
        bodyWorldCenter: Vec3,
        bodyRotation: Quaternionf,
        pointsLocal: List<Vec3>,
        outSurfaceY: DoubleArray,
    ) {
        val scratch = Vector3f()
        val mutablePos = BlockPos.MutableBlockPos()
        val count = minOf(pointsLocal.size, outSurfaceY.size)
        for (i in 0 until count) {
            val local = pointsLocal[i]
            scratch.set(local.x.toFloat(), local.y.toFloat(), local.z.toFloat()).rotate(bodyRotation)
            val wx = bodyWorldCenter.x + scratch.x.toDouble()
            val wy = bodyWorldCenter.y + scratch.y.toDouble()
            val wz = bodyWorldCenter.z + scratch.z.toDouble()
            outSurfaceY[i] = sampleColumn(level, wx, wy, wz, mutablePos)
        }
    }

    /**
     * 在给定 (wx, wy, wz) 附近垂直搜索最高流体液面高度（从船底上方 3 格向下到下方 1 格）。
     */
    fun sampleColumn(
        level: Level,
        wx: Double,
        wy: Double,
        wz: Double,
        mutablePos: BlockPos.MutableBlockPos = BlockPos.MutableBlockPos(),
    ): Double {
        val bx = floor(wx).toInt()
        val bz = floor(wz).toInt()
        if (!level.hasChunk(bx shr 4, bz shr 4)) return Double.NaN
        val baseY = floor(wy).toInt()
        val maxY = minOf(level.maxBuildHeight - 1, baseY + 3)
        val minY = maxOf(level.minBuildHeight, baseY - 1)
        for (by in maxY downTo minY) {
            mutablePos.set(bx, by, bz)
            val fluid = level.getFluidState(mutablePos)
            if (!fluid.isEmpty) {
                val h = fluid.getHeight(level, mutablePos).toDouble().coerceIn(0.05, 1.0)
                return by.toDouble() + h
            }
        }
        return Double.NaN
    }
}
