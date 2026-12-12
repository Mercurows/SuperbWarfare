package com.atsuishio.superbwarfare.client.renderer.laser

import com.mojang.blaze3d.vertex.VertexConsumer
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** POSITION_COLOR quads in the caller's local frame. The view matrix is never modified. */
internal class LaserBeamGeometry(private val buffer: VertexConsumer, private val matrix: Matrix4f) {
    fun vertex(point: Vec3, color: Vec3, alpha: Float) {
        buffer.vertex(matrix, point.x.toFloat(), point.y.toFloat(), point.z.toFloat())
            .color(color.x.toFloat(), color.y.toFloat(), color.z.toFloat(), alpha).endVertex()
    }

    /** Extrude one cross section, reusing its vertices across the glow, body and core. */
    fun tube(
        start: Vec3, end: Vec3, section: Array<Vec3>, scale: Double,
        color: Vec3, alpha: Float, endColor: Vec3 = color,
    ) {
        if (scale <= 0.0 || alpha <= 0f) return
        var offset = section[0].scale(scale)
        var a = start.add(offset)
        var b = end.add(offset)
        for (i in 1..section.size) {
            offset = section[i % section.size].scale(scale)
            val c = end.add(offset)
            val d = start.add(offset)
            vertex(a, color, alpha)
            vertex(b, endColor, alpha)
            vertex(c, endColor, alpha)
            vertex(d, color, alpha)
            a = d
            b = c
        }
    }

    /** View-facing strip. Both endpoints are relative to the camera, not to the muzzle. */
    fun ribbon(a: Vec3, b: Vec3, width: Double, color: Vec3, alpha: Float) {
        val normal = a.cross(b)
        val length = normal.length()
        if (length < 1e-10 || width <= 0.0) return
        val offset = normal.scale(width * 0.5 / length)
        vertex(a.add(offset), color, alpha)
        vertex(b.add(offset), color, alpha)
        vertex(b.subtract(offset), color, alpha)
        vertex(a.subtract(offset), color, alpha)
    }

    /** Inverse camera rotation is the transpose: use rows 0 and 1 as billboard axes. */
    fun billboard(center: Vec3, size: Double, sides: Int, color: Vec3, alpha: Float) {
        if (size <= 0.0) return
        val right = Vec3(matrix.m00().toDouble(), matrix.m10().toDouble(), matrix.m20().toDouble())
        val up = Vec3(matrix.m01().toDouble(), matrix.m11().toDouble(), matrix.m21().toDouble())
        val edge = circle(right.scale(size * 0.5), up.scale(size * 0.5), sides)
        val white = Vec3(1.0, 1.0, 1.0)
        var inner = center.add(edge.last().scale(0.3))
        var outer = center.add(edge.last())
        for (offset in edge) {
            val nextInner = center.add(offset.scale(0.3))
            val nextOuter = center.add(offset)
            vertex(center, white, alpha)
            vertex(inner, color, alpha * 0.55f)
            vertex(nextInner, color, alpha * 0.55f)
            vertex(center, white, alpha)
            vertex(inner, color, alpha * 0.55f)
            vertex(outer, color, 0f)
            vertex(nextOuter, color, 0f)
            vertex(nextInner, color, alpha * 0.55f)
            inner = nextInner
            outer = nextOuter
        }
    }

    companion object {
        fun circle(right: Vec3, up: Vec3, sides: Int) = Array(sides) { i ->
            val angle = i * 2.0 * PI / sides
            right.scale(cos(angle)).add(up.scale(sin(angle)))
        }

        fun rectangle(right: Vec3, up: Vec3) = arrayOf(
            right.add(up), up.subtract(right), right.add(up).scale(-1.0), right.subtract(up),
        )
    }
}
