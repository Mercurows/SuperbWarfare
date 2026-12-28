package com.atsuishio.superbwarfare.entity.vehicle.utils

import com.atsuishio.superbwarfare.config.server.VehicleConfig
import com.atsuishio.superbwarfare.data.vehicle.subdata.CollisionLevel
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.init.ModTags
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import net.minecraft.core.BlockPos
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB
import net.neoforged.neoforge.common.NeoForge
import net.neoforged.neoforge.event.level.BlockEvent

internal object VehicleBlockCollision {
    private fun tiers(level: Int): Int {
        val serverLevel = when {
            VehicleConfig.COLLISION_DESTROY_BLOCKS_BEASTLY.get() -> 4
            VehicleConfig.COLLISION_DESTROY_HARD_BLOCKS.get() -> 3
            VehicleConfig.COLLISION_DESTROY_NORMAL_BLOCKS.get() -> 2
            VehicleConfig.COLLISION_DESTROY_SOFT_BLOCKS.get() -> 1
            else -> 0
        }
        return tierMask(level, serverLevel)
    }

    // Apply the vehicle cap after resolving the highest enabled server tier. Each
    // lower tier still uses its own PowerLimits entry, even if its switch is off.
    fun tierMask(vehicleLevel: Int, serverLevel: Int) =
        (1 shl minOf(vehicleLevel, serverLevel).coerceIn(0, 4)) - 1

    fun enabled(vehicle: VehicleEntity) = tiers(vehicle.computed().collisionLevel.level) != 0

    fun permits(mask: Int, limits: List<CollisionLevel.Limit>, power: Float, speed: Double): Boolean {
        if (!speed.isFinite() || speed < 0.1) return false
        for (i in 0..3) {
            if (mask and (1 shl i) == 0) continue
            val limit = limits.getOrNull(i) ?: return true
            if (power > limit.power || speed > limit.motion) return true
            if (limit.equals && (power == limit.power || speed == limit.motion.toDouble())) return true
        }
        return false
    }

    fun beastly(hardness: Float) = hardness > 0f && hardness <= 4f

    private fun matching(state: BlockState, hardness: Float, enabled: Int): Int {
        if (!hardness.isFinite() || hardness < 0f) return 0
        var mask = 0
        if (enabled and 1 != 0 && state.`is`(ModTags.Blocks.SOFT_COLLISION)) mask = mask or 1
        if (enabled and 2 != 0 && state.`is`(ModTags.Blocks.NORMAL_COLLISION)) mask = mask or 2
        if (enabled and 4 != 0 && state.`is`(ModTags.Blocks.HARD_COLLISION)) mask = mask or 4
        if (enabled and 8 != 0 && beastly(hardness)) mask = mask or 8
        return mask
    }

    fun collide(vehicle: VehicleEntity) {
        val level = vehicle.level() as? ServerLevel ?: return
        if (vehicle.isRemoved || vehicle.isPassenger) return
        val rules = vehicle.computed().collisionLevel
        val enabled = tiers(rules.level)
        if (enabled == 0) return
        val hits = HashMap<BlockPos, Double>()
        VehiclePhysics.readyBody(vehicle)?.blockContacts?.current?.let { hits.putAll(it) }

        // Also sweep pass-through foliage, thin shapes and animated parts between server poses.
        val frame = VehicleImpact.current(vehicle, level.gameTime)
            ?: VehicleImpact.capture(vehicle, VehiclePhysics.worldMotion(vehicle))
        for (part in frame.parts) {
            val box = part.box
            val old = part.old
            // Upper bound on any corner's translation plus rotation chord.
            val dot = box.rotation.dot(old.rotation)
            val travel = box.center.distance(old.center) +
                    2.0 * box.extents.length() * kotlin.math.sqrt((1.0 - dot * dot).coerceAtLeast(0.0))
            if (!travel.isFinite() || travel < 0.1) continue
            val area = part.bounds
            for (pos in BlockPos.betweenClosed(BlockPos.containing(area.minX, area.minY, area.minZ),
                BlockPos.containing(area.maxX, area.maxY, area.maxZ))) {
                if (!level.isLoaded(pos) || !level.worldBorder.isWithinBounds(pos)) continue
                val state = level.getBlockState(pos)
                if (state.isAir || matching(state, state.getDestroySpeed(level, pos), enabled) == 0) continue
                val passThrough = state.`is`(ModTags.Blocks.VEHICLE_PASS_THROUGH)
                val shape = state.getCollisionShape(level, pos).takeUnless { it.isEmpty } ?: state.getShape(level, pos)
                var speed = hits[pos] ?: 0.0
                // A tagged block can lack both a physical shape and an outline. It still
                // occupies a cell for destruction, but only after matching a damage tier.
                if (passThrough && shape.isEmpty) {
                    speed = maxOf(speed, VehicleImpact.blockSpeed(part, AABB(pos), true))
                }
                for (local in shape.toAabbs()) {
                    val bounds = local.move(pos)
                    if (area.intersects(bounds)) speed = maxOf(speed, VehicleImpact.blockSpeed(part, bounds, passThrough))
                }
                if (speed >= 0.1) hits[pos.immutable()] = speed
            }
        }

        val driver = vehicle.getActiveDriver() as? ServerPlayer
        for ((pos, speed) in hits) {
            if (!level.isLoaded(pos) || !level.worldBorder.isWithinBounds(pos)) continue
            val state = level.getBlockState(pos)
            if (state.isAir) continue
            val mask = matching(state, state.getDestroySpeed(level, pos), enabled)
            if (!permits(mask, rules.powerLimits, vehicle.power, speed) || !state.canEntityDestroy(level, pos, vehicle)) continue
            if (driver != null && (!level.mayInteract(driver, pos) ||
                driver.blockActionRestricted(level, pos, driver.gameMode.gameModeForPlayer) ||
                NeoForge.EVENT_BUS.post(BlockEvent.BreakEvent(level, pos, state, driver)).isCanceled)) continue
            if (level.getBlockState(pos) == state) level.destroyBlock(pos, true, vehicle)
        }
    }
}
