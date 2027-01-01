package com.atsuishio.superbwarfare.client.lighting

import com.atsuishio.superbwarfare.Mod
import com.kltyton.lumenfx.api.client.EffectHandle
import com.kltyton.lumenfx.api.client.VfxEffects
import com.kltyton.lumenfx.client.VfxEngine
import com.kltyton.lumenfx.client.render.EffectFrame
import com.kltyton.lumenfx.client.render.EffectMeshBuilder
import com.kltyton.lumenfx.client.render.hdr.WorldHdrCapture
import com.kltyton.lumenfx.client.simulation.EmitterInstance
import com.kltyton.lumenfx.gpu.LumenGpuBootstrap
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.renderer.texture.AbstractTexture
import net.minecraft.server.packs.resources.ResourceManager
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import org.joml.Quaternionf
import org.lwjgl.BufferUtils
import org.lwjgl.opengl.GL11
import org.lwjgl.opengl.GL15
import org.lwjgl.opengl.GL21
import org.lwjgl.opengl.GL30
import java.nio.FloatBuffer

/** One camera-facing JSON sprite for the entire light list. LumenFX owns depth copies and drawing. */
internal object LumenFxLightBackend {
    private val effectId = Mod.loc("lighting/dynamic_light")
    // EffectResources checks file existence. Keep these plain PNGs without Lumen texture
    // metadata so the material resolves our live TextureManager registrations at draw time.
    private val dataId = Mod.loc("textures/dynamic_lights/data.png")
    private val depthId = Mod.loc("textures/dynamic_lights/world_depth.png")
    private val colorId = Mod.loc("textures/dynamic_lights/surface.png")
    // RGBA32F texels: header, two sets of matrices, 65 lights (including the hand), 192 OBBs.
    private const val MAX_LIGHTS = 65
    private const val BOX_OFFSET = 33 + MAX_LIGHTS * 7
    private const val MAX_BOXES = 192
    private const val GRID_OFFSET = BOX_OFFSET + MAX_BOXES * 3
    private const val WIDTH = GRID_OFFSET + BlockShadowGrid.CAPACITY
    private val grids = BlockShadowGrid()
    private val data = BufferUtils.createFloatBuffer(WIDTH * 4)
    private val inverse = Matrix4f()
    private val worldProjection = Matrix4f()
    private var level: ClientLevel? = null
    private var handle: EffectHandle? = null
    private var texture: FrameTexture? = null
    private var world: DepthAlias? = null
    private var surface: SurfaceTexture? = null

