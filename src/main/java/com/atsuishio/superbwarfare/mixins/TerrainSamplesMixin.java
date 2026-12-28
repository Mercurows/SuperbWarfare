package com.atsuishio.superbwarfare.mixins;

import cn.solarmoon.spark_core.physics.terrain.SectionSnapshot;
import cn.solarmoon.spark_core.physics.terrain.climb.TerrainSamples;
import com.atsuishio.superbwarfare.init.ModTags;
import com.atsuishio.superbwarfare.physics.terrain.VehicleTerrainSampler;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(value = TerrainSamples.class, remap = false)
public abstract class TerrainSamplesMixin implements VehicleTerrainSampler {
    @Unique private boolean superbwarfare$vehicle;

    @Override
    public void superbwarfare$IgnorePassThrough() {
        superbwarfare$vehicle = true;
    }

    @ModifyExpressionValue(method = "sample", at = @At(value = "INVOKE",
            target = "Lcn/solarmoon/spark_core/physics/terrain/PhysicsChunkSection;getBlockSnapshot(Lnet/minecraft/core/BlockPos;)Lcn/solarmoon/spark_core/physics/terrain/SectionSnapshot$BlockSnapshot;"))
    private SectionSnapshot.BlockSnapshot superbwarfare$filterSurface(SectionSnapshot.BlockSnapshot block) {
        return superbwarfare$vehicle && block != null && block.getState().is(ModTags.Blocks.VEHICLE_PASS_THROUGH)
                ? null : block;
    }
}
