package com.atsuishio.superbwarfare.client.renderer.special

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.client.lighting.GunMuzzleLightHandler
import com.atsuishio.superbwarfare.tools.ParticleTool.ParticleType
import kotlin.math.exp
import com.kltyton.lumenfx.gpu.LumenGpu
import com.kltyton.lumenfx.gpu.LumenGpuBootstrap
import com.kltyton.lumenfx.gpu.LumenRenderPassDescriptor
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer
import com.kltyton.lumenfx.gpu.gl.DirectGlCompiledPipeline
import com.kltyton.lumenfx.gpu.gl.DirectGlDevice
import com.kltyton.lumenfx.gpu.gl.DirectGlRenderTarget
import com.kltyton.lumenfx.gpu.pipeline.LumenBindGroupLayout
import com.kltyton.lumenfx.gpu.pipeline.LumenBlendFunction
import com.kltyton.lumenfx.gpu.pipeline.LumenColorTargetState
import com.kltyton.lumenfx.gpu.pipeline.LumenPrimitiveTopology
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline
import com.kltyton.lumenfx.gpu.pipeline.LumenUniformType
import com.kltyton.lumenfx.gpu.texture.LumenFilterMode
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat
import com.atsuishio.superbwarfare.mixins.LightTextureAccessor
import com.mojang.blaze3d.platform.NativeImage
import com.mojang.logging.LogUtils
import net.minecraft.core.BlockPos
import net.minecraft.world.level.LightLayer
import net.minecraft.Util
import net.minecraft.client.Minecraft
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.api.distmarker.OnlyIn
import org.joml.FrustumIntersection
import org.joml.Matrix4f
import org.lwjgl.BufferUtils
import org.lwjgl.opengl.GL11
import org.lwjgl.opengl.GL30
import java.util.Optional
import java.util.concurrent.ThreadLocalRandom

/** LARGE and HUGE share one depth-sorted batch and one animation atlas. */
@OnlyIn(Dist.CLIENT)
internal object LumenExplosionFx {
    private const val MAX_BURSTS = 32
    private const val INSTANCES = 176 // Match instancesPerBurst in lumen_explosion.vsh
    private const val FRAME_BYTES = 128 + MAX_BURSTS * 64
    private const val BLOCK = "BlastFrame"
    private val logger = LogUtils.getLogger()
    private class Burst(val pos: Vec3, val tick: Double, val seed: Float, val scale: Float, val compact: Boolean) {
        val lifetime = if (compact) 44.0 else 50.0
        val key = BlockPos.containing(pos)
        val radius = if (compact) ParticleType.LARGE.baseFlashRadius * 3.2f * scale / 0.78f
            else ParticleType.HUGE.baseFlashRadius * 3.2f * scale
        var age = 0f
        var heat = 0f

        fun advance(now: Double) {
            age = ((now - tick).coerceAtLeast(0.0) / lifetime * 2.5).toFloat()
            // End illumination at the main flame's ember transition, not when the fire pockets disappear.
            val t = age * 1.1f
            fun fade(start: Float, end: Float): Float {
                val x = ((t - start) / (end - start)).coerceIn(0f, 1f)
                return 1f - x * x * (3f - 2f * x)
            }
            heat = 0.32f * fade(0f, 0.23f) + 0.68f * fade(0.44f, 0.98f)
        }
    }

    // Evaluated before frustum culling: an off-screen fireball can illuminate visible terrain.
    val fireLights = linkedMapOf<BlockPos, GunMuzzleLightHandler.Light>()
    private val queue = ArrayDeque<Burst>(MAX_BURSTS)
    private val visible = ArrayList<Burst>(MAX_BURSTS)
    private val frame = BufferUtils.createByteBuffer(FRAME_BYTES)
    private var world: Level? = null
    private var renderer: Renderer? = null
    private var retryAt = 0L
    private var retryDelay = 100L

    fun enqueue(level: Level, pos: Vec3, compact: Boolean) {
        val mc = Minecraft.getInstance()
        if (level !== mc.level) return
        if (world !== level) {
            queue.clear()
            world = level
        }
        // MAX_BURSTS is the UBO capacity per draw, not a limit on active explosions.
        val random = ThreadLocalRandom.current()
        queue.addLast(Burst(pos, level.gameTime.toDouble() + mc.frameTime,
            random.nextInt(1, 1001).toFloat(), (0.92f + random.nextFloat() * 0.16f) * (if (compact) 0.78f else 1f), compact))
    }

