package com.atsuishio.superbwarfare.mixins;

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.atsuishio.superbwarfare.init.ModKeyMappings;
import com.atsuishio.superbwarfare.physics.VehiclePhysics;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.PacketUtils;
import net.minecraft.network.protocol.game.ClientboundSetPassengersPacket;
import net.minecraft.network.protocol.game.ClientboundTeleportEntityPacket;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPacketListener.class)
public abstract class ClientPacketListenerMixin {

    @Shadow
    @Final
    private Minecraft minecraft;

    @Shadow
    private ClientLevel level;

    /**
     * 正确处理VehicleEntity的带顺序乘客
     */
    @Inject(method = "handleSetEntityPassengersPacket(Lnet/minecraft/network/protocol/game/ClientboundSetPassengersPacket;)V", at = @At("HEAD"), cancellable = true)
    public void vehicleEntityUpdate(ClientboundSetPassengersPacket pPacket, CallbackInfo ci) {
        PacketUtils.ensureRunningOnSameThread(pPacket, (ClientPacketListener) (Object) this, this.minecraft);

        // 只处理VehicleEntity
        Entity entity = this.level.getEntity(pPacket.getVehicle());
        if (!(entity instanceof VehicleEntity vehicle)) return;
        ci.cancel();

        var player = this.minecraft.player;
        assert player != null;
        boolean hasIndirectPassenger = entity.hasIndirectPassenger(player);

        entity.ejectPassengers();

        // 获取排序后的Passengers
        var passengers = pPacket.getPassengers();
        vehicle.setEntityIndexOverride((e) -> {
            for (int i = 0; i < passengers.length; i++) {
                if (e != null && passengers[i] == e.getId()) {
                    return i;
                }
            }
            return -1;
        });

        for (int i : passengers) {
            if (i == -1) continue;

            Entity passenger = this.level.getEntity(i);
            if (passenger != null) {
                passenger.startRiding(entity, true);

                if (passenger == player || hasIndirectPassenger) {
                    Component component = Component.translatable("mount.onboard", ModKeyMappings.DISMOUNT.getTranslatedKeyMessage());
                    if (vehicle.allowEjection(vehicle.getSeatIndex(passenger))) {
                        component = Component.translatable("tips.superbwarfare.mount.onboard", ModKeyMappings.DISMOUNT.getTranslatedKeyMessage());
                    }

                    this.minecraft.gui.setOverlayMessage(component, false);
                    this.minecraft.getNarrator().sayNow(component);
                }
            }
        }

        vehicle.setEntityIndexOverride(null);
    }

    /**
     * 物理快照时间轴已接管呈现的载具：仅同步原版差分坐标编码器，阻止周期性传送包 absMoveTo 将实体拉回旧 20 Hz 位置产生闪回。
     */
    @Inject(method = "handleTeleportEntity(Lnet/minecraft/network/protocol/game/ClientboundTeleportEntityPacket;)V", at = @At("HEAD"), cancellable = true)
    private void superbWarfare$suppressManagedVehicleTeleportSnap(ClientboundTeleportEntityPacket pPacket, CallbackInfo ci) {
        PacketUtils.ensureRunningOnSameThread(pPacket, (ClientPacketListener) (Object) this, this.minecraft);
        if (this.level == null) return;
        Entity entity = this.level.getEntity(pPacket.getId());
        if (entity instanceof VehicleEntity vehicle &&
                VehiclePhysics.shouldSuppressVanillaTeleport(vehicle, pPacket.getX(), pPacket.getY(), pPacket.getZ())) {
            vehicle.syncPacketPositionCodec(pPacket.getX(), pPacket.getY(), pPacket.getZ());
            ci.cancel();
        }
    }
}
