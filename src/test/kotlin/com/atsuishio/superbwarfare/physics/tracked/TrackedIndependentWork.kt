package com.atsuishio.superbwarfare.physics.tracked

import com.jme3.bullet.objects.PhysicsRigidBody
import cn.solarmoon.spark_core.physics.constraint.NativeConstraintRows
import com.jme3.math.Vector3f
import kotlin.math.abs

/** Reconstructs midpoint impulse work independently from native work/momentum
 * totals, using material velocities and the pre-integration inertia frame. */
internal class TrackedIndependentWork(bodies: List<PhysicsRigidBody>) {
    private data class State(val raw: DoubleArray) {
        val linear = raw.copyOfRange(7,10)
        val angular = raw.copyOfRange(10,13)
        val inverseInertia = raw.copyOfRange(14,17)
        val mass = 1.0/raw[13]
        private val x=raw[3]; private val y=raw[4]; private val z=raw[5]; private val w=raw[6]
        private val scale=2.0/(x*x+y*y+z*z+w*w)
        private val columns = arrayOf(
            doubleArrayOf(1-scale*(y*y+z*z),scale*(x*y+z*w),scale*(x*z-y*w)),
            doubleArrayOf(scale*(x*y-z*w),1-scale*(x*x+z*z),scale*(y*z+x*w)),
            doubleArrayOf(scale*(x*z+y*w),scale*(y*z-x*w),1-scale*(x*x+y*y)))
        fun kinetic(velocity: DoubleArray, spin: DoubleArray): Double {
            var energy = (0..2).sumOf { .5 * mass * velocity[it] * velocity[it] }
            for (local in 0..2) {
                val component = (0..2).sumOf { columns[local][it] * spin[it] }
                energy += .5 * component * component / inverseInertia[local]
            }
            return energy
        }
    }
    private val states = bodies.filter { it.isDynamic }.associateWith {
        State(NativeConstraintRows.bodyState(it))
    }

    data class Reconciliation(val linearDeltaJ: Double, val angularDeltaJ: Double,
                              val linearWorkJ: Double, val angularWorkJ: Double, val signedResidualJ: Double) {
        val linearResidualJ get() = linearDeltaJ - linearWorkJ
        val angularResidualJ get() = angularDeltaJ - angularWorkJ
        val errorJ get() = abs(signedResidualJ)
    }

    fun error(evidence: TrackedNativeMechanism.SolveEvidence, gravity: Vector3f, dt: Float): Double =
        reconcile(evidence, gravity, dt).errorJ

    /** Decompose actual readback without changing integration or the work gate. */
    fun reconcile(evidence: TrackedNativeMechanism.SolveEvidence, gravity: Vector3f, dt: Float): Reconciliation {
        val count = evidence.participants.size
        require(evidence.coefficients.size % (count * 6) == 0)
        val rows = evidence.coefficients.size / (count * 6)
        require(evidence.rowImpulses.size == count * 6 + rows)
        require(evidence.contactImpulses.size == count * 6 + 4)
        var linearDelta = 0.0; var angularDelta = 0.0
        var linearWork = 0.0; var angularWork = 0.0
        var totalDelta = 0.0; var totalWork = 0.0
        for ((i, body) in evidence.participants.withIndex()) {
            val state = states.getValue(body)
            val solved = NativeConstraintRows.bodyState(body)
            val velocity = solved.copyOfRange(7,10); val spin = solved.copyOfRange(10,13)
            // Keep the original complete kinetic calculation intact. Linear
            // and angular partitions are diagnostics only, never audit inputs.
            val delta = state.kinetic(velocity, spin) - state.kinetic(state.linear, state.angular)
            totalDelta += delta
            val translation = (0..2).sumOf { axis -> .5 * state.mass *
                (velocity[axis].toDouble() * velocity[axis] - state.linear[axis].toDouble() * state.linear[axis]) }
            linearDelta += translation
            angularDelta += delta - translation
            for (axis in 0..5) {
                var impulse = evidence.contactImpulses[i * 6 + axis].toDouble()
                if (axis < 3) impulse += state.mass * state.raw[17+axis] * dt.toDouble()
                for (row in 0 until rows)
                    impulse += evidence.coefficients[(row * count + i) * 6 + axis].toDouble() * evidence.rowImpulses[count * 6 + row]
                val average = if (axis < 3) (state.linear[axis].toDouble() + velocity[axis]) * .5
                    else (state.angular[axis - 3].toDouble() + spin[axis - 3]) * .5
                if (axis < 3) linearWork += impulse * average else angularWork += impulse * average
                totalWork += impulse * average
            }
        }
        return Reconciliation(linearDelta, angularDelta, linearWork, angularWork, totalDelta - totalWork)
    }
}
