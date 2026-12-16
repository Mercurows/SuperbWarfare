@file:JvmName("CameraTool")

package com.atsuishio.superbwarfare.tools

import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.api.distmarker.OnlyIn
import org.joml.Matrix4d
import org.joml.Vector4d
import kotlin.math.abs
import kotlin.math.floor

internal const val CAMERA_CLIP_MARGIN = 0.35
private const val START_INSIDE_BLOCK_EPS = 1.0e-3
private const val START_ESCAPE_EPS = 0.02
private const val MAX_START_ESCAPE_STEPS = 3
private const val MAX_START_ESCAPE_DIST = 1.5

@OnlyIn(Dist.CLIENT)
fun Vector4d.maxZoom(transform: Matrix4d): Vec3 = getMaxZoom(transform, this)

@OnlyIn(Dist.CLIENT)
fun getMaxZoom(transform: Matrix4d, maxCameraPos: Vector4d): Vec3 {
    val vehiclePos = transform.transform(Vector4d(0.0, 0.0, 0.0, 1.0))
    val maxCameraPosVec3 = Vec3(maxCameraPos.x, maxCameraPos.y, maxCameraPos.z)

    val player = localPlayer ?: return maxCameraPosVec3
    val vehiclePosVec3 = Vec3(vehiclePos.x, vehiclePos.y, vehiclePos.z)

    return clipCameraRay(vehiclePosVec3, maxCameraPosVec3) { start, end ->
        val hitResult = player.level().clip(
            ClipContext(
                start,
                end,
                ClipContext.Block.VISUAL,
                ClipContext.Fluid.NONE,
                player
            )
        )
        if (hitResult.type == HitResult.Type.BLOCK) hitResult.location else null
    }
}

/**
 * 沿 [origin] → [desired] 裁剪第三人称相机视线：
 * - 留出 [margin] 防止相机近裁面穿入障碍方块；
 * - 若 [origin] 自身落入接触方块（如起落架压缩或机腹着地贴入地面），仅跳过该起始方块再继续探测，
 *   避免误将脚下地面当作阻挡视线的墙壁；
 * - 最终距离严格钳制在 `[0, totalDist]`，禁止沿反方向倒穿 [origin] 陷入地下。
 */
internal fun clipCameraRay(
    origin: Vec3,
    desired: Vec3,
    margin: Double = CAMERA_CLIP_MARGIN,
    clip: (start: Vec3, end: Vec3) -> Vec3?,
): Vec3 {
    val toVec = desired.subtract(origin)
    val totalDist = toVec.length()
    if (!totalDist.isFinite() || totalDist < 1.0e-6) {
        return desired
    }

    val dir = toVec.scale(1.0 / totalDist)
    val safeMargin = margin.coerceIn(0.0, totalDist * 0.5)
    val rayEnd = origin.add(dir.scale(totalDist + safeMargin))

    var hit = clip(origin, rayEnd) ?: return desired
    var hitDist = hit.subtract(origin).dot(dir)

    if (hitDist <= START_INSIDE_BLOCK_EPS) {
        var curT = 0.0
        var escaped = false
        for (attempt in 0 until MAX_START_ESCAPE_STEPS) {
            val curPoint = origin.add(dir.scale(curT))
            val step = distanceToLeaveVoxel(curPoint, dir) + START_ESCAPE_EPS
            if (!step.isFinite() || step <= 0.0) break
            curT += step
            if (curT >= totalDist || curT > MAX_START_ESCAPE_DIST) break

            val escapedStart = origin.add(dir.scale(curT))
            val escapedHit = clip(escapedStart, rayEnd)
            if (escapedHit == null) {
                return desired
            }
            val distFromEscaped = escapedHit.subtract(escapedStart).dot(dir)
            if (distFromEscaped > START_INSIDE_BLOCK_EPS) {
                hit = escapedHit
                hitDist = hit.subtract(origin).dot(dir)
                escaped = true
                break
            }
        }
        if (!escaped) {
            // 起点连续多个体素均在实心墙体内：原地钳制在安全枢轴，不穿透墙体也不倒穿入地
            hitDist = 0.0
        }
    }

    val clampedDist = (hitDist - safeMargin).coerceIn(0.0, totalDist)
    return origin.add(dir.scale(clampedDist))
}

private fun distanceToLeaveVoxel(origin: Vec3, dir: Vec3): Double {
    fun axisStep(coord: Double, comp: Double): Double {
        if (abs(comp) < 1.0e-9) return Double.POSITIVE_INFINITY
        val boundary = if (comp > 0.0) floor(coord) + 1.0 else floor(coord)
        val step = (boundary - coord) / comp
        return if (step >= 0.0) step else 0.0
    }
    return minOf(
        axisStep(origin.x, dir.x),
        axisStep(origin.y, dir.y),
        axisStep(origin.z, dir.z),
    )
}
