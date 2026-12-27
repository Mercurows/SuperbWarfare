package com.atsuishio.superbwarfare.entity.vehicle.utils

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.network.message.receive.DeckAnchor
import com.atsuishio.superbwarfare.network.message.receive.DeckContactsMessage
import com.atsuishio.superbwarfare.tools.OBB
import com.atsuishio.superbwarfare.tools.sendPacketToTrackingThis
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4d
import org.joml.Vector3d
import java.util.WeakHashMap
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sqrt

/** One pass over a vehicle's contacts. A frame contains no reference to the level or its entities. */
internal class VehicleDeckCarry(private val vehicle: VehicleEntity, private val bounds: AABB) {
    private class Frame(val tick: Long, val bounds: AABB)
    internal class Contact(val index: Int, private val box: OBB) {
        // OBBs are updated in place. Freeze the old pose and reject a rebuilt or disabled part.
        val pose = snapshot()
        private fun snapshot() = Matrix4d().translation(box.center).rotate(box.rotation)
        fun active(boxes: List<OBB>) = boxes.getOrNull(index) === box && box.extents.lengthSquared() > 0.0
        fun current(boxes: List<OBB>): Matrix4d? = if (active(boxes)) snapshot() else null
    }
    private class Rider(val frame: Frame, val contact: Contact)
    private class Support(val hull: Int, val tick: Long, val contact: Contact, val local: Vector3d, var closing: Vec3)

    companion object {
        const val CONTACT = 0.025
        private const val MAX_STEP_SQ = 64.0 // Never follow a teleport or a large network correction.

        // Integrated servers have two independent entity tick threads. A shared frame identity links
        // each supported entity to exactly one deck, even when two vehicles touch at a seam.
        private val hullFrames = ThreadLocal.withInitial { WeakHashMap<VehicleEntity, Frame>() }
        private val contacts = ThreadLocal.withInitial { WeakHashMap<Entity, Rider>() }
        // Server tick thread only. Physics impacts can arrive before this tick's carry pass.
        private val supported = WeakHashMap<Entity, Support>()

        // The mob can tick before or after the hull. Validate the feet against the exact
        // pose that recorded them, not a possibly already advanced physics snapshot.
        fun locksMovement(entity: LivingEntity): Boolean {
            if (entity is Player || entity.level().isClientSide || entity.isPassenger || !entity.isAlive || entity.noPhysics) return false
            val last = supported[entity] ?: return false
            if (VehicleEntityCollisionUtils.ignoresVehicleObb(entity)) return false
            val level = entity.level()
            val hull = level.getEntity(last.hull) as? VehicleEntity ?: return false
            if (!hull.isAlive || hull.noPhysics || hull.enableAABB()) return false
            val frame = hullFrames.get()[hull] ?: return false
            if (frame !== contacts.get()[entity]?.frame || frame.tick != last.tick) return false
            return atRecordedFeet(level.gameTime - last.tick, last.contact.pose, last.local, Vector3d(entity.x, entity.y, entity.z))
        }

        internal fun atRecordedFeet(age: Long, pose: Matrix4d, local: Vector3d, feet: Vector3d) =
            age in 0L..1L && closingMotion(pose, local, feet).lengthSquared() <= CONTACT * CONTACT

        fun relativeImpact(vehicle: VehicleEntity, entity: Entity): Vec3? {
            if (vehicle.level().isClientSide) return null
            val last = supported[entity] ?: return null
            if (last.hull != vehicle.id || vehicle.level().gameTime - last.tick !in 0L..1L) return null
            return last.closing
        }

        // (deck point displacement) - (actual entity displacement), including rotation and
        // any clipping by terrain. deltaMovement alone contains none of the external carry.
        fun closingMotion(pose: Matrix4d, previousLocal: Vector3d, feet: Vector3d): Vector3d =
            pose.transformPosition(Vector3d(previousLocal)).sub(feet)

        fun relativePose(previous: Matrix4d, current: Matrix4d): Matrix4d =
            Matrix4d(current).mul(Matrix4d(previous).invertAffine())

        // World-Y twist in Minecraft's yaw convention, without imposing the hull pitch or roll.
        fun yawChange(delta: Matrix4d): Float =
            Math.toDegrees(atan2(delta.m02() - delta.m20(), delta.m00() + delta.m22())).toFloat()

        /** Clip only the external displacement. Entity.move would also consume the walker's own
         * collision flags, step-up, fall damage and velocity a second time. */
        fun displace(vehicle: VehicleEntity, entity: Entity, requested: Vec3): Boolean {
            if (requested.lengthSqr() < 1e-16) return false
            val level = entity.level()
            val box = entity.boundingBox
            val terrain = Entity.collideBoundingBox(entity, requested, box, level,
                level.getEntityCollisions(entity, box.expandTowards(requested)))
            val allowed = VehicleEntityCollisionUtils.clipMovement(entity, terrain, vehicle)
            if (allowed.lengthSqr() < 1e-16) return false
            entity.setPos(entity.position().add(allowed))
            return true
        }
    }

