package com.atsuishio.superbwarfare.tools

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import net.minecraft.world.entity.Entity
import java.util.function.Predicate

/** Keep index-only bounds out of every AABB pass, including fallback raycasts. */
class VehicleRayFilter(val original: Predicate<Entity>) : Predicate<Entity> {
    override fun test(entity: Entity): Boolean =
        (entity !is VehicleEntity || !entity.physicsBoundsOnly) && original.test(entity)
}
