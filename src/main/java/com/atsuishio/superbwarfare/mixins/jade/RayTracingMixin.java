package com.atsuishio.superbwarfare.mixins.jade;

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
public abstract class RayTracingMixin {
    @Inject(method = "getEntityHitResult(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;)Lnet/minecraft/world/phys/EntityHitResult;",
            at = @At("RETURN"), cancellable = true, require = 0)
    private static void sbw$clipVehicleParts(Level worldIn, Entity projectile, Vec3 startVec, Vec3 endVec, AABB boundingBox,
                                             Predicate<Entity> filter, CallbackInfoReturnable<EntityHitResult> cir) {
        var selected = cir.getReturnValue();
        if (selected == null || !(selected.getEntity() instanceof VehicleEntity vehicle) || !vehicle.getPhysicsBoundsOnly())
            return;

        EntityHitResult nearest = null;
        double best = Double.POSITIVE_INFINITY;
        for (Entity entity : worldIn.getEntities(projectile, boundingBox, filter)) {
            Vec3 hit;
            if (entity instanceof VehicleEntity candidate && candidate.getPhysicsBoundsOnly()) {
                hit = candidate.clipVehicleParts(startVec, endVec);
            } else {
                var box = entity.getBoundingBox();
                if (box.getSize() < 0.3) box = box.inflate(0.3);
                hit = box.contains(startVec) ? startVec : box.clip(startVec, endVec).orElse(null);
            }
            if (hit == null) continue;
            double distance = startVec.distanceToSqr(hit);
            if (distance >= best) continue;
            best = distance;
            nearest = new EntityHitResult(entity, hit);
            if (best == 0) break;
        }
        cir.setReturnValue(nearest);
    }
}