    private val frames = hullFrames.get()
    private val riders = contacts.get()
    private val tick = vehicle.level().gameTime
    private val previous = frames[vehicle]?.takeIf {
        it.tick == tick - 1 && it.bounds.center.distanceToSqr(bounds.center) <= MAX_STEP_SQ
    }
    private var current: Frame? = null
    private var anchors: MutableList<DeckAnchor>? = null

    // A rider on the trailing edge can lie outside the new bounds before being carried.
    fun searchBox(): AABB = (previous?.bounds?.minmax(bounds) ?: bounds).inflate(0.5)

    private fun frame(): Frame = current ?: Frame(tick, bounds).also { current = it }

    fun carry(entity: Entity) {
        // LocalPlayer reports the resulting position and yaw in vanilla movement packets. Neither
        // the server nor remote clients should apply this deck transform to that report again.
        if (entity is Player && !entity.isLocalPlayer) return
        val old = previous ?: return
        val rider = riders[entity] ?: return
        if (rider.frame !== old || entity is Player && entity.abilities.flying) return
        if (entity is LivingEntity && entity !is Player && locksMovement(entity)) entity.deltaMovement = Vec3.ZERO
        if (entity.deltaMovement.y > 1e-5) return

        // Transform the *current* feet, not last tick's anchor: this retains independent walking.
        val pose = rider.contact.current(vehicle.getOBBs()) ?: return
        if (pose == rider.contact.pose) {
            // The vehicle may still advance later in this client tick.
            if (entity is Player) DeckPresentation.recordLocal(entity, vehicle, rider.contact, pose, 0f)
            return
        }
        val delta = relativePose(rider.contact.pose, pose)
        val feet = delta.transformPosition(Vector3d(entity.x, entity.y, entity.z))
        val move = Vec3(feet.x - entity.x, feet.y - entity.y, feet.z - entity.z)
        if (!move.lengthSqr().isFinite() || move.lengthSqr() > MAX_STEP_SQ) return

        // The rider stays upright, so a different corner of the footprint can touch after a
        // rotation. Bound the extra height probe by the rotation chord and footprint, never
        // by travel speed or step height (a translation cannot pull someone onto a stair).
        val box = entity.boundingBox.move(move)
        val chord = sqrt((3.0 - delta.m00() - delta.m11() - delta.m22()).coerceAtLeast(0.0))
        val margin = (CONTACT + 1.5 * hypot(box.xsize, box.zsize) * chord).coerceAtMost(0.2)
        val correction = VehicleEntityCollisionUtils.carryOffset(vehicle, box, margin) ?: return
        riders.remove(entity) // Consume the old contact even if clipping leaves us off the deck.
        displace(vehicle, entity, move.add(correction))

        val yaw = yawChange(delta)
        entity.yRot += yaw
        if (entity is Player) DeckPresentation.recordLocal(entity, vehicle, rider.contact, pose, yaw)
        if (entity is LivingEntity) {
            entity.yHeadRot += yaw
            entity.yBodyRot += yaw
        }
    }

    fun measure(entity: Entity) {
        if (vehicle.level().isClientSide) return
        val last = supported[entity] ?: return
        if (last.hull != vehicle.id || last.tick != tick - 1 || previous == null) return
        val pose = last.contact.current(vehicle.getOBBs()) ?: return
        val diff = closingMotion(pose, last.local, Vector3d(entity.x, entity.y, entity.z))
        last.closing = Vec3(diff.x, diff.y, diff.z)
    }

    fun record(entity: Entity, index: Int) {
        if (entity is Player && entity.abilities.flying) return
        if (entity.deltaMovement.y > 1e-5 || riders[entity]?.frame?.tick == tick) return
        val contact = Contact(index, vehicle.getOBBs().getOrNull(index) ?: return)
        val now = frame()
        frames[vehicle] = now
        riders[entity] = Rider(now, contact)
        if (vehicle.level().isClientSide) return
        if (entity is LivingEntity && entity !is Player) entity.deltaMovement = Vec3.ZERO
        val local = Matrix4d(contact.pose).invertAffine().transformPosition(Vector3d(entity.x, entity.y, entity.z))
        val closing = relativeImpact(vehicle, entity) ?: Vec3.ZERO
        supported[entity] = Support(vehicle.id, tick, contact, local, closing)
        val batch = anchors ?: ArrayList<DeckAnchor>().also { anchors = it }
        batch.add(DeckAnchor(entity.id, local.x.toFloat(), local.y.toFloat(), local.z.toFloat(), index))
    }

    fun publish() {
        if (vehicle.level().isClientSide || anchors == null && previous == null) return
        vehicle.sendPacketToTrackingThis(DeckContactsMessage(vehicle.id, anchors.orEmpty()))
    }
}
