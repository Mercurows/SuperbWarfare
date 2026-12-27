package com.atsuishio.superbwarfare.physics.tracked

import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

/** Immutable assembly geometry only. Live links are never projected back onto this envelope. */
data class CompiledClosedBelt(
    val links: List<CompiledClosedBeltLink>,
    val pitchM: Double,
    val idlerOffsetM: Double,
    val maxBendDegrees: Double,
    val minInnerClearanceM: Double,
) {
    val lengthM: Double get() = links.size * pitchM
}

data class CompiledClosedBeltLink(val index: Int, val start: Vec3, val end: Vec3, val massKg: Double) {
    val center: Vec3 get() = start.add(end).scale(0.5)
    val pitchRad: Double get() = atan2(-(end.y - start.y), end.z - start.z)
    val lengthM: Double get() = start.distanceTo(end)
}

object TrackedClosedBeltCompiler {
    fun compile(side: CompiledTrackSide, envelope: CompiledEnvelopeBelt, pitchM: Double,
                declaredCount: Int, clearanceM: Double): CompiledClosedBelt {
        val wheels = side.beltWheels
        require(wheels.all { it.wrap == TrackWrap.OUTSIDE }) { "closed convex belt requires Outside wheel wraps" }
        val idler = wheels.indexOfFirst { it.role == TrackWheelRole.IDLER_GUIDE }
        require(idler >= 0)
        val tensioner = requireNotNull(wheels[idler].tensioner) { "closed belt requires an authored idler tensioner" }
        require(abs(abs(tensioner.axis.z) - 1.0) < 1e-6 && abs(tensioner.axis.y) < 1e-6 && abs(tensioner.axis.x) < 1e-6) {
            "closed belt tensioner must travel fore/aft"
        }
        val idlerZ = envelope.wheelCenters.getValue(wheels[idler].index).z
        val driveZ = envelope.wheelCenters.getValue(envelope.driveWheel).z
        require(tensioner.axis.z * (idlerZ - driveZ) < 0.0) {
            "tensioner Axis must point inward; spring preload pushes opposite the travel axis"
        }
        val half = envelope.thicknessM / 2
        val circles = wheels.map { wheel ->
            val c = envelope.wheelCenters.getValue(wheel.index)
            ClosedTrackLoopSolver.Circle(c.z, c.y,
                ClosedTrackLoopSolver.pinLocusRadius(wheel.radius, half, clearanceM, pitchM), wheel.radius)
        }
        val counts = if (declaredCount > 0) declaredCount..declaredCount
            else ClosedTrackLoopSolver.candidateCounts(circles, pitchM)
        val candidates = counts.mapNotNull { count ->
            ClosedTrackLoopSolver.solve(circles, pitchM, count, idler, tensioner.travel)
                ?.takeIf { it.valid && it.maxJointAngleDegrees <= Math.toDegrees(envelope.policy.maxBendRad) + 1e-6 }
        }
        val solved = requireNotNull(candidates.minByOrNull { abs(it.idlerOffset) }) {
            "equal-pitch loop cannot close inside the authored tensioner travel/angle limits"
        }
        require(abs(solved.idlerOffset) < tensioner.travel * 0.9) { "assembled idler leaves less than 10% travel reserve" }
        val pins = solved.pins.map { Vec3(side.belt.centerPlaneX, it.y, it.z) }
        val links = pins.indices.map { i ->
            CompiledClosedBeltLink(i, pins[i], pins[(i + 1) % pins.size], side.runMassTotalKg / pins.size)
        }
        // Check the finite inner face against every wheel, not just the pin locus.
        val minimum = links.minOf { link ->
            wheels.minOf { wheel ->
                var c = envelope.wheelCenters.getValue(wheel.index)
                if (wheel.index == wheels[idler].index) c = c.add(0.0, 0.0, solved.idlerOffset)
                val d = link.end.subtract(link.start)
                val u = c.subtract(link.start).dot(d).div(d.lengthSqr()).coerceIn(0.0, 1.0)
                val p = link.start.add(d.scale(u))
                hypot(p.y - c.y, p.z - c.z) - wheel.radius - half
            }
        }
        require(minimum >= -1e-5) { "closed belt inner face intersects a wheel by ${-minimum} m" }
        return CompiledClosedBelt(links, pitchM, solved.idlerOffset, solved.maxJointAngleDegrees, minimum)
    }
}

// MIGRATION-TODO(TRACK-03): native tensioner spring and drive actuators return with the tracked runtime in B6.
