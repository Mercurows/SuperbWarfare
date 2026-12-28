package com.atsuishio.superbwarfare.mixins;

import cn.solarmoon.spark_core.physics.terrain.BlockShapeManager;
import com.atsuishio.superbwarfare.init.ModTags;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = BlockShapeManager.class, remap = false)
public abstract class BlockShapeManagerMixin {
    // Keep the solid face behind a pass-through block exposed. Mask zero makes
    // SparkCore build a separate shape, preserving collision for other bodies.
    @Inject(method = "getHalfVoxelMask", at = @At("HEAD"), cancellable = true)
    private void superbwarfare$keepSeparate(BlockState state, CallbackInfoReturnable<Integer> cir) {
        if (state.is(ModTags.Blocks.VEHICLE_PASS_THROUGH)) cir.setReturnValue(0);
    }
}
