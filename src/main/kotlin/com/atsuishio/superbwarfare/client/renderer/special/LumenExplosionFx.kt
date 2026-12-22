package com.atsuishio.superbwarfare.client.renderer.special

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.client.lighting.GunMuzzleLightHandler
import com.atsuishio.superbwarfare.config.client.DisplayConfig
import com.atsuishio.superbwarfare.mixins.LightTextureAccessor
import com.atsuishio.superbwarfare.tools.ParticleTool.ParticleType
import com.kltyton.lumenfx.api.client.EffectHandle
import com.kltyton.lumenfx.api.client.VfxEffects
import com.mojang.blaze3d.platform.NativeImage
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.world.level.Level
import net.minecraft.world.level.LightLayer
import net.minecraft.world.phys.Vec3
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.api.distmarker.OnlyIn
import org.joml.FrustumIntersection
import org.joml.Matrix4f
import java.util.concurrent.ThreadLocalRandom
import kotlin.math.exp

/** LumenFX owns the sprites, render passes, scene depth and atlas for both tiers. */
@OnlyIn(Dist.CLIENT)
internal object LumenExplosionFx {
    // Bound simultaneous native sprites to 64 * 176; this is not a limit on light sources.
    private const val MAX_HANDLES = 64
    private val effect = Mod.loc("lumen_explosion")
    private class Burst(val pos: Vec3, val tick: Double, val seed: Int, val scale: Float, val compact: Boolean) {
        val lifetime = if (compact) 44.0 else 50.0
        val key = BlockPos.containing(pos)
        val radius = if (compact) ParticleType.LARGE.baseFlashRadius * 3.2f * scale / 0.78f
            else ParticleType.HUGE.baseFlashRadius * 3.2f * scale
        var handle: EffectHandle? = null
        fun release() {
            handle?.invalidate()
            handle = null
        }
    }

    // Evaluated before frustum culling: an off-screen fireball can illuminate visible terrain.
    val fireLights = linkedMapOf<BlockPos, GunMuzzleLightHandler.Light>()
    private val queue = ArrayDeque<Burst>()
    private var world: Level? = null

    fun enqueue(level: Level, pos: Vec3, compact: Boolean) {
        val mc = Minecraft.getInstance()
        if (level !== mc.level) return
        if (world !== level) {
            clear()
            world = level
        }
        val random = ThreadLocalRandom.current()
        queue.addLast(Burst(pos, level.gameTime.toDouble() + mc.frameTime,
            random.nextInt(1, 1001), (0.92f + random.nextFloat() * 0.16f) * (if (compact) 0.78f else 1f), compact))
    }

    fun prepare(worldView: Matrix4f, worldProjection: Matrix4f) {
        val mc = Minecraft.getInstance()
        val level = mc.level
        fireLights.clear()
        if (level !== world) return clear()
        if (level == null || queue.isEmpty()) return
        val now = level.gameTime.toDouble() + mc.frameTime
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
            frustum.testSphere(p.x.toFloat(), p.y.toFloat(), p.z.toFloat(), 32f * burst.scale)
        }
        val selected = if (visible.size > MAX_HANDLES) {
            visible.sortedBy { it.pos.distanceToSqr(camera) }.take(MAX_HANDLES).toHashSet()
        } else visible.toHashSet()
        for (burst in queue) if (burst !in selected) burst.release()
        val player = if (DisplayConfig.ENABLE_FIRE_FLASH_LIGHT.get()) mc.player else null
        val pixels = (mc.gameRenderer.lightTexture() as LightTextureAccessor).`sbw$getLightPixels`()
        for (burst in queue) {
            val age = ((now - burst.tick).coerceAtLeast(0.0) / burst.lifetime * 2.5).toFloat()
            val t = age * 1.1f
            fun fade(start: Float, end: Float): Float {
                val x = ((t - start) / (end - start)).coerceIn(0f, 1f)
                return 1f - x * x * (3f - 2f * x)
            }
            val heat = 0.32f * fade(0f, 0.23f) + 0.68f * fade(0.44f, 0.98f)
            if (burst in selected && burst.handle?.isAlive != true && VfxEffects.hasEffect(effect)) {
                burst.handle = VfxEffects.spawn(level, effect, burst.pos, burst.seed.toLong())
            }
            // Four native material channels: age, signed seed + fractional scale, two RGB24 light samples.
            val packed = burst.seed * 2f + burst.scale
            burst.handle?.setMaterialParameters(age, if (burst.compact) -packed else packed,
                light(level, pixels, burst.pos.add(0.0, 1.0, 0.0)),
                light(level, pixels, burst.pos.add(0.0, 8.0 * burst.scale, 0.0)))
            if (player == null || heat < 0.002f) continue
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
    }

    private fun light(level: Level, pixels: NativeImage, point: Vec3): Float {
        val pos = BlockPos.containing(point)
        val color = pixels.getPixelRGBA(level.getBrightness(LightLayer.BLOCK, pos), level.getBrightness(LightLayer.SKY, pos))
        return (color and 0xffffff).toFloat()
    }

    fun clear() {
        queue.forEach { it.release() }
        queue.clear()
        fireLights.clear()
        world = null
    }
}
