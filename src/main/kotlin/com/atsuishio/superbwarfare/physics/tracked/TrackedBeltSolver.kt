package com.atsuishio.superbwarfare.physics.tracked

import com.jme3.bullet.PhysicsSpace
import java.util.IdentityHashMap

/** Spring2 locked rows use the world's joint ERP, ignoring motor StopErp.
 * Shared by continuous production belts and native fixtures. All calls run on
 * the space's physics thread; the last belt restores the pre-existing value. */
internal object TrackedBeltSolver {
    const val JOINT_ERP = .5f
    private class Request(val previous: Float) {
        val owners = java.util.Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
    }
    private val requests = IdentityHashMap<PhysicsSpace, Request>()

    @Synchronized
    fun acquire(space: PhysicsSpace, owner: Any) {
        val request = requests.getOrPut(space) { Request(space.solverInfo.jointErp()) }
        request.owners.add(owner)
        space.solverInfo.setJointErp(maxOf(request.previous, JOINT_ERP))
    }

    @Synchronized
    fun release(space: PhysicsSpace, owner: Any) {
        val request = requests[space] ?: return
        if (!request.owners.remove(owner)) return
        if (request.owners.isEmpty()) {
            space.solverInfo.setJointErp(request.previous)
            requests.remove(space)
        }
    }
}
