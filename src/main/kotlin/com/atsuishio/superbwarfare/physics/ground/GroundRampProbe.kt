package com.atsuishio.superbwarfare.physics.ground

import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import cn.solarmoon.spark_core.physics.platform.MovingPlatforms
import cn.solarmoon.spark_core.physics.platform.PlatformSurface
import com.atsuishio.superbwarfare.compat.movingplatform.scanRamp
import com.atsuishio.superbwarfare.physics.terrain.vehicleTerrainSamples
import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelSide
import com.atsuishio.superbwarfare.physics.NativeHullPlan
import com.jme3.bullet.objects.PhysicsRigidBody
import com.simsilica.mathd.Vec3d
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.joml.Vector3d
import kotlin.math.*

/** Vertical clearance missing at the leading and trailing contact patches, in metres. */
internal data class RampClearance(
    val leading: Double, val trailing: Double, val continuous: Boolean,
    val embeddedM: Double = 0.0,
    /** Normalized local rise, independent of the accumulated height of the staircase. */
    val riseScale: Double = 1.0,
) {
    val strength get() = ((leading + trailing) / 0.65).coerceIn(0.0, 1.0)

    /** Central support in units of vehicle weight. Never count predicted steps as penetration. */
    fun recoveryLift(verticalSpeed: Double, uphillSpeed: Double, gravity: Double): Double {
        if (!continuous || embeddedM <= 0.045 || !gravity.isFinite() || gravity <= 0.0) return 0.0
        val depth = embeddedM - 0.045
        val load = (depth / 0.12).coerceAtMost(1.0)
        // Follow the slope plus a bounded separating speed. Unload as soon as the hull catches up.
        // Ease shallow corrections on slabs, but retain full recovery for a buried chassis.
        val correction = max(riseScale, (depth / 0.24).coerceAtMost(1.0))
        val target = uphillSpeed.coerceIn(0.0, 3.0) + min(1.55, depth * 7.5) * correction
        return (load * (1.0 + (target - verticalSpeed) * 9.0 / gravity)).coerceIn(0.0, 2.35)
    }
}

/** Scan along the actual wheel lanes on the physics thread, using the same snapshots as collision handling. */
internal class GroundRampProbe(
    private val physics: PhysicsLevel, wheels: List<Wheel>, private val stepHeight: Float, hull: NativeHullPlan,
) {
    data class Wheel(val body: PhysicsRigidBody, val side: WheelSide, val z: Double, val radius: Float,
                     val supporting: Boolean = true)

    private class Lane(val front: Wheel, val rear: Wheel, val frontReach: Double, val rearReach: Double) {
        var crests: List<Double> = emptyList()
    }

    // Project the low hull corners onto a 45-degree ramp. A low bumper can touch a
    // second riser before the tyre reaches the first, especially with a long overhang.
    private fun hullReach(hull: NativeHullPlan, wheel: Wheel, dir: Double): Double {
        var reach = 0.0
        for (box in hull.boxes) {
            val h = box.halfExtents
            for (i in 0..7) {
                val corner = Vector3d(if (i and 1 == 0) -h.x else h.x,
                    if (i and 2 == 0) -h.y else h.y, if (i and 4 == 0) -h.z else h.z)
                box.rotation.transform(corner).add(box.center)
                reach = max(reach, dir * (corner.z - wheel.z) - max(0.0, corner.y))
            }
        }
        return reach
    }

    private val lanes = wheels.groupBy { it.side }.mapNotNull { (side, group) ->
        val supports = group.filter { it.supporting }
        val front = supports.maxByOrNull { it.z } ?: return@mapNotNull null
        val rear = supports.minBy { it.z }
        if (front.z - rear.z < 0.4) return@mapNotNull null
        val forward = max(group.maxOf { it.z + it.radius } - front.z, hullReach(hull, front, 1.0))
        val backward = max(rear.z - group.minOf { it.z - it.radius }, hullReach(hull, rear, -1.0))
        side to Lane(front, rear, forward, backward)
    }.toMap()
    private val surfaces = ArrayList<PlatformSurface>()
    private val block = BlockPos.MutableBlockPos()
    private val start = Vec3d()
    private val end = Vec3d()

    fun crests(side: WheelSide): List<Double> = lanes[side]?.crests.orEmpty()

    fun sample(reverse: Boolean, speed: Double): RampClearance? {
        if (stepHeight <= 0f) return null
        val samples = vehicleTerrainSamples(physics)
        var best: RampClearance? = null
        for (lane in lanes.values) {
            val a = if (reverse) lane.front else lane.rear
            val b = if (reverse) lane.rear else lane.front
            val reach = if (reverse) lane.rearReach else lane.frontReach
            a.body.getPhysicsLocationDp(start)
            b.body.getPhysicsLocationDp(end)
            val path = RampPath(start.x, start.y - a.radius, start.z, end.x, end.y - b.radius, end.z)
            val terrain = { x: Int, y: Int, z: Int ->
                samples.applyAsDouble(block.set(x, y, z))
            }
            val ground = path.scan(reach, speed, stepHeight.toDouble(), terrain)
            // RampPath 最多向前采样 1.1 + 1.45 + 2.2 格，向后采样 1.25 格。
            var result = ground
            if (MovingPlatforms.isAvailable()) {
                val from = Vec3(start.x, start.y - a.radius, start.z)
                val to = Vec3(end.x, end.y - b.radius, end.z)
                MovingPlatforms.surfacesIn(physics, AABB(from, to).inflate(5.0), surfaces)
                for (i in surfaces.indices) {
                    val moving = surfaces[i].scanRamp(block, from, to, reach, speed, stepHeight.toDouble(), terrain, path.crests)
                    if (moving != null) {
                        result = moving
                        break
                    }
                }
                surfaces.clear()
            }
            lane.crests = path.crests
            if (result != null) {
                best = if (best == null) result else RampClearance(max(best.leading, result.leading),
                    max(best.trailing, result.trailing), best.continuous || result.continuous,
                    max(best.embeddedM, result.embeddedM), max(best.riseScale, result.riseScale))
            }
        }
        return best
    }
}

