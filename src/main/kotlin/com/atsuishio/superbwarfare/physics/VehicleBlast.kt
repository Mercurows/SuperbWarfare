package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.tools.OBB
import org.joml.Intersectiond
import org.joml.Vector2d
import org.joml.Vector3d
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 用同范围原版爆炸的伤害系数（7 × 实体作用距离）和实际伤害系数的几何平均值标定冲量。
 * 原版两者相同。距离和遮挡沿用原版击退的线性衰减，只计算一次。
 */
internal fun blastStrength(reach: Double, peakDamage: Double, exposure: Double): Double {
    if (!reach.isFinite() || reach <= 0.0 || !peakDamage.isFinite() || peakDamage <= 0.0) return 0.0
    if (!exposure.isFinite() || exposure <= 0.0) return 0.0
    return sqrt(7.0 * reach * peakDamage) * exposure.coerceAtMost(1.0)
}

internal data class BlastPart(val part: OBB.Part, val partId: String?)

/** 线冲量与关于采样参考点的角冲量，尚未乘整车爆炸倍率。 */
internal class BlastLoad {
    val linear = Vector3d()
    val angular = Vector3d()
    var exposure = 0.0
    var rays = 0
    // 按部件合并多个碰撞箱。车身命中也计入分母，不能把整车伤害全部分给小部件。
    val partShares = mutableMapOf<BlastPart, Double>()
}

private class BlastTarget(val box: OBB, source: Vector3d) {
    val axes = box.getAxes()
    val part = when (box.part) {
        OBB.Part.TURRET, OBB.Part.ENGINE -> BlastPart(box.part, box.partId())
        OBB.Part.MAIN_ENGINE, OBB.Part.SUB_ENGINE, OBB.Part.WHEEL_LEFT, OBB.Part.WHEEL_RIGHT ->
            BlastPart(box.part, null)
        else -> null
    }
    var weight = 0.0
    val start = Vector3d(source).sub(box.center).let { Vector3d(it.dot(axes[0]), it.dot(axes[1]), it.dot(axes[2])) }
    private val closest = Vector3d(start).max(Vector3d(box.extents).negate()).min(box.extents)
    val distance = closest.distance(start)
    val internal = distance == 0.0 && abs(start.x) < box.extents.x &&
            abs(start.y) < box.extents.y && abs(start.z) < box.extents.z

    /** 各轴使用相同的微小内缩量，避免长轴缩得更多，导致擦角时误选窄侧面。 */
    fun aim(ray: Vector3d) {
        ray.zero()
        val inset = minOf(1e-6, distance * 1e-4)
        for (i in 0..2) {
            val edge = (box.extents.get(i) - inset).coerceAtLeast(0.0)
            ray.fma(closest.get(i).coerceIn(-edge, edge) - start.get(i), axes[i])
        }
        ray.normalize()
    }
}

// 每个八分区镜像采样，避免射线正好落在方盒的对角棱上。
private val blastRings = Array(3) { index ->
    val count = 8 * (index + 1)
    Array(count) { i ->
        val angle = 2.0 * PI * (i + 0.5) / count
        Vector2d(cos(angle), sin(angle))
    }
}

/**
 * 对包围球所张的立体角等权采样。射线密度自然包含表面投影面积，压力沿表面法线传递。
 * 分母保留被方块挡住和超出射程的命中，避免仅露出一角的载具吃到全部冲量。
 */
