package com.atsuishio.superbwarfare.physics.tracked

import cn.solarmoon.spark_core.physics.terrain.ExactTerrainBox
import com.atsuishio.superbwarfare.physics.tracked.TrackedArticulationLayout.Crease
import com.atsuishio.superbwarfare.physics.tracked.TrackedBoxTerrainCorners.BoxEdgeId
import com.atsuishio.superbwarfare.physics.tracked.TrackedBoxTerrainCorners.Crossing
import com.atsuishio.superbwarfare.physics.tracked.TrackedFoldGeometry.Section
import com.atsuishio.superbwarfare.tools.toVec3
import com.atsuishio.superbwarfare.tools.toVector3d
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.math.abs

/**
 * Crease of one road-wheel interval, chosen from the solved supports between physics steps.
 *
 * Without a supported terrain corner the interval lies straight (zero height). The crease then
 * gathers at the end the vehicle moves towards: the interval start, which is the front reference
 * point, when moving forward, and the interval end when reversing. Each half keeps at least
 * [TrackedArticulationLayout.MIN_HALF_LENGTH_M] (decision D1), so the fraction stays inside
 * [MIN_HALF_LENGTH_M / L, 1 - MIN_HALF_LENGTH_M / L] for the current chord length L. When the
 * vehicle is at rest the direction is undefined and the previous fraction is kept, so a resting
 * vehicle never moves its crease.
 *
 * With zero height both hulls stay collinear wherever the crease sits, so this choice changes the
 * material split between the two hulls but not the belt's shape or load path.
 */
internal object TrackedCreasePolicy {
    /**
     * A solved upward reaction on this interval and the associated point on the installed terrain.
     * [normalImpulseNs] is that contact's solved normal impulse (N*s, positive); it is evidence only and
     * no selection rule reads it.
     */
    data class Support(val box: ExactTerrainBox, val point: Vec3, val normalImpulseNs: Double = 0.0)

    /** Load the solved-support and fold-section classes during placement, ahead of the first contact callback. */
    fun preloadStepClasses() {
        val loader = TrackedCreasePolicy::class.java.classLoader
        Class.forName(Support::class.java.name, true, loader)
        Class.forName(Section::class.java.name, true, loader)
    }

    /**
     * Chassis speed along its forward axis below which travel has no direction, in m/s. It is far
     * above the rate of a resting vehicle (contact acceptance is 1e-8 m/s) and moves the belt
     * only 0.017 mm per 60 Hz step, so intentional motion always exceeds it.
     */
    const val STILL_SPEED_MPS = 1e-3

    /**
     * Next crease of an interval whose chord is [chordM] metres long, from the [previous] crease
     * and the chassis speed along its forward axis [forwardSpeedMps]. Positive speed is forward.
     */
    fun straight(previous: Crease, chordM: Double, forwardSpeedMps: Double): Crease {
        require(chordM.isFinite() && chordM > 0.0 && forwardSpeedMps.isFinite())
        val minimum = TrackedArticulationLayout.MIN_HALF_LENGTH_M / chordM
        // A chord shorter than two minimum halves cannot honour D1; keep the middle then.
        if (minimum >= 0.5) {
            return Crease(0.5, 0.0)
        }
        val fraction = when {
            forwardSpeedMps > STILL_SPEED_MPS -> minimum
            forwardSpeedMps < -STILL_SPEED_MPS -> 1.0 - minimum
            else -> previous.fraction.coerceIn(minimum, 1.0 - minimum)
        }
        return Crease(fraction, 0.0)
    }

    fun searchBounds(
        section: Section, installed: Crease, halfHeight: Double, halfWidth: Double, witnesses: List<Support>,
    ): AABB {
        val fold = section.center(installed)
        val belt = AABB(section.start, section.end).minmax(AABB(fold, fold)).inflate(halfHeight + halfWidth)
        return witnesses.fold(belt) { bounds, witness -> bounds.minmax(AABB(witness.point, witness.point)) }
    }

    /** Keep the first edge while it intersects this interval. Support comes from this substep's solved witnesses. */
    fun select(
        section: Section,
        boxes: List<ExactTerrainBox>,
        witnesses: List<Support>,
        engagement: TrackedFoldEngagement,
        forwardAlongInterval: Boolean,
    ): TrackedFoldEngagement.Selection<Crossing> {
        val crossings = TrackedBoxTerrainCorners.crossings(
            boxes, section.start.toVector3d(), section.planeNormal.toVector3d(),
        ).filter { crossing ->
            crossing.convex && crossing.faceNormals.any { it.y > 0.0 } &&
                section.station(crossing.point.toVec3()) in 0.0..section.length
        }
        return engagement.advance(crossings, forwardAlongInterval, Crossing::edgeId, {
            section.station(it.point.toVec3())
        }) { crossing, _ ->
            witnesses.any { onEdge(crossing.edgeId, it) }
        }
    }

    /** The installed collision seam must meet the real edge within the current minimum-length contract. */
    fun supportedCrease(section: Section, point: Vec3, halfHeight: Double, halfWidth: Double): Crease? {
        val crease = section.miter(point, halfHeight, halfWidth) ?: return null
        val minimum = TrackedArticulationLayout.MIN_HALF_LENGTH_M / section.length
        return crease.takeIf { it.fraction in minimum..(1.0 - minimum) }
    }

    private fun onEdge(edge: BoxEdgeId, witness: Support): Boolean {
        val firstAxis = (edge.axis + 1) % 3
        val secondAxis = (edge.axis + 2) % 3
        // The witness's collider must meet both planes of this convex edge exactly.
        if (bound(witness.box, firstAxis, edge.firstSide) != edge.first ||
            bound(witness.box, secondAxis, edge.secondSide) != edge.second
        ) return false

        val start = maxOf(edge.start, bound(witness.box, edge.axis, -1))
        val end = minOf(edge.end, bound(witness.box, edge.axis, 1))
        val along = coordinate(witness.point, edge.axis)
        return end > start && along >= start - roundoff(along, start) && along <= end + roundoff(along, end) &&
            coincides(coordinate(witness.point, firstAxis), edge.first) &&
            coincides(coordinate(witness.point, secondAxis), edge.second)
    }

    // World-double arithmetic in the published witness. Box identity and positive gaps use exact bounds.
    private fun coincides(point: Double, face: Double) = abs(point - face) <= roundoff(point, face)

    private fun roundoff(point: Double, face: Double) = 32.0 * Math.ulp(maxOf(1.0, abs(point), abs(face)))

    private fun coordinate(point: Vec3, axis: Int) = when (axis) {
        0 -> point.x
        1 -> point.y
        else -> point.z
    }

    private fun bound(box: ExactTerrainBox, axis: Int, side: Int) = when (axis) {
        0 -> if (side > 0) box.maxX else box.minX
        1 -> if (side > 0) box.maxY else box.minY
        else -> if (side > 0) box.maxZ else box.minZ
    }
}
