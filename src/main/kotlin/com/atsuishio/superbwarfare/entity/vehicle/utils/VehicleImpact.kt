package com.atsuishio.superbwarfare.entity.vehicle.utils

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.tools.OBB
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.joml.Quaterniond
import org.joml.Vector3d
import java.util.WeakHashMap

/** Server tick snapshots. Mutable OBBs keep their identity while their bone poses change. */
internal object VehicleImpact {
    private const val SKIN = VehicleDeckCarry.CONTACT
    const val MIN_SPEED = 0.3
    private val frames = WeakHashMap<VehicleEntity, Frame>()

    class Part(val source: OBB?, val box: OBB, val old: OBB) {
        val bounds = OBB.getWorldAABB(box).minmax(OBB.getWorldAABB(old)).inflate(SKIN)

        // Follow the same material point through translation, hull rotation and bone animation.
        fun motion(point: Vector3d): Vector3d {
            val local = box.rotation.transformInverse(Vector3d(point).sub(box.center))
            return Vector3d(point).sub(old.rotation.transform(local).add(old.center))
        }
    }

    class Frame(val tick: Long, val parts: List<Part>, val bounds: AABB)

    fun capture(vehicle: VehicleEntity, motion: Vec3): Frame {
        val tick = vehicle.level().gameTime
        val previous = frames[vehicle]?.takeIf { it.tick == tick - 1 }
        var activeIndex = 0
        val parts = if (vehicle.enableAABB()) {
            listOf(axisAligned(vehicle.boundingBox, motion))
        } else vehicle.getOBBs().mapNotNull { source ->
            if (source.extents.lengthSquared() == 0.0) return@mapNotNull null
            val box = OBB(Vector3d(source.center), Vector3d(source.extents), Quaterniond(source.rotation), source.part)
            val prior = previous?.parts
            val old = prior?.getOrNull(activeIndex)?.takeIf { it.source === source }?.box
                ?: prior?.firstOrNull { it.source === source }?.box
            activeIndex++
            // Discontinuities (teleports, enabled parts, model reloads) are not sweeps.
            val start = if (old != null && old.center.distanceSquared(box.center) <= 64.0) old
                else box.move(motion.scale(-1.0))
            Part(source, box, start)
        }
        var bounds = parts.firstOrNull()?.bounds ?: vehicle.boundingBox
        for (i in 1 until parts.size) bounds = bounds.minmax(parts[i].bounds)
        return Frame(tick, parts, bounds).also { frames[vehicle] = it }
    }

    // Only the second vehicle to tick resolves the pair, with both bone poses up to date.
    fun current(vehicle: VehicleEntity, tick: Long) = frames[vehicle]?.takeIf { it.tick == tick }

    fun axisAligned(bounds: AABB, motion: Vec3): Part {
        val box = OBB(OBB.vec3ToVector3d(bounds.center), Vector3d(bounds.xsize, bounds.ysize, bounds.zsize).mul(0.5),
            Quaterniond(), OBB.Part.EMPTY)
        return Part(null, box, box.move(motion.scale(-1.0)))
    }

    data class Hit(val velocity: Vec3, val speed: Double, val firstApproach: Double, val secondApproach: Double) {
        fun reversed() = Hit(velocity.scale(-1.0), speed, secondApproach, firstApproach)
    }

    fun strongest(a: List<Part>, b: List<Part>, bothVehicles: Boolean): Hit? {
        var best: Hit? = null
        for (first in a) for (second in b) {
            if (!first.bounds.intersects(second.bounds)) continue
            val forward = strike(first, second)
            if (forward != null && (bothVehicles || forward.firstApproach > 1e-6) &&
                forward.speed > (best?.speed ?: MIN_SPEED)) best = forward
            // A rotating target may sweep the first vehicle even when its own center is fixed.
            if (bothVehicles) {
                val reverse = strike(second, first)
                if (reverse != null && reverse.speed > (best?.speed ?: MIN_SPEED)) best = reverse.reversed()
            }
        }
        return best
    }

    /** Use the actual shape without the entity contact skin, so driving on a road leaves it intact. */
    fun blockSpeed(part: Part, shape: AABB, passThrough: Boolean = false): Double {
        if (passThrough && OBB.isColliding(part.box, shape)) {
            // A part may already be inside foliage when the tick starts. There is no
            // blocking face, so use the motion at the overlap even while exiting.
            val point = OBB.getClosestPointOBB(OBB.vec3ToVector3d(shape.center), part.box)
            return part.motion(point).length()
        }
        // Suspension and the solver's contact margin can put the lowest face slightly
        // into the road. Crossing a seam between two road blocks is not a wall impact.
        if (!passThrough && shape.ysize >= 0.1 && shape.maxY <= part.bounds.minY + SKIN + 0.1 &&
            part.old.center.y - part.box.center.y <= 0.4) return 0.0
        val hit = strike(part, axisAligned(shape, Vec3.ZERO), 0.0, 0.0) ?: return 0.0
        if (!passThrough && hit.velocity.y < 0 && hit.speed <= 0.4) return 0.0
        return hit.speed
    }

    private fun strike(a: Part, b: Part, skin: Double = SKIN, minSpeed: Double = MIN_SPEED): Hit? {
        val box = a.box
        val target = b.box
        // Express the target's previous center in the part's current pose. A long barrel
        // sweeps a stationary target even when neither vehicle origin moves.
        val offset = a.old.rotation.transformInverse(Vector3d(b.old.center).sub(a.old.center))
        val start = target.rotation.transformInverse(box.rotation.transform(offset))
        val end = target.rotation.transformInverse(Vector3d(target.center).sub(box.center))
        if (start.distanceSquared(end) < 1e-12) return null
        val rotation = Quaterniond(target.rotation).invert().mul(box.rotation)
        val obstacle = VehicleDeckSpace.Obstacle(Vector3d(), box.extents, rotation)
        val half = Vector3d(target.extents).add(skin, skin, skin)
        val (time, normal) = VehicleDeckSpace.impactSweep(start, end, half, obstacle) ?: return null
        target.rotation.transform(normal)
        val center = target.rotation.transform(start.lerp(end, time)).add(box.center)
        val point = OBB.getClosestPointOBB(center, box)
        val otherPoint = Vector3d(point).sub(center).add(target.center)
        val first = a.motion(point).dot(normal)
        val second = -b.motion(otherPoint).dot(normal)
        val closing = first + second
        if (!closing.isFinite() || closing <= minSpeed) return null
        return Hit(OBB.vector3dToVec3(normal.mul(closing)), closing, first, second)
    }
}
