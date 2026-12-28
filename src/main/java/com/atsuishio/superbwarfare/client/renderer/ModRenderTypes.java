package com.atsuishio.superbwarfare.client.renderer;

import com.atsuishio.superbwarfare.Mod;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.client.event.RegisterShadersEvent;

import java.io.IOException;
import java.util.OptionalDouble;
import java.util.function.Function;

public class ModRenderTypes extends RenderType {

    /** Overlapping halos must not write depth and hide their own brighter inner geometry. */
    public static final RenderType REFORGING_GLOW = create("reforging_glow",
            DefaultVertexFormat.POSITION_COLOR, VertexFormat.Mode.QUADS, 256, false, true,
            CompositeState.builder()
                    .setShaderState(RENDERTYPE_LIGHTNING_SHADER)
                    .setTransparencyState(LIGHTNING_TRANSPARENCY)
                    .setCullState(NO_CULL)
                    .setWriteMaskState(COLOR_WRITE)
                    .createCompositeState(false));

    public static final RenderType GRAVITY_BEAM = create("gravity_beam",
            DefaultVertexFormat.POSITION_COLOR, VertexFormat.Mode.QUADS, 256, false, true,
            CompositeState.builder()
                    .setShaderState(RENDERTYPE_LIGHTNING_SHADER)
                    .setTransparencyState(LIGHTNING_TRANSPARENCY)
                    .setCullState(NO_CULL)
                    .setDepthTestState(NO_DEPTH_TEST)
                    .setWriteMaskState(COLOR_WRITE)
                    .createCompositeState(false));

    public static final RenderType BLADE_TRAIL = create("blade_trail",
            DefaultVertexFormat.POSITION_COLOR, VertexFormat.Mode.QUADS, 256, false, false,
            CompositeState.builder()
                    .setShaderState(POSITION_COLOR_SHADER)
                    .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
                    .setCullState(NO_CULL)
                    .setWriteMaskState(COLOR_WRITE)
                    .createCompositeState(false));

    private static ShaderInstance swordWaveRimShader;
    private static final ShaderStateShard SWORD_WAVE_RIM_SHADER = new ShaderStateShard(() -> swordWaveRimShader);
    private static final TransparencyStateShard SWORD_WAVE_RIM_TRANSPARENCY = new TransparencyStateShard("sword_wave_rim", () -> {
        RenderSystem.enableBlend();
        RenderSystem.blendFuncSeparate(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE,
                GlStateManager.SourceFactor.ZERO, GlStateManager.DestFactor.ONE);
    }, () -> {
        RenderSystem.disableBlend();
        RenderSystem.defaultBlendFunc();
    });

    public static final Function<ResourceLocation, RenderType> SWORD_WAVE = Util.memoize(texture ->
            swordWave("sword_wave", texture, RENDERTYPE_BEACON_BEAM_SHADER, TRANSLUCENT_TRANSPARENCY));

    public static final Function<ResourceLocation, RenderType> SWORD_WAVE_RIM = Util.memoize(texture ->
            swordWave("sword_wave_rim", texture, SWORD_WAVE_RIM_SHADER, SWORD_WAVE_RIM_TRANSPARENCY));

    public static void registerSwordWaveShader(RegisterShadersEvent event) throws IOException {
        event.registerShader(new ShaderInstance(event.getResourceProvider(),
                Mod.loc("sword_wave_rim"), DefaultVertexFormat.BLOCK), shader -> swordWaveRimShader = shader);
    }

    private static RenderType swordWave(String name, ResourceLocation texture, ShaderStateShard shader,
                                        TransparencyStateShard transparency) {
        return create(name, DefaultVertexFormat.BLOCK, VertexFormat.Mode.QUADS, 256, false, true,
                CompositeState.builder()
                        .setShaderState(shader)
                        .setTextureState(new TextureStateShard(texture, true, false))
                        .setTransparencyState(transparency)
                        .setCullState(NO_CULL)
                        .setWriteMaskState(COLOR_WRITE)
                        .createCompositeState(false));
    }

