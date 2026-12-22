package com.atsuishio.superbwarfare.physics.tracked

import cn.solarmoon.spark_core.physics.articulation.MultiBodyQueries
import cn.solarmoon.spark_core.physics.articulation.Vector3d
import kotlin.math.abs
import kotlin.math.hypot

/** The velocity at the hub includes yaw and suspension motion, but not tread spin. */
internal class WheelPath(
    val x: Double, val bottom: Double, val z: Double, vx: Double, vz: Double,
    val radius: Double, val halfWidth: Double,
) {
    val speed = hypot(vx, vz)
    val dx = if (speed > 0.02) vx / speed else 0.0
    val dz = if (speed > 0.02) vz / speed else 0.0

    fun stopped() = if (speed == 0.0) this else WheelPath(x, bottom, z, 0.0, 0.0, radius, halfWidth)

    companion object {
        fun from(kin: MultiBodyQueries.TreeKinematics, link: Int, radius: Double, halfWidth: Double): WheelPath {
            val hub = kin.point(link, Vector3d.ZERO)
            val p = hub.position()
            val v = hub.velocity()
            return WheelPath(p.x(), p.y() - radius, p.z(), v.x(), v.z(), radius, halfWidth)
        }
    }
}

/** A one-cell crest, not its approach rectangle. Crossing the latter alone is a side pass. */
internal data class RampFace(
    val direction: RampDirection, val face: Double, val lane: Int, val low: Double, val high: Double,
) {
    val alongX = direction == RampDirection.EAST || direction == RampDirection.WEST
    val sign = if (direction == RampDirection.EAST || direction == RampDirection.SOUTH) 1 else -1

    fun needed(wheels: List<WheelPath>, run: Double, installed: Boolean, hull: List<HullPath> = emptyList()): Boolean {
        for (wheel in wheels) {
            if (wheel.bottom < low - 0.5 || wheel.bottom > high + 0.15) continue
            val distance = sign * (face - if (alongX) wheel.x else wheel.z)
            val lateral = if (alongX) wheel.z else wheel.x
            // Keep an existing supporting strip when braking on it or rolling over its crest.
            if (installed && distance > -wheel.radius && distance < run + wheel.radius &&
                lateral + wheel.halfWidth > lane && lateral - wheel.halfWidth < lane + 1) return true
            val normal = sign * if (alongX) wheel.dx else wheel.dz
            if (normal <= 0.0 || distance <= 0.0 || wheel.bottom >= high) continue
            val tangent = if (alongX) wheel.dz else wheel.dx
            // Clip the face segment against the forward swept strip in wheel coordinates.
            // Its two endpoints must satisfy both tests at the SAME point on the face.
            val reach = run + wheel.radius + 1.0 + 0.6 * wheel.speed
            if (distance > reach + wheel.halfWidth) continue
            var lo = maxOf(lane - lateral, (distance * tangent - wheel.halfWidth) / normal)
            var hi = minOf(lane + 1.0 - lateral, (distance * tangent + wheel.halfWidth) / normal)
            if (abs(tangent) > 1e-9) {
                val start = -distance * normal / tangent
                val end = (reach - distance * normal) / tangent
                lo = maxOf(lo, minOf(start, end))
                hi = minOf(hi, maxOf(start, end))
            } else if (distance > reach) continue
            if (hi - lo > 1e-6) return true
        }
        return hull.any { it.hits(this, run, installed) }
    }
}

/** Owned by one mesh build; after publication only read. Keep rejected faces too, so a
 * turn can enable a ramp without a block edit or a sampling-window shift. */
class WheelRampSelection internal constructor(
    private val paths: List<WheelPath>, previous: WheelRampSelection? = null,
    private val hull: List<HullPath> = emptyList(),
) {
    private val previousFaces = previous?.selected.orEmpty()
    private val candidates = HashMap<RampFace, Double>()
    private val selected = HashSet<RampFace>()

    internal fun accept(face: RampFace, run: Double): Boolean {
        candidates[face] = run
        if (!face.needed(paths, run, face in previousFaces, hull)) return false
        selected.add(face)
        return true
    }

    internal fun changed(wheels: List<WheelPath>, hull: List<HullPath> = emptyList()): Boolean = candidates.any { (face, run) ->
        val was = face in selected
        was != face.needed(wheels, run, was, hull)
    }

    internal fun stale(wheels: List<WheelPath>, hull: List<HullPath> = emptyList()): Boolean = selected.any { face ->
        !face.needed(wheels, candidates.getValue(face), face in previousFaces, hull)
    }
}
