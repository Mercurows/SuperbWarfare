package com.atsuishio.superbwarfare.client.lighting

import com.atsuishio.superbwarfare.client.renderer.scope.ScopeThermalRenderer
import com.atsuishio.superbwarfare.client.renderer.special.LumenExplosionFx
import com.atsuishio.superbwarfare.compat.shader.ShaderCompat
import com.atsuishio.superbwarfare.config.client.DisplayConfig
import com.mojang.blaze3d.pipeline.RenderTarget
import com.mojang.blaze3d.pipeline.TextureTarget
import com.mojang.blaze3d.platform.GlStateManager
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.logging.LogUtils
import net.minecraft.Util
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import net.neoforged.api.distmarker.Dist
import net.neoforged.api.distmarker.OnlyIn
import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.lwjgl.BufferUtils
import org.lwjgl.opengl.*
import kotlin.math.exp

/** Feed world effects to the same frame as the LumenFX particle engine. */
@OnlyIn(Dist.CLIENT)
object GunMuzzleLightRenderer {

    private const val FLASHLIGHT_BEAM_LENGTH = 2.0

    private class FlashlightVisibility(var value: Float, var updatedAt: Long)

    private val logger = LogUtils.getLogger()
    private val flashlightVisibility = mutableMapOf<String, FlashlightVisibility>()
    private var inverseWorldPose: Matrix4f? = null
    private var rendered = false
    @JvmStatic
    var renderFrameId: Long = 0L
        private set

    @JvmStatic
    fun beginFrame() {
        renderFrameId++
        rendered = false
        pendingHand = null
        inverseWorldPose = null
        FlashlightHandler.beginFrame()
    }

    @JvmStatic
    fun captureWorld(worldPose: Matrix4f) {
        if (ShaderCompat.isRenderingShadowPass()) return
        inverseWorldPose = Matrix4f(worldPose).invert()
    }

    @JvmStatic
    fun worldPoseInverse(): Matrix4f? = inverseWorldPose

    @JvmStatic
    fun prepare(view: Matrix4fc, projection: Matrix4fc, shaderPack: Boolean) {
        if (rendered) return
        rendered = true
        val mc = Minecraft.getInstance()
        val main = mc.mainRenderTarget
        val camera = mc.gameRenderer.mainCamera.position
        val now = Util.getMillis()
        flashlightVisibility.values.removeIf { now - it.updatedAt > 250L }
        val worldView = Matrix4f(view)
        val state = if (shaderPack) ShaderCompat.getPostProcessWorldState() else null
        val worldProjection = state?.first ?: Matrix4f(projection)
        // Explosion sprites still render when dynamic lighting is disabled.
        LumenExplosionFx.prepare(worldView, worldProjection)
        if (!DisplayConfig.ENABLE_FIRE_FLASH_LIGHT.get() || ScopeThermalRenderer.isFullScreenActive() ||
            main.width <= 0 || main.height <= 0 || (shaderPack && (state == null || !GL11.glIsTexture(state.second)))) {
            LumenFxLightBackend.submit(emptyList(), worldView, worldProjection, shaderPack)
            return
        }
        val draws = DynamicLightCollector.collect(camera, worldView, worldProjection, main.width, main.height)
        val showFlashlightGlare = !DisplayConfig.ANTI_FLASH_MODE.get()
        var totalShadowBoxes = 0
        for (draw in draws) {
            if (draw.light.shadowThickness > 0f && totalShadowBoxes < MAX_TOTAL_SHADOW_BOXES) {
                val rows = VehicleShadowBoxes.collect(draw.light)
                if (rows != null) {
                    val count = rows.size / VehicleShadowBoxes.FLOATS_PER_BOX
                    if (totalShadowBoxes + count <= MAX_TOTAL_SHADOW_BOXES) {
                        draw.vehicleRows = rows
                        totalShadowBoxes += count
                    }
                }
            }
        }
        val effects = mutableMapOf<LightDraw, Pair<Float, Float>>()
        for (draw in draws) {
            val light = draw.light
            val emitter = light.flashlight ?: continue
            if (!emitter.showEffects) continue
            val point = draw.point
            val beamEnd = light.position.add(light.direction.scale(minOf(FLASHLIGHT_BEAM_LENGTH, light.radius.toDouble())))
            val beamHit = clipFlashlight(light, beamEnd)
            val beamLength = light.position.distanceTo(beamHit.location).toFloat()
            val glareVisibility = if (showFlashlightGlare) {
                val checkLens = if (emitter.vehicleLamp) point.dot(light.direction) < 0.0
                    else point.lengthSqr() < light.radius * light.radius
                val lensVisible = checkLens && clipFlashlight(light, camera).type == HitResult.Type.MISS
                smoothFlashlightVisibility(emitter.key, lensVisible, now)
            } else 0f
            effects[draw] = beamLength to glareVisibility
        }
        val hand = pendingHand.takeIf { shaderPack }
        val all = if (hand == null) draws else draws + LightDraw(hand.light, hand.light.position,
            intArrayOf(0, 0, main.width, main.height), hand.light.strength, firstPerson = true)
        LumenFxLightBackend.submit(all, worldView, worldProjection, shaderPack, effects,
            hand?.projection, hand?.view, state?.second ?: 0)
    }

