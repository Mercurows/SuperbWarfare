package com.atsuishio.superbwarfare.entity.vehicle.utils

import com.atsuishio.superbwarfare.entity.misc.CatapultShuttleEntity
import com.atsuishio.superbwarfare.entity.projectile.C4Entity
import com.atsuishio.superbwarfare.entity.projectile.FlareDecoyEntity
import com.atsuishio.superbwarfare.entity.projectile.SmokeDecoyEntity
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleDeckSpace.Obstacle
import com.atsuishio.superbwarfare.init.ModTags
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import com.atsuishio.superbwarfare.tools.OBB
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.decoration.HangingEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.entity.projectile.Projectile
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.joml.Quaterniond
import org.joml.Vector3d
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.max

/** Solid vehicle parts participate in the same requested-vs-allowed move as vanilla terrain. */
object VehicleEntityCollisionUtils {
    private const val EPS = 1e-6

    // Vanilla looks up entities by their origin section, not every section crossed by a long hull.
    // Keep only outsize hulls here. Client and integrated server have separate tick threads.
    private val largeDecks = ThreadLocal.withInitial { WeakHashMap<VehicleEntity, AABB>() }

    fun indexDeck(vehicle: VehicleEntity, bounds: AABB) {
        val index = largeDecks.get()
        if (bounds.minX < vehicle.x - 4 || bounds.maxX > vehicle.x + 4 ||
            bounds.minZ < vehicle.z - 4 || bounds.maxZ > vehicle.z + 4 ||
            bounds.minY < vehicle.y - 2 || bounds.maxY > vehicle.y + 6 || !vehicle.boundingBox.inflate(2.0).let {
                it.contains(bounds.minX, bounds.minY, bounds.minZ) && it.contains(bounds.maxX, bounds.maxY, bounds.maxZ)
            }) {
            index[vehicle] = bounds
        } else index.remove(vehicle)
    }

    internal fun nearby(entity: Entity, area: AABB): List<VehicleEntity> {
        val level = entity.level()
        val found = level.getEntitiesOfClass(VehicleEntity::class.java, area.inflate(2.0))
        forEachLargeVehicle(level, area) { if (it !in found) found.add(it) }
        return found
    }

    internal fun forEachLargeVehicle(level: net.minecraft.world.level.Level, area: AABB, visit: (VehicleEntity) -> Unit) {
        for ((vehicle, bounds) in largeDecks.get()) {
            if (vehicle.level() === level && !vehicle.isRemoved && bounds.intersects(area)) visit(vehicle)
        }
    }

    /**
     * 载具 OBB 黑名单中的实体完全不受载具 OBB 影响：
     * 不被支撑/携带、不被 OBB 裁剪移动，也不参与 OBB 碾压。
     */
    @JvmStatic
    fun ignoresVehicleObb(entity: Entity): Boolean =
        entity.type.`is`(ModTags.EntityTypes.VEHICLE_OBB_BLACKLIST)

    fun participates(entity: Entity): Boolean = !ignoresVehicleObb(entity) &&
        !entity.noPhysics && !entity.isPassenger && !entity.isSpectator &&
        entity.isAlive && entity !is Projectile && entity !is VehicleEntity && entity !is C4Entity &&
        entity !is SmokeDecoyEntity && entity !is FlareDecoyEntity && entity !is CatapultShuttleEntity &&
        !VehiclePhysics.isManaged(entity) && entity !is HangingEntity

    private fun solid(vehicle: VehicleEntity) = vehicle.isAlive && !vehicle.isRemoved && !vehicle.noPhysics && !vehicle.enableAABB()
    private fun AABB.mid() = Vector3d((minX + maxX) * .5, (minY + maxY) * .5, (minZ + maxZ) * .5)
    private fun AABB.half() = Vector3d(xsize * .5, ysize * .5, zsize * .5)

    private fun collect(vehicle: VehicleEntity, area: AABB, parts: MutableList<Obstacle>) {
        if (!solid(vehicle)) return
        for ((index, obb) in vehicle.getOBBs().withIndex()) {
            if (obb.extents.lengthSquared() == 0.0) continue
            if (OBB.getWorldAABB(obb).intersects(area)) {
                parts.add(Obstacle(obb.center, obb.extents, obb.rotation, index))
            }
        }
    }

    fun supports(vehicle: VehicleEntity, entity: Entity, tolerance: Double) =
        !ignoresVehicleObb(entity) && supports(vehicle, entity.boundingBox, tolerance)

    internal fun carryOffset(vehicle: VehicleEntity, box: AABB, margin: Double): Vec3? {
        val parts = ArrayList<Obstacle>()
        collect(vehicle, box.inflate(VehicleDeckSpace.CARRY_REACH_FACTOR * margin + EPS), parts)
        val offset = VehicleDeckSpace.carryOffset(box.mid(), box.half(), parts, margin) ?: return null
        return Vec3(offset.x, offset.y, offset.z)
    }

    fun supports(vehicle: VehicleEntity, box: AABB, tolerance: Double) =
        supportingObstacle(vehicle, box, tolerance) != null

    internal fun supportingObstacle(vehicle: VehicleEntity, box: AABB, tolerance: Double): Obstacle? {
        val parts = ArrayList<Obstacle>()
        collect(vehicle, box.expandTowards(0.0, -tolerance, 0.0).inflate(EPS), parts)
        return VehicleDeckSpace.supportingObstacle(box.mid(), box.half(), parts, tolerance)
    }