    public static final Function<ResourceLocation, RenderType> EXPLOSION_SMOKE = Util.memoize(texture ->
            explosionParticle("explosion_smoke", new TextureStateShard(texture, false, false)));

    public static final RenderType EXPLOSION_FLASH = explosionParticle("explosion_flash", new EmptyTextureStateShard(
            () -> {
                var atlas = TextureAtlas.LOCATION_PARTICLES;
                Minecraft.getInstance().getTextureManager().getTexture(atlas).setBlurMipmap(true, false);
                RenderSystem.setShaderTexture(0, atlas);
            },
            () -> Minecraft.getInstance().getTextureManager().getTexture(TextureAtlas.LOCATION_PARTICLES).restoreLastBlurMipmap()));

    private static RenderType explosionParticle(String name, EmptyTextureStateShard texture) {
        return create(name, DefaultVertexFormat.PARTICLE, VertexFormat.Mode.QUADS, 256, false, false,
                CompositeState.builder()
                        .setShaderState(new ShaderStateShard(ModParticleRenderTypes::softShader))
                        .setTextureState(texture)
                        .setLightmapState(LIGHTMAP)
                        .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
                        .setCullState(NO_CULL)
                        .setWriteMaskState(COLOR_WRITE)
                        .createCompositeState(false));
    }

    public ModRenderTypes(String pName, VertexFormat pFormat, VertexFormat.Mode pMode, int pBufferSize, boolean pAffectsCrumbling, boolean pSortOnUpload, Runnable pSetupState, Runnable pClearState) {
        super(pName, pFormat, pMode, pBufferSize, pAffectsCrumbling, pSortOnUpload, pSetupState, pClearState);
    }

    public static final Function<ResourceLocation, RenderType> LASER = Util.memoize((location) -> {
        TextureStateShard shard = new TextureStateShard(location, false, false);
        CompositeState state = CompositeState.builder().setTextureState(shard)
                .setShaderState(RENDERTYPE_ENTITY_TRANSLUCENT_EMISSIVE_SHADER).setTransparencyState(ADDITIVE_TRANSPARENCY)
                .setCullState(NO_CULL).setOverlayState(OVERLAY).setWriteMaskState(COLOR_WRITE).createCompositeState(false);
        return RenderType.create("laser", DefaultVertexFormat.NEW_ENTITY, VertexFormat.Mode.QUADS, 256, true, false, state);
    });

    /** 激光束的附加混合 */
    public static final TransparencyStateShard LASER_BEAM_ADDITIVE = new TransparencyStateShard("laser_beam_additive", () -> {
        RenderSystem.enableBlend();
        RenderSystem.blendFuncSeparate(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE,
                GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ZERO);
    }, () -> {
        RenderSystem.disableBlend();
        RenderSystem.defaultBlendFunc();
    });

    /** 枪械激光瞄准器的光束 */
    public static final Function<ResourceLocation, RenderType> LASER_BEAM = Util.memoize((location) -> {
        TextureStateShard shard = new RenderStateShard.TextureStateShard(location, false, false);
        RenderType.CompositeState state = RenderType.CompositeState.builder()
                .setShaderState(RENDERTYPE_ENTITY_TRANSLUCENT_EMISSIVE_SHADER)
                .setTextureState(shard)
                .setLayeringState(VIEW_OFFSET_Z_LAYERING)
                .setTransparencyState(LASER_BEAM_ADDITIVE)
                .setOutputState(ITEM_ENTITY_TARGET)
                .setCullState(NO_CULL)
                .setLightmapState(LIGHTMAP)
                .setOverlayState(OVERLAY)
                .setWriteMaskState(COLOR_DEPTH_WRITE)
                .createCompositeState(false);
        return RenderType.create("laser_beam", DefaultVertexFormat.NEW_ENTITY, VertexFormat.Mode.QUADS, 256, true, true, state);
    });

    public static RenderType laserBeam(ResourceLocation location) {
        return LASER_BEAM.apply(location);
    }

