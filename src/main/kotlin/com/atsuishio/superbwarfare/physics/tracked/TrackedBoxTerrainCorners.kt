package com.atsuishio.superbwarfare.physics.tracked

import cn.solarmoon.spark_core.physics.terrain.ExactTerrainBox
import org.joml.Vector3d

/**
 * Real terrain edges crossed by a tracked belt's centre plane, read from the exact union of Core's
 * installed, axis-aligned terrain boxes (plan K4; exchanges 0228, 0230, 0233). Pure function of the boxes:
 * no mesh, no slope threshold and no quantisation in any geometric or identity decision.
 *
 * For every box edge whose closed extent contains the plane's crossing, the four quadrants around the edge
 * (in the two axes across it) are classified on each side of the crossing along the edge: a quadrant is
 * solid when some box covers the open quadrant next to the edge on that side. Boundaries are compared
 * exactly: terrain boxes are dyadic (D8-B), so equal boundaries are equal numbers and a real gap, however
 * small, is a nonzero difference.
 *  - The same pattern on both sides is a local edge profile (also where the crossing lies on a box
 *    boundary along the edge and the edge continues into the next box); different patterns are a real
 *    vertex of the union and are skipped.
 *  - One solid quadrant: a convex (crest) edge; three: a concave (foot) edge. Two adjacent solid quadrants
 *    (a flat face or a closed seam), two diagonal ones, none or four are not edges.
 *
 * Identity ([BoxEdgeId]): the edge axis, its exact transverse coordinates, the exposed side across each
 * transverse axis and the maximal interval along the edge over which the same profile holds, across box
 * boundaries. A different box partition of the same union keeps the identity; a window clip changes the
 * interval but [BoxEdgeId.continues] holds while the intervals overlap with positive length. Units: metres,
 * world coordinates, double precision.
 */
internal object TrackedBoxTerrainCorners {
    /**
     * Exact identity of one edge of the box union. [first] and [second] are the transverse coordinates on the
     * axes (axis + 1) % 3 and (axis + 2) % 3, [firstSide] and [secondSide] the outward side (+1 or -1) of the
     * exposed face across each of them, [start] < [end] the extent along [axis].
     */
    data class BoxEdgeId(
        val axis: Int,
        val first: Double,
        val second: Double,
        val firstSide: Int,
        val secondSide: Int,
        val convex: Boolean,
        val start: Double,
        val end: Double,
    ) : TrackedEdgeIdentity {
        /** The same supporting line, faces and profile, with extents overlapping over a positive length. */
        override fun continues(other: TrackedEdgeIdentity): Boolean {
            if (other !is BoxEdgeId) {
                return false
            }
            val sameEdge = axis == other.axis && first == other.first && second == other.second &&
                firstSide == other.firstSide && secondSide == other.secondSide && convex == other.convex
            return sameEdge && minOf(end, other.end) > maxOf(start, other.start)
        }
    }

    /**
     * One edge crossing. [faceNormals] are the outward normals of the two exposed faces at the edge,
     * [axis] the edge direction (0 = x, 1 = y, 2 = z).
     */
    data class Crossing(
        val point: Vector3d,
        val convex: Boolean,
        val axis: Int,
        val faceNormals: List<Vector3d>,
        val edgeId: BoxEdgeId,
    )

    /** Edges crossed by the plane through [planePoint] with unit normal [planeNormal]. */
    fun crossings(boxes: List<ExactTerrainBox>, planePoint: Vector3d, planeNormal: Vector3d): List<Crossing> {
        // The same union edge is an edge of several boxes; duplicates are removed by the exact crossing.
        val found = LinkedHashMap<List<Double>, Crossing>()
        for (box in boxes) {
            for (axis in 0..2) {
                val normalAlong = planeNormal.get(axis)
                if (normalAlong == 0.0) {
                    continue
                }
                val first = (axis + 1) % 3
                val second = (axis + 2) % 3
                for (firstValue in listOf(lower(box, first), upper(box, first))) {
                    for (secondValue in listOf(lower(box, second), upper(box, second))) {
                        // Crossing parameter along the edge: n . (p - o) = 0 with p = base + t e.
                        var offset = 0.0
                        offset += planeNormal.get(first) * (firstValue - planePoint.get(first))
                        offset += planeNormal.get(second) * (secondValue - planePoint.get(second))
                        val along = planePoint.get(axis) - offset / normalAlong
                        if (!(lower(box, axis) <= along && along <= upper(box, axis))) {
                            continue
                        }
                        val key = listOf(axis.toDouble(), firstValue, secondValue, along)
                        if (key in found) {
                            continue
                        }
                        val crossing = classify(boxes, axis, firstValue, secondValue, along) ?: continue
                        found[key] = crossing
                    }
                }
            }
        }
        return found.values.toList()
    }