    // Without Iris the hand is rendered after world depth has been cleared. Only this
    // model-local pass needs its own before/after snapshots; it never submits world lights.
    private const val MAX_TOTAL_SHADOW_BOXES = 192
    private val viewport = BufferUtils.createIntBuffer(4)
    private val savedViewport = BufferUtils.createIntBuffer(4)
    private val savedScissorBox = BufferUtils.createIntBuffer(4)
    private val savedColorMask = BufferUtils.createByteBuffer(4)
    private val savedTextures = IntArray(4)
    private val savedSamplers = IntArray(4)

    private fun isMainTarget(main: RenderTarget): Boolean {
        val drawFbo = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING)
        GL11.glGetIntegerv(GL11.GL_VIEWPORT, viewport)
        // Require the completed main scene, including when another renderer uses a same-size target.
        if (drawFbo != main.frameBufferId || viewport[0] != 0 || viewport[1] != 0 ||
            viewport[2] != main.width || viewport[3] != main.height
        ) return false
        return true
    }

    private inline fun withLightState(drawPass: () -> Unit) {
        val program = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM)
        val drawFbo = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING)
        val readFbo = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING)
        GL11.glGetIntegerv(GL11.GL_VIEWPORT, savedViewport)
        val vp0 = savedViewport[0]; val vp1 = savedViewport[1]; val vp2 = savedViewport[2]; val vp3 = savedViewport[3]
        val depthTest = GL11.glIsEnabled(GL11.GL_DEPTH_TEST)
        val depthWrite = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK)
        val blend = GL11.glIsEnabled(GL11.GL_BLEND)
        val cull = GL11.glIsEnabled(GL11.GL_CULL_FACE)
        val stencil = GL11.glIsEnabled(GL11.GL_STENCIL_TEST)
        val scissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST)
        if (scissor) {
            GL11.glGetIntegerv(GL11.GL_SCISSOR_BOX, savedScissorBox)
        }
        val sc0 = savedScissorBox[0]; val sc1 = savedScissorBox[1]; val sc2 = savedScissorBox[2]; val sc3 = savedScissorBox[3]
        GL11.glGetBooleanv(GL11.GL_COLOR_WRITEMASK, savedColorMask)
        val cm0 = savedColorMask[0].toInt() != 0
        val cm1 = savedColorMask[1].toInt() != 0
        val cm2 = savedColorMask[2].toInt() != 0
        val cm3 = savedColorMask[3].toInt() != 0
        val blendSrc = GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB)
        val blendDst = GL11.glGetInteger(GL14.GL_BLEND_DST_RGB)
        val blendSrcAlpha = GL11.glGetInteger(GL14.GL_BLEND_SRC_ALPHA)
        val blendDstAlpha = GL11.glGetInteger(GL14.GL_BLEND_DST_ALPHA)
        val blendEquationRgb = GL11.glGetInteger(GL20.GL_BLEND_EQUATION_RGB)
        val blendEquationAlpha = GL11.glGetInteger(GL20.GL_BLEND_EQUATION_ALPHA)
        val activeTexture = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE)
        for (unit in savedTextures.indices) {
            RenderSystem.activeTexture(GL13.GL_TEXTURE0 + unit)
            savedTextures[unit] = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D)
            savedSamplers[unit] = GL30.glGetIntegeri(GL33.GL_SAMPLER_BINDING, unit)
        }
        try {
            RenderSystem.activeTexture(GL13.GL_TEXTURE0)
            if (scissor) RenderSystem.disableScissor()
            if (stencil) GL11.glDisable(GL11.GL_STENCIL_TEST)
            RenderSystem.colorMask(true, true, true, true)
            for (unit in savedSamplers.indices) {
                if (savedSamplers[unit] != 0) GL33.glBindSampler(unit, 0)
            }
            drawPass()
        } finally {
            GlStateManager._glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, drawFbo)
            GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, readFbo)
            RenderSystem.viewport(vp0, vp1, vp2, vp3)
            RenderSystem.colorMask(cm0, cm1, cm2, cm3)
            RenderSystem.depthMask(depthWrite)
            if (depthTest) RenderSystem.enableDepthTest() else RenderSystem.disableDepthTest()
            if (cull) RenderSystem.enableCull() else RenderSystem.disableCull()
            if (stencil) GL11.glEnable(GL11.GL_STENCIL_TEST) else GL11.glDisable(GL11.GL_STENCIL_TEST)
            if (scissor) RenderSystem.enableScissor(sc0, sc1, sc2, sc3)
            else RenderSystem.disableScissor()
            GL20.glBlendEquationSeparate(blendEquationRgb, blendEquationAlpha)
            // Restore both the Blaze3D cache and the state set directly for the draw.
            RenderSystem.blendFuncSeparate(blendSrc, blendDst, blendSrcAlpha, blendDstAlpha)
            GL14.glBlendFuncSeparate(blendSrc, blendDst, blendSrcAlpha, blendDstAlpha)
            if (blend) {
                RenderSystem.enableBlend()
                GL11.glEnable(GL11.GL_BLEND)
            } else {
                RenderSystem.disableBlend()
                GL11.glDisable(GL11.GL_BLEND)
            }
            for (unit in savedTextures.indices) {
                RenderSystem.activeTexture(GL13.GL_TEXTURE0 + unit)
                GlStateManager._bindTexture(savedTextures[unit])
                GL33.glBindSampler(unit, savedSamplers[unit])
            }
            RenderSystem.activeTexture(activeTexture)
            GlStateManager._glUseProgram(program)
        }
    }

    // Iris batches hands in its own framebuffer. Only retain matrices and light data, never pack textures.
    private class ModelPass(val light: GunMuzzleLightHandler.Light, val view: Matrix4f, val projection: Matrix4f)

    private var pendingHand: ModelPass? = null
    private var beforeModel: TextureTarget? = null
    private var modelFailed = false

    internal fun beginModel(source: MultiBufferSource, light: GunMuzzleLightHandler.Light): (() -> Unit)? {
        if (modelFailed || !GL.getCapabilities().OpenGL33) return null
        // The muzzle is already centered in view space. Both hand paths must project it directly.
        val pass = ModelPass(light, Matrix4f(), Matrix4f(RenderSystem.getProjectionMatrix()))
        if (ShaderCompat.isShaderPackActive()) {
            // Do not flush Iris's wrapped buffers or draw into its G-buffer. Keep one submission per frame.
            return { if (!rendered) pendingHand = pass }
        }
        val main = Minecraft.getInstance().mainRenderTarget
        if (source !is MultiBufferSource.BufferSource || main.depthTextureId <= 0 || !isMainTarget(main)) return null
        fun flush() {
            if (!ShaderCompat.endBatch(source)) source.endBatch()
        }
        flush()
        val width = main.width
        val height = main.height
        if (!captureModelDepth(main)) return null
        return finish@{
            flush()
            val before = beforeModel ?: return@finish
            if (!isMainTarget(main) || main.width != width || main.height != height ||
                main.isStencilEnabled != before.isStencilEnabled) return@finish
            runModelPass {
                LumenFxLightBackend.drawModel(pass.light, pass.view, pass.projection, before.depthTextureId)
            }
        }
    }

    private fun captureModelDepth(main: RenderTarget): Boolean {
        val target = beforeModel
        // Allocation and scissored draws require full state protection. A plain depth blit only
        // changes the read/draw FBOs; restore the actual bindings left by the preceding batch.
        if (target == null || target.width != main.width || target.height != main.height ||
            target.isStencilEnabled != main.isStencilEnabled || GL11.glIsEnabled(GL11.GL_SCISSOR_TEST)) {
            return runModelPass {
                val copy = matchingTarget(main, target)
                beforeModel = copy
                copy.copyDepthFrom(main)
                true
            }
        }
        return submitModel {
            val read = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING)
            val draw = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING)
            try {
                target.copyDepthFrom(main)
                true
            } finally {
                GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, read)
                GlStateManager._glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, draw)
            }
        }
    }

    private inline fun runModelPass(pass: () -> Boolean): Boolean = submitModel {
        var drawn = false
        withLightState { drawn = pass() }
        drawn
    }

    private inline fun submitModel(pass: () -> Boolean): Boolean {
        try {
            if (pass()) return true
        } catch (error: LinkageError) {
            logger.warn("First-person LumenFX unavailable", error)
        } catch (error: Exception) {
            logger.warn("First-person LumenFX failed", error)
        }
        modelFailed = true
        return false
    }

    private fun matchingTarget(main: RenderTarget, previous: TextureTarget?): TextureTarget {
        var copy = previous
        if (copy == null || copy.width != main.width || copy.height != main.height ||
            copy.isStencilEnabled != main.isStencilEnabled) {
            copy?.destroyBuffers()
            copy = TextureTarget(main.width, main.height, true, Minecraft.ON_OSX)
            if (main.isStencilEnabled) copy.enableStencil()
        }
        return copy
    }

    private fun smoothFlashlightVisibility(key: String, visible: Boolean, now: Long): Float {
        val target = if (visible) 1f else 0f
        val state = flashlightVisibility.getOrPut(key) { FlashlightVisibility(target, now) }
        // 方块边缘会使 raycast 在命中和未命中之间跳变，让可见度在几帧内过渡。
        val elapsed = (now - state.updatedAt).coerceAtLeast(0L)
        val fraction = (1.0 - exp(-elapsed / 45.0)).toFloat()
        state.value += (target - state.value) * fraction
        state.updatedAt = now
        return state.value
    }

    @JvmStatic
    internal fun clipFlashlight(light: GunMuzzleLightHandler.Light, end: Vec3): HitResult =
        light.holder.level().clip(
            ClipContext(light.position, end, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, light.holder)
        )

    @JvmStatic
    fun close() {
        LumenExplosionFx.clear()
        LumenFxLightBackend.reset()
        flashlightVisibility.clear()
        modelFailed = false
        pendingHand = null
        beforeModel?.destroyBuffers()
        beforeModel = null
    }
}
