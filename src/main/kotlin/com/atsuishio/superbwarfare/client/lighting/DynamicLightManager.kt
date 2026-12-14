package com.atsuishio.superbwarfare.client.lighting

import com.atsuishio.superbwarfare.client.lighting.GunMuzzleLightRenderer.LightDraw
import com.atsuishio.superbwarfare.client.renderer.special.LumenExplosionFx
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.Vec3
import org.joml.FrustumIntersection
import org.joml.Matrix4f

/** Collect every contributing emitter. Only the GPU upload, not the view, has a batch size. */
internal object DynamicLightManager {
    fun collect(camera: Vec3, view: Matrix4f, projection: Matrix4f, width: Int, height: Int): List<LightDraw> {
        val mc = Minecraft.getInstance()
        val level = mc.level ?: return emptyList()
        val time = level.gameTime.toDouble() + mc.frameTime
        val distance = mc.options.renderDistance().get() * 16.0
        val draws = ArrayList<LightDraw>()
        val frustum = FrustumIntersection(Matrix4f(projection).mul(view))
        val fireLights = LumenExplosionFx.fireLights

        fun submit(light: GunMuzzleLightHandler.Light) {
            val strength = light.intensity(time)
            if (!strength.isFinite() || strength <= 0f || !light.radius.isFinite() || light.radius <= 0f) return
            val point = light.position.subtract(camera)
            // Chunk view distance is horizontal. Include overlapping light volumes at its edges,
            // even if the emitter itself is outside the view or far above/below the camera.
            val reach = distance + light.radius
            if (!point.lengthSqr().isFinite() || kotlin.math.abs(point.x) > reach || kotlin.math.abs(point.z) > reach) return
            val x = point.x.toFloat()
            val y = point.y.toFloat()
            val z = point.z.toFloat()
            if (!frustum.testSphere(x, y, z, light.radius)) return
            val bounds = GunMuzzleLightRenderer.screenBounds(view, projection, x, y, z,
                light.radius, width, height) ?: return
            draws.add(LightDraw(light, point, bounds, strength))
        }
        for (light in FlashlightHandler.visibleLights()) submit(light)
        for (light in GunMuzzleLightHandler.visibleLights()) submit(light)
        for (light in WorldLightHandler.visibleLights()) {
            // Projectile removal can also emit a one-shot flash at the same block.
            if (light.sourceKey is BlockPos && light.sourceKey in fireLights) continue
            submit(light)
        }
        for (light in fireLights.values) submit(light)
        return draws
    }
}
