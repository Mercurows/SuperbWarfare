package com.atsuishio.superbwarfare.mixins;

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.function.Predicate;

@Pseudo
@Mixin(targets = "snownee.jade.overlay.RayTracing", remap = false)
public abstract class JadeRayTracingMixin {
    // Jade's extended reach bypasses ProjectileUtil. Only a winning vehicle AABB
    // can hide a closer real hit; leave all other Jade selections untouched.
    @Inject(method = "getEntityHitResult(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;)Lnet/minecraft/world/phys/EntityHitResult;",
            at = @At("RETURN"), cancellable = true, require = 0)
    private static void sbw$clipVehicleParts(Level level, Entity camera, Vec3 start, Vec3 end, AABB search,
                                             Predicate<Entity> filter, CallbackInfoReturnable<EntityHitResult> cir) {
        var selected = cir.getReturnValue();
        if (selected == null || !(selected.getEntity() instanceof VehicleEntity vehicle) || !vehicle.getPhysicsBoundsOnly()) return;

        EntityHitResult nearest = null;
        double best = Double.POSITIVE_INFINITY;
        for (Entity entity : level.getEntities(camera, search, filter)) {
            Vec3 hit;
            if (entity instanceof VehicleEntity candidate && candidate.getPhysicsBoundsOnly()) {
                hit = candidate.clipVehicleParts(start, end);
            } else {
                // Preserve Jade's tolerance for small entities and cameras inside a box.
                var box = entity.getBoundingBox();
                if (box.getSize() < 0.3) box = box.inflate(0.3);
                hit = box.contains(start) ? start : box.clip(start, end).orElse(null);
            }
            if (hit == null) continue;
            double distance = start.distanceToSqr(hit);
            if (distance >= best) continue;
            best = distance;
            // Jade compares this location with its block trace after this method returns.
            nearest = new EntityHitResult(entity, hit);
            if (best == 0) break;
        }
        cir.setReturnValue(nearest);
    }
}
