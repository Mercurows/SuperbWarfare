package com.atsuishio.superbwarfare.mixins;

import com.atsuishio.superbwarfare.client.shader.RadiationShaderHandler;
import com.mojang.blaze3d.shaders.Uniform;
import net.minecraft.client.renderer.EffectInstance;
import net.minecraft.client.renderer.PostPass;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(PostPass.class)
public class PostPassMixin {

    @Shadow
    @Final
    private EffectInstance effect;

    @Unique
    private static long superbwarfare$lastMillis = 0;

    @Unique
    private static float superbwarfare$rainbowSeconds = 0;

    @Unique
    private static long superbwarfare$radiationLastMillis = 0;

    @Unique
    private static float superbwarfare$radiationSeconds = 0;

    /**
     * Sets time-dependent uniforms for post-processing shaders when they are present.
     */
    @Inject(method = "process(F)V", at = @At("HEAD"))
    private void setRadiationUniforms(float partialTicks, CallbackInfo ci) {
        Uniform strength = this.effect.getUniform("RadiationStrength");
        Uniform time = this.effect.getUniform("RadiationTime");
        if (strength == null && time == null) {
            return;
        }

        if (strength != null) {
            strength.set(RadiationShaderHandler.getStrength());
        }

        if (time != null) {
            long now = System.currentTimeMillis();
            if (superbwarfare$radiationLastMillis == 0) {
                superbwarfare$radiationLastMillis = now;
            }
            superbwarfare$radiationSeconds += (now - superbwarfare$radiationLastMillis) / 1000.0f;
            superbwarfare$radiationLastMillis = now;
            if (superbwarfare$radiationSeconds > 7200.0f) {
                superbwarfare$radiationSeconds -= 7200.0f;
            }
            time.set(superbwarfare$radiationSeconds);
        }
    }

    @Unique
    private static long superbwarfare$droneLastMillis = 0;

    @Unique
    private static float superbwarfare$droneSeconds = 0;

    /**
     * Sets a monotonically increasing time uniform for the drone FPV post-processing shader.
     * The vanilla Time uniform wraps every ~1 second, which makes glitch timing repeat too often.
     */
    @Inject(method = "process(F)V", at = @At("HEAD"))
    private void setDroneTime(float partialTicks, CallbackInfo ci) {
        Uniform uniform = this.effect.getUniform("DroneTime");
        if (uniform == null) {
            return;
        }
        long now = System.currentTimeMillis();
        if (superbwarfare$droneLastMillis == 0) {
            superbwarfare$droneLastMillis = now;
        }
        float delta = (now - superbwarfare$droneLastMillis) / 1000.0f;
        superbwarfare$droneLastMillis = now;
        superbwarfare$droneSeconds += delta;
        if (superbwarfare$droneSeconds > 7200.0f) {
            superbwarfare$droneSeconds -= 3600.0f;
        }
        uniform.set(superbwarfare$droneSeconds);
    }

    /**
     * Sets the RainbowTime uniform to a continuously increasing value in seconds.
     * Unlike Minecraft's built-in Time uniform which wraps every ~1 second,
     * this time source is monotonically increasing with no sudden jumps,
     * allowing arbitrary flow speeds in the handsome goggles rainbow shader.
     */
    @Inject(method = "process(F)V", at = @At("HEAD"))
    private void setRainbowTime(float pPartialTicks, CallbackInfo ci) {
        Uniform uniform = this.effect.getUniform("RainbowTime");
        if (uniform != null) {
            long now = System.currentTimeMillis();
            if (superbwarfare$lastMillis == 0) {
                superbwarfare$lastMillis = now;
            }
            float delta = (now - superbwarfare$lastMillis) / 1000.0f;
            superbwarfare$lastMillis = now;
            superbwarfare$rainbowSeconds += delta;
            // Prevent float precision loss by keeping the value bounded
            if (superbwarfare$rainbowSeconds > 7200.0f) {
                superbwarfare$rainbowSeconds -= 3600.0f;
            }
            uniform.set(superbwarfare$rainbowSeconds);
        }
    }
}