    fun prepare(camera: Vec3, view: Matrix4f, projection: Matrix4f): Int {
        val mc = Minecraft.getInstance()
        val level = mc.level
        visible.clear()
        fireLights.clear()
        if (level !== world) {
            world = level
            queue.clear()
        }
        if (level == null || queue.isEmpty()) return 0
        val now = level.gameTime.toDouble() + mc.frameTime
        queue.removeAll { now - it.tick >= it.lifetime }
        val player = if (com.atsuishio.superbwarfare.config.client.DisplayConfig.ENABLE_FIRE_FLASH_LIGHT.get()) mc.player else null
        for (burst in queue) {
            burst.advance(now)
            val heat = burst.heat
            if (player == null || heat < 0.002f) continue
            val t = burst.age * 1.1
            val rise = 2.6 * (1.0 - exp(-8.5 * t)) + 3.25 * t
            val position = burst.pos.add(0.0, 0.55 + rise * 0.65 * burst.scale, 0.0)
            val strength = heat * 1.45f
            if ((fireLights[burst.key]?.strength ?: 0f) >= strength) continue
            fireLights[burst.key] = GunMuzzleLightHandler.Light(
                player, burst.tick, burst.lifetime, strength, burst.radius * (0.7f + 0.3f * heat),
                position, Vec3.ZERO, color = Vec3(1.0, 0.32 + 0.5 * heat, 0.07 + 0.48 * heat * heat),
                steady = true, shadowThickness = 0.9f, muzzleFlash = true, sourceKey = burst.key
            )
        }
        if (queue.isEmpty() || Util.getMillis() < retryAt) return 0
        val frustum = FrustumIntersection(Matrix4f(projection).mul(view))
        for (burst in queue) {
            val p = burst.pos.subtract(camera)
            if (frustum.testSphere(p.x.toFloat(), p.y.toFloat(), p.z.toFloat(), 32f * burst.scale)) visible.add(burst)
        }
        if (visible.isEmpty()) return 0
        visible.sortByDescending { it.pos.distanceToSqr(camera) }
        frame.clear()
        projection.get(0, frame)
        view.get(64, frame)
        return visible.size
    }

    private fun prepareBatch(level: Level, camera: Vec3, pixels: NativeImage, start: Int, end: Int) {
        // Keep the projection/view header prepared once for the entire sorted list.
        frame.clear()
        frame.position(128)
        for (i in start until end) {
            val burst = visible[i]
            val p = burst.pos.subtract(camera)
            frame.putFloat(p.x.toFloat()).putFloat(p.y.toFloat()).putFloat(p.z.toFloat())
                .putFloat(burst.age)
                .putFloat(burst.seed).putFloat(burst.scale).putFloat(if (burst.compact) 1f else 0f).putFloat(burst.heat)
            // Sample above the impact surface and in the rising crown, not at the camera.
            putLight(level, pixels, BlockPos.containing(burst.pos.x, burst.pos.y + 1, burst.pos.z))
            putLight(level, pixels, BlockPos.containing(burst.pos.x, burst.pos.y + 8 * burst.scale, burst.pos.z))
        }
        frame.flip()
    }

    // The CPU lightmap already includes day cycle, weather, gamma and night vision. No GPU readback.
    private fun putLight(level: Level, pixels: NativeImage, pos: BlockPos) {
        val color = pixels.getPixelRGBA(level.getBrightness(LightLayer.BLOCK, pos), level.getBrightness(LightLayer.SKY, pos))
        frame.putFloat((color and 255) / 255f).putFloat(((color ushr 8) and 255) / 255f)
            .putFloat(((color ushr 16) and 255) / 255f).putFloat(0f)
    }

    /** Called only inside the world renderer's saved GL state scope. */
    fun draw(count: Int) {
        val main = Minecraft.getInstance().mainRenderTarget
        if (!GL11.glIsTexture(main.colorTextureId) || !GL11.glIsTexture(main.depthTextureId)) return
        try {
            val device = checkNotNull(LumenGpuBootstrap.directBackend()).directDevice()
            if (renderer?.device !== device) {
                releaseRenderer()
                renderer = Renderer(device)
            }
            val mc = Minecraft.getInstance()
            val level = mc.level ?: return
            val camera = mc.gameRenderer.mainCamera.position
            val pixels = (mc.gameRenderer.lightTexture() as LightTextureAccessor).`sbw$getLightPixels`()
            for (start in 0 until count step MAX_BURSTS) {
                val end = minOf(start + MAX_BURSTS, count)
                prepareBatch(level, camera, pixels, start, end)
                renderer!!.draw(end - start)
            }
            retryDelay = 100L
            retryAt = 0L
        } catch (error: Throwable) {
            if (error !is Exception && error !is LinkageError) throw error
            releaseRenderer()
            retryAt = Util.getMillis() + retryDelay
            logger.warn("LumenFX LARGE/HUGE draw failed ({}x{}, FBO {}, color {}, depth {}); retry in {} ms",
                main.width, main.height, main.frameBufferId, main.colorTextureId, main.depthTextureId, retryDelay, error)
            retryDelay = (retryDelay * 2).coerceAtMost(5000L)
        }
    }

    fun clear() {
        queue.clear()
        visible.clear()
        fireLights.clear()
        world = null
        retryAt = 0L
        retryDelay = 100L
        releaseRenderer()
    }

    private fun releaseRenderer() {
        val old = renderer ?: return
        renderer = null
        try {
            old.close()
        } catch (error: Throwable) {
            if (error !is Exception && error !is LinkageError) throw error
            logger.warn("Could not release LumenFX LARGE/HUGE renderer", error)
        }
    }

