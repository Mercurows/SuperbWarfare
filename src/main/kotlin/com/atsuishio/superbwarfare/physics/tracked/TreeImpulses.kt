package com.atsuishio.superbwarfare.physics.tracked

import cn.solarmoon.spark_core.physics.articulation.MultiBodyAttachment
import cn.solarmoon.spark_core.physics.articulation.MultiBodyQueries
import cn.solarmoon.spark_core.physics.articulation.Vector3d
import com.jme3.bullet.MultiBody
import com.jme3.bullet.MultiBodySpace
import net.minecraft.world.phys.Vec3
import org.joml.Quaterniond
import org.joml.Quaternionf
import kotlin.math.abs
import java.util.Queue

/** An instantaneous load queued by the game thread and consumed by the next physics step. */
internal sealed interface TreeImpulseEvent {
    /**
     * Firing recoil. With [drivesBarrelSlide] the impulse [impulseNs] acts on the sliding
     * barrel along its live rearward axis and [worldDirection] / [worldPoint] are only the
     * fallback for a tree without a gun mount. Otherwise it is a light kick along
     * [worldDirection] at [worldPoint], on the cradle when [onCradle] and else on the turret.
     */
    data class Recoil(
        val impulseNs: Double,
        val worldDirection: Vec3,
        val worldPoint: Vec3?,
        val drivesBarrelSlide: Boolean,
        val onCradle: Boolean,
    ) : TreeImpulseEvent

    /** Explosions, collisions and other pushes on the hull; a null point means the hull origin. */
    data class External(val impulse: Vec3, val worldPoint: Vec3?) : TreeImpulseEvent

    /** A requested change of hull angular velocity, world frame, rad/s. */
    data class HullSpin(val deltaAngularVelocity: Vec3) : TreeImpulseEvent
}

/** Applies world-frame loads to one admitted multibody tree. Physics thread only. */
internal object TreeImpulses {
    const val BASE_LINK = -1

    /**
     * Applies and removes every queued load. [mount] takes the recoil when the tree has a
     * gun mount; [hullInertia] is the hull's own principal inertia, kg m^2, and
     * [rotation] its current orientation, both used for requested hull spins.
     */
    fun applyQueued(
        source: Queue<TreeImpulseEvent>,
        space: MultiBodySpace,
        tree: MultiBody,
        query: MultiBodyQueries,
        mount: TurretArticulationController?,
        hullInertia: Vector3d,
        rotation: Quaternionf,
    ) {
        while (true) {
            when (val event = source.poll() ?: break) {
                is TreeImpulseEvent.Recoil -> {
                    if (mount != null) {
                        mount.applyRecoil(space, tree, query, event)
                    } else if (event.worldDirection.lengthSqr() > 1.0e-12) {
                        point(
                            space, tree, query, BASE_LINK,
                            event.worldDirection.normalize().scale(event.impulseNs), event.worldPoint,
                        )
                    }
                }
                is TreeImpulseEvent.External ->
                    point(space, tree, query, BASE_LINK, event.impulse, event.worldPoint)
                is TreeImpulseEvent.HullSpin -> {
                    // dL = R * I_hull * R^-1 * dw. Only the hull's own inertia is used, so the
                    // spin actually gained is somewhat smaller once turret and wheels are carried.
                    val toWorld = Quaterniond(rotation)
                    val local = org.joml.Vector3d(
                        event.deltaAngularVelocity.x, event.deltaAngularVelocity.y, event.deltaAngularVelocity.z,
                    )
                    Quaterniond(toWorld).conjugate().transform(local)
                    local.mul(hullInertia.x(), hullInertia.y(), hullInertia.z())
                    toWorld.transform(local)
                    hullCouple(space, tree, query, Vec3(local.x, local.y, local.z))
                }
            }
        }
    }

    fun point(
        space: MultiBodySpace,
        tree: MultiBody,
        query: MultiBodyQueries,
        link: Int,
        impulse: Vec3,
        worldPoint: Vec3?,
    ) {
        if (!impulse.isFiniteVector()) return
        val at = worldPoint?.takeIf { it.isFiniteVector() }?.toArticulation()
            ?: query.point(MultiBodyQueries.Point(link, Vector3d.ZERO)).position()
        MultiBodyAttachment.applyPointImpulse(space, tree, link, impulse.toArticulation(), at)
    }

    /**
     * Core has no direct angular impulse, so apply a force couple about the hull origin:
     * +f at +r and -f at -r give zero linear and exactly `2 r x f` angular momentum.
     */
    fun hullCouple(space: MultiBodySpace, tree: MultiBody, query: MultiBodyQueries, angularMomentum: Vec3) {
        if (!angularMomentum.isFiniteVector() || angularMomentum.lengthSqr() <= 1.0e-12) return
        val axis = angularMomentum.normalize()
        val helper = if (abs(axis.y) < 0.9) Vec3(0.0, 1.0, 0.0) else Vec3(1.0, 0.0, 0.0)
        val arm = axis.cross(helper).normalize()
        val force = angularMomentum.cross(arm).scale(0.5)
        val origin = query.point(MultiBodyQueries.Point(BASE_LINK, Vector3d.ZERO)).position().toMinecraft()
        point(space, tree, query, BASE_LINK, force, origin.add(arm))
        point(space, tree, query, BASE_LINK, force.scale(-1.0), origin.subtract(arm))
    }

    private fun Vec3.isFiniteVector(): Boolean = x.isFinite() && y.isFinite() && z.isFinite()
}
