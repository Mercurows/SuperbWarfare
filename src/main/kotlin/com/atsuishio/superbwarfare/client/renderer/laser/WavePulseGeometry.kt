package com.atsuishio.superbwarfare.client.renderer.laser

import com.atsuishio.superbwarfare.data.gun.LaserEffectInfo
import net.minecraft.world.phys.Vec3
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin

/** Stable white filament, parallel moving streaks and three short-lived electric wavefronts. */
internal fun LaserBeamGeometry.wavePulse(
    start: Vec3, forward: Vec3, length: Double, right: Vec3, up: Vec3, radius: Double, thickness: Double,
    fx: LaserEffectInfo, seconds: Double, alpha: Float, body: Vec3, glow: Vec3, core: Vec3,
    muzzle: Boolean, quality: Int,
) {
    val end = start.add(forward.scale(length))
    val energy = alpha * alpha
    val coreWidth = thickness * 2 * fx.coreRatio
    // Soft, camera-facing halo. The much narrower solid filament stays visible along the axis too.
    val normal = start.cross(forward).normalize()
    fun halo(width: Double, color: Vec3, opacity: Float) {
        for (sign in intArrayOf(-1, 1)) {
            val edge = normal.scale(width * sign)
            vertex(start, color, opacity)
            vertex(end, color, opacity)
            vertex(end.add(edge), color, 0f)
            vertex(start.add(edge), color, 0f)
        }
    }
    halo(radius * fx.glowScale * 0.55, glow, energy * fx.glowAlpha)
    halo(thickness, body, alpha * fx.beamAlpha)
    val section = LaserBeamGeometry.circle(right.scale(coreWidth * 0.5), up.scale(coreWidth * 0.5), 8)
    tube(start, end, section, 1.0, core, alpha * fx.coreAlpha * 0.58f)

    // Each lane has a fixed offset and speed. Clip the tail and head separately instead of stretching
    // the streak as it enters/leaves the beam. Bound the work even for very long rays.
    val lanes = 4 + quality * 4
    val repeats = ceil(length / 10).toInt().coerceIn(1, 8)
    for (i in 0 until lanes) {
        val angle = i * 2.39996323
        val spread = radius * (0.42 + 0.65 * ((i * 0.618) % 1.0))
        val axis = start.add(right.scale(cos(angle) * spread)).add(up.scale(sin(angle) * spread))
        val span = minOf(length * 0.72, 1.4 + (i * 1.731) % 4.8)
        val period = length + span
        val speed = 14.0 + (i * 5.37) % 19.0
        val width = thickness * (0.17 + 0.26 * ((i * 0.371) % 1.0))
        val edge = axis.cross(forward).normalize().scale(width * 0.5)
        for (j in 0 until repeats) {
            val head = (seconds * speed + period * (j + (i * 0.75488) % 1.0) / repeats) % period
            val tail = head - span
            val a = axis.add(forward.scale(maxOf(0.0, tail)))
            val b = axis.add(forward.scale(minOf(length, head)))
            val brightness = energy * fx.beamAlpha
            ribbon(a, b, width * 3.8, glow, brightness * 0.27f)
            val low = brightness * (maxOf(0.0, -tail) / span).toFloat()
            val high = brightness * ((minOf(length, head) - tail) / span).toFloat()
            val tip = if (i % 3 == 0) core else body
            vertex(a.add(edge), body, low)
            vertex(b.add(edge), tip, high)
            vertex(b.subtract(edge), tip, high)
            vertex(a.subtract(edge), body, low)
        }
    }

    if (!muzzle || quality == 0) return
    val steps = 24 * quality
    // A smaller rear ring hugs the emitter while the two forward rings expand away from it.
    for (i in -1..1) {
        val rear = i < 0
        val t = (seconds * 20 / fx.duration - maxOf(i, 0) * 0.18) / 0.78
        if (t !in 0.0..1.0) continue
        val distance = if (rear) -radius * (0.9 + 0.45 * t)
            else radius * (0.12 + (if (i == 0) 1.1 else 4.2) * (1 - (1 - t) * (1 - t)))
        if (distance >= length) continue
        val size = radius * (0.48 + (if (i == 0) 2.1 else 1.0) * kotlin.math.sqrt(t))
        val depth = if (rear) radius * 0.14 else minOf(distance, length - distance, radius * 0.14)
        val opacity = alpha * (1 - t).toFloat() * 0.74f
        val center = start.add(forward.scale(distance))
        var previous: Vec3? = null
        for (k in 0..steps) {
            val a = (k % steps) * 2.0 * PI / steps
            val jitter = sin(13 * a + seconds * 42 + i * 2.1) + 0.6 * sin(19 * a - seconds * 63 - i)
            val r = size * (1 + 0.055 * jitter)
            val point = center.add(right.scale(r * cos(a))).add(up.scale(r * sin(a)))
                .add(forward.scale(depth * jitter * 0.6))
            previous?.let { ribbon(it, point, thickness * 0.085, core, opacity) }
            previous = point
        }
    }
}
