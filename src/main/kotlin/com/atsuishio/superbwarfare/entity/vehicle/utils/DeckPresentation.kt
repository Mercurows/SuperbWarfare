package com.atsuishio.superbwarfare.entity.vehicle.utils

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.network.message.receive.DeckAnchor
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4d
import org.joml.Vector3d
import java.util.WeakHashMap

/** Client main thread only. Never change vanilla packet coordinates, AI or local prediction. */
object DeckPresentation {
    private class Sample(val hull: Int, val tick: Long, val from: Vector3d, val to: Vector3d)
    private val samples = WeakHashMap<Entity, Sample>()
    private val occupants = WeakHashMap<VehicleEntity, Set<Int>>()

    internal fun receive(vehicle: VehicleEntity, anchors: List<DeckAnchor>) {
        val level = vehicle.level()
        val now = level.gameTime
        val ids = anchors.mapTo(HashSet()) { it.id }
        for (id in occupants.put(vehicle, ids).orEmpty()) {
            if (id in ids) continue
            val entity = level.getEntity(id) ?: continue
            if (samples[entity]?.hull == vehicle.id) samples.remove(entity)
        }
        for (anchor in anchors) {
            val entity = level.getEntity(anchor.id) ?: continue
            if (entity is Player && entity.isLocalPlayer) continue
            val point = Vector3d(anchor.x.toDouble(), anchor.y.toDouble(), anchor.z.toDouble())
            val old = samples[entity]?.takeIf { it.hull == vehicle.id && now - it.tick in 0L..2L }
            val start = if (old?.tick == now) old.from else old?.to ?: point
            samples[entity] = Sample(vehicle.id, now, start, point)
        }
    }

    @JvmStatic
    fun renderOffset(entity: Entity, partial: Float): Vec3? {
        val sample = samples[entity] ?: return null
        val level = entity.level()
        val vehicle = level.getEntity(sample.hull) as? VehicleEntity
        val age = level.gameTime - sample.tick
        if (age !in 0L..4L || vehicle == null || !vehicle.isAlive || entity.isPassenger || !entity.isAlive) {
            samples.remove(entity)
            return null
        }
        val t = partial.toDouble()
        val point = worldFeet(vehicle.getVehicleTransform(partial), sample.from, sample.to, if (age == 0L) t else 1.0)
        // LevelRenderer interpolates xOld/yOld/zOld, not the physics snapshot timeline.
        val vanilla = Vec3(entity.xOld, entity.yOld, entity.zOld).lerp(entity.position(), t)
        return Vec3(point.x, point.y, point.z).subtract(vanilla)
    }

    internal fun worldFeet(pose: Matrix4d, from: Vector3d, to: Vector3d, t: Double): Vector3d =
        pose.transformPosition(Vector3d(from).lerp(to, t))
}
