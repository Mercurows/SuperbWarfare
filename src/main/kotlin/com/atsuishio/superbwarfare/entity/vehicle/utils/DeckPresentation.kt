package com.atsuishio.superbwarfare.entity.vehicle.utils

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.network.message.receive.DeckAnchor
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.WalkAnimationState
import net.minecraft.world.entity.player.Player
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4d
import org.joml.Vector3d
import java.util.WeakHashMap

/** Client main thread only. Never change vanilla packet coordinates, AI or local prediction. */
object DeckPresentation {
    internal class Sample(val hull: Int, val obbIndex: Int, val tick: Long, val from: Vector3d, val to: Vector3d)
    private val samples = WeakHashMap<Entity, Sample>()
    private val occupants = WeakHashMap<VehicleEntity, Set<Int>>()
    private class Turn(val tick: Int, val yaw: Float)
    private val turns = WeakHashMap<Player, Turn>()

    internal fun recordTurn(player: Player, yaw: Float) {
        turns[player] = Turn(player.tickCount, yaw)
    }

    @JvmStatic
    fun viewYaw(player: Player, current: Float, partial: Float): Float {
        val turn = turns[player] ?: return current
        if (player.isPassenger || !player.isAlive) return current
        return interpolateTurn(current, turn.yaw, partial, turn.tick == player.tickCount)
    }

    // Logic already applied the full shortest-arc deck turn. Remove only its unrendered
    // fraction, never interpolate mouse input or replay the turn after stepping off.
    internal fun interpolateTurn(current: Float, yaw: Float, partial: Float, sameTick: Boolean) =
        if (sameTick) current - yaw * (1f - partial.coerceIn(0f, 1f)) else current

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
            samples[entity] = nextSample(samples[entity], vehicle.id, now, anchor)
        }
    }

    internal fun nextSample(previous: Sample?, hull: Int, now: Long, anchor: DeckAnchor): Sample {
        val point = Vector3d(anchor.x.toDouble(), anchor.y.toDouble(), anchor.z.toDouble())
        // Never blend coordinates belonging to different cube origins.
        val old = previous?.takeIf {
            it.hull == hull && it.obbIndex == anchor.obbIndex && now - it.tick in 0L..2L
        }
        val start = if (old?.tick == now) old.from else old?.to ?: point
        return Sample(hull, anchor.obbIndex, now, start, point)
    }

    private fun Sample.activeVehicle(entity: Entity): VehicleEntity? {
        val level = entity.level()
        val vehicle = level.getEntity(hull) as? VehicleEntity
        val age = level.gameTime - tick
        if (age !in 0L..4L || vehicle == null || !vehicle.isAlive || entity.isPassenger || !entity.isAlive) {
            samples.remove(entity)
            return null
        }
        return vehicle
    }

    @JvmStatic
    fun suppressDeckWalk(entity: LivingEntity): Boolean {
        if (!entity.level().isClientSide || entity is Player || samples[entity]?.activeVehicle(entity) == null) return false
        stopWalk(entity.walkAnimation)
        return true
    }

    internal fun stopWalk(walk: WalkAnimationState) {
        // Clear both ends of the interpolation without advancing the stride.
        walk.setSpeed(0f)
        walk.update(0f, 1f)
    }

    @JvmStatic
    fun renderOffset(entity: Entity, partial: Float): Vec3? {
        val sample = samples[entity] ?: return null
        val vehicle = sample.activeVehicle(entity) ?: return null
        val age = entity.level().gameTime - sample.tick
        val t = partial.toDouble()
        // A missing packet holds the foot in cube space, never the moving cube itself.
        val pose = vehicle.deckObbPose(sample.obbIndex, partial) ?: return null
        val point = worldFeet(pose, sample.from, sample.to, if (age == 0L) t else 1.0)
        // LevelRenderer interpolates xOld/yOld/zOld, not the physics snapshot timeline.
        val vanilla = Vec3(entity.xOld, entity.yOld, entity.zOld).lerp(entity.position(), t)
        return Vec3(point.x, point.y, point.z).subtract(vanilla)
    }

    internal fun worldFeet(pose: Matrix4d, from: Vector3d, to: Vector3d, t: Double): Vector3d =
        pose.transformPosition(Vector3d(from).lerp(to, t))
}
