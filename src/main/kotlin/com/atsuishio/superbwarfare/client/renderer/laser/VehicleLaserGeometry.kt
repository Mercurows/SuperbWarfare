package com.atsuishio.superbwarfare.client.renderer.laser

import com.atsuishio.superbwarfare.client.renderer.ModRenderTypes
import com.atsuishio.superbwarfare.data.gun.LaserEffectInfo
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin

/** Stateless renderer. Positions are already camera-relative; matrix contains only the view rotation. */
object VehicleLaserGeometry {
    private const val TAU = 2.0 * PI

    fun draw(
        buffers: MultiBufferSource, matrix: Matrix4f, start: Vec3, end: Vec3, up: Vec3,
        fx: LaserEffectInfo, age: Float, remaining: Float, impact: Boolean, muzzle: Boolean, quality: Int,
    ) {
        if (!fx.enabled || remaining <= 0f || age < 0f) return
        val delta = end.subtract(start)
        val length = delta.length()
        if (!length.isFinite() || length < 0.001) return
        val forward = delta.scale(1.0 / length)
        // Use bone roll throughout vertical travel. Only an absent/parallel up axis needs a fallback.
        var side = forward.cross(up)
        if (!side.lengthSqr().isFinite() || side.lengthSqr() < 1e-8) {
            side = forward.cross(if (abs(forward.y) < 0.9) Vec3(0.0, 1.0, 0.0) else Vec3(1.0, 0.0, 0.0))
        }
        val x = side.normalize()
        val y = x.cross(forward)
        val roll = Math.toRadians(fx.rotation.toDouble())
        val right = x.scale(cos(roll)).add(y.scale(sin(roll)))
        val vertical = y.scale(cos(roll)).subtract(x.scale(sin(roll)))

        // Refreshing a continuous beam replenishes its remaining lifetime, not the animation clock.
        val duration = fx.duration.coerceAtLeast(0.001f)
        val progress = ((if (fx.mode.equals("Continuous", true)) duration - remaining else age) / duration)
            .coerceIn(0f, 1f).toDouble()
        val fadeIn = if (fx.fadeIn > 0f) age / fx.fadeIn else 1f
        val fadeOut = if (fx.fadeOut > 0f) remaining / fx.fadeOut else 1f
        val seconds = age / 20.0
        val wave = fx.flicker?.takeIf { it.enabled }?.let { it.amplitude * sin(TAU * seconds * it.frequency) } ?: 0.0
        val alpha = (minOf(1f, fadeIn, fadeOut) * (1.0 + wave)).coerceIn(0.0, 1.0).toFloat()
        val scale = (fx.startScale + (fx.endScale - fx.startScale) * progress) * (1.0 + wave)
        if (alpha <= 0f || scale <= 0.0 || !scale.isFinite()) return
        val rectangle = fx.shape.equals("Rectangle", true)
        val halfWidth = fx.width * scale * 0.5
        val halfHeight = if (rectangle) (fx.height ?: fx.width) * scale * 0.5 else halfWidth
        if (halfWidth <= 0 || halfHeight <= 0) return
        val radius = maxOf(halfWidth, halfHeight)
        val sides = 6 shl quality.coerceIn(0, 2)
        val tint = fx.fadeColor?.let(::rgb)
        fun color(value: Int): Vec3 = if (tint == null) rgb(value) else rgb(value).lerp(tint, progress)
        val body = color(fx.color)
        val tip = fx.endColor?.let(::color) ?: body
        val glow = fx.glowColor?.let(::color)
        val geometry = LaserBeamGeometry(buffers.getBuffer(ModRenderTypes.REFORGING_GLOW), matrix)
        with(geometry) {
            if (fx.mode == "WavePulse") {
                wavePulse(start, forward, length, right, vertical, radius, minOf(halfWidth, halfHeight),
                    fx, seconds, alpha, body, glow ?: body, color(fx.coreColor), muzzle, quality)
            } else {
                val section = if (rectangle) LaserBeamGeometry.rectangle(right.scale(halfWidth), vertical.scale(halfHeight))
                    else LaserBeamGeometry.circle(right.scale(halfWidth), vertical.scale(halfHeight), sides)
                tube(start, end, section, fx.glowScale.toDouble(), glow ?: body, alpha * fx.glowAlpha, glow ?: tip)
                tube(start, end, section, 1.0, body, alpha * fx.beamAlpha, tip)
                tube(start, end, section, fx.coreRatio.toDouble(), color(fx.coreColor), alpha * fx.coreAlpha)
            }
            if (muzzle) fx.muzzleGlow?.takeIf { it.enabled }?.let {
                billboard(start, it.size.toDouble(), sides, it.color?.let(::color) ?: body, alpha)
            }
            if (impact) fx.impactGlow?.takeIf { it.enabled }?.let {
                val center = end.subtract(forward.scale(minOf(0.025, length * 0.5)))
                billboard(center, it.size.toDouble(), sides, it.color?.let(::color) ?: tip, alpha)
            }
            if (quality >= 1) fx.energyRing?.takeIf { it.enabled }?.let { ring ->
                val count = ring.count.coerceIn(0, 32)
                val offset = if (ring.animated) (seconds + 0.5) % 1.0 else 0.5
                val size = radius * ring.size
                val rim = LaserBeamGeometry.circle(right.scale(size), vertical.scale(size), sides)
                val ringColor = ring.color?.let(::color) ?: body
                for (i in 0 until count) {
                    val center = start.add(delta.scale((i + offset) / count))
                    var previous = center.add(rim.last())
                    for (point in rim) {
                        val next = center.add(point)
                        ribbon(previous, next, ring.width.toDouble(), ringColor, alpha)
                        previous = next
                    }
                }
            }
            if (quality >= 2) fx.helix?.takeIf { it.enabled }?.let { coil ->
                val count = coil.count.coerceIn(0, 8)
                val turns = coil.turns.toDouble().coerceIn(-32.0, 32.0)
                val steps = ceil(abs(turns) * 12).toInt().coerceAtLeast(1)
                val size = radius * coil.radiusScale
                val coilColor = coil.color?.let(::color) ?: body
                for (i in 0 until count) {
                    val phase = i.toDouble() / count - seconds * coil.speed
                    var previous: Vec3? = null
                    for (j in 0..steps) {
                        val t = j.toDouble() / steps
                        val angle = TAU * (phase + turns * t)
                        val point = start.add(delta.scale(t)).add(right.scale(size * cos(angle)))
                            .add(vertical.scale(size * sin(angle)))
                        previous?.let { ribbon(it, point, coil.width.toDouble(), coilColor, alpha) }
                        previous = point
                    }
                }
            }
        }
    }

    private fun rgb(value: Int) = Vec3(
        ((value ushr 16) and 255) / 255.0, ((value ushr 8) and 255) / 255.0, (value and 255) / 255.0,
    )
}
