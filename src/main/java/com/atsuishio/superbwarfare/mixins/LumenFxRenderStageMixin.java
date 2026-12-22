package com.atsuishio.superbwarfare.mixins;

import com.atsuishio.superbwarfare.client.lighting.GunMuzzleLightRenderer;
import com.atsuishio.superbwarfare.event.ClientEventHandler;
import com.kltyton.lumenfx.client.compat.iris.IrisBridge;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraftforge.client.event.RenderLevelStageEvent.Stage;
import org.joml.Matrix4fc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/** LumenFX Forge 0.4.7 writes to the main target, not Oculus' intermediate G-buffer. */
@Pseudo
@Mixin(targets = "com.kltyton.lumenfx.loader.forge.LumenFxForge1201Mod$ClientInit", remap = false)
abstract class LumenFxRenderStageMixin {
    // Forge's AFTER_LEVEL pose contains the projection, not the world view. Pass the
    // view captured by LevelRendererMixin without changing the event for other mods.
    @WrapOperation(method = "lambda$register$9", at = @At(value = "INVOKE",
            target = "Lcom/kltyton/lumenfx/client/DirectGlHostRuntime;renderWorld(Lorg/joml/Matrix4fc;Lorg/joml/Matrix4fc;DDDFFFLjava/lang/Object;)V"))
    private static void superbWarfare$lumenFxWorld(Matrix4fc projection, Matrix4fc view, double x, double y, double z,
                                                  float yaw, float pitch, float partialTick, Object target, Operation<Void> original) {
        boolean pack = IrisBridge.isShaderPackInUse();
        if (pack && ClientEventHandler.modelViewMatrix != null) view = ClientEventHandler.modelViewMatrix;
        // Prepare handles before the engine extracts this frame, independent of Forge listener order.
        if (!IrisBridge.isRenderingShadowPass()) GunMuzzleLightRenderer.prepare(view, projection, pack);
        original.call(projection, view, x, y, z, yaw, pitch, partialTick, target);
    }

    // Keep the native LumenFX pass, but run it once after Oculus has composited.
    @ModifyExpressionValue(method = "lambda$register$9", at = @At(value = "FIELD",
            target = "Lnet/minecraftforge/client/event/RenderLevelStageEvent$Stage;AFTER_PARTICLES:Lnet/minecraftforge/client/event/RenderLevelStageEvent$Stage;"))
    private static Stage superbWarfare$lumenFxWorldStage(Stage original) {
        return IrisBridge.isShaderPackInUse() ? Stage.AFTER_LEVEL : original;
    }
}
