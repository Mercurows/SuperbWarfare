package com.atsuishio.superbwarfare.mixins;

import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleEntityCollisionUtils;
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleCrushUtils;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ServerGamePacketListenerImpl.class)
public abstract class ServerGamePacketListenerMixin {
    @Shadow public ServerPlayer player;

    @Shadow public abstract void teleport(double x, double y, double z, float yaw, float pitch);

    /** Pinning also applies to status-only packets. Normal walking uses vanilla's move below. */
    @Inject(method = "handleMovePlayer", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/level/ServerPlayer;move(Lnet/minecraft/world/entity/MoverType;Lnet/minecraft/world/phys/Vec3;)V"),
            cancellable = true)
    private void sbw$rejectPinnedMove(ServerboundMovePlayerPacket packet, CallbackInfo ci) {
        // Even a zero-displacement packet can change vanilla's grounded flag. Reject it while
        // fully pinned, otherwise onGround=false could disable the next crush check entirely.
        if (VehicleCrushUtils.response(player).getPinned()) {
            teleport(player.getX(), player.getY(), player.getZ(), player.getYRot(), player.getXRot());
            ci.cancel();
        }
    }

    @Inject(method = "isPlayerCollidingWithAnythingNew", at = @At("RETURN"), cancellable = true)
    private void sbw$checkDeckEntry(LevelReader level, AABB before, double x, double y, double z,
                                    CallbackInfoReturnable<Boolean> cir) {
        if (cir.getReturnValue() || (x == player.getX() && y == player.getY() && z == player.getZ())) return;
        AABB target = player.getBoundingBox().move(x - player.getX(), y - player.getY(), z - player.getZ());
        if (VehicleEntityCollisionUtils.entersPart(player, before, target)) cir.setReturnValue(true);
    }

    @Inject(method = "noBlocksAround", at = @At("RETURN"), cancellable = true)
    private void sbw$checkDeckSupport(Entity entity, CallbackInfoReturnable<Boolean> cir) {
        if (entity == player && cir.getReturnValue() && VehicleEntityCollisionUtils.hasSupport(player, player.getBoundingBox(), 0.0625)) {
            cir.setReturnValue(false);
        }
    }
}
