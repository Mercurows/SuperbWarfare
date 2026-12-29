package com.atsuishio.superbwarfare.client.renderer.special

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.mixins.LightTextureAccessor
import com.atsuishio.superbwarfare.tools.ParticleTool.ParticleType
import com.kltyton.lumenfx.api.client.EffectHandle
import com.kltyton.lumenfx.api.client.VfxEffects
import com.mojang.blaze3d.platform.NativeImage
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.texture.AbstractTexture
import net.minecraft.client.renderer.texture.DynamicTexture
import net.minecraft.client.renderer.texture.TextureAtlas
import net.minecraft.core.BlockPos
import net.minecraft.server.packs.resources.ResourceManager
import net.minecraft.world.level.Level
import net.minecraft.world.level.LightLayer
import net.minecraft.world.phys.Vec3
import net.neoforged.api.distmarker.Dist
import net.neoforged.api.distmarker.OnlyIn
import org.joml.FrustumIntersection
import org.joml.Matrix4f
import java.util.concurrent.ThreadLocalRandom
import kotlin.math.roundToInt

/** LumenFX renders all explosion tiers with sprites from the live Minecraft particle atlas. */
@OnlyIn(Dist.CLIENT)
internal object LumenExplosionFx {
    // One LumenFX handle per visible burst. Keep new bursts ahead of residual campfire smoke.
    private const val MAX_HANDLES = 64
    // Shader IDs are independent of packet enum ordering.
    private enum class Profile(val id: Int, suffix: String, val lightHeight: Double, val bounds: Float) {
        MINI(0, "_mini", 2.0, 16f),
        SMALL(1, "_small", 2.0, 24f),
        MEDIUM(2, "_medium", 4.0, 32f),
        LARGE(3, "", 5.3, 64f),
        HUGE(4, "", 8.0, 64f),
        GIANT(5, "_giant", 18.0, 128f),
        EPIC(6, "_epic", 54.0, 384f);

        val effect = Mod.loc("classic_explosion$suffix")
    }

    private class Burst(val pos: Vec3, val tick: Double, val seed: Int, val profile: Profile) {
        val lifetime = if (profile == Profile.EPIC) 215.0 else 130.0
        var handle: EffectHandle? = null
        fun release() {
            handle?.invalidate()
            handle = null
        }
    }

    private val queue = ArrayDeque<Burst>()
    private var world: Level? = null

    fun enqueue(level: Level, pos: Vec3, type: ParticleType) {
        val mc = Minecraft.getInstance()
        if (level !== mc.level) return
        if (world !== level) {
            clear()
            world = level
        }
        val random = ThreadLocalRandom.current()
        queue.addLast(Burst(pos, level.gameTime.toDouble() + mc.timer.getGameTimeDeltaPartialTick(true),
            random.nextInt(1, 1001), Profile.valueOf(type.name)))
    }

    fun prepare(worldView: Matrix4f, worldProjection: Matrix4f) {
        val mc = Minecraft.getInstance()
        val level = mc.level
        if (level !== world) return clear()
        if (level == null || queue.isEmpty()) return
        val now = level.gameTime.toDouble() + mc.timer.getGameTimeDeltaPartialTick(true)
        queue.removeAll {
            val expired = now - it.tick >= it.lifetime
            if (expired) it.release()
            expired
        }
        if (queue.isEmpty()) return
        val camera = mc.gameRenderer.mainCamera.position
        val frustum = FrustumIntersection(Matrix4f(worldProjection).mul(worldView))
        val visible = queue.filter { burst ->
            val p = burst.pos.subtract(camera)
            frustum.testSphere(p.x.toFloat(), p.y.toFloat(), p.z.toFloat(), burst.profile.bounds)
        }
        val selected = if (visible.size > MAX_HANDLES) {
            visible.sortedWith(compareBy<Burst> { now - it.tick >= 60 }.thenBy { it.pos.distanceToSqr(camera) })
                .take(MAX_HANDLES).toHashSet()
        } else visible.toHashSet()
        for (burst in queue) if (burst !in selected) burst.release()
        val pixels = (mc.gameRenderer.lightTexture() as LightTextureAccessor).`sbw$getLightPixels`()
        for (burst in selected) {
            val age = (now - burst.tick).coerceAtLeast(0.0).toFloat()
            val effect = burst.profile.effect
            if (burst.handle?.isAlive != true && VfxEffects.hasEffect(effect)) {
                bindParticleAtlas(mc)
                burst.handle = VfxEffects.spawn(level, effect, burst.pos, burst.seed.toLong())
            }
            // Low ten bits hold the seed. Keep both lightmap samples available to the shader.
            val packed = (burst.profile.id shl 10) or burst.seed
            burst.handle?.setMaterialParameters(age, packed.toFloat(),
                light(level, pixels, burst.pos.add(0.0, 1.0, 0.0)),
                light(level, pixels, burst.pos.add(0.0, burst.profile.lightHeight, 0.0)))
        }
    }

    private fun light(level: Level, pixels: NativeImage, point: Vec3): Float {
        val pos = BlockPos.containing(point)
        val color = pixels.getPixelRGBA(level.getBrightness(LightLayer.BLOCK, pos), level.getBrightness(LightLayer.SKY, pos))
        return (color and 0xffffff).toFloat()
    }

    // File-backed sampler names are required by LumenFX. As with the light backend,
    // bind live TextureManager entries. The particle atlas remains Minecraft-owned.
    private val atlasId = Mod.loc("textures/vfx/classic_particles.png")
    private val framesId = Mod.loc("textures/vfx/classic_frames.png")
    private var boundAtlas: TextureAtlas? = null

    private fun bindParticleAtlas(mc: Minecraft) {
        val manager = mc.textureManager
        val atlas = manager.getTexture(TextureAtlas.LOCATION_PARTICLES) as TextureAtlas
        if (boundAtlas === atlas) return
        val frames = NativeImage(64, 2, true)
        // Each row stores two UNORM16 texture coordinates as low/high byte pairs.
        fun pack(u: Float, v: Float) = (u * 65535).roundToInt() or ((v * 65535).roundToInt() shl 16)
        fun sequence(first: Int, count: Int, namespace: String, prefix: String) {
            repeat(count) { i ->
                val sprite = atlas.getSprite(Mod.rl(namespace, prefix + i))
                frames.setPixelRGBA(first + i, 0, pack(sprite.u0, sprite.v0))
                frames.setPixelRGBA(first + i, 1, pack(sprite.u1, sprite.v1))
            }
        }
        sequence(0, 12, Mod.MODID, "custom_flare_")
        sequence(12, 8, Mod.MODID, "fire_star_")
        sequence(20, 16, "minecraft", "explosion_")
        sequence(36, 12, "minecraft", "big_smoke_")
        sequence(48, 8, "minecraft", "generic_")
        val flash = atlas.getSprite(Mod.rl("minecraft", "flash"))
        frames.setPixelRGBA(56, 0, pack(flash.u0, flash.v0))
        frames.setPixelRGBA(56, 1, pack(flash.u1, flash.v1))
        manager.register(atlasId, object : AbstractTexture() {
            override fun getId() = atlas.id
            override fun load(manager: ResourceManager) = Unit
            override fun releaseId() = Unit
        })
        manager.register(framesId, DynamicTexture(frames))
        boundAtlas = atlas
    }

    fun clear() {
        if (boundAtlas != null) {
            val manager = Minecraft.getInstance().textureManager
            manager.release(atlasId)
            manager.release(framesId)
            boundAtlas = null
        }
        queue.forEach { it.release() }
        queue.clear()
        world = null
    }
}