internal fun sampleBlast(
    source: Vector3d, reference: Vector3d, radius: Double, boxes: List<OBB>,
    reach: Double, visible: (Vector3d) -> Boolean
): BlastLoad {
    val load = BlastLoad()
    val forward = Vector3d(reference).sub(source)
    val distance = forward.length()
    if (distance >= reach + radius || reach <= 0.0 || radius <= 0.0) return load
    // 先剔除爆炸球外的 OBB，避免每条射线都与整车所有零件求交。
    val targets = ArrayList<BlastTarget>(boxes.size)
    var closest = Double.POSITIVE_INFINITY
    for (box in boxes) {
        val target = BlastTarget(box, source)
        if (target.distance >= reach) continue
        targets.add(target)
        closest = minOf(closest, target.distance)
    }
    if (targets.isEmpty()) return load
    if (distance < 1e-8) forward.set(0.0, 1.0, 0.0) else forward.div(distance)
    val right = if (abs(forward.y) < 0.9) Vector3d(0.0, 1.0, 0.0) else Vector3d(1.0, 0.0, 0.0)
    right.cross(forward).normalize()
    val up = Vector3d(forward).cross(right)
    val inside = distance <= radius
    val minCos = if (inside) 0.0 else sqrt(1.0 - radius * radius / (distance * distance))
    val ray = Vector3d()
    val local = Vector3d()
    val interval = Vector2d()
    val point = Vector3d()
    val normal = Vector3d()
    var hits = 0

    fun trace() {
        load.rays++
        var nearest = Double.POSITIVE_INFINITY
        var hit: BlastTarget? = null
        for (target in targets) {
            val axes = target.axes
            val e = target.box.extents
            val start = target.start
            local.set(ray.dot(axes[0]), ray.dot(axes[1]), ray.dot(axes[2]))
            if (!Intersectiond.intersectRayAab(
                    start.x, start.y, start.z, local.x, local.y, local.z,
                    -e.x, -e.y, -e.z, e.x, e.y, e.z, interval
                ) || interval.y <= 1e-7) continue
            // 贴面起爆取入口，盒内起爆则由内向外冲击出口。
            val t = if (interval.x < -1e-7) interval.y else interval.x.coerceAtLeast(0.0)
            if (t >= nearest) continue
            nearest = t
            hit = target
            point.set(start).fma(t, local)
            val dx = abs(abs(point.x) - e.x)
            val dy = abs(abs(point.y) - e.y)
            val dz = abs(abs(point.z) - e.z)
            val face = if (dx <= dy && dx <= dz) 0 else if (dy <= dz) 1 else 2
            // 法线取沿传播方向的分量，掠射时传递的法向动量更小。
            normal.set(axes[face]).mul(local.get(face))
        }
        val surface = hit ?: return
        hits++
        if (nearest >= reach) return
        point.set(source).fma(nearest, ray)
        if (!visible(point)) return
        val attenuation = 1.0 - nearest / reach
        load.exposure += attenuation
        surface.weight += attenuation
        normal.mul(attenuation)
        load.linear.add(normal)
        load.angular.add(point.sub(reference).cross(normal))
    }

    // 各环宽度按 cos(theta) 分配。球内用成对反向射线消除中心起爆时的方向偏差。
    // 有效尺寸同时考虑爆炸覆盖、视角和距离衰减。球外 8/24/48 条，球内 16/48 条。
    val detail = minOf(radius, reach) * (1.0 - closest / reach) * (if (inside) 1.0 else radius / distance)
    val rings = when {
        detail < 0.35 -> 1
        inside || detail < 1.8 -> 2
        else -> 3
    }
    for (ring in 1..rings) {
        val fraction = if (rings == 1 && !inside) 0.3 else ring.toDouble() * ring / (rings * (rings + 1))
        val axial = 1.0 - (1.0 - minCos) * fraction
        val radial = sqrt(1.0 - axial * axial)
        for (offset in blastRings[ring - 1]) {
            ray.set(forward).mul(axial).fma(radial * offset.x, right).fma(radial * offset.y, up)
            trace()
            if (inside) {
                ray.negate()
                trace()
            }
        }
    }
    // 小爆炸只覆盖翼尖或车尾时，均匀射线可能全部错过。按最近表面补射，仍检查遮挡。
    if (load.exposure == 0.0 && closest > 0.0) {
        targets.sortBy { it.distance }
        for (i in 0 until minOf(4, targets.size)) {
            targets[i].aim(ray)
            trace()
            if (load.exposure > 0.0) break
        }
    }
    if (load.exposure > 0.0) {
        for (target in targets) {
            val part = target.part ?: continue
            if (target.weight > 0.0) load.partShares[part] =
                (load.partShares[part] ?: 0.0) + target.weight / load.exposure
        }
    }
    if (hits > 0) {
        load.exposure /= hits
        load.linear.div(hits.toDouble())
        load.angular.div(hits.toDouble())
    }
    // 爆心位于实体内部时，即使冲击波够不到出口，也应受到内部爆炸伤害。
    if (closest == 0.0 && targets.any { it.internal }) {
        if (load.exposure == 0.0) {
            val insideBoxes = targets.filter { it.internal }
            for (target in insideBoxes) {
                val part = target.part ?: continue
                load.partShares[part] = (load.partShares[part] ?: 0.0) + 1.0 / insideBoxes.size
            }
        }
        load.exposure = 1.0
    }
    return load
}
