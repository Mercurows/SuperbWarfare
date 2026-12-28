package com.atsuishio.superbwarfare.mixins;

import com.atsuishio.superbwarfare.client.lighting.GunMuzzleLightRenderer;
import com.atsuishio.superbwarfare.client.map.TacticalMapCache;
import com.atsuishio.superbwarfare.client.renderer.scope.ScopeThermalRenderer;
import com.atsuishio.superbwarfare.compat.shader.ShaderCompat;
import com.atsuishio.superbwarfare.entity.vehicle.utils.DeckPresentation;
import com.atsuishio.superbwarfare.event.ClientEventHandler;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelRenderer.class)
public class LevelRendererMixin {

    @Inject(method = "blockChanged", at = @At("HEAD"), require = 0)
    private void superbWarfare$mapChanged(BlockGetter level, BlockPos pos, BlockState before,
                                         BlockState after, int flags, CallbackInfo ci) {
        TacticalMapCache.blockChanged(level, pos);
    }

// 感谢 Minecraft-Ping-Wheel 开源
    // https://github.com/LukenSkyne/Minecraft-Ping-Wheel/blob/ede72b18f57bd9dfe55ef44afe61190421fbc084/common/src/main/java/nx/pingwheel/common/mixin/LevelRendererMixin.java

    @Inject(method = "renderLevel", at = @At("HEAD"))
    private void onStartRenderLevel(DeltaTracker deltaTracker, boolean bl, Camera camera, GameRenderer gameRenderer, LightTexture lightTexture, Matrix4f matrix4f, Matrix4f matrix4f2, CallbackInfo ci) {
        if (ShaderCompat.isRenderingShadowPass()) return;
        ClientEventHandler.modelViewMatrix = new Matrix4f(matrix4f);
        ClientEventHandler.projectionMatrix = new Matrix4f(matrix4f2);
        GunMuzzleLightRenderer.captureWorld(new Matrix4f());
    }

    // Capture heat-source geometry without changing normal entity lighting.
    @WrapOperation(method = "renderEntity(Lnet/minecraft/world/entity/Entity;DDDFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/entity/EntityRenderDispatcher;render(Lnet/minecraft/world/entity/Entity;DDDFFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V"))
    private void superbWarfare$captureThermalEntity(EntityRenderDispatcher dispatcher, Entity entity,
                                                    double x, double y, double z, float yaw, float partialTick,
                                                    PoseStack poses, MultiBufferSource source, int light,
                                                    Operation<Void> original) {
        var offset = DeckPresentation.renderOffset(entity, partialTick);
        if (offset != null) {
            x += offset.x;
            y += offset.y;
            z += offset.z;
        }
        original.call(dispatcher, entity, x, y, z, yaw, partialTick, poses,
                ScopeThermalRenderer.capture(entity, source), light);
    }
}
