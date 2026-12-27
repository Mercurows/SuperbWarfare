package com.atsuishio.superbwarfare.mixins;

import com.kltyton.lumenfx.client.render.material.vertex.MaterialVertexShaders;
import com.kltyton.lumenfx.gpu.gl.DirectGlShaderPreprocessor;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderDefines;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

/** NeoForge 1.21.1 LumenFX 0.4.7 supplies raw sprite sources to its vertex material scanner. */
@Mixin(value = MaterialVertexShaders.class, remap = false)
public abstract class LumenFxVertexMaterialMixin {
    @ModifyReturnValue(method = "require", at = @At("RETURN"))
    private String superbWarfare$expandSpriteImports(String source, ResourceLocation shader) {
        if (!source.contains("#moj_import")) return source;
        // Expand before the scanner looks for main() inside niagara_sprite_main.glsl.
        // The runtime still supplies the actual pipeline defines at compile time.
        return DirectGlShaderPreprocessor.preprocess(source, shader, LumenShaderDefines.EMPTY,
                LumenFxVertexMaterialMixin::superbWarfare$include);
    }

    @Unique
    private static String superbWarfare$include(ResourceLocation id) {
        var resource = Minecraft.getInstance().getResourceManager().getResource(id);
        if (resource.isEmpty()) return null;
        try (var stream = resource.get().open()) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read LumenFX shader include " + id, e);
        }
    }
}
