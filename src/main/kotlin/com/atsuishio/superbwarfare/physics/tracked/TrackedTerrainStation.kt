package com.atsuishio.superbwarfare.physics.tracked

import com.jme3.math.Vector3f
import kotlin.math.abs

/** A fixed static-terrain chart through the actual ridge and parallel to gravity.
 * Independent of wheel pose, mesh winding and the clipped ridge's endpoints.
 * Only the opt-in native mechanism consumes it until full-belt integration. */
internal object TrackedTerrainStation {
    data class Plane(val normal: Vector3f, val coordinate: Float)

    fun fromEdge(point: Vector3f, edgeDirection: Vector3f, up: Vector3f): Plane? {
        if (!point.finite() || !edgeDirection.finite() || !up.finite()) return null
        val edgeLength = edgeDirection.length()
        val upLength = up.length()
        if (edgeLength < 1e-6f || upLength < 1e-6f) return null
        val normal = edgeDirection.mult(1f / edgeLength).cross(up.mult(1f / upLength))
        val length = normal.length()
        // A vertical ridge has no gravity-parallel station plane. Diagnose it;
        // choosing a world-axis fallback would invent a different constraint.
        if (length < 1e-4f) return null
        normal.divideLocal(length)
        val sign = when {
            abs(normal.z) > 1e-6f -> normal.z
            abs(normal.x) > 1e-6f -> normal.x
            else -> normal.y
        }
        if (sign < 0f) normal.negateLocal()
        return Plane(normal, normal.dot(point))
    }

    private fun Vector3f.finite() = x.isFinite() && y.isFinite() && z.isFinite()
}