    // Capture the actual opaque scene, not the intermediate HDR particle layer.
    private class SurfaceTexture : AbstractTexture() {
        private var width = 0
        private var height = 0
        override fun load(manager: ResourceManager) { width = 0 }
        fun capture(main: com.mojang.blaze3d.pipeline.RenderTarget) {
            val read = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING)
            val previous = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D)
            try {
                GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, main.frameBufferId)
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, getId())
                if (width != main.width || height != main.height) {
                    GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST)
                    GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST)
                    GL11.glCopyTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, 0, 0, main.width, main.height, 0)
                    width = main.width
                    height = main.height
                } else {
                    GL11.glCopyTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, 0, 0, 0, width, height)
                }
            } finally {
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, previous)
                GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, read)
            }
        }
    }

    private class FrameTexture : AbstractTexture() {
        private var allocated = false
        override fun load(manager: ResourceManager) { allocated = false }
        fun upload() {
            val previous = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D)
            // Atlas uploads can leave a sub-rectangle selected. Even a single RGBA32F row
            // would then read past our direct buffer, or use its address as a PBO offset.
            val unpackBuffer = GL11.glGetInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING)
            val rowLength = GL11.glGetInteger(GL11.GL_UNPACK_ROW_LENGTH)
            val skipRows = GL11.glGetInteger(GL11.GL_UNPACK_SKIP_ROWS)
            val skipPixels = GL11.glGetInteger(GL11.GL_UNPACK_SKIP_PIXELS)
            val swapBytes = GL11.glGetInteger(GL11.GL_UNPACK_SWAP_BYTES)
            try {
                if (unpackBuffer != 0) GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0)
                GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, 0)
                GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, 0)
                GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, 0)
                GL11.glPixelStorei(GL11.GL_UNPACK_SWAP_BYTES, 0)
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, getId())
                if (!allocated) {
                    GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST)
                    GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST)
                    GL11.glTexParameteri(GL11.GL_TEXTURE_2D, org.lwjgl.opengl.GL12.GL_TEXTURE_MAX_LEVEL, 0)
                    GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL30.GL_RGBA32F, WIDTH, 1, 0, GL11.GL_RGBA, GL11.GL_FLOAT, 0L)
                    allocated = true
                }
                GL11.glTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, 0, data.remaining() / 4, 1, GL11.GL_RGBA, GL11.GL_FLOAT, data)
            } finally {
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, previous)
                GL11.glPixelStorei(GL11.GL_UNPACK_SWAP_BYTES, swapBytes)
                GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, skipPixels)
                GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, skipRows)
                GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, rowLength)
                if (unpackBuffer != 0) GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, unpackBuffer)
            }
        }
    }

    // Borrow Iris depthtex2 or the pre-model depth without owning either texture.
    private class DepthAlias : AbstractTexture() {
        var source = 0
        override fun getId() = source
        override fun load(manager: ResourceManager) = Unit
        override fun releaseId() = Unit
    }

    fun submit(
        draws: List<LightDraw>, view: Matrix4f, projection: Matrix4f, shaderPack: Boolean,
        flashlightEffects: Map<LightDraw, Pair<Float, Float>> = emptyMap(),
        handProjection: Matrix4f? = null, handView: Matrix4f? = null, worldDepth: Int = 0,
    ) {
        val mc = Minecraft.getInstance()
        worldProjection.set(projection)
        val current = mc.level
        if (current !== level || draws.isEmpty() || current == null) {
            handle?.invalidate()
            handle = null
            level = current
        }
        if (current == null || draws.isEmpty() || !VfxEffects.hasEffect(effectId)) return
        upload(draws, view, projection, flashlightEffects, handProjection, handView, if (shaderPack) worldDepth else 0)
        val camera = mc.gameRenderer.mainCamera
        val anchor = camera.position.add(Vec3(camera.lookVector).scale(0.5))
        val active = handle?.takeIf { it.isAlive } ?: VfxEffects.spawn(current, effectId, anchor, 0L).also {
            handle = it
            it.trackRenderSamples()
        }
        active.moveTo(anchor)
    }

    // Vanilla clears world depth before rendering hands. Use the same JSON material in an
    // isolated frame here: replaying the world frame would also draw all the explosions twice.
    private val handBuilder by lazy { EffectMeshBuilder(1) }
    private val handHandle by lazy { EffectHandle(Vec3(0.0, 0.0, -0.5)) }
    fun drawModel(light: GunMuzzleLightHandler.Light, view: Matrix4f, projection: Matrix4f, beforeDepth: Int): Boolean {
        val engine = VfxEngine.INSTANCE
        val definition = engine.loadedDefinition(effectId) ?: return true
        val main = LumenGpuBootstrap.directBackend()?.mainRenderTarget() ?: return false
        val draw = LightDraw(light, light.position, intArrayOf(0, 0, main.width, main.height), light.strength, firstPerson = true)
        upload(listOf(draw), view, projection, emptyMap(), projection, view, beforeDepth)
        val rotation = Quaternionf()
        handBuilder.begin(Vec3.ZERO, rotation)
        val sprite = EmitterInstance(definition.emitters().first(), 0L).update(0.05, handHandle.input(), true)
        handBuilder.add(definition, sprite)
        val frame = EffectFrame(0L, 0.0, handBuilder.finish())
        // The scene-depth material also reads the canonical projection, not just the frame UBO.
        val capture = WorldHdrCapture.INSTANCE
        capture.captureCameraProjection(projection)
        try {
            engine.renderIsolatedPreviewFrame(frame, Matrix4f(), projection, rotation, Vec3.ZERO, main)
        } finally {
            capture.captureCameraProjection(worldProjection)
        }
        return true
    }

    private fun upload(draws: List<LightDraw>, view: Matrix4f, projection: Matrix4f,
                       flashlightEffects: Map<LightDraw, Pair<Float, Float>>, handProjection: Matrix4f?,
                       handView: Matrix4f?, worldDepth: Int) {
        val mc = Minecraft.getInstance()
        val frame = texture ?: FrameTexture().also { mc.textureManager.register(dataId, it); texture = it }
        val depth = world ?: DepthAlias().also { mc.textureManager.register(depthId, it); world = it }
        val color = surface ?: SurfaceTexture().also { mc.textureManager.register(colorId, it); surface = it }
        color.capture(mc.mainRenderTarget)
        val splitDepth = worldDepth > 0
        val count = minOf(draws.size, MAX_LIGHTS)
        data.clear()
        data.put(count.toFloat()).put(if (splitDepth) 1f else 0f).put(0f).put(0f)
        matrices(view, projection)
        matrices(handView ?: view, handProjection ?: projection)
        var boxes = 0
        grids.begin(mc.level, draws)
        for (i in 0 until count) {
            val draw = draws[i]
            val light = draw.light
            data.putVec4(draw.point, light.radius)
            data.putVec4(light.direction, draw.strength)
            data.putVec4(light.color, light.shadowThickness)
            data.put(light.coneCosOuter).put(light.coneCosInner).put(light.selfMask).put(if (light.muzzleFlash) 1f else 0f)
            val b = draw.bounds
            data.put(b[0].toFloat()).put(b[1].toFloat()).put((b[0] + b[2]).toFloat()).put((b[1] + b[3]).toFloat())
            val rows = draw.vehicleRows
            val size = minOf((rows?.size ?: 0) / VehicleShadowBoxes.FLOATS_PER_BOX, MAX_BOXES - boxes)
            val grid = grids.write(draw, data, GRID_OFFSET)
            data.put(boxes.toFloat()).put(size.toFloat()).put(if (draw.firstPerson) 1f else 0f).put(grid.toFloat())
            val fx = flashlightEffects[draw]
            data.put(fx?.first ?: 0f).put(fx?.second ?: 0f)
                .put(if (light.flashlight?.vehicleLamp == true) 1f else 0f).put(0f)
            if (rows != null && size > 0) {
                data.put(4 * (BOX_OFFSET + 3 * boxes), rows, 0, size * VehicleShadowBoxes.FLOATS_PER_BOX)
                boxes += size
            }
        }
        if (grids.used > 0) data.position(4 * (GRID_OFFSET + grids.used))
        else if (boxes > 0) data.position(4 * (BOX_OFFSET + 3 * boxes))
        data.flip()
        frame.upload()
        depth.source = if (splitDepth) worldDepth else frame.id // unused sampler without Iris
    }

    private fun matrices(view: Matrix4f, projection: Matrix4f) {
        val offset = data.position()
        inverse.set(projection).invert().get(offset, data)
        inverse.set(view).invert().get(offset + 16, data)
        projection.get(offset + 32, data)
        view.get(offset + 48, data)
        data.position(offset + 64)
    }

    private fun FloatBuffer.putVec4(v: Vec3, w: Float) {
        put(v.x.toFloat()).put(v.y.toFloat()).put(v.z.toFloat()).put(w)
    }

    fun reset() {
        grids.begin(null, emptyList())
        handle?.invalidate()
        handle = null
        level = null
        val manager = Minecraft.getInstance().textureManager
        if (texture != null) manager.release(dataId)
        if (world != null) manager.release(depthId)
        if (surface != null) manager.release(colorId)
        surface = null
        texture = null
        world = null
    }
}
