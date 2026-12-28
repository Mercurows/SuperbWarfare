package com.atsuishio.superbwarfare.entity.vehicle

import org.joml.Matrix4d
import org.joml.Quaterniond
import org.joml.Vector3d
import kotlin.math.sqrt

/** Four suspended corners, in model space (blocks). The basket rim stays square. */
internal class AirSheepBasket {
    companion object {
        const val RIM_Y = 7.5 / 16
        const val DROP = 20.5 / 16
        private const val HALF = 10.5 / 16
        private const val FLARE = 3.0 / 16
        private val length = sqrt(DROP * DROP + 2 * FLARE * FLARE)

        fun corner(i: Int) = Vector3d(if (i < 2) HALF else -HALF, 0.0, if (i % 2 == 0) -HALF else HALF)
        fun anchor(i: Int) = corner(i).mul((HALF + FLARE) / HALF).add(0.0, RIM_Y + DROP, 0.0)
    }

    val center = Vector3d(0.0, RIM_Y, 0.0)
    val rotation = Quaterniond()
    private val rim = Array(4, ::corner)
    private val anchors = Array(4, ::anchor)
    private val points = Array(4) { Vector3d() }
    private val previous = Array(4) { Vector3d() }
    private val frame = Matrix4d()
    private val velocity = Vector3d()
    private var samples = 0
    private val right = Vector3d()
    private val back = Vector3d()
    private val up = Vector3d()
    private val delta = Vector3d()

    private fun reset() {
        center.set(0.0, RIM_Y, 0.0)
        rotation.identity()
        for (i in points.indices) {
            points[i].set(rim[i]).add(center)
            previous[i].set(points[i])
        }
    }

    fun step(current: Matrix4d) {
        val motion = current.getTranslation(Vector3d()).sub(frame.getTranslation(Vector3d()))
        if (samples == 0 || motion.lengthSquared() > 16.0) {
            frame.set(current)
            samples = 1
            reset()
            return
        }
        // Verlet integration in a translating frame. Constant speed adds no force.
        val force = Vector3d(0.0, -9.81 / 400.0, 0.0)
        if (samples > 1) force.add(velocity).sub(motion)
        velocity.set(motion)
        samples = 2
        val inverse = current.invertAffine(Matrix4d())
        inverse.transformDirection(force)
        val change = inverse.mul(frame)
        frame.set(current)
        for (i in points.indices) {
            val p = points[i]
            p.sub(previous[i], delta).mul(0.94)
            change.transformDirection(p, previous[i])
            change.transformDirection(delta)
            p.set(previous[i]).add(delta).add(force)
        }

        // Alternate tension-only distance constraints with a rigid fit of the rim.
        repeat(10) {
            center.zero()
            for (i in points.indices) {
                val p = points[i]
                p.sub(anchors[i], delta)
                val distance = delta.length()
                if (distance > length) p.set(anchors[i]).fma(length / distance, delta)
                center.add(p)
            }
            center.mul(0.25)
            right.set(points[0]).add(points[1]).sub(points[2]).sub(points[3])
            back.set(points[1]).add(points[3]).sub(points[0]).sub(points[2])
            back.cross(right, up).normalize()
            right.cross(up, back).normalize()
            rotation.identity().lookAlong(back.negate(), up)
            for (i in points.indices) rotation.transform(rim[i], points[i]).add(center)
        }
        // Discard degenerate fits or an inverted rig after a discontinuous body correction.
        if (!center.isFinite || !rotation.isFinite || up.y < 0.5 || center.y > RIM_Y + DROP * 0.7) reset()
    }
}
