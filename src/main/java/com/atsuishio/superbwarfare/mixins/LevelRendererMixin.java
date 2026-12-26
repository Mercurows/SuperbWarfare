package com.atsuishio.superbwarfare.mixins;

import com.atsuishio.superbwarfare.client.lighting.GunMuzzleLightRenderer;
import com.atsuishio.superbwarfare.client.map.TacticalMapCache;
import com.atsuishio.superbwarfare.client.renderer.scope.ScopeThermalRenderer;
import com.atsuishio.superbwarfare.entity.vehicle.utils.DeckPresentation;
import com.atsuishio.superbwarfare.event.ClientEventHandler;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Camera;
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
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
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

    @Shadow
    @Final
    private EntityRenderDispatcher entityRenderDispatcher;

    @Inject(method = "renderLevel", at = @At("HEAD"))
    private void superbWarfare$captureLightingView(PoseStack poses, float partialTick, long finishTime,
                                                  boolean renderOutline, Camera camera, GameRenderer renderer,
                                                  LightTexture lightTexture, Matrix4f projection, CallbackInfo ci) {
        GunMuzzleLightRenderer.captureWorld(poses.last().pose());
    }

    // 感谢 Minecraft-Ping-Wheel 开源
    // https://github.com/LukenSkyne/Minecraft-Ping-Wheel/blob/138295954dab9d2451ad19e16d8d413ef018a2d8/fabric/src/main/java/nx/pingwheel/fabric/mixin/LevelRendererMixin.java
    @Inject(method = "renderLevel", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/systems/RenderSystem;applyModelViewMatrix()V", ordinal = 1, shift = At.Shift.AFTER))
    private void onStartRenderLevel(PoseStack $$0, float tickDelta, long $$2, boolean $$3, Camera $$4, GameRenderer $$5, LightTexture $$6, Matrix4f $$7, CallbackInfo ci) {
        ClientEventHandler.modelViewMatrix = RenderSystem.getModelViewMatrix();
        ClientEventHandler.projectionMatrix = RenderSystem.getProjectionMatrix();
    }

    // 热成像不再需要给实体整体提亮：热源轮廓来自 ScopeThermalRenderer 的遮罩，这里只负责把几何喂给它。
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
