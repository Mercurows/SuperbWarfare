package com.atsuishio.superbwarfare.entity.vehicle.utils

import org.joml.Matrix4d
import org.joml.Matrix4dc
import org.joml.Vector3d
import org.joml.Vector3dc

/** Direction-frame conversion and render compensation; never mutates the supplied snapshot. */
object VehicleShotDirection {
    fun toRenderedWorld(
        source: String,
        logicalDirection: Vector3dc,
        logicalHull: Matrix4dc,
        renderedHull: Matrix4dc,
    ): Vector3d {
        val direction = Vector3d(logicalDirection)
        // Velocity is already a world-space axis, not a hull-local weapon orientation.
        if (source == "DeltaMovement") return direction
        Matrix4d(logicalHull).invert().transformDirection(direction)
        return renderedHull.transformDirection(direction)
    }
}
