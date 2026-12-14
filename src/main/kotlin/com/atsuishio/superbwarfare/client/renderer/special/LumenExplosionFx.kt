package com.atsuishio.superbwarfare.client.renderer.special

import com.atsuishio.superbwarfare.Mod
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
import com.mojang.logging.LogUtils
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
    private const val FRAME_BYTES = 128 + MAX_BURSTS * 32
    private const val BLOCK = "BlastFrame"
    private val logger = LogUtils.getLogger()
    private class Burst(val pos: Vec3, val tick: Double, val seed: Float, val scale: Float, val compact: Boolean) {
        val lifetime = if (compact) 44.0 else 50.0
    }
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
        if (queue.size == MAX_BURSTS) queue.removeFirst()
        val random = ThreadLocalRandom.current()
        queue.addLast(Burst(pos, level.gameTime.toDouble() + mc.frameTime,
            random.nextInt(1, 1001).toFloat(), (0.92f + random.nextFloat() * 0.16f) * (if (compact) 0.78f else 1f), compact))
    }

    fun prepare(camera: Vec3, view: Matrix4f, projection: Matrix4f): Int {
        val mc = Minecraft.getInstance()
        val level = mc.level
        visible.clear()
        if (level !== world) {
            world = level
            queue.clear()
        }
        if (level == null || queue.isEmpty()) return 0
        val now = level.gameTime.toDouble() + mc.frameTime
        queue.removeAll { now - it.tick >= it.lifetime }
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
        frame.position(128)
        for (burst in visible) {
            val p = burst.pos.subtract(camera)
            frame.putFloat(p.x.toFloat()).putFloat(p.y.toFloat()).putFloat(p.z.toFloat())
                .putFloat(((now - burst.tick).coerceAtLeast(0.0) / burst.lifetime * 2.5).toFloat())
                .putFloat(burst.seed).putFloat(burst.scale).putFloat(if (burst.compact) 1f else 0f).putFloat(0f)
        }
        frame.flip()
        return visible.size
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
            renderer!!.draw(count)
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
