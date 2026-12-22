package com.atsuishio.superbwarfare.physics.tracked

import com.atsuishio.superbwarfare.physics.CollisionPart
import com.atsuishio.superbwarfare.physics.rotate
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import kotlin.math.abs
import kotlin.math.hypot

/** One committed chassis child, in world space. Never fill the gaps between compound children. */
internal class HullPath(
    part: CollisionPart, private val pivot: Vec3, rotation: Quaternionf,
    private val velocity: Vec3, private val yawRate: Double,
) {
    private val center = pivot.add(rotation.rotate(part.center))
    private val orientation = Quaternionf(rotation).mul(part.rotation).normalize()
    private val half = part.half
    private val radius = half.length()
    // Limit the tangent approximation to a short arc, especially during slow pivots.
    private val turnHorizon = minOf(0.8, 0.35 / maxOf(abs(yawRate), 1e-6))
    private val linearSpeed = hypot(velocity.x, velocity.z)

    private class Axis(val n: Vec3, val extent: Double)

    // The 15 separating axes for an OBB and an axis-aligned box (the riser has zero
    // depth). Defer projections until a nearby candidate actually needs this child.
    private val axes by lazy {
        val world = arrayOf(Vec3(1.0, 0.0, 0.0), Vec3(0.0, 1.0, 0.0), Vec3(0.0, 0.0, 1.0))
        val local = world.map { orientation.rotate(it) }
        val directions = world.toMutableList()
        directions.addAll(local)
        for (a in local) for (b in world) {
            val cross = a.cross(b)
            if (cross.lengthSqr() > 1e-10) directions.add(cross.normalize())
        }
        directions.map { n -> Axis(n, abs(n.dot(local[0])) * half.x +
            abs(n.dot(local[1])) * half.y + abs(n.dot(local[2])) * half.z) }.toTypedArray()
    }

    fun hits(face: RampFace, run: Double, installed: Boolean): Boolean {
        if (center.y - radius >= face.high || center.y + radius <= face.low) return false
        val x = if (face.alongX) face.face else face.lane + 0.5
        val z = if (face.alongX) face.lane + 0.5 else face.face
        val dx = x - center.x
        val dz = z - center.z
        val dy = (face.high + face.low) * 0.5 - center.y
        val hy = (face.high - face.low) * 0.5
        val hx = if (face.alongX) 0.0 else 0.5
        val hz = if (face.alongX) 0.5 else 0.0
        // Keep support when stopped on the approach, but never create one from this test.
        if (installed && abs(dx) < radius + run + hx && abs(dz) < radius + run + hz) {
            val rx = if (face.alongX) run * 0.5 else 0.0
            val rz = if (face.alongX) 0.0 else run * 0.5
            if (intersects(dx - face.sign * rx, dy, dz - face.sign * rz, hx + rx, hy, hz + rz, 0.0, 0.0)) return true
        }

        // Linearize yaw at the candidate, not the COM: opposite ends of a pivoting
        // chassis advance in opposite directions even with zero translational speed.
        val turnX = yawRate * (z - pivot.z)
        val turnZ = -yawRate * (x - pivot.x)
        val vx = velocity.x + turnX
        val vz = velocity.z + turnZ
        if (face.sign * (if (face.alongX) vx else vz) <= 0.02) return false
        val duration = 0.6 + (run + 1.0) / maxOf(linearSpeed, hypot(vx, vz))
        val turnTime = minOf(duration, turnHorizon)
        val travelX = velocity.x * duration + turnX * turnTime
        val travelZ = velocity.z * duration + turnZ * turnTime
        if (face.sign * (if (face.alongX) travelX else travelZ) <= 0.0) return false
        if (abs(dx) >= radius + hx + abs(travelX) || abs(dz) >= radius + hz + abs(travelZ)) return false
        return intersects(dx, dy, dz, hx, hy, hz, travelX, travelZ)
    }

    /** Clip one common travel interval, not just the bounding box of both endpoints. */
    private fun intersects(dx: Double, dy: Double, dz: Double, hx: Double, hy: Double, hz: Double,
                           travelX: Double, travelZ: Double): Boolean {
        var enter = 0.0
        var exit = 1.0
        for (axis in axes) {
            val n = axis.n
            val extent = axis.extent + abs(n.x) * hx + abs(n.y) * hy + abs(n.z) * hz - 1e-6
            val gap = n.x * dx + n.y * dy + n.z * dz
            val travel = n.x * travelX + n.z * travelZ
            if (abs(travel) < 1e-9) {
                if (abs(gap) >= extent) return false
            } else {
                val a = (gap - extent) / travel
                val b = (gap + extent) / travel
                enter = maxOf(enter, minOf(a, b))
                exit = minOf(exit, maxOf(a, b))
                if (enter >= exit) return false
            }
        }
        return true
    }
}
