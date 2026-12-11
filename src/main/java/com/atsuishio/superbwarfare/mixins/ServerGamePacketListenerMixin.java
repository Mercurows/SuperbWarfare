package com.atsuishio.superbwarfare.mixins;

import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleEntityCollisionUtils;
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleCrushUtils;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.entity.MoverType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerGamePacketListenerImpl.class)
public abstract class ServerGamePacketListenerMixin {
    @Shadow public ServerPlayer player;

    @Shadow public abstract void teleport(double x, double y, double z, float yaw, float pitch);

    /**
     * Vanilla accepts small discrepancies after move() and then absMoveTo's the packet target.
     * Reject unsafe entry before that happens, after vanilla's threading/packet validity checks.
     */
    @Inject(method = "handleMovePlayer", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/level/ServerPlayer;move(Lnet/minecraft/world/entity/MoverType;Lnet/minecraft/world/phys/Vec3;)V"),
            cancellable = true)
    private void sbw$rejectUnsafeCrawlEntry(ServerboundMovePlayerPacket packet, CallbackInfo ci) {
        // Even a zero-displacement packet can change vanilla's grounded flag. Reject it while
        // fully pinned, otherwise onGround=false could disable the next crush check entirely.
        if (VehicleCrushUtils.response(player).getPinned()) {
            teleport(player.getX(), player.getY(), player.getZ(), player.getYRot(), player.getXRot());
            ci.cancel();
            return;
        }
        Vec3 requested = new Vec3(packet.getX(player.getX()) - player.getX(),
                packet.getY(player.getY()) - player.getY(), packet.getZ(player.getZ()) - player.getZ());
        Vec3 allowed = VehicleEntityCollisionUtils.clipPlayerCrawlMovement(player, requested);
        if (allowed.distanceToSqr(requested) > 1.0e-18) {
            // Keep the safe tangential part even when the client also requested inward movement.
            // move() still resolves blocks/OBBs; never teleport directly to an unchecked slide target.
            player.move(MoverType.PLAYER, allowed);
            teleport(player.getX(), player.getY(), player.getZ(), player.getYRot(), player.getXRot());
            ci.cancel();
        }
    }
}
