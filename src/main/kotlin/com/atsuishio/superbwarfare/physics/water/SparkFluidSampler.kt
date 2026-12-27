package com.atsuishio.superbwarfare.physics.water

import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import cn.solarmoon.spark_core.physics.terrain.SectionFluidIndex
import cn.solarmoon.spark_core.util.FluidCollisionUtil
import kotlin.math.floor

/**
 * 物理线程专用的零分配流体批量采样缓冲区。
 *
 * 每个需要浮力的模块在物理线程独占一份实例，严禁跨线程共享。
 */
internal class FluidSampleBuffer(val capacity: Int) {
    init {
        require(capacity > 0)
    }

    /** 交错排列的世界坐标采样点：`[x0, y0, z0, x1, y1, z1, ...]`。 */
    val points: DoubleArray = DoubleArray(capacity * 3)

    /** Spark 流体全局 Id，`-1` 表示该点不在可提供浮力的流体中。 */
    val fluidIds: IntArray = IntArray(capacity) { -1 }

    /** 有效液面世界 Y（已跨 section 续查并叠加 `FluidPhysicsData.surfaceBias`）；无流体时为负无穷。 */
    val surfaceY: FloatArray = FloatArray(capacity) { Float.NEGATIVE_INFINITY }

    /** 相对标准水（1000 kg/m³）的流体密度倍率，无流体或禁用浮力时为 0。 */
    val densityScale: FloatArray = FloatArray(capacity)

    fun setPoint(index: Int, x: Double, y: Double, z: Double) {
        val base = index * 3
        points[base] = x
        points[base + 1] = y
        points[base + 2] = z
    }
}

/**
 * 基于 Spark Core 2.0 `SectionFluidIndex` 的物理线程流体采样助手。
 *
 * 直接消费 [PhysicsLevel.sampleFluidBatch] 与 [FluidCollisionUtil.getFluidPhysicsData]，
 * 并在命中跨 section 水柱（`reachesTop == true`）时向上追踪至真实最高自由液面，
 * 避免深水区或跨越 `y = 16n` 截面边界时液面高度被截断。
 */
internal object SparkFluidSampler {
    const val STANDARD_WATER_DENSITY_KG_M3: Float = 1000f
    const val MAX_UPWARD_SECTIONS: Int = 4
    private const val SECTION_TOP_EPSILON: Float = 1.0e-3f

    /**
     * 在物理线程对 [buffer] 中前 [count] 个世界坐标点执行批量流体采样。
     *
     * @return 命中且允许浮力的采样点数量
     */
    fun sampleBatch(physicsLevel: PhysicsLevel, buffer: FluidSampleBuffer, count: Int): Int {
        require(count in 0..buffer.capacity)
        if (count == 0) return 0

        physicsLevel.sampleFluidBatch(buffer.points, buffer.fluidIds, buffer.surfaceY)
        val terrain = physicsLevel.terrainManager
        var buoyantHits = 0

        for (k in 0 until count) {
            val fluidId = buffer.fluidIds[k]
            if (fluidId < 0) {
                buffer.surfaceY[k] = Float.NEGATIVE_INFINITY
                buffer.densityScale[k] = 0f
                continue
            }

            val fluidData = FluidCollisionUtil.getFluidPhysicsData(fluidId)
            val resolved = resolveEffectiveFluid(
                baseSurfaceY = buffer.surfaceY[k],
                surfaceBias = fluidData.surfaceBias,
                densityKgM3 = fluidData.density,
                buoyancyEnabled = fluidData.buoyancyEnabled,
            )
            if (resolved == null) {
                buffer.fluidIds[k] = -1
                buffer.surfaceY[k] = Float.NEGATIVE_INFINITY
                buffer.densityScale[k] = 0f
                continue
            }

            // 若液面触及本 section 顶部且柱顶续接到上方同类流体，向上追踪真实最高液面。
            val base = k * 3
            val wx = buffer.points[base]
            val wy = buffer.points[base + 1]
            val wz = buffer.points[base + 2]
            val fx = floor(wx).toInt()
            val fy = floor(wy).toInt()
            val fz = floor(wz).toInt()
            val cx = fx shr 4
            val cz = fz shr 4
            var curSy = fy shr 4
            var topSurfaceY = buffer.surfaceY[k]
            val colIdx = SectionFluidIndex.colIndexOf(fx and 15, fz and 15)

            var steps = 0
            while (steps < MAX_UPWARD_SECTIONS && topSurfaceY >= ((curSy + 1) shl 4) - SECTION_TOP_EPSILON) {
                val curIdx = terrain.getSectionByCoords(cx, cz, curSy)?.getFluidIndex() ?: break
                if (!curIdx.reachesTop(colIdx)) break
                val nextSy = curSy + 1
                val probeY = (nextSy shl 4) + 0.01
                val upper = physicsLevel.sampleFluid(wx, probeY, wz) ?: break
                if (upper.fluidId != fluidId) break
                topSurfaceY = upper.surfaceY
                curSy = nextSy
                steps++
            }

            buffer.surfaceY[k] = topSurfaceY + fluidData.surfaceBias
            buffer.densityScale[k] = resolved.densityScale
            buoyantHits++
        }
        return buoyantHits
    }

    internal data class ResolvedFluid(
        val effectiveSurfaceY: Float,
        val densityScale: Float,
    )

    /** 根据流体 DataMap 属性计算有效液面与相对水密度倍率；禁用浮力或非法数值时返回 null。 */
    internal fun resolveEffectiveFluid(
        baseSurfaceY: Float,
        surfaceBias: Float,
        densityKgM3: Float,
        buoyancyEnabled: Boolean,
    ): ResolvedFluid? {
        if (!buoyancyEnabled || !baseSurfaceY.isFinite() || !surfaceBias.isFinite() || !densityKgM3.isFinite()) {
            return null
        }
        if (densityKgM3 <= 0f) return null
        val scale = (densityKgM3 / STANDARD_WATER_DENSITY_KG_M3).coerceIn(0.1f, 5.0f)
        return ResolvedFluid(
            effectiveSurfaceY = baseSurfaceY + surfaceBias,
            densityScale = scale,
        )
    }
}
