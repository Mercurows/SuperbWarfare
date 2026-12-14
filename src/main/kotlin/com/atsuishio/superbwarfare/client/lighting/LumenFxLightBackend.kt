package com.atsuishio.superbwarfare.client.lighting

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
import com.mojang.blaze3d.pipeline.TextureTarget
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import org.lwjgl.BufferUtils
import org.lwjgl.opengl.GL
import org.lwjgl.opengl.GL11
import java.nio.ByteBuffer
import java.util.Optional

/** Render-thread only. The caller supplies a snapshot, never the active color attachment. */
internal object LumenFxLightBackend {
    private const val MAX_LIGHTS = 64
    private const val MATRIX_BYTES = 64
    private const val BOX_OFFSET = 4 * MATRIX_BYTES + 16 + MAX_LIGHTS * 6 * 16
    private const val MAX_BOXES = 192
    private const val BLOCK_BYTES = BOX_OFFSET + MAX_BOXES * VehicleShadowBoxes.FLOATS_PER_BOX * Float.SIZE_BYTES
    private const val BLOCK = "DynamicLights"
    private val data = BufferUtils.createByteBuffer(BLOCK_BYTES)
    private val inverse = Matrix4f()
    private val polygonMode = BufferUtils.createIntBuffer(2)
    private var owner: DirectGlDevice? = null
    private var uniform: LumenGpuBuffer? = null
    private val logger = com.mojang.logging.LogUtils.getLogger()
    private val reportedSkips = mutableSetOf<String>()
    private var submitted = false

    private fun skip(reason: String): Boolean {
        if (reportedSkips.add(reason)) logger.warn("LumenFX dynamic lights skipped: {}", reason)
        return false
    }

    private val pipeline = LumenRenderPipeline.builder()
        .withLocation(Mod.loc("pipeline/dynamic_light"))
        .withVertexShader(Mod.loc("lighting/dynamic_light"))
        .withFragmentShader(Mod.loc("lighting/dynamic_light"))
        .withBindGroupLayout(LumenBindGroupLayout.builder()
            .withUniform(BLOCK, LumenUniformType.UNIFORM_BUFFER)
            .withSampler("SceneColor").withSampler("SceneDepth").withSampler("WorldDepth")
            .build())
        .withColorTargetState(0, LumenColorTargetState(Optional.of(LumenBlendFunction.ADDITIVE),
            LumenGpuFormat.RGBA8_UNORM, LumenColorTargetState.WRITE_COLOR))
        .withDepthStencilState(Optional.empty())
        .withCull(false)
        .withPrimitiveTopology(LumenPrimitiveTopology.TRIANGLES)
        .build()

    fun draw(
        draws: List<GunMuzzleLightRenderer.LightDraw>, view: Matrix4f, projection: Matrix4f,
        scene: TextureTarget, worldDepth: Int, shaderPack: Boolean, shadows: Boolean,
    ): Boolean {
        if (!GL.getCapabilities().OpenGL33) return skip("OpenGL 3.3 required")
        if (worldDepth <= 0) return skip("missing world depth")
        // Core profiles write one value, compatibility profiles can write front and back.
        // Seed the optional back mode on every query, including after wireframe draws.
        polygonMode.put(1, GL11.GL_FILL)
        GL11.glGetIntegerv(GL11.GL_POLYGON_MODE, polygonMode)
        if (polygonMode[0] != GL11.GL_FILL || polygonMode[1] != GL11.GL_FILL) {
            return skip("non-fill polygon mode")
        }
        // Split at light boundaries so even a full vehicle scene keeps every shadow box.
        var start = 0
        var boxes = 0
        for (i in draws.indices) {
            val next = (draws[i].vehicleRows?.size ?: 0) / VehicleShadowBoxes.FLOATS_PER_BOX
            if (boxes + next > MAX_BOXES || i - start == MAX_LIGHTS) {
                if (!drawBatch(draws.subList(start, i), view, projection, scene, worldDepth, shaderPack, shadows)) return false
                start = i
                boxes = 0
            }
            boxes += next
        }
        return start == draws.size || drawBatch(draws.subList(start, draws.size), view, projection, scene, worldDepth, shaderPack, shadows)
    }

