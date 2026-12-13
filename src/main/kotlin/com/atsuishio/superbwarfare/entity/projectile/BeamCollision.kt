package com.atsuishio.superbwarfare.entity.projectile

import com.atsuishio.superbwarfare.entity.OBBEntity
import com.atsuishio.superbwarfare.entity.multipartRoot
import com.atsuishio.superbwarfare.entity.projectile.LaserBeamEntity.BeamIntersection
import com.atsuishio.superbwarfare.tools.HitboxHelper
import com.atsuishio.superbwarfare.tools.OBB
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.boss.EnderDragonPart
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.EntityHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import org.joml.Quaterniond
import org.joml.Vector3d
import kotlin.math.*

/** One vehicle's current tick only. Never retain entity references or maintain a second history. */
internal class BeamPlayerCache {
    class Pose(val bounds: AABB, val eyeY: Double)
    private val poses = mutableMapOf<Int, Pose>()
    private var tick = Long.MIN_VALUE
    private var rewind = -1

    fun sample(target: ServerPlayer, shooter: ServerPlayer): Pose {
        val now = target.level().gameTime
        val ticks = HitboxHelper.rewindTicks(shooter)
        if (tick != now || rewind != ticks) {
            poses.clear()
            tick = now
            rewind = ticks
        }
        return poses.getOrPut(target.id) {
            Pose(HitboxHelper.getCompensatedBoundingBox(target, shooter), HitboxHelper.getCompensatedEyeY(target, shooter))
        }
    }
}

/** End is already clipped against blocks. A null height denotes a round section. */
internal class BeamTraceContext(
    val source: Entity, val shooter: Entity?, val start: Vec3, val end: Vec3,
    val width: Double, val height: Double? = null, val up: Vec3 = Vec3(0.0, 1.0, 0.0),
    val rotation: Double = 0.0, val compensatePlayers: Boolean = true,
    val playerCache: BeamPlayerCache? = null, val extraObbMargin: Double = 0.0,
) {
    val reach = if (height == null) width * 0.5 else hypot(width, height) * 0.5
    val region = AABB(start, end).inflate(reach + 1e-7)
    fun intersect(box: AABB) = if (height == null) BeamCollision.intersectBeam(box, start, end, reach)
        else RectangularBeam.intersect(box, start, end, up, width, height, rotation)
    fun intersect(box: OBB) = if (height == null) BeamCollision.intersectBeam(box, start, end, reach)
        else RectangularBeam.intersect(box, start, end, up, width, height, rotation)
}

/** Game effects use the surface contact; rendering and ordering use the point on the beam axis. */
internal class BeamTraceResult(
    target: Entity, intersection: BeamIntersection, val headshot: Boolean, val legShot: Boolean, val box: OBB?,
) : EntityHitResult(target, intersection.contact) {
    val axis = intersection.axis
}

internal object BeamCollision {
    fun nearest(ctx: BeamTraceContext, filter: (Entity) -> Boolean): BeamTraceResult? {
        var best: BeamTraceResult? = null
        var distance = Double.POSITIVE_INFINITY
        trace(ctx, filter) { hit ->
            val d = ctx.start.distanceToSqr(hit.axis)
            if (d < distance) {
                best = hit
                distance = d
            }
        }
        return best
    }

    fun trace(ctx: BeamTraceContext, filter: (Entity) -> Boolean, accept: (BeamTraceResult) -> Unit) {
        val level = ctx.source.level() as? ServerLevel ?: return
        val offset = ctx.end.subtract(ctx.start)
        val segments = ceil(offset.length() / 16.0).toInt().coerceAtLeast(1)
        val examined = hashSetOf<Int>()
        fun examine(target: Entity) {
            if (!examined.add(target.id) || !filter(target)) return
            contact(ctx, target)?.let(accept)
        }
        // OBB parts can extend beyond the parent entity's world AABB (same margin as ProjectileUtilMixin).
        val padding = ctx.reach + 1.0 + ctx.extraObbMargin
        var from = ctx.start
        for (i in 1..segments) {
            val to = ctx.start.add(offset.scale(i.toDouble() / segments))
            for (target in level.getEntities(ctx.source, AABB(from, to).inflate(padding))) examine(target)
            from = to
        }
        // A historical box may not overlap any current-position query. Never rewind non-player owners.
        if (ctx.compensatePlayers && ctx.shooter is ServerPlayer) level.players().forEach(::examine)
    }

