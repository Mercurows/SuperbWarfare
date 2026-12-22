package com.atsuishio.superbwarfare.physics.tracked.belt

import net.minecraft.world.phys.Vec3
import org.joml.Quaterniond
import org.joml.Vector3d
import kotlin.math.max
import kotlin.math.min
import kotlin.math.hypot

/**
 * One terrain vertex projected into a belt span and offset to the belt centre line.
 *
 * [worldPoint] is the exact point on the terrain box (without the belt half-thickness
 * offset), so it remains fixed in the world while the chassis moves and is safe to
 * send across the network for client-side interpolation.
 */
data class ProbedTerrainPoint(
    val span: Int,
    val beltPoint: BeltPoint,
    val terrainPoint: BeltPoint,
    val worldPoint: Vec3,
)

/**
 * Result of probing installed terrain boxes against one side's contactable spans.
 *
 * [obstacles] feeds directly into [BeltLoopSolver.taut]. [worldPointOf] maps each
 * surviving [BeltCrest] back to its exact world-space terrain contact point.
 */
class BeltProbeResult(
    val obstacles: BeltObstacles,
    private val bySpan: List<List<ProbedTerrainPoint>>,
) {
    /** Exact world terrain point that produced [crest], or `null` if none matched. */
    fun worldPointOf(crest: BeltCrest): Vec3? = pointOf(crest)?.worldPoint

    internal fun pointOf(crest: BeltCrest): ProbedTerrainPoint? {
        val list = bySpan.getOrNull(crest.span) ?: return null
        return list.firstOrNull { it.beltPoint == crest.point }
    }

    companion object {
        val EMPTY = BeltProbeResult(BeltObstacles.NONE, emptyList())
    }
}

/**
 * Projects world-synced terrain crest points into one side's belt plane.
 *
 * The removed local-mesh terrain probe used to query installed mesh triangles and
 * block boxes directly. Only the projection of already-synced world points remains,
 * which is what the client renderer needs for keeping crests pinned to static terrain.
 *
 * Units: metres, world and chassis double precision. Pure and thread-safe.
 */
object BeltTerrainProbe {
    /**
     * Re-project server-synced world terrain points into the current (interpolated)
     * chassis belt plane. Used on the client so terrain crests stay pinned to static
     * blocks while the chassis moves and pitches between network snapshots.
     */
    fun fromWorldPoints(
        spec: BeltLoopSpec,
        droops: DoubleArray,
        basePosition: Vec3,
        rotation: Quaterniond,
        halfThickness: Double,
        contactMargin: Double,
        worldPoints: List<Vec3>,
        maxIntrusionM: Double = spec.anchorWrapRadius,
    ): BeltObstacles {
        if (worldPoints.isEmpty()) return BeltObstacles.NONE
        val bare = BeltLoopSolver.taut(spec, droops, BeltObstacles.NONE)
        val basisY = axis(rotation, 0.0, 1.0, 0.0)
        val basisZ = axis(rotation, 0.0, 0.0, 1.0)
        val candidates = worldPoints.map { world ->
            val dx = world.x - basePosition.x
            val dy = world.y - basePosition.y
            val dz = world.z - basePosition.z
            val y = dx * basisY.x + dy * basisY.y + dz * basisY.z
            val z = dx * basisZ.x + dy * basisZ.y + dz * basisZ.z
            ProjectedVertex(y, z, world)
        }
        return assignToSpans(bare, candidates, halfThickness + contactMargin, maxIntrusionM).obstacles
    }

    private data class ProjectedVertex(val planeY: Double, val planeZ: Double, val world: Vec3)

    private fun assignToSpans(
        bare: BeltTautLoop,
        candidates: List<ProjectedVertex>,
        offset: Double,
        maxIntrusionM: Double,
    ): BeltProbeResult {
        val spanCount = bare.spans.size
        val probedBySpan = List(spanCount) { ArrayList<ProbedTerrainPoint>(4) }
        val obstaclePoints = List(spanCount) { ArrayList<BeltPoint>(4) }
        var found = false
        for (spanIndex in 0 until spanCount) {
            val span = bare.spans[spanIndex]
            val fromPulley = bare.pulleys[spanIndex]
            val toPulley = bare.pulleys[spanIndex + 1]
            val chordY = span.end.y - span.start.y
            val chordZ = span.end.z - span.start.z
            val chordLength = hypot(chordY, chordZ)
            if (chordLength <= 1.0e-12) continue
            val alongY = chordY / chordLength
            val alongZ = chordZ / chordLength
            // Right normal of (alongY, alongZ) is (-alongZ, alongY).
            val inwardY = -alongZ
            val inwardZ = alongY
            val shiftY = inwardY * offset
            val shiftZ = inwardZ * offset
            val zHigh = max(fromPulley.center.z, toPulley.center.z)
            val zLow = min(fromPulley.center.z, toPulley.center.z)
            val fromR = fromPulley.radius * (1.0 + 1.0e-9)
            val fromR2 = fromR * fromR
            val toR = toPulley.radius * (1.0 + 1.0e-9)
            val toR2 = toR * toR
            val fromCy = fromPulley.center.y
            val fromCz = fromPulley.center.z
            val toCy = toPulley.center.y
            val toCz = toPulley.center.z
            val startY = span.start.y
            val startZ = span.start.z

            for (vertex in candidates) {
                val shiftedZ = vertex.planeZ + shiftZ
                if (shiftedZ > zHigh || shiftedZ < zLow) continue
                val shiftedY = vertex.planeY + shiftY
                val relY = shiftedY - startY
                val relZ = shiftedZ - startZ
                val alongCoord = relY * alongY + relZ * alongZ
                if (alongCoord <= 0.0 || alongCoord >= chordLength) continue
                val depth = relY * inwardY + relZ * inwardZ
                if (depth <= 0.0 || depth > maxIntrusionM) continue
                if (fromR > 0.0) {
                    val dy = shiftedY - fromCy
                    val dz = shiftedZ - fromCz
                    if (dy * dy + dz * dz <= fromR2) continue
                }
                if (toR > 0.0) {
                    val dy = shiftedY - toCy
                    val dz = shiftedZ - toCz
                    if (dy * dy + dz * dz <= toR2) continue
                }
                val shifted = BeltPoint(shiftedY, shiftedZ)
                probedBySpan[spanIndex] += ProbedTerrainPoint(spanIndex, shifted, BeltPoint(vertex.planeY, vertex.planeZ), vertex.world)
                obstaclePoints[spanIndex] += shifted
                found = true
            }
        }
        return if (found) BeltProbeResult(BeltObstacles(obstaclePoints), probedBySpan) else BeltProbeResult.EMPTY
    }

    private fun axis(rotation: Quaterniond, x: Double, y: Double, z: Double): Vec3 {
        val vector = Vector3d(x, y, z)
        rotation.transform(vector)
        return Vec3(vector.x, vector.y, vector.z)
    }

}
