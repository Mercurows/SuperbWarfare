package com.atsuishio.superbwarfare.physics.tracked

import net.minecraft.world.phys.Vec3
import org.joml.Quaterniondc
import org.joml.Vector3d

/** Velocity and virtual-work map for junctions computed in the non-spinning chassis plane.
 * These values are not yet used as production constraint rows. Wheel orientation/spin
 * does not enter circular tangency; chassis rotation and neighbouring centres do. */
internal object TrackedTangentKinematics {
    data class BodyJacobian(val linear: TrackedTangentGeometry.CenterJacobian,
                            val angular: TrackedTangentGeometry.CenterJacobian) {
        fun velocity(linearVelocity: Vec3, angularVelocity: Vec3): Vec3 =
            linear.velocity(linearVelocity).add(angular.velocity(angularVelocity))
        fun reaction(impulse: Vec3): Pair<Vec3, Vec3> = linear.reaction(impulse) to angular.reaction(impulse)
    }

    data class Junction(val point: Vec3, val chassis: BodyJacobian,
                        val wheels: List<BodyJacobian>)

    private val axes = listOf(Vec3(1.0, 0.0, 0.0), Vec3(0.0, 1.0, 0.0), Vec3(0.0, 0.0, 1.0))
    private val zero = TrackedTangentGeometry.CenterJacobian(Vec3.ZERO, Vec3.ZERO, Vec3.ZERO)

    fun evaluate(origin: Vec3, rotation: Quaterniondc, wheels: List<TrackedTangentGeometry.Circle>): List<Junction> {
        return evaluate(origin, rotation, wheels, false)
    }

    fun evaluatePins(origin: Vec3, rotation: Quaterniondc, wheels: List<TrackedTangentGeometry.Circle>): List<Junction> =
        evaluate(origin, rotation, wheels, true)

    /** A supported ridge is a zero-radius, static node of the same tangent
     * construction. Keeping the wheel-wheel chord after a real fold bends the
     * plate through its wheel instead of following the actual support lines. */
    fun evaluateSupportedPins(origin: Vec3, rotation: Quaterniondc,
                              wheels: List<TrackedTangentGeometry.Circle>, corners: Map<Int, Vec3>): List<Junction> {
        if (corners.isEmpty()) return evaluatePins(origin, rotation, wheels)
        val nodes = arrayListOf<TrackedTangentGeometry.Circle>()
        val wheelNodes = IntArray(wheels.size)
        for (wheel in wheels.indices) {
            wheelNodes[wheel] = nodes.size
            nodes += wheels[wheel]
            corners[wheel]?.let { nodes += TrackedTangentGeometry.Circle(it, 0.0) }
        }
        val evaluated = evaluatePins(origin, rotation, nodes)
        return wheelNodes.map { node -> evaluated[node].let { it.copy(wheels = wheelNodes.map(it.wheels::get)) } }
    }

    private fun evaluate(origin: Vec3, rotation: Quaterniondc, wheels: List<TrackedTangentGeometry.Circle>, includeGuides: Boolean): List<Junction> {
        fun rotate(v: Vec3): Vec3 = rotation.transform(Vector3d(v.x, v.y, v.z)).vec()
        fun inverse(v: Vec3): Vec3 = rotation.transformInverse(Vector3d(v.x, v.y, v.z)).vec()
        val local = wheels.map { it.copy(center = inverse(it.center.subtract(origin))) }
        val layout = TrackedTangentGeometry.lower(local)
        val points = if (includeGuides) listOf(layout.spans.first().start) + layout.junctions + layout.spans.last().end else layout.junctions
        val jacobians = if (includeGuides) TrackedTangentGeometry.pinJacobians(local) else TrackedTangentGeometry.junctionJacobians(local)
        fun columns(block: (Vec3) -> Vec3) = axes.map(block).let {
            TrackedTangentGeometry.CenterJacobian(it[0], it[1], it[2])
        }
        return points.mapIndexed { j, point ->
            val wheelRows = jacobians[j].map { localRow ->
                BodyJacobian(columns { rotate(localRow.velocity(inverse(it))) }, zero)
            }
            val worldLever = rotate(point)
            val frameLinear = columns { axis ->
                wheelRows.fold(axis) { sum, row -> sum.subtract(row.linear.velocity(axis)) }
            }
            val frameAngular = columns { axis ->
                wheelRows.indices.fold(axis.cross(worldLever)) { sum, i ->
                    sum.subtract(wheelRows[i].linear.velocity(axis.cross(wheels[i].center.subtract(origin))))
                }
            }
            Junction(origin.add(worldLever), BodyJacobian(frameLinear, frameAngular), wheelRows)
        }
    }

    private fun Vector3d.vec() = Vec3(x, y, z)
}
