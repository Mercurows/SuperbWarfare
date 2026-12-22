package com.atsuishio.superbwarfare.mixins;

import com.atsuishio.superbwarfare.config.client.DisplayConfig;
import com.kltyton.lumenfx.client.render.EffectMesh;
import com.kltyton.lumenfx.client.simulation.budget.LumenDynamicLodPolicy.LodDistances;
import com.kltyton.lumenfx.client.simulation.budget.LumenDynamicLodPolicy.Tier;
import com.kltyton.lumenfx.client.simulation.budget.LumenGlobalFxBudget;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/**
 * LumenFX's frame extractor drops every standard effect mesh beyond its pressure-scaled far LOD
 * distance (128 blocks at most). Keep the LumenFX tiers for nearby meshes, but apply our client
 * setting to the shared LARGE/HUGE explosion material instead.
 */
@Pseudo
@Mixin(targets = "com.kltyton.lumenfx.client.render.frame.VfxFrameExtractor", remap = false)
abstract class LumenExplosionDistanceMixin {
    private static final ResourceLocation SUPERB_WARFARE_EXPLOSION_SHADER =
            new ResourceLocation("superbwarfare", "effects/lumen_explosion");

    /*
     * VfxFrameExtractor feeds this value both to evaluateLod() and to its overdraw estimate.
     * Intercepting the distance here also gives us the mesh without relying on local-variable
     * debug data (the LumenFX jar does not ship a LocalVariableTable).
     */
    @WrapOperation(method = "extract", at = @At(value = "INVOKE",
            target = "Lcom/kltyton/lumenfx/client/render/EffectMesh;cameraDistanceSquared()D"))
    private static double superbWarfare$explosionRenderDistance(EffectMesh mesh, Operation<Double> original) {
        double distanceSquared = original.call(mesh);
        if (!SUPERB_WARFARE_EXPLOSION_SHADER.equals(mesh.material().fragmentShader())) return distanceSquared;

        int limit = 4096;
        double limitSquared = (double) limit * (double) limit;
        // evaluateLod treats this as a normal squared distance and culls it.
        if (distanceSquared > limitSquared) return Double.MAX_VALUE;

        Tier tier = LumenGlobalFxBudget.INSTANCE.evaluateLod(distanceSquared, LodDistances.DEFAULT);
        if (tier.isVisible()) return distanceSquared;

        // 32^2 is within the smallest far LOD distance LumenFX can produce (128 * 0.25).
        // It keeps the mesh visible without inflating the overdraw estimate (which stays at its
        // 0.01 floor for 176 instances).
        return 1024.0;
    }
}
