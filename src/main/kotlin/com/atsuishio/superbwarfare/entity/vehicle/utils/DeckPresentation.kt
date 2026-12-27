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
    private class LocalFrame(val tick: Int, val hull: Int, val contact: VehicleDeckCarry.Contact,
                             val end: Matrix4d, val yaw: Float)
    private val localFrames = WeakHashMap<Player, LocalFrame>()

    internal fun recordLocal(player: Player, vehicle: VehicleEntity, contact: VehicleDeckCarry.Contact,
                             end: Matrix4d, yaw: Float) {
        localFrames[player] = LocalFrame(player.tickCount, vehicle.id, contact, end, yaw)
    }

    class LocalView(val feet: Vec3, val yaw: Float)

    // The player can tick before the vehicle. Match the rendered cube to the pose that actually
    // carried the player, even when the vehicle has since advanced another physics sample.
    @JvmStatic
    fun localView(player: Player, partial: Float): LocalView? {
        val frame = localFrames[player] ?: return null
        if (frame.tick != player.tickCount || player.isPassenger || !player.isAlive || player.abilities.flying) return null
        val vehicle = player.level().getEntity(frame.hull) as? VehicleEntity ?: return null
        if (!vehicle.isAlive || !frame.contact.active(vehicle.getOBBs())) return null
        val t = partial.coerceIn(0f, 1f)
        val start = Vec3(player.xo, player.yo, player.zo)
        val end = player.position()
        val pose = vehicle.deckObbPose(frame.contact.index, t)
            ?: return LocalView(start.lerp(end, t.toDouble()), interpolateTurn(player.yRot, frame.yaw, t, true))
        return localViewAt(frame.contact.pose, frame.end, pose, start, end, player.yRot, t.toDouble())
    }

    internal fun localViewAt(before: Matrix4d, after: Matrix4d, rendered: Matrix4d,
                             start: Vec3, end: Vec3, yaw: Float, t: Double): LocalView? {
        val from = Matrix4d(before).invertAffine().transformPosition(Vector3d(start.x, start.y, start.z))
        val to = Matrix4d(after).invertAffine().transformPosition(Vector3d(end.x, end.y, end.z))
        val point = worldFeet(rendered, from, to, t)
        val feet = Vec3(point.x, point.y, point.z)
        if (feet.distanceToSqr(start.lerp(end, t)) !in 0.0..64.0) return null
        val correction = VehicleDeckCarry.yawChange(VehicleDeckCarry.relativePose(after, rendered))
        return LocalView(feet, yaw + correction)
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
        if (entity is Player && entity.isLocalPlayer) {
            val view = localView(entity, partial) ?: return null
            return view.feet.subtract(Vec3(entity.xOld, entity.yOld, entity.zOld).lerp(entity.position(), partial.toDouble()))
        }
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
