package com.atsuishio.superbwarfare.physics.tracked

import net.minecraft.world.phys.Vec3
import kotlin.math.*

/** Two extensible plates share each interval's physical fold. Both outer ends
 * follow their wheels' bottom tangents; adjacent intervals share that endpoint. */
object TrackedSplitRunGeometry {
    fun wheelOrder(envelope: CompiledEnvelopeBelt): List<Int> =
        listOf(envelope.front.startWheel) + envelope.roadFeet.map { it.wheelIndex } + envelope.rear.endWheel

    /** Lower path at the compiled wheel centres, in chassis-local metres. */
    internal fun neutralLayout(side: CompiledTrackSide, envelope: CompiledEnvelopeBelt): TrackedTangentGeometry.Layout {
        val wheels = side.wheels.associateBy { it.index }
        val halfThickness = envelope.thicknessM / 2.0
        val circles = wheelOrder(envelope).map { index ->
            TrackedTangentGeometry.Circle(envelope.wheelCenters.getValue(index), wheels.getValue(index).radius + halfThickness)
        }
        return TrackedTangentGeometry.lower(circles)
    }

    fun compile(side: CompiledTrackSide, envelope: CompiledEnvelopeBelt,
                maxBendRad: Double, inertiaScale: Double): List<CompiledPhysicalRun> {
        val links = arrayListOf<CompiledPhysicalLink>()
        val targets = linkedMapOf<Int, Int>()
        val travel = side.wheels.filter { it.isSuspended }.maxOf {
            it.suspension.travelUp + it.suspension.travelDown
        }
        fun rotation(a: Vec3, b: Vec3): CompiledRotation {
            val angle = atan2(-(b.y - a.y), b.z - a.z)
            return CompiledRotation(sin(angle / 2).toFloat(), 0f, 0f, cos(angle / 2).toFloat())
        }
        fun add(a: Vec3, b: Vec3, direction: Int, wheel: Int? = null) {
            val length = a.distanceTo(b)
            val half = length / 2
            val origin = if (direction > 0) a else if (direction < 0) b else a.add(b).scale(.5)
            if (wheel != null) targets[links.size] = wheel
            links += CompiledPhysicalLink(origin, rotation(a, b),
                Vec3(envelope.widthM / 2, envelope.thicknessM / 2, half), length,
                startPin = Vec3(0.0, 0.0, if (direction > 0) 0.0 else if (direction < 0) -length else -half),
                endPin = Vec3(0.0, 0.0, if (direction > 0) length else if (direction < 0) 0.0 else half),
                shapeCenter = Vec3(0.0, 0.0, direction * half), stretchDirection = direction,
                minLengthM = if (direction == 0) length else max(.05, length - travel),
                maxLengthM = if (direction == 0) length else length + travel)
        }
        val roads = envelope.roadFeet
        val layout = neutralLayout(side, envelope)
        val stations = layout.junctions
        add(layout.spans.first().start, stations.first(), 1, roads.first().wheelIndex)
        for (i in 0 until roads.lastIndex) {
            val a = stations[i]; val b = stations[i + 1]; val fold = a.add(b).scale(.5)
            // Body mass remains on its captured wheel tangent. Moving the fold
            // changes material extents/pivots, not the origins of two masses.
            add(a, fold, 1, roads[i].wheelIndex)
            add(fold, b, -1, roads[i + 1].wheelIndex)
            for (index in links.lastIndex - 1..links.lastIndex) links[index] = links[index].copy(
                minLengthM = 0.0, maxLengthM = a.distanceTo(b) + travel)
        }
        val rear = links.size
        add(stations.last(), layout.spans.last().end, -1, roads.last().wheelIndex)
        // Fixed return and guide wraps are animation only. Keep the complete
        // authored belt mass on the twelve actual moving plates.
        val length = links.sumOf { it.massKg }
        val masses = links.map { it.massKg / length * side.runMassTotalKg }.toMutableList()
        masses[masses.lastIndex] += side.runMassTotalKg - masses.sum()
        val weighted = links.mapIndexed { i, link -> link.copy(massKg = masses[i]) }
        fun local(i: Int, p: Vec3): Vec3 {
            val link = weighted[i]
            val angle = -2 * atan2(link.rotation.x.toDouble(), link.rotation.w.toDouble())
            val d = p.subtract(link.center)
            return Vec3(d.x, cos(angle) * d.y - sin(angle) * d.z, sin(angle) * d.y + cos(angle) * d.z)
        }
        fun inverse(q: CompiledRotation) = CompiledRotation(-q.x, -q.y, -q.z, q.w)
        val hinges = arrayListOf<CompiledPhysicalHinge>()
        fun pin(a: Int, b: Int, point: Vec3, limit: Double) {
            hinges += CompiledPhysicalHinge(a, b, local(a, point), local(b, point),
                inverse(weighted[a].rotation), inverse(weighted[b].rotation), limit)
        }
        for (i in 0 until roads.lastIndex) pin(1 + 2 * i, 2 + 2 * i,
            stations[i].add(stations[i + 1]).scale(.5), maxBendRad)
        for (i in 0..roads.lastIndex) {
            val a = if (i == 0) 0 else 2 * i
            val b = if (i == roads.lastIndex) rear else 1 + 2 * i
            hinges += CompiledPhysicalHinge(a, b, Vec3.ZERO, Vec3.ZERO,
                inverse(weighted[a].rotation), inverse(weighted[b].rotation), maxBendRad,
                variableEnds = true)
        }
        val externals = arrayListOf<CompiledExternalJoint>()
        fun ref(kind: CompiledBodyKind, ordinal: Int) = CompiledBodyRef(kind, side.side, ordinal)
        for ((link, point) in listOf(0 to layout.spans.first().start, rear to layout.spans.last().end)) {
            externals += CompiledExternalJoint(link, CompiledJointPlan("${side.side}_fixed_guide_$link",
                ref(CompiledBodyKind.CHASSIS, -1), ref(CompiledBodyKind.RUN, 0),
                CompiledConstraintFrame(point), CompiledConstraintFrame(Vec3.ZERO),
                List(3) { CompiledAxisLimit.Locked },
                listOf(CompiledAxisLimit.Free, CompiledAxisLimit.Locked, CompiledAxisLimit.Locked), false))
        }
        for ((link, wheelIndex) in targets) {
            val plate = weighted[link]
            val bottom = link > 0 && link < weighted.lastIndex
            val pin = if (bottom) Vec3.ZERO else if (plate.stretchDirection > 0) plate.endPin else plate.startPin
            val lower = plate.stretchDirection * (plate.minLengthM - plate.halfExtents.z * 2)
            val upper = plate.stretchDirection * (plate.maxLengthM - plate.halfExtents.z * 2)
            // The axial material row has no transverse lock. A separate joint
            // below captures the changing endpoint with its current moment arm.
            externals += CompiledExternalJoint(link, CompiledJointPlan("${side.side}_tangent_${link}_$wheelIndex",
                ref(CompiledBodyKind.RUN, 0), ref(CompiledBodyKind.WHEEL, wheelIndex),
                CompiledConstraintFrame(pin),
                CompiledConstraintFrame(Vec3.ZERO, plate.rotation),
                listOf(CompiledAxisLimit.Free, CompiledAxisLimit.Free,
                    if (bottom) CompiledAxisLimit.Free else CompiledAxisLimit.Limited(min(lower, upper), max(lower, upper))),
                List(3) { CompiledAxisLimit.Free }, true), wheelIndex)
            // Keep the axial material row separate from the changing endpoint.
            // The wheel is frame A; only frame B's physical plate pin moves.
            externals += CompiledExternalJoint(link, CompiledJointPlan("${side.side}_capture_${link}_$wheelIndex",
                ref(CompiledBodyKind.WHEEL, wheelIndex), ref(CompiledBodyKind.RUN, 0),
                CompiledConstraintFrame(Vec3.ZERO), CompiledConstraintFrame(pin),
                listOf(CompiledAxisLimit.Locked, CompiledAxisLimit.Locked,
                    if (bottom) CompiledAxisLimit.Locked else CompiledAxisLimit.Free),
                List(3) { CompiledAxisLimit.Free }, true), tangentCaptureWheel = wheelIndex)
        }
        return listOf(CompiledPhysicalRun(0, "wheel_anchored_pairs", weighted, hinges, externals, inertiaScale))
    }
}
