package com.atsuishio.superbwarfare.physics.ground

import cn.solarmoon.spark_core.physics.articulation.MultiBodyQueries
import cn.solarmoon.spark_core.physics.articulation.Vector3d
import com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainSurface
import com.jme3.bullet.MultiBody
import com.jme3.bullet.objects.MultiBodyCollider
import kotlin.math.sqrt

/** Compare both meshes at the *same* wheel pose: driving onto an existing step is not a terrain edit. */
internal class WheelTerrainRecovery {
    private var installed: TrackedTerrainSurface? = null

    fun replace(surface: TrackedTerrainSurface?): Change? {
        val previous = installed
        installed = surface
        return if (previous == null || surface == null || previous === surface) null else Change(previous, surface)
    }

    class Change(private val before: TrackedTerrainSurface, private val after: TrackedTerrainSurface) {
        var lift = 0.0
            private set

        fun wheel(kin: MultiBodyQueries.TreeKinematics, link: Int, radius: Double, halfWidth: Double) {
            sample(kin.position(link), kin.direction(link, AXLE), radius, halfWidth)
        }

        // A block may catch only the outer tread, or straddle two neighbouring road wheels.
        fun sample(hub: Vector3d, axle: Vector3d, radius: Double, halfWidth: Double) {
            val horizontal = sqrt(axle.x() * axle.x() + axle.z() * axle.z())
            if (horizontal < 0.7) return
            val x = axle.x() / horizontal
            val z = axle.z() / horizontal
            for (side in -1..1) {
                val lateral = side * halfWidth * 0.9
                for (end in -1..1) {
                    val along = end * radius * 0.65
                    val down = sqrt(radius * radius - along * along)
                    val bottom = hub.y() + lateral * axle.y() - down * horizontal
                    val across = lateral * horizontal + down * axle.y()
                    val px = hub.x() + x * across - z * along
                    val pz = hub.z() + z * across + x * along
                    // A newly predicted approach is not a solid block placed inside the wheel.
                    val top = after.supportHeightAt(px, pz, bottom + MIN_DEPTH, bottom + MAX_DEPTH, includeRamps = false) ?: continue
                    val old = before.supportHeightAt(px, pz, bottom - 1.0, bottom + MAX_DEPTH)
                    if (old != null && top - old < MIN_DEPTH) continue
                    // One translation for the entire articulation, never a sum of wheel impulses.
                    lift = maxOf(lift, top - bottom + CLEARANCE)
                }
            }
        }

        fun apply(tree: MultiBody, colliders: List<MultiBodyCollider>) {
            if (lift <= 0.0) return
            val delta = lift.toFloat()
            tree.setBaseLocation(tree.baseLocation(null).addLocal(0f, delta, 0f))
            // Bullet normally synchronizes link colliders after integration. Move them before
            // narrow phase too, without changing joint positions or injecting launch velocity.
            for (collider in colliders) {
                val p = collider.getPhysicsLocationDp(null)
                p.y += delta.toDouble()
                collider.setPhysicsLocationDp(p)
            }
        }
    }

    private companion object {
        val AXLE = Vector3d(1.0, 0.0, 0.0)
        const val MIN_DEPTH = 0.08 // tolerate contact margins and ordinary suspension sag
        const val MAX_DEPTH = 1.12 // one new block plus existing contact penetration
        const val CLEARANCE = 0.01
    }
}
