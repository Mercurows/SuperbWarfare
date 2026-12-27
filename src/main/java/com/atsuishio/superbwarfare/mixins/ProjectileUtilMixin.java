package com.atsuishio.superbwarfare.mixins;

import com.atsuishio.superbwarfare.entity.OBBEntity;
import com.atsuishio.superbwarfare.entity.mixin.OBBHitter;
import com.atsuishio.superbwarfare.init.ModParticleTypes;
import com.atsuishio.superbwarfare.init.ModSounds;
import com.atsuishio.superbwarfare.tools.OBB;
import com.atsuishio.superbwarfare.tools.VehicleRayFilter;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.Slice;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Optional;
import java.util.function.Predicate;

import static com.atsuishio.superbwarfare.tools.ParticleTool.sendParticle;

@Mixin(ProjectileUtil.class)
public class ProjectileUtilMixin {

    @ModifyVariable(method = {
            "getEntityHitResult(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;F)Lnet/minecraft/world/phys/EntityHitResult;",
            "getEntityHitResult(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;D)Lnet/minecraft/world/phys/EntityHitResult;"
    }, at = @At("HEAD"), argsOnly = true, require = 2)
    private static Predicate<Entity> sbw$excludePhysicsBounds(Predicate<Entity> filter) {
        return new VehicleRayFilter(filter);
    }

    @Inject(method = "getEntityHitResult(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;F)Lnet/minecraft/world/phys/EntityHitResult;",
            at = @At("RETURN"), cancellable = true)
    private static void getEntityHitResult(Level pLevel, Entity pProjectile, Vec3 pStartVec, Vec3 pEndVec, AABB pBoundingBox, Predicate<Entity> pFilter, float pInflationAmount, CallbackInfoReturnable<EntityHitResult> cir) {
        double pDistance = pStartVec.distanceToSqr(pEndVec);
        Vector3d startVec = OBB.vec3ToVector3d(pStartVec);
        Vector3d endVec = OBB.vec3ToVector3d(pEndVec);

        EntityHitResult bestHit = null;
        double bestDistanceSqr = cir.getReturnValue() == null ? Double.MAX_VALUE : pStartVec.distanceToSqr(cir.getReturnValue().getLocation());
        OBB.Part bestPart = null;
        String bestTurretId = null;

        var original = pFilter instanceof VehicleRayFilter filter ? filter.getOriginal() : pFilter;
        for (var entity : pLevel.getEntities(pProjectile, pBoundingBox.inflate(8), original)) {
            if (entity instanceof OBBEntity obbEntity && !obbEntity.enableAABB()) {
                if (pProjectile instanceof Projectile projectile &&
                        (projectile.getOwner() == entity || entity.getPassengers().contains(projectile.getOwner()))) {
                    continue;
                }
                var obbList = obbEntity.getOBBs();
                for (var obb : obbList) {
                    obb = obb.inflate(entity.getPickRadius() * 2);
                    Optional<Vector3d> optional = obb.clip(startVec, endVec);
                    if (obb.contains(pStartVec)) {
                        if (pDistance >= 0) {
                            EntityHitResult hitResult = new EntityHitResult(entity, OBB.vector3dToVec3(optional.orElse(startVec)));
                            var acc = OBBHitter.getInstance(pProjectile);
                            acc.sbw$setCurrentHitPart(obb.part);
                            acc.sbw$setCurrentHitTurretId(obb.turretId);
                            cir.setReturnValue(hitResult);
                            if (pLevel instanceof ServerLevel serverLevel && pProjectile.getDeltaMovement().lengthSqr() > 0.01 && pProjectile instanceof Projectile) {
                                Vec3 hitPos = hitResult.getLocation();
                                pLevel.playSound(null, BlockPos.containing(hitPos), ModSounds.HIT.get(), SoundSource.PLAYERS, 1, 1);
                                sendParticle(serverLevel, ModParticleTypes.FIRE_STAR.get(), hitPos.x, hitPos.y, hitPos.z, 2, 0, 0, 0, 0.2, false);
                                sendParticle(serverLevel, ParticleTypes.SMOKE, hitPos.x, hitPos.y, hitPos.z, 2, 0, 0, 0, 0.01, false);
                            }
                            return;
                        }
                    } else if (optional.isPresent()) {
                        var vec = new Vector3d(optional.get());
                        double d1 = pStartVec.distanceToSqr(OBB.vector3dToVec3(vec));
                        if ((d1 < pDistance || pDistance == 0) && d1 < bestDistanceSqr) {
                            bestDistanceSqr = d1;
                            bestHit = new EntityHitResult(entity, OBB.vector3dToVec3(vec));
                            bestPart = obb.part;
                            bestTurretId = obb.turretId;
                        }
                    }
                }

            }
        }

        if (bestHit != null) {
            var acc = OBBHitter.getInstance(pProjectile);
            acc.sbw$setCurrentHitPart(bestPart);
            acc.sbw$setCurrentHitTurretId(bestTurretId);
            cir.setReturnValue(bestHit);
            if (pLevel instanceof ServerLevel serverLevel && pProjectile.getDeltaMovement().lengthSqr() > 0.01 && pProjectile instanceof Projectile) {
                Vec3 hitPos = bestHit.getLocation();
                pLevel.playSound(null, BlockPos.containing(hitPos), ModSounds.HIT.get(), SoundSource.PLAYERS, 1, 1);
                sendParticle(serverLevel, ModParticleTypes.FIRE_STAR.get(), hitPos.x, hitPos.y, hitPos.z, 2, 0, 0, 0, 0.2, false);
                sendParticle(serverLevel, ParticleTypes.SMOKE, hitPos.x, hitPos.y, hitPos.z, 2, 0, 0, 0, 0.01, false);
            }
        }
    }