    private static final ShaderStateShard SCOPE_RETICLE_SHADER = new ShaderStateShard(() -> {
        ShaderInstance unlit = GameRenderer.getPositionColorTexLightmapShader();
        return unlit != null && unlit.getVertexFormat() != DefaultVertexFormat.POSITION_TEX_COLOR
                ? GameRenderer.getRendertypeEntityTranslucentEmissiveShader() : unlit;
    });

    private static final Function<ResourceLocation, RenderType> SCOPE_RETICLE = Util.memoize(location ->
            scopeReticle(location, VertexFormat.Mode.QUADS));
    private static final Function<ResourceLocation, RenderType> SCOPE_RETICLE_MESH = Util.memoize(location ->
            scopeReticle(location, VertexFormat.Mode.TRIANGLES));

    /** Unlit reticles use the shader pack's matching emissive entity pipeline when it overrides shaders. */
    private static RenderType scopeReticle(ResourceLocation location, VertexFormat.Mode mode) {
        CompositeState state = CompositeState.builder()
                .setShaderState(SCOPE_RETICLE_SHADER)
                .setTextureState(new TextureStateShard(location, false, false))
                .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
                .setCullState(NO_CULL)
                .setLightmapState(NO_LIGHTMAP)
                .setOverlayState(NO_OVERLAY)
                .setWriteMaskState(COLOR_DEPTH_WRITE)
                .createCompositeState(false);
        // Keep the model's vertex format; this shader only reads Position, Color and UV0.
        return create("scope_reticle_" + mode, DefaultVertexFormat.NEW_ENTITY, mode, 256, false, true, state);
    }

    public static RenderType scopeReticle(ResourceLocation location) {
        return SCOPE_RETICLE.apply(location);
    }

    public static RenderType scopeReticleMesh(ResourceLocation location) {
        return SCOPE_RETICLE_MESH.apply(location);
    }

    private record SightReticleKey(ResourceLocation texture, VertexFormat.Mode mode, boolean illuminated) {
    }

    private static final Function<SightReticleKey, RenderType> SIGHT_RETICLE = Util.memoize(key ->
            create("sight_reticle_" + key.mode + "_" + key.illuminated,
                    DefaultVertexFormat.NEW_ENTITY, key.mode, 256, false, true,
                    CompositeState.builder()
                            .setShaderState(key.illuminated ? SCOPE_RETICLE_SHADER : RENDERTYPE_ENTITY_TRANSLUCENT_SHADER)
                            .setTextureState(new TextureStateShard(key.texture, false, false))
                            .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
                            .setCullState(NO_CULL)
                            .setLightmapState(key.illuminated ? NO_LIGHTMAP : LIGHTMAP)
                            .setOverlayState(key.illuminated ? NO_OVERLAY : OVERLAY)
                            .setDepthTestState(NO_DEPTH_TEST)
                            .setWriteMaskState(COLOR_WRITE)
                            .createCompositeState(false)));

    /** Caller disables depth testing; these materials never enable it or write reticle depth. */
    public static RenderType sightReticle(ResourceLocation texture, boolean mesh, boolean illuminated) {
        return SIGHT_RETICLE.apply(new SightReticleKey(texture,
                mesh ? VertexFormat.Mode.TRIANGLES : VertexFormat.Mode.QUADS, illuminated));
    }

    public static final Function<ResourceLocation, RenderType> ILLUMINATED = Util.memoize((location) -> {
        TextureStateShard shard = new RenderStateShard.TextureStateShard(location, false, false);
        RenderType.CompositeState state = RenderType.CompositeState.builder().setTextureState(shard)
                .setShaderState(RENDERTYPE_BEACON_BEAM_SHADER).setTransparencyState(RenderStateShard.GLINT_TRANSPARENCY)
                .setLightmapState(RenderStateShard.NO_LIGHTMAP).setCullState(NO_CULL).setOverlayState(NO_OVERLAY).setWriteMaskState(COLOR_WRITE).createCompositeState(false);
        return RenderType.create("illuminated", DefaultVertexFormat.NEW_ENTITY, VertexFormat.Mode.QUADS, 256, true, false, state);
    });