    private class Renderer(val device: DirectGlDevice) {
        private val atlas = Mod.loc("textures/effects/lumen_explosion.png")
        private val shader = Mod.loc("effects/lumen_explosion")
        private var colorFbo = 0
        private var atlasId = -1
        private var atlasSize = 0
        private val polygon = BufferUtils.createIntBuffer(2)
        private val pipeline = LumenRenderPipeline.builder()
            .withLocation(Mod.loc("pipeline/lumen_explosion"))
            .withVertexShader(shader).withFragmentShader(shader)
            .withBindGroupLayout(LumenBindGroupLayout.builder()
                .withUniform(BLOCK, LumenUniformType.UNIFORM_BUFFER)
                .withSampler("BlastAtlas").withSampler("SceneDepth").build())
            .withColorTargetState(0, LumenColorTargetState(
                Optional.of(LumenBlendFunction.TRANSLUCENT_PREMULTIPLIED_ALPHA),
                LumenGpuFormat.RGBA8_UNORM, LumenColorTargetState.WRITE_COLOR))
            .withDepthStencilState(Optional.empty()).withCull(false)
            .withPrimitiveTopology(LumenPrimitiveTopology.TRIANGLES).build()
        private val buffer = device.createBuffer({ "SW LARGE/HUGE bursts" },
            LumenGpuBuffer.USAGE_UNIFORM or LumenGpuBuffer.USAGE_COPY_DST or LumenGpuBuffer.USAGE_MAP_WRITE,
            FRAME_BYTES.toLong())

        fun draw(count: Int) {
            polygon.put(1, GL11.GL_FILL)
            GL11.glGetIntegerv(GL11.GL_POLYGON_MODE, polygon)
            if (polygon[0] != GL11.GL_FILL || polygon[1] != GL11.GL_FILL) return
            val compiled = device.precompilePipeline(pipeline) as DirectGlCompiledPipeline
            check(compiled.isValid && compiled.uboSlot(BLOCK) != null && compiled.samplerUnit("BlastAtlas") != null &&
                compiled.samplerUnit("SceneDepth") != null) { "Invalid LARGE/HUGE explosion shader or bindings" }
            val mc = Minecraft.getInstance()
            val main = mc.mainRenderTarget
            // Resizing can recycle a GL texture name while a cached, complete FBO still
            // references the deleted storage. Reattach every draw, even for the same ID.
            if (colorFbo == 0) colorFbo = GL30.glGenFramebuffers()
            check(colorFbo != 0)
            val previous = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING)
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, colorFbo)
            try {
                GL30.glFramebufferTexture2D(GL30.GL_DRAW_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0,
                    GL11.GL_TEXTURE_2D, main.colorTextureId, 0)
                val status = GL30.glCheckFramebufferStatus(GL30.GL_DRAW_FRAMEBUFFER)
                check(status == GL30.GL_FRAMEBUFFER_COMPLETE) { "Incomplete blast framebuffer: $status" }
            } finally {
                GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, previous)
            }
            val color = DirectGlRenderTarget.wrapExternal("SW blast color", main.width, main.height,
                main.colorTextureId, 0, colorFbo).colorTextureView
            val depth = DirectGlRenderTarget.wrapExternal("SW blast depth", main.width, main.height,
                0, main.depthTextureId).depthTextureView
            val id = mc.textureManager.getTexture(atlas).id
            if (atlasId != id) {
                val bound = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D)
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, id)
                try {
                    atlasSize = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH)
                    check(atlasSize > 0 && atlasSize % 8 == 0 && atlasSize ==
                        GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_HEIGHT))
                    atlasId = id
                } finally {
                    GL11.glBindTexture(GL11.GL_TEXTURE_2D, bound)
                }
            }
            val texture = DirectGlRenderTarget.wrapExternal("SW blast atlas", atlasSize, atlasSize,
                id, 0).colorTextureView
            val encoder = device.createCommandEncoder()
            encoder.writeToBuffer(buffer.slice(0L, frame.remaining().toLong()), frame)
            val samplers = LumenGpu.getSamplerCache()
            val descriptor = LumenRenderPassDescriptor.create { "SW LARGE/HUGE explosions" }.withColorAttachment(color)
            encoder.createRenderPass(descriptor).use { pass ->
                pass.setPipeline(pipeline)
                pass.setUniform(BLOCK, buffer)
                pass.bindTexture("BlastAtlas", texture, samplers.getClampToEdge(LumenFilterMode.LINEAR))
                pass.bindTexture("SceneDepth", depth, samplers.getClampToEdge(LumenFilterMode.NEAREST))
                pass.draw(6, INSTANCES * count, 0, 0)
            }
        }

        fun close() {
            if (colorFbo != 0) GL30.glDeleteFramebuffers(colorFbo)
            try {
                buffer.close()
            } finally {
                device.releasePipeline(pipeline)
            }
        }
    }
}
