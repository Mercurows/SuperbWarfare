package com.atsuishio.superbwarfare.entity.vehicle.utils

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.init.ModMobEffects
import com.atsuishio.superbwarfare.tools.OBB
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.ai.attributes.AttributeModifier
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.entity.player.Player
import net.minecraft.world.phys.AABB
import java.util.UUID

/** Shared geometry/response for damage, movement attributes and authoritative packet pinning. */
object VehicleCrushUtils {
    private val SPEED_MODIFIER = UUID.fromString("68764e3d-4f19-47ac-9e3f-90cb14392e31")
    private val UNRESTRICTED = VehicleCrushResponse.evaluate(1.0, 1.0, 0.0)

    private fun canBeCrushed(entity: LivingEntity): Boolean {
        if (!entity.isAlive || entity.isDeadOrDying || entity.noPhysics || entity.isPassenger ||
            entity is Player && (entity.isCreative || entity.isSpectator) ||
            entity.hasEffect(ModMobEffects.STRIKE_PROTECTION.get())) return false
        if (entity.onGround()) return true
        // Player packets can clear onGround without moving. Use actual support as a fallback,
        // otherwise a status-only packet would turn off pressure while still trapped on the floor.
        val box = entity.boundingBox
        val feet = AABB(box.minX + 1.0e-4, box.minY - 0.02, box.minZ + 1.0e-4,
            box.maxX - 1.0e-4, box.minY + 1.0e-4, box.maxZ - 1.0e-4)
        return !entity.level().noCollision(entity, feet)
    }

    /** Minimum free height over the footprint, not the sloped OBB's global minimum Y. */
    private fun remainingClearance(entity: LivingEntity, obb: OBB, required: Double): Double {
        val bounds = entity.boundingBox
        val feet = entity.y + 1.0e-4
        var low = 0.0
        var high = required
        // Nested probes make this monotone even for pitched/rolled parts. ~0.00015 block precision.
        repeat(12) {
            val height = (low + high) * 0.5
            val probe = AABB(bounds.minX + 1.0e-4, feet, bounds.minZ + 1.0e-4,
                bounds.maxX - 1.0e-4, feet + height, bounds.maxZ - 1.0e-4)
            if (OBB.isColliding(obb, probe)) high = height else low = height
        }
        return low
    }

    @JvmStatic
    fun responseForVehicle(vehicle: VehicleEntity, entity: LivingEntity): VehicleCrushResponse.Response? {
        if (VehicleEntityCollisionUtils.ignoresVehicleObb(entity)) return null
        if (!canBeCrushed(entity) || vehicle.isRemoved || !vehicle.isAlive || vehicle.noPhysics || vehicle.enableAABB()) return null
        if (!vehicle.mass.isFinite() || vehicle.mass <= 0f) return null
        val required = if (entity is Player) 0.6 else 0.5
        val bounds = entity.boundingBox
        val probe = AABB(bounds.minX, entity.y, bounds.minZ, bounds.maxX, entity.y + required, bounds.maxZ).deflate(1.0e-4)
        var clearance = required
        for (obb in vehicle.getOBBs()) {
            if (!VehicleObbSpace.isPoseBlocking(obb)) continue
            if (OBB.getWorldAABB(obb).maxY <= entity.y + VehicleObbSpace.POSE_CLEARANCE) continue
            if (!VehicleObbSpace.horizontallyContains(obb, entity.x, entity.z)) continue
            if (!OBB.isColliding(obb, entity.boundingBox) || !OBB.isColliding(obb, probe)) continue
            // A tilted deck can extend far above the feet at its uphill end. Local floor
            // contact is not a roof, even for a slightly embedded foot after a hull update.
            val mtv = OBB.computeObbAabbMtv(obb, entity.boundingBox) ?: continue
            val vertical = mtv.y / mtv.length()
            if (vertical <= -0.6) continue
            // A side rail intersecting the footprint of a walker on this deck is not a
            // zero-clearance ceiling. Keep true overhead compression, even at rest.
            if (vertical < 0.6 && (VehicleDeckCarry.relativeImpact(vehicle, entity) != null ||
                    VehicleEntityCollisionUtils.supports(vehicle, entity, VehicleDeckCarry.CONTACT))) continue
            clearance = kotlin.math.min(clearance, remainingClearance(entity, obb, required))
        }
        if (clearance >= required) return null
        return VehicleCrushResponse.evaluate(clearance, required, vehicle.mass.toDouble())
    }

    @JvmStatic
    fun response(entity: LivingEntity): VehicleCrushResponse.Response {
        if (!canBeCrushed(entity)) return UNRESTRICTED
        var result = UNRESTRICTED
        for (vehicle in VehicleEntityCollisionUtils.nearby(entity, entity.boundingBox)) {
            val candidate = responseForVehicle(vehicle, entity) ?: continue
            // Do not stack overlapping parts/vehicles into an artificial instant full pin.
            if (candidate.pressure > result.pressure) result = candidate
        }
        return result
    }

    /** Transient, server-synchronised attribute: applied once to locomotion, not once per packet.
     * Recomputed each tick, so leaving the gap/removing the vehicle immediately restores speed.
     */
    @JvmStatic
    fun updateMovementRestriction(entity: LivingEntity) {
        val attribute = entity.getAttribute(Attributes.MOVEMENT_SPEED) ?: return
        val amount = response(entity).movementScale - 1.0
        val previous = attribute.getModifier(SPEED_MODIFIER)
        if (previous != null && kotlin.math.abs(previous.amount - amount) < 1.0e-6) return
        if (previous != null) attribute.removeModifier(SPEED_MODIFIER)
        if (amount < -1.0e-6) attribute.addTransientModifier(AttributeModifier(
            SPEED_MODIFIER, "Vehicle crush pressure", amount, AttributeModifier.Operation.MULTIPLY_TOTAL))
    }
}
