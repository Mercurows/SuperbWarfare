package com.atsuishio.superbwarfare.mixins;

import com.mojang.blaze3d.audio.Channel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(Channel.class)
public interface AudioChannelAccessor {
    @Accessor("source")
    int superbwarfare$getSource();
}
