package com.atsuishio.superbwarfare.client.lighting

import com.atsuishio.superbwarfare.client.renderer.special.LumenExplosionFx
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.Vec3
import org.joml.FrustumIntersection
import org.joml.Matrix4f
import org.joml.Vector3f
import org.joml.Vector4f
import kotlin.math.ceil
import kotlin.math.floor

internal class LightDraw(
    val light: GunMuzzleLightHandler.Light,
    val point: Vec3,
    val bounds: IntArray,
    val strength: Float,
    val firstPerson: Boolean = false,
) {
    var vehicleRows: FloatArray? = null
}

/** Collect every contributing emitter. Only the GPU upload, not the view, has a batch size. */
internal object DynamicLightCollector {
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
            val bounds = screenBounds(view, projection, x, y, z,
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
        if (draws.size > MAX_SINGLE_PASS_LIGHTS) {
            // 百车同时开火/爆炸时按视觉权重截取单 Pass 最显著的 64 盏光源，杜绝多批次全屏 Overdraw 掉帧
            draws.sortByDescending { d ->
                val dist = kotlin.math.sqrt(d.point.lengthSqr()).toFloat()
                (if (d.firstPerson) 1000f else 0f) + (d.strength * d.light.radius) / (dist + 4f)
            }
            return ArrayList(draws.subList(0, MAX_SINGLE_PASS_LIGHTS))
        }
        return draws
    }

    private const val MAX_SINGLE_PASS_LIGHTS = 64

    /** 投影包围盒而非枪口中心，因此屏幕外枪口仍能照到画面内的墙。近裁剪相交时保守覆盖全屏。 */
    private fun screenBounds(view: Matrix4f, projection: Matrix4f, x: Float, y: Float, z: Float,
                             radius: Float, width: Int, height: Int): IntArray? {
        val center = view.transformPosition(Vector3f(x, y, z))
        if (center.z > radius) return null
        if (center.z + radius >= -0.05f) return intArrayOf(0, 0, width, height)
        var minX = 1f
        var minY = 1f
        var maxX = -1f
        var maxY = -1f
        val p = Vector4f()
        for (corner in 0 until 8) {
            val dx = if (corner and 1 == 0) -radius else radius
            val dy = if (corner and 2 == 0) -radius else radius
            val dz = if (corner and 4 == 0) -radius else radius
            projection.transform(p.set(center.x + dx, center.y + dy, center.z + dz, 1f))
            minX = minOf(minX, p.x / p.w)
            minY = minOf(minY, p.y / p.w)
            maxX = maxOf(maxX, p.x / p.w)
            maxY = maxOf(maxY, p.y / p.w)
        }
        val left = floor((minX * 0.5f + 0.5f) * width).toInt().coerceIn(0, width)
        val bottom = floor((minY * 0.5f + 0.5f) * height).toInt().coerceIn(0, height)
        val right = ceil((maxX * 0.5f + 0.5f) * width).toInt().coerceIn(0, width)
        val top = ceil((maxY * 0.5f + 0.5f) * height).toInt().coerceIn(0, height)
        return if (left >= right || bottom >= top) null else intArrayOf(left, bottom, right - left, top - bottom)
    }
}