/** Traverse exact grid boundaries so a stair edge stays fixed in world space as the vehicle moves. */
internal class RampPath(
    private val x: Double, private val bottom: Double, private val z: Double,
    private val endX: Double, private val endBottom: Double, private val endZ: Double,
) {
    val crests = ArrayList<Double>()

    private fun snapBoundary(value: Double): Double {
        val boundary = kotlin.math.round(value)
        return if (abs(value - boundary) < 1e-8) boundary else value
    }

    fun scan(reach: Double, speed: Double, stepHeight: Double,
             top: (Int, Int, Int) -> Double): RampClearance? {
        crests.clear()
        val length = hypot(endX - x, endZ - z)
        if (!length.isFinite() || length !in 0.3..48.0 || !bottom.isFinite() || !endBottom.isFinite()) return null
        val dx = (endX - x) / length
        val dz = (endZ - z) / length
        val aligned = ((endBottom - bottom) / length).coerceIn(0.0, 1.0)
        val lead = (abs(speed) * 0.17).coerceAtMost(1.45) * (1.0 - aligned)
        val extension = (reach - 0.45).coerceIn(0.15, 1.1)
        var d = -1.25
        var prev = Double.NaN
        var lastRise = Double.NEGATIVE_INFINITY
        var stairs = false
        var front = 0.0
        var rear = 0.0
        var middle = 0.0
        var embedded = 0.0
        var rising = false
        var riseScale = 0.0
        while (d <= length + extension + lead + 2.2) {
            val cx = floor(x + dx * (d + 1e-6)).toInt()
            val cz = floor(z + dz * (d + 1e-6)).toInt()
            val base = bottom + (endBottom - bottom) * d / length
            val ref = floor(if (prev.isFinite()) prev else base + 0.1).toInt()
            var height = Double.NaN
            for (y in ref + 1 downTo ref - 2) {
                height = top(cx, y, cz)
                if (height.isFinite()) break
            }
            if (prev.isFinite() && height.isFinite()) {
                val delta = height - prev
                if (abs(delta) in 0.12..min(1.05, stepHeight + 0.01)) {
                    if (d <= length + reach && abs(max(height, prev) - base) < 1.1) {
                        crests.add(snapBoundary(x + dx * d))
                        crests.add(max(height, prev))
                        crests.add(snapBoundary(z + dz * d))
                    }
                    if (delta > 0.0) {
                        // A 1:1 tangent through the upper corners clears the risers. Predict only
                        // the leading axle; use actual geometry under the belly and at the crest.
                        val spacing = d - lastRise
                        if (spacing <= 1.65) stairs = true
                        lastRise = d
                        val gap = height - endBottom - max(0.0, d - length - extension * (1.0 - aligned) - lead - 0.12)
                        front = max(front, gap)
                        rear = max(rear, height - bottom - max(0.0, d - 0.16))
                        if (d in 0.0..length) {
                            // Only real edges between the support wheels. Fade in as the leading
                            // wheel rolls past the edge to avoid a full impulse at first contact.
                            val overlap = ((length - d) / 0.35).coerceIn(0.0, 1.0)
                            embedded = max(embedded, (height - base) * overlap)
                            val t = d / length
                            middle = max(middle, height - base + 0.08 - (front * t + rear * (1.0 - t)))
                        }
                        if (gap > 0.0 || d in 0.0..length) {
                            rising = true
                            // A tall edge still needs clearance even on widely spaced steps.
                            // Ignore distant edges outside the active preview and short diagonal grid slivers.
                            val slope = delta / max(1.0, spacing)
                            riseScale = max(riseScale, (0.75 * delta + 0.25 * slope).coerceIn(0.2, 1.0))
                        }
                    }
                }
            }
            prev = height
            val tx = if (abs(dx) < 1e-9) Double.POSITIVE_INFINITY else
                (cx + (if (dx > 0) 1 else 0) - x) / dx
            val tz = if (abs(dz) < 1e-9) Double.POSITIVE_INFINITY else
                (cz + (if (dz > 0) 1 else 0) - z) / dz
            val next = min(tx, tz)
            if (next <= d) break
            d = next
        }
        if (!rising) return null
        return RampClearance((front + middle).coerceAtMost(1.6), (rear + middle).coerceAtMost(1.2),
            stairs, if (stairs) embedded else 0.0, riseScale)
    }
}
