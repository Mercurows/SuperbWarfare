package com.atsuishio.superbwarfare.physics.tracked

import cn.solarmoon.spark_core.physics.PhysicsSuspensionRow
import cn.solarmoon.spark_core.physics.SuspensionRowSpec
import cn.solarmoon.spark_core.physics.SuspensionRowState
import cn.solarmoon.spark_core.physics.body.PhysicsJoints
import com.jme3.bullet.joints.New6Dof
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Quaternion
import com.jme3.math.Vector3f
import kotlin.math.abs

/**
 * Splits a suspension row into a part the constraint solver carries and a part
 * the runtime still applies as a force.
 *
 * A sprung road wheel under a belt is a long chain: hull, spring, wheel, belt,
 * ground. A spring force applied from outside is integrated explicitly against a
 * 900 kg wheel and is only seen by the solver one step late. Measured on the
 * 99A rig (TrackedEnvelopeBeltNativeTest), the explicit rows leave about ten
 * times more residual creep at rest than the same spring held by the mount
 * joint itself (3.0 against 0.27 mm/s), because the joint's own spring row is
 * solved with every other row of the island.
 *
 * A wheel that is pushed on every update can never fall asleep: applying a force
 * wakes the body, so a parked vehicle whose road wheels carry explicit spring forces
 * stays awake for ever and keeps creeping at a few mm/s on the belt's ground friction.
 * With the spring in the joint, nothing is applied from outside while the wheel rides
 * in its normal range, and the vehicle can sleep.
 *
 * Adaptive belts keep the historical linear spring and mean damper in the mount
 * joint. [residual] returns exactly
 * the full row minus the joint's own spring and damper, but only once the wheel is
 * into its bump-stop range (and zero before, where compression and rebound damping
 * differ by ten per cent of critical and the joint carries their mean).
 * Fixed plates use [update] for the authored damping directions, bump stop and
 * signed force cap, all carried by one solver spring with no explicit residual.
 */
object TrackedSuspensionSprings {
    /** Same mount-frame travel and point-relative rate in production and native fixtures. */
    fun sample(chassis: PhysicsRigidBody, wheel: PhysicsRigidBody, frame: CompiledConstraintFrame): SuspensionRowState {
        val rotation = chassis.getPhysicsRotation(null)
        val offset = wheel.getPhysicsLocation(null).subtract(chassis.getPhysicsLocation(null))
        val local = rotation.inverse().toRotationMatrix().mult(offset, Vector3f()).subtractLocal(
            frame.origin.x.toFloat(), frame.origin.y.toFloat(), frame.origin.z.toFloat())
        val q = frame.rotation
        val frameRotation = Quaternion(q.x, q.y, q.z, q.w).normalizeLocal()
        val travel = frameRotation.inverse().toRotationMatrix().mult(local, Vector3f()).y
        val axis = rotation.mult(frameRotation).toRotationMatrix().mult(Vector3f.UNIT_Y, Vector3f())
        val hullAtWheel = if (!chassis.isDynamic) Vector3f() else chassis.getLinearVelocity(null)
            .add(chassis.getAngularVelocity(null).cross(offset, Vector3f()))
        val wheelVelocity = if (wheel.isDynamic) wheel.getLinearVelocity(null) else Vector3f()
        return SuspensionRowState(travel, wheelVelocity.subtract(hullAtWheel).dot(axis))
    }

    /** State-dependent coefficients keep the authored asymmetric damper and signed cap in the solver. */
    data class Coefficients(val stiffness: Float, val damping: Float)

    fun coefficients(row: SuspensionRowSpec, travelM: Float, rateMps: Float): Coefficients {
        if (!row.isUsable || !travelM.isFinite() || !rateMps.isFinite()) return Coefficients(0f, 0f)
        val travel = travelM.coerceIn(-row.travelDownM, row.travelUpM)
        val spring = row.stiffnessNPerM * travel + PhysicsSuspensionRow.bumpStop(row, travel)
        val damping = if (rateMps >= 0f) row.compressionDampingNsPerM else row.reboundDampingNsPerM
        val total = spring + damping * rateMps
        val capped = fullForce(row, travelM, rateMps)
        val scale = if (total != 0f) (capped / total).coerceIn(0f, 1f) else 1f
        var stiffness = (if (travelM != 0f) spring / travelM else row.stiffnessNPerM) * scale
        var nativeDamping = damping * scale
        // Spring2 bounds its row by both (spring+damper)*dt and damper*dt.
        // Opposing large components can cancel in the total, while leaving an
        // uncapped damper-only impulse. Preserve the signed total and cap both.
        val damperForce = nativeDamping * rateMps
        if (abs(damperForce) > row.maxForceN && travelM != 0f) {
            val bounded = damperForce.coerceIn(-row.maxForceN, row.maxForceN)
            nativeDamping = bounded / rateMps
            stiffness = (capped - bounded) / travelM
        }
        return Coefficients(stiffness, nativeDamping)
    }

    /** One native spring/damper, including bump stop and force cap; no explicit residual pair. */
    fun update(joint: New6Dof, row: SuspensionRowSpec, travelM: Float, rateMps: Float) {
        val c = coefficients(row, travelM, rateMps)
        joint.setStiffness(PhysicsJoints.LIN_Y, c.stiffness, false)
        joint.setDamping(PhysicsJoints.LIN_Y, c.damping, false)
    }

    /** Damper rate the joint carries: the mean of the row's two directions. */
    fun jointDamping(row: SuspensionRowSpec): Float =
        (row.compressionDampingNsPerM + row.reboundDampingNsPerM) * 0.5f

    /**
     * Enable the spring on the travel axis (the mount frame's Y) of [joint].
     * Equilibrium is zero travel, the bind pose, as for the explicit row. The
     * travel limits are already in the joint from [TrackedJointFactory].
     */
    fun configure(joint: New6Dof, row: SuspensionRowSpec) {
        joint.enableSpring(PhysicsJoints.LIN_Y, true)
        joint.setStiffness(PhysicsJoints.LIN_Y, row.stiffnessNPerM, false)
        joint.setDamping(PhysicsJoints.LIN_Y, jointDamping(row), false)
        joint.setEquilibriumPoint(PhysicsJoints.LIN_Y, 0f)
    }

    /** The full row force for [travelM] / [rateMps], as the explicit model computes it. */
    fun fullForce(row: SuspensionRowSpec, travelM: Float, rateMps: Float): Float =
        PhysicsSuspensionRow.force(row, SuspensionRowState(travelM, rateMps))

    /**
     * What the row asks beyond the joint's own spring and damper, newtons; zero while
     * the wheel is below the start of its bump stop.
     */
    fun residual(row: SuspensionRowSpec, travelM: Float, rateMps: Float): Float {
        if (travelM <= row.bumpStopTravelM) return 0f
        val full = fullForce(row, travelM, rateMps)
        if (!full.isFinite()) return 0f
        return full - (row.stiffnessNPerM * travelM + jointDamping(row) * rateMps)
    }
}