    // DickSheep的恩情还不完
    public static final TransparencyStateShard TEST_TRANSPARENCY = new TransparencyStateShard("test_transparency", () -> {
        RenderSystem.enableBlend();
        RenderSystem.blendFuncSeparate(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE, GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ONE);
    }, () -> {
        RenderSystem.disableBlend();
        RenderSystem.defaultBlendFunc();
    });

    // 支持半透明和自发光的多边形网格渲染类型，用于载具特效（如枪口火焰）
    public static final Function<ResourceLocation, RenderType> POLY_MESH_TRANSLUCENT_EMISSIVE = Util.memoize((location) -> {
        RenderType.CompositeState state = RenderType.CompositeState.builder()
                .setShaderState(RENDERTYPE_EYES_SHADER)
                .setTextureState(new RenderStateShard.TextureStateShard(location, false, false))
                .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
                .setCullState(NO_CULL)
                .setLightmapState(NO_LIGHTMAP)
                .setOverlayState(OVERLAY)
                .setWriteMaskState(COLOR_WRITE)
                .createCompositeState(false);
        return RenderType.create("poly_mesh_translucent_emissive", DefaultVertexFormat.NEW_ENTITY, VertexFormat.Mode.TRIANGLES, 256, false, true, state);
    });

    // 自发光多边形网格：与 net.minecraft.client.renderer.RenderType.eyes 同一套状态
    // （rendertype_eyes 着色器、加法混合、无光照、只写颜色），只是换成 TRIANGLES + NO_CULL，
    // 好和 polyMeshCutout 那一遍的剪影对齐（那一遍就是 NO_CULL）。
    // 枪械的自发光层（_e 贴图）就是靠它 + RenderType.eyes 把模型再画一遍，见 GunEmissiveTextures。
    public static final Function<ResourceLocation, RenderType> POLY_MESH_EYES = Util.memoize((location) -> {
        RenderType.CompositeState state = RenderType.CompositeState.builder()
                .setShaderState(RENDERTYPE_EYES_SHADER)
                .setTextureState(new RenderStateShard.TextureStateShard(location, false, false))
                .setTransparencyState(ADDITIVE_TRANSPARENCY)
                .setCullState(NO_CULL)
                .setLightmapState(NO_LIGHTMAP)
                .setOverlayState(NO_OVERLAY)
                .setWriteMaskState(COLOR_WRITE)
                .createCompositeState(false);
        return RenderType.create("poly_mesh_eyes", DefaultVertexFormat.NEW_ENTITY, VertexFormat.Mode.TRIANGLES, 256, false, true, state);
    });

    public static RenderType polyMeshEyes(ResourceLocation location) {
        return POLY_MESH_EYES.apply(location);
    }

    public static final Function<ResourceLocation, RenderType> MUZZLE_FLASH_TYPE = Util.memoize(location ->
            create("muzzle_flash", DefaultVertexFormat.NEW_ENTITY, VertexFormat.Mode.QUADS, 256, false, true,
                    CompositeState.builder()
                            .setShaderState(RENDERTYPE_EYES_SHADER)
                            .setTextureState(new TextureStateShard(location, false, false))
                            .setTransparencyState(TEST_TRANSPARENCY)
                            .setCullState(NO_CULL)
                            .setWriteMaskState(COLOR_WRITE)
                            .createCompositeState(false)));

    private static final TransparencyStateShard MUZZLE_SURFACE_BLEND = new TransparencyStateShard("muzzle_surface_blend", () -> {
        RenderSystem.enableBlend();
        RenderSystem.blendFuncSeparate(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE,
                GlStateManager.SourceFactor.ZERO, GlStateManager.DestFactor.ONE);
    }, () -> {
        RenderSystem.disableBlend();
        RenderSystem.defaultBlendFunc();
    });

    private record MuzzleSurface(ResourceLocation texture, VertexFormat.Mode mode) {
    }

