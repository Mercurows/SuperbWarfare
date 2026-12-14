package com.atsuishio.superbwarfare.client.lighting

import com.atsuishio.superbwarfare.client.lighting.GunMuzzleLightRenderer.LightDraw
import com.atsuishio.superbwarfare.config.client.DisplayConfig
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f

/** One budget per view. Only logical emitters enter it; particles never allocate GPU lights. */
internal object DynamicLightManager {
    private data class Key(val type: Type, val source: Any)
    private enum class Type { FLASHLIGHT, MUZZLE, WORLD }
    private data class Candidate(val key: Key, val priority: Double, val draw: LightDraw)

    private var world: ClientLevel? = null
    private val previous = hashSetOf<Key>()

    fun clear() {
        world = null
        previous.clear()
    }

    fun collect(camera: Vec3, view: Matrix4f, projection: Matrix4f, width: Int, height: Int): List<LightDraw> {
        val mc = Minecraft.getInstance()
        val level = mc.level ?: return emptyList()
        if (world !== level) {
            previous.clear()
            world = level
        }
        val quality = DisplayConfig.DYNAMIC_LIGHT_QUALITY.get()
        val limit = 8 shl quality
        val distance = 32.0 * (quality + 1)
        val time = level.gameTime.toDouble() + mc.frameTime
        val scale = DisplayConfig.MUZZLE_LIGHT_STRENGTH.get().toFloat()
        val candidates = ArrayList<Candidate>()
        val frustum = org.joml.FrustumIntersection(Matrix4f(projection).mul(view))

        fun submit(type: Type, lights: List<GunMuzzleLightHandler.Light>) {
            for (light in lights) {
                val strength = light.intensity(time) * scale
                if (!strength.isFinite() || strength <= 0f || !light.radius.isFinite()) continue
                // Skip the sub-LSB tail before it can trigger a scene snapshot and a full-screen draw.
                if (light.muzzleFlash && strength * 2.2f < 1f / 255f) continue
                val point = light.position.subtract(camera)
                val distanceSq = point.lengthSqr()
                if (!distanceSq.isFinite() || distanceSq > distance * distance) continue
                val x = point.x.toFloat()
                val y = point.y.toFloat()
                val z = point.z.toFloat()
                if (!frustum.testSphere(x, y, z, light.radius)) continue
                val bounds = GunMuzzleLightRenderer.screenBounds(view, projection, x, y, z,
                    light.radius, width, height) ?: continue
                val key = Key(type, light.sourceKey)
                // World entries use the local player as a clip context, not as their owner.
                val local = type != Type.WORLD && light.holder === mc.player
                val priority = if (local) -1.0 else distanceSq * (if (key in previous) 0.81 else 1.0)
                candidates.add(Candidate(key, priority, LightDraw(light, point, bounds, strength)))
            }
        }
        submit(Type.FLASHLIGHT, FlashlightHandler.visibleLights())
        submit(Type.MUZZLE, GunMuzzleLightHandler.visibleLights())
        submit(Type.WORLD, WorldLightHandler.visibleLights())
        previous.clear()
        candidates.sortBy { it.priority }
        return List(minOf(limit, candidates.size)) { index ->
            val candidate = candidates[index]
            previous.add(candidate.key)
            candidate.draw
        }
    }
}