    @Unique
    private static final String SBW_PICK = "getEntityHitResult(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;D)Lnet/minecraft/world/phys/EntityHitResult;";

    // Resolve a vanilla miss before cancellable RETURN hooks can replace it with an AABB fallback.
    @Inject(method = SBW_PICK, at = @At(value = "CONSTANT", args = "nullValue=true"),
            slice = @Slice(from = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;getEntities(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;)Ljava/util/List;")),
            cancellable = true, require = 1, allow = 1)
    private static void sbw$pickOnMiss(Entity shooter, Vec3 start, Vec3 end, AABB box, Predicate<Entity> filter, double distance, CallbackInfoReturnable<EntityHitResult> cir) {
        sbw$pickParts(shooter, start, end, box, filter, distance, cir);
    }

    @Inject(method = SBW_PICK, at = @At("RETURN"), cancellable = true)
    private static void sbw$pickBeforeHit(Entity shooter, Vec3 start, Vec3 end, AABB box, Predicate<Entity> filter, double distance, CallbackInfoReturnable<EntityHitResult> cir) {
        if (cir.getReturnValue() != null) sbw$pickParts(shooter, start, end, box, filter, distance, cir);
    }

    @Unique
    private static void sbw$pickParts(Entity pShooter, Vec3 pStartVec, Vec3 pEndVec, AABB pBoundingBox, Predicate<Entity> pFilter, double pDistance, CallbackInfoReturnable<EntityHitResult> cir) {
        Level level = pShooter.level();
        var original = pFilter instanceof VehicleRayFilter filter ? filter.getOriginal() : pFilter;
        var entities = level.getEntities(pShooter, pBoundingBox.inflate(8), original);
        Vector3d startVec = OBB.vec3ToVector3d(pStartVec);
        Vector3d endVec = OBB.vec3ToVector3d(pEndVec);

        EntityHitResult bestHit = null;
        double bestDistanceSqr = cir.getReturnValue() == null ? Double.MAX_VALUE : pStartVec.distanceToSqr(cir.getReturnValue().getLocation());
        OBB.Part bestPart = null;
        String bestTurretId = null;

        for (Entity entity : entities) {
            if (!(entity instanceof OBBEntity obbEntity) || obbEntity.enableAABB()) {
                continue;
            }

            if (entity.getPassengers().contains(pShooter)) {
                continue;
            }

            var obbList = obbEntity.getOBBs();
            for (var obb : obbList) {
                obb = obb.inflate(entity.getPickRadius() * 2);
                Optional<Vector3d> optional = obb.clip(startVec, endVec);
                if (obb.contains(pStartVec)) {
                    if (pDistance >= 0) {
                        var acc = OBBHitter.getInstance(pShooter);
                        acc.sbw$setCurrentHitPart(obb.part);
                        acc.sbw$setCurrentHitTurretId(obb.turretId);
                        cir.setReturnValue(new EntityHitResult(entity, OBB.vector3dToVec3(optional.orElse(startVec))));
                        return;
                    }
                } else if (optional.isPresent()) {
                    var vec = new Vector3d(optional.get());
                    double d1 = pStartVec.distanceToSqr(OBB.vector3dToVec3(vec));
                    if ((d1 < pDistance || pDistance == 0) && d1 < bestDistanceSqr) {
                        // Skip self-ridden vehicle unless pDistance == 0
                        if (entity.getRootVehicle() == pShooter.getRootVehicle() && !entity.canRiderInteract()) {
                            if (pDistance == 0) {
                                bestDistanceSqr = d1;
                                bestHit = new EntityHitResult(entity, OBB.vector3dToVec3(vec));
                                bestPart = obb.part;
                                bestTurretId = obb.turretId;
                            }
                            // else: skip this entity (don't update best)
                        } else {
                            bestDistanceSqr = d1;
                            bestHit = new EntityHitResult(entity, OBB.vector3dToVec3(vec));
                            bestPart = obb.part;
                            bestTurretId = obb.turretId;
                        }
                    }
                }
            }

        }

        if (bestHit != null) {
            var acc = OBBHitter.getInstance(pShooter);
            acc.sbw$setCurrentHitPart(bestPart);
            acc.sbw$setCurrentHitTurretId(bestTurretId);
            cir.setReturnValue(bestHit);
        }
    }
}
