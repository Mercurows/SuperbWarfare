package com.atsuishio.superbwarfare.mixins;

import com.atsuishio.superbwarfare.entity.vehicle.base.RCEntity;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ServerPlayer.class)
public class ServerPlayerMixin {
    @Inject(method = "drop(Z)Z", at = @At("HEAD"), cancellable = true)
    private void superbwarfare$preventRemoteDrop(boolean fullStack, CallbackInfoReturnable<Boolean> cir) {
        var player = (ServerPlayer) (Object) this;
        if (player.getVehicle() instanceof RCEntity) {
            // Correct a predicted drop if the client has yet to receive the passenger update.
            var inventory = player.getInventory();
            player.connection.send(new ClientboundContainerSetSlotPacket(
                    ClientboundContainerSetSlotPacket.PLAYER_INVENTORY, 0, inventory.selected, inventory.getSelected()));
            cir.setReturnValue(false);
        }
    }
}