    // Quadrant profile around the edge line (first = a, second = b) at `along`, on both sides along the edge.
    private fun classify(boxes: List<ExactTerrainBox>, axis: Int, a: Double, b: Double, along: Double): Crossing? {
        val first = (axis + 1) % 3
        val second = (axis + 2) % 3
        val below = pattern(boxes, axis, a, b) { box -> lower(box, axis) < along && along <= upper(box, axis) }
        val above = pattern(boxes, axis, a, b) { box -> lower(box, axis) <= along && along < upper(box, axis) }
        if (below != above) {
            return null
        }
        val profile = below
        val solid = profile.count { it }
        if (solid != 1 && solid != 3) {
            return null
        }
        val convex = solid == 1
        // The quadrant that differs from the others: the only solid one (convex) or the only empty one.
        val index = profile.indexOfFirst { it == convex }
        val signA = if (index and 1 == 0) 1 else -1
        val signB = if (index and 2 == 0) 1 else -1
        // Exposed faces point away from the solid quadrant of a crest and into the empty quadrant of a foot.
        val sideA = if (convex) -signA else signA
        val sideB = if (convex) -signB else signB
        val (start, end) = extent(boxes, axis, a, b, along, profile)
        val point = Vector3d()
        point.setComponent(axis, along)
        point.setComponent(first, a)
        point.setComponent(second, b)
        val normals = listOf(unit(first, sideA.toDouble()), unit(second, sideB.toDouble()))
        return Crossing(point, convex, axis, normals, BoxEdgeId(axis, a, b, sideA, sideB, convex, start, end))
    }

    // Solid flags of the quadrants (signA, signB) = (+,+), (-,+), (+,-), (-,-) for boxes passing `alongTest`.
    private fun pattern(boxes: List<ExactTerrainBox>, axis: Int, a: Double, b: Double,
                        alongTest: (ExactTerrainBox) -> Boolean): List<Boolean> {
        val first = (axis + 1) % 3
        val second = (axis + 2) % 3
        return listOf(1.0 to 1.0, -1.0 to 1.0, 1.0 to -1.0, -1.0 to -1.0).map { (signA, signB) ->
            boxes.any { box ->
                alongTest(box) && covers(box, first, a, signA) && covers(box, second, b, signB)
            }
        }
    }

    // The box covers the open half-neighbourhood on side `sign` of coordinate `value` along `axis`.
    private fun covers(box: ExactTerrainBox, axis: Int, value: Double, sign: Double): Boolean =
        if (sign > 0) lower(box, axis) <= value && value < upper(box, axis)
        else lower(box, axis) < value && value <= upper(box, axis)

    private fun touchesLine(box: ExactTerrainBox, first: Int, a: Double, second: Int, b: Double): Boolean =
        lower(box, first) <= a && a <= upper(box, first) && lower(box, second) <= b && b <= upper(box, second)

    // Maximal interval along the edge, across box boundaries, over which the profile is unchanged.
    private fun extent(boxes: List<ExactTerrainBox>, axis: Int, a: Double, b: Double, along: Double,
                       profile: List<Boolean>): Pair<Double, Double> {
        val first = (axis + 1) % 3
        val second = (axis + 2) % 3
        val breaks = boxes.filter { touchesLine(it, first, a, second, b) }
            .flatMap { listOf(lower(it, axis), upper(it, axis)) }
            .distinct()
            .sorted()
        // Profile on the open interval between two consecutive breaks.
        val profileOn = { low: Double, high: Double ->
            pattern(boxes, axis, a, b) { box -> lower(box, axis) <= low && high <= upper(box, axis) }
        }
        var lowIndex = breaks.indexOfLast { it < along }
        var highIndex = breaks.indexOfFirst { it > along }
        if (lowIndex < 0 || highIndex < 0) {
            return along to along
        }
        while (lowIndex > 0 && profileOn(breaks[lowIndex - 1], breaks[lowIndex]) == profile) {
            lowIndex--
        }
        while (highIndex + 1 < breaks.size && profileOn(breaks[highIndex], breaks[highIndex + 1]) == profile) {
            highIndex++
        }
        return breaks[lowIndex] to breaks[highIndex]
    }

    private fun unit(axis: Int, sign: Double): Vector3d {
        val v = Vector3d()
        v.setComponent(axis, sign)
        return v
    }

    private fun lower(box: ExactTerrainBox, axis: Int) = when (axis) {
        0 -> box.minX
        1 -> box.minY
        else -> box.minZ
    }

    private fun upper(box: ExactTerrainBox, axis: Int) = when (axis) {
        0 -> box.maxX
        1 -> box.maxY
        else -> box.maxZ
    }
}
