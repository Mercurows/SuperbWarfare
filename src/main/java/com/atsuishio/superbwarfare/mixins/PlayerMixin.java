package com.atsuishio.superbwarfare.mixins;

import com.atsuishio.superbwarfare.entity.vehicle.base.RCEntity;
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.atsuishio.superbwarfare.entity.vehicle.fastrope.FastRopeEntity;
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleEntityCollisionUtils;
import com.atsuishio.superbwarfare.item.curio.ParachuteItem;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = Player.class, priority = 1145)
public abstract class PlayerMixin extends Entity {

    public PlayerMixin(EntityType<?> type, Level world) {
        super(type, world);
    }

    // Keep vanilla's separate X, Z and diagonal sneak-edge reductions, including block/deck seams.
    @WrapOperation(method = "canFallAtLeast(DDF)Z", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/Level;noCollision(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;)Z"))
    private boolean sbw$deckEdge(Level level, Entity entity, AABB probe, Operation<Boolean> original) {
        return original.call(level, entity, probe) && !VehicleEntityCollisionUtils.supportsEdge((Player) (Object) this, probe);
    }

    /**
     * Code based on @Luke100000's ImmersiveAircraft
     */
    @Inject(method = "wantsToStopRiding", at = @At("HEAD"), cancellable = true)
    public void shouldDismountInjection(CallbackInfoReturnable<Boolean> cir) {
        if (this.getRootVehicle() instanceof VehicleEntity || this.getVehicle() instanceof FastRopeEntity) {
            cir.setReturnValue(false);
        }
    }

    @Inject(method = "touch(Lnet/minecraft/world/entity/Entity;)V", at = @At("HEAD"), cancellable = true)
    private void superbwarfare$skipRemoteEntityContact(Entity entity, CallbackInfo ci) {
        if (getVehicle() instanceof RCEntity) ci.cancel();
    }

    @Inject(method = "updatePlayerPose()V", at = @At("TAIL"))
    public void updatePostInjection(CallbackInfo ci) {
        if (getRootVehicle() instanceof VehicleEntity) {
            this.setPose(Pose.STANDING);
        }
        var player = (Player) (Object) this;
        if (ParachuteItem.isParachuteOpen(player)) {
            this.setPose(Pose.STANDING);
        }
    }

    /** A player who deliberately ducked under a vehicle must have clearance to stand up. */
    @Inject(method = "canPlayerFitWithinBlocksAndEntitiesWhen", at = @At("HEAD"), cancellable = true)
    private void sbw$considerVehicleObbForPose(Pose pose, CallbackInfoReturnable<Boolean> cir) {
        var player = (Player) (Object) this;
        if (player.isPassenger() || player.isSpectator()) return;
        var poseBox = player.getDimensions(pose).makeBoundingBox(player.position()).deflate(1.0E-7D);
        if (VehicleEntityCollisionUtils.blocksPlayerPose(player, poseBox)) {
            cir.setReturnValue(false);
        }
    }
}