    @JvmStatic
    fun hasSupport(entity: Entity, box: AABB, depth: Double): Boolean {
        if (!participates(entity)) return false
        return nearby(entity, box.expandTowards(0.0, -depth, 0.0).inflate(EPS)).any { supports(it, box, depth) }
    }

    /** Vanilla's crouch probe is already lowered by maxUpStep. Probe both downhill and uphill. */
    @JvmStatic
    fun supportsEdge(player: Player, probe: AABB): Boolean {
        val depth = max(0.0, player.boundingBox.minY - probe.minY) + player.maxUpStep()
        return hasSupport(player, probe.move(0.0, depth, 0.0), depth)
    }

    @JvmStatic
    fun blocksPlayerPose(player: Player, poseBox: AABB): Boolean {
        // Only prevent standing up into a roof. Never force a smaller pose to resolve penetration.
        if (ignoresVehicleObb(player) || poseBox.ysize <= player.boundingBox.ysize + EPS) return false
        val headroom = poseBox.setMinY(player.boundingBox.maxY).deflate(1e-4)
        return nearby(player, headroom).any { solid(it) && VehicleObbSpace.intersectsPoseBlocker(it.getOBBs(), headroom) }
    }

    /** Vanilla accepts small packet discrepancies after move(). Don't let absMoveTo undo a wall stop. */
    @JvmStatic
    fun entersPart(player: Player, from: AABB, to: AABB): Boolean {
        if (!participates(player)) return false
        val initial = from.deflate(EPS)
        // Presentation can trail the authoritative deck slightly. Tolerate a shallow sole
        // contact only, keeping full-height side and head clearance checks.
        val destination = to.deflate(EPS).setMinY(to.minY + VehicleDeckCarry.CONTACT)
        for (vehicle in nearby(player, to)) {
            if (!solid(vehicle)) continue
            for (obb in vehicle.getOBBs()) {
                if (OBB.isColliding(obb, destination) && !OBB.isColliding(obb, initial)) return true
            }
        }
        return false
    }

    @JvmStatic
    @JvmOverloads
    fun clipMovement(entity: Entity, movement: Vec3, excludedVehicle: VehicleEntity? = null): Vec3 {
        if (movement.lengthSqr() < 1e-20 || !participates(entity)) return movement
        val box = entity.boundingBox
        val step = if (excludedVehicle == null) max(0.0, entity.stepHeight.toDouble()) else 0.0
        val grounded = excludedVehicle == null && entity.onGround()
        val reach = movement.horizontalDistance()
        val localMove = reach <= 4 && abs(movement.y) <= 4 && step <= 4
        // Gravity can create horizontal travel even when the entity supplies no X/Z input.
        val padding = VehicleDeckSpace.RECOVERY_REACH + EPS + (-movement.y).coerceIn(0.0, 4.0)
        val area = if (localMove) {
            box.inflate(reach + padding, max(step, reach * 1.34) + padding, reach + padding).expandTowards(0.0, movement.y, 0.0)
        } else box.expandTowards(movement).inflate(padding)
        val parts = ArrayList<Obstacle>()
        for (vehicle in nearby(entity, area)) if (vehicle !== excludedVehicle) collect(vehicle, area, parts)
        if (parts.isEmpty()) return movement

        val center = box.mid()
        val half = box.half()
        val delta = Vector3d(movement.x, movement.y, movement.z)
        fun solve(): Vec3 {
            var result = VehicleDeckSpace.move(center, half, delta, parts, step, grounded)
            // A server packet already includes the rise that the client's step solver chose.
            // Reconstruct the up/across/down path only when it actually reaches that endpoint.
            if (entity is ServerPlayer && grounded && delta.y > 0 && delta.y <= step + EPS && result.distanceSquared(delta) > EPS * EPS) {
                val stepped = VehicleDeckSpace.move(center, half, Vector3d(delta.x, 0.0, delta.z), parts, step, true)
                if (stepped.distanceSquared(delta) <= EPS * EPS) result = stepped
            }
            // Vanilla compares Y exactly, not with an epsilon. Avoid a false landing solely
            // from adding and subtracting world coordinates during an airborne wall slide.
            val y = if (abs(result.y - movement.y) < 1e-10) movement.y else result.y
            return Vec3(result.x, y, result.z)
        }
        val allowed = solve()
        if (allowed.distanceToSqr(movement) < 1e-20) return movement
        // A slide or a rise can enter blocks outside vanilla's original sweep. Resolve both sets
        // together only at a mixed contact, never accepting an unchecked second displacement.
        if (abs(allowed.x - movement.x) > EPS || abs(allowed.z - movement.z) > EPS || allowed.y > EPS || allowed.y < movement.y - EPS) {
            // Do not materialize a cube of terrain around a high-speed impact. Reject a
            // redirected path if vanilla terrain would clip it again.
            if (!localMove) {
                val level = entity.level()
                val clipped = Entity.collideBoundingBox(entity, allowed, box, level,
                    level.getEntityCollisions(entity, box.expandTowards(allowed)))
                return if (clipped.distanceToSqr(allowed) <= EPS * EPS) allowed else Vec3.ZERO
            }
            val count = parts.size
            for (shape in entity.level().getCollisions(entity, area)) {
                for (block in shape.toAabbs()) if (block.intersects(area)) parts.add(Obstacle(block.mid(), block.half(), Quaterniond()))
            }
            if (parts.size > count) return solve()
        }
        return allowed
    }
}
