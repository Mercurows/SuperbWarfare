package com.atsuishio.superbwarfare.entity.vehicle.base

import com.atsuishio.superbwarfare.tools.OBB
import org.joml.Vector3d

internal object AutomationHit {
    /** Test the clicked vehicle only. A nearer hull blocks interaction with the far turret. */
    fun closest(boxes: List<OBB>, start: Vector3d, end: Vector3d): OBB? {
        var closest: OBB? = null
        var distance = Double.POSITIVE_INFINITY
        for (box in boxes) {
            val hit = box.clip(start, end).orElse(null) ?: continue
            val d = start.distanceSquared(hit)
            if (d < distance || (d == distance && box.part == OBB.Part.INTERACTIVE)) {
                closest = box
                distance = d
            }
        }
        return closest
    }
}