    private fun drawBatch(
        draws: List<GunMuzzleLightRenderer.LightDraw>, view: Matrix4f, projection: Matrix4f,
        scene: TextureTarget, worldDepth: Int, shaderPack: Boolean, shadows: Boolean,
    ): Boolean {
        val count = draws.size
        val backend = LumenGpuBootstrap.directBackend() ?: return skip("no DirectGL backend")
        val device = backend.directDevice()
        if (owner !== device) {
            reset()
            owner = device
        }
        // Validate the bindings before DirectGL can silently skip a failed pipeline.
        val compiled = device.precompilePipeline(pipeline) as? DirectGlCompiledPipeline
        if (compiled == null || !compiled.isValid || compiled.uboSlot(BLOCK) == null ||
            compiled.samplerUnit("SceneColor") == null || compiled.samplerUnit("SceneDepth") == null ||
            compiled.samplerUnit("WorldDepth") == null) {
            return skip("invalid shader or missing DynamicLights/scene bindings")
        }

        val main = backend.mainRenderTarget()
        val target = main.colorTextureView ?: return skip("missing main color target")
        val width = scene.width
        val height = scene.height
        if (width <= 0 || height <= 0 || main.width != width || main.height != height ||
            scene.colorTextureId <= 0 || scene.depthTextureId <= 0) return skip("invalid or mismatched scene target")
        val snapshot = DirectGlRenderTarget.wrapExternal("SW scene", width, height,
            scene.colorTextureId, scene.depthTextureId)
        val color = snapshot.colorTextureView ?: return skip("missing scene color view")
        val depth = snapshot.depthTextureView ?: return skip("missing scene depth view")
        val world = if (worldDepth == scene.depthTextureId) depth else
            DirectGlRenderTarget.wrapExternal("SW world depth", width, height, 0, worldDepth).depthTextureView
                ?: return skip("missing world depth view")

        // DirectGlHostRuntime owns beginFrame(). Do not rotate its transient arenas before particles.
        val buffer = uniform ?: device.createBuffer({ "SW dynamic lights" },
            LumenGpuBuffer.USAGE_UNIFORM or LumenGpuBuffer.USAGE_COPY_DST or LumenGpuBuffer.USAGE_MAP_WRITE,
            BLOCK_BYTES.toLong()).also { uniform = it }
        data.clear()
        inverse.set(projection).invert().get(0, data)
        inverse.set(view).invert().get(MATRIX_BYTES, data)
        projection.get(2 * MATRIX_BYTES, data)
        view.get(3 * MATRIX_BYTES, data)
        data.position(4 * MATRIX_BYTES)
        val dx = 1f / width
        val dy = 1f / height
        val firstPerson = draws.first().firstPerson
        data.putFloat(dx).putFloat(dy).putFloat(if (shaderPack) 1f else 0f).putFloat(if (firstPerson) 1f else 0f)
        var boxCount = 0
        for (draw in draws) {
            val light = draw.light
            data.putVec4(draw.point, light.radius)
            data.putVec4(light.direction, draw.strength)
            data.putVec4(light.color, if (shadows) light.shadowThickness else 0f)
            data.putFloat(light.coneCosOuter).putFloat(light.coneCosInner)
                .putFloat(light.selfMask).putFloat(if (light.muzzleFlash) 1f else 0f)
            // Scissor bounds are lower-left pixel coordinates plus extent, not the upper-right corner.
            val b = draw.bounds
            data.putFloat(b[0] * 2f * dx - 1f).putFloat(b[1] * 2f * dy - 1f)
                .putFloat((b[0] + b[2]) * 2f * dx - 1f).putFloat((b[1] + b[3]) * 2f * dy - 1f)
            val countForLight = (draw.vehicleRows?.size ?: 0) / VehicleShadowBoxes.FLOATS_PER_BOX
            data.putFloat(boxCount.toFloat()).putFloat(countForLight.toFloat()).putLong(0L)
            boxCount += countForLight
        }
        check(boxCount <= MAX_BOXES)
        if (boxCount > 0) {
            data.position(BOX_OFFSET)
            for (draw in draws) {
                val rows = draw.vehicleRows ?: continue
                for (value in rows) data.putFloat(value)
            }
        }
        data.flip()
        val encoder = device.createCommandEncoder()
        encoder.writeToBuffer(buffer.slice(0L, data.remaining().toLong()), data)
        val nearest = LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.NEAREST)
        val descriptor = LumenRenderPassDescriptor.create { "SW dynamic lights" }.withColorAttachment(target)
        encoder.createRenderPass(descriptor).use { pass ->
            pass.setPipeline(pipeline)
            pass.setUniform(BLOCK, buffer)
            pass.bindTexture("SceneColor", color, nearest)
            pass.bindTexture("SceneDepth", if (firstPerson) world else depth, nearest)
            pass.bindTexture("WorldDepth", if (firstPerson) depth else world, nearest)
            pass.draw(6, count, 0, 0)
        }
        if (!submitted) {
            logger.info("LumenFX dynamic lights submitted: count={}, shadows={}, shaderPack={}", count, shadows, shaderPack)
            submitted = true
        }
        return true
    }

    private fun ByteBuffer.putVec4(v: Vec3, w: Float) {
        putFloat(v.x.toFloat()).putFloat(v.y.toFloat()).putFloat(v.z.toFloat()).putFloat(w)
    }

    fun reset() {
        uniform?.close()
        uniform = null
        owner?.releasePipeline(pipeline)
        owner = null
        reportedSkips.clear()
        submitted = false
    }
}