    private fun contact(ctx: BeamTraceContext, target: Entity): BeamTraceResult? {
        val root = target.multipartRoot
        var eyeY = root.eyeY
        var legY = root.y + root.bbHeight * 0.33
        var selected: OBB? = null
        val hit = if (target is OBBEntity && !target.enableAABB()) {
            var closest: BeamIntersection? = null
            var distance = Double.POSITIVE_INFINITY
            for (box in target.getOBBs()) {
                val candidate = ctx.intersect(box) ?: continue
                val d = ctx.start.distanceToSqr(candidate.axis)
                if (d < distance && visible(ctx, candidate)) {
                    closest = candidate
                    selected = box
                    distance = d
                }
            }
            closest ?: return null
        } else {
            val player = (target as? ServerPlayer)?.takeIf { ctx.compensatePlayers }
            val pose = if (player != null && ctx.shooter is ServerPlayer) ctx.playerCache?.sample(player, ctx.shooter) else null
            val bounds = pose?.bounds ?: player?.let { HitboxHelper.getCompensatedBoundingBox(it, ctx.shooter) }
                ?: target.boundingBox
            if (!ctx.region.intersects(bounds)) return null
            val candidate = ctx.intersect(bounds) ?: return null
            if (!visible(ctx, candidate)) return null
            if (player != null) {
                eyeY = pose?.eyeY ?: HitboxHelper.getCompensatedEyeY(player, ctx.shooter)
                legY = bounds.minY + bounds.ysize * 0.33
            }
            candidate
        }
        val y = hit.contact.y
        val head = if (target is EnderDragonPart) target === target.parentMob.head
            else root is LivingEntity && y > eyeY - 0.25 && y < eyeY + 0.3
        return BeamTraceResult(target, hit, head, root is LivingEntity && y < legY, selected)
    }

    private fun visible(ctx: BeamTraceContext, hit: BeamIntersection): Boolean {
        val block = ctx.source.level().clip(ClipContext(ctx.start, hit.contact,
            ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, ctx.source))
        return block.type != HitResult.Type.BLOCK ||
            ctx.start.distanceToSqr(block.location) + 1e-8 >= ctx.start.distanceToSqr(hit.contact)
    }

    /** Finite round beam vs box; avoids the square corners of an inflated AABB. */
    fun intersectBeam(bounds: AABB, start: Vec3, end: Vec3, radius: Double): BeamIntersection? {
        val r = radius.coerceAtLeast(0.0)
        val delta = end.subtract(start)
        val origins = doubleArrayOf(start.x, start.y, start.z)
        val directions = doubleArrayOf(delta.x, delta.y, delta.z)
        val lows = doubleArrayOf(bounds.minX, bounds.minY, bounds.minZ)
        val highs = doubleArrayOf(bounds.maxX, bounds.maxY, bounds.maxZ)
        val breaks = mutableListOf(0.0, 1.0)
        for (axis in 0..2) {
            if (directions[axis] == 0.0) continue
            for (plane in doubleArrayOf(lows[axis], highs[axis])) {
                val t = (plane - origins[axis]) / directions[axis]
                if (t > 0.0 && t < 1.0) breaks.add(t)
            }
        }
        breaks.sort()
        // The squared distance to a box is quadratic between crossings of its six face planes.
        for (i in 0 until breaks.lastIndex) {
            val low = breaks[i]
            val high = breaks[i + 1]
            val middle = (low + high) * 0.5
            var a = 0.0
            var b = 0.0
            var c = -r * r
            for (axis in 0..2) {
                val at = origins[axis] + directions[axis] * middle
                val boundary = if (at < lows[axis]) lows[axis] else if (at > highs[axis]) highs[axis] else continue
                val offset = origins[axis] - boundary
                a += directions[axis] * directions[axis]
                b += offset * directions[axis]
                c += offset * offset
            }
            val t = if (a < 1e-20) {
                if (c > 1e-10) continue
                low
            } else {
                val discriminant = b * b - a * c
                if (discriminant < -1e-10) continue
                val root = sqrt(discriminant.coerceAtLeast(0.0))
                val entry = max(low, (-b - root) / a)
                val exit = min(high, (-b + root) / a)
                if (entry > exit + 1e-10) continue
                entry.coerceIn(low, high)
            }
            val point = start.add(delta.scale(t))
            return BeamIntersection(point, closestPoint(bounds, point))
        }
        return null
    }

    fun intersectBeam(obb: OBB, start: Vec3, end: Vec3, radius: Double): BeamIntersection? {
        val inverse = Quaterniond(obb.rotation).invert()
        fun local(point: Vec3): Vec3 {
            val v = Vector3d(point.x, point.y, point.z).sub(obb.center).rotate(inverse)
            return Vec3(v.x, v.y, v.z)
        }
        fun world(point: Vec3): Vec3 {
            val v = Vector3d(point.x, point.y, point.z).rotate(obb.rotation).add(obb.center)
            return Vec3(v.x, v.y, v.z)
        }
        val e = obb.extents
        val hit = intersectBeam(AABB(-e.x, -e.y, -e.z, e.x, e.y, e.z), local(start), local(end), radius) ?: return null
        return BeamIntersection(world(hit.axis), world(hit.contact))
    }

    fun closestPoint(bounds: AABB, point: Vec3) = Vec3(
        point.x.coerceIn(bounds.minX, bounds.maxX), point.y.coerceIn(bounds.minY, bounds.maxY),
        point.z.coerceIn(bounds.minZ, bounds.maxZ)
    )
}
