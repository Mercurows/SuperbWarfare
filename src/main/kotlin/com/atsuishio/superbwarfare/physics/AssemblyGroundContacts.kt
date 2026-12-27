package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.physics.terrain.SmoothTerrainContactMath
import com.jme3.math.Vector3f

/** Physics-thread contact history in assembly attachment order. */
internal class AssemblyGroundContacts(size: Int) {
    private val observed = BooleanArray(size)
    private val supported = BooleanArray(size)

    fun observe(index: Int, normal: Vector3f, distance: Float) {
        if (SmoothTerrainContactMath.isRawTerrainGrounded(normal, distance)) observed[index] = true
    }

    inline fun finishStep(active: (Int) -> Boolean, enabled: (Int) -> Boolean, platform: (Int) -> Boolean): Boolean {
        var grounded = false
        for (i in observed.indices) {
            // Sleeping bodies may stop emitting callbacks. Never infer contact from sleep alone.
            val collidable = enabled(i)
            supported[i] = collidable && (observed[i] || (supported[i] && !active(i)))
            observed[i] = false
            if (supported[i] || (collidable && platform(i))) grounded = true
        }
        return grounded
    }
}