    private static final Function<MuzzleSurface, RenderType> MUZZLE_SURFACE_LIGHT = Util.memoize(surface ->
            create("muzzle_surface_light", DefaultVertexFormat.NEW_ENTITY, surface.mode(), 256, false, false,
                    CompositeState.builder()
                            .setShaderState(RENDERTYPE_ENTITY_TRANSLUCENT_EMISSIVE_SHADER)
                            .setTextureState(new TextureStateShard(surface.texture(), false, false))
                            .setTransparencyState(MUZZLE_SURFACE_BLEND)
                            .setCullState(NO_CULL)
                            .setOverlayState(OVERLAY)
                            .setWriteMaskState(COLOR_WRITE)
                            .createCompositeState(false)));

    public static RenderType muzzleSurfaceLight(ResourceLocation texture, VertexFormat.Mode mode) {
        return MUZZLE_SURFACE_LIGHT.apply(new MuzzleSurface(texture, mode));
    }

    public static final Function<ResourceLocation, RenderType> TOW_CHAIN = Util.memoize(location ->
            towType(location, VertexFormat.Mode.TRIANGLE_STRIP));
    public static final Function<ResourceLocation, RenderType> TOW_RIBBON = Util.memoize(location ->
            towType(location, VertexFormat.Mode.QUADS));

    private static RenderType towType(ResourceLocation location, VertexFormat.Mode mode) {
        RenderType.CompositeState state = RenderType.CompositeState.builder()
                .setShaderState(new RenderStateShard.ShaderStateShard(GameRenderer::getPositionTexColorShader))
                .setTextureState(new RenderStateShard.TextureStateShard(location, false, false))
                .setCullState(RenderStateShard.NO_CULL)
                .setLightmapState(RenderStateShard.NO_LIGHTMAP)
                .setTransparencyState(RenderStateShard.NO_TRANSPARENCY)
                .setDepthTestState(RenderStateShard.LEQUAL_DEPTH_TEST)
                .createCompositeState(false);
        return RenderType.create("tow_chain", DefaultVertexFormat.POSITION_TEX_COLOR,
                mode, 4096, false, mode == VertexFormat.Mode.TRIANGLE_STRIP, state);
    }

    public static final RenderType VEHICLE_MASS_MARKERS = create("vehicle_mass_markers",
            DefaultVertexFormat.POSITION_COLOR_NORMAL, VertexFormat.Mode.LINES, 4096, false, false,
            CompositeState.builder()
                    .setShaderState(RENDERTYPE_LINES_SHADER)
                    .setLineState(new LineStateShard(OptionalDouble.of(2.5)))
                    .setCullState(NO_CULL)
                    .setDepthTestState(NO_DEPTH_TEST)
                    .setWriteMaskState(COLOR_WRITE)
                    .createCompositeState(false));

    public static final RenderType CONTAINER_OUTLINE = create("container_outline",
            DefaultVertexFormat.POSITION_COLOR_NORMAL, VertexFormat.Mode.LINES, 1536, false, false,
            CompositeState.builder()
                    .setShaderState(RENDERTYPE_LINES_SHADER)
                    .setLineState(new LineStateShard(OptionalDouble.of(7.0)))
                    .setCullState(NO_CULL)
                    .setWriteMaskState(COLOR_WRITE)
                    .createCompositeState(false));

    public static final RenderType BLOCK_OVERLAY = create("block_overlay",
            DefaultVertexFormat.POSITION_COLOR, VertexFormat.Mode.QUADS, 256, false, false,
            CompositeState.builder()
                    .setShaderState(ShaderStateShard.POSITION_COLOR_SHADER)
                    .setLayeringState(NO_LAYERING)
                    .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
                    .setTextureState(NO_TEXTURE)
                    .setDepthTestState(LEQUAL_DEPTH_TEST)
                    .setCullState(NO_CULL)
                    .setLightmapState(NO_LIGHTMAP)
                    .setWriteMaskState(COLOR_WRITE)
                    .createCompositeState(false));
}
