package com.atsuishio.superbwarfare.physics.tracked.belt

import com.atsuishio.superbwarfare.physics.tracked.CompiledTrackSide
import com.atsuishio.superbwarfare.physics.tracked.TrackWheelRole
import net.minecraft.world.phys.Vec3

/**
 * Builds [BeltLoopSpec] from a compiled track side.
 *
 * Inputs reused from the compiled definition, so the animated belt and the
 * physical wheels share one source:
 * - guides: the IdlerGuide/DriveGuide wheels, centre-line radius from
 *   [com.atsuishio.superbwarfare.physics.tracked.CompiledBeltGeometry.runCenterOffset];
 * - anchors: the authored road-wheel reference cubes ([CompiledTrackSide.wheelReferences]),
 *   moved with their wheel to the settled rest centre ([CompiledEnvelopeBelt.wheelCenters]) so that
 *   zero suspension travel is the static pose on flat ground;
 * - supports: the top faces of the authored return supports plus half a belt thickness.
 */
object BeltLoopSpecs {
    /**
     * Returns null when the side lacks the authored inputs this loop needs.
     *
     * [centers] are the rest wheel centres in the chassis frame, keyed by wheel
     * index; they default to the settled envelope centres, else the bind centres.
     */
    fun of(
        side: CompiledTrackSide,
        linkCount: Int,
        restSagM: Double,
        maxSagM: Double,
        centers: Map<Int, Vec3> = side.envelope?.wheelCenters ?: side.wheels.associate { it.index to it.bindCenter },
    ): BeltLoopSpec? {
        val guides = side.wheels.filter {
            it.role == TrackWheelRole.IDLER_GUIDE || it.role == TrackWheelRole.DRIVE_GUIDE
        }
        if (guides.size != 2) return null
        val front = guides.maxBy { it.bindCenter.z }
        val rear = guides.minBy { it.bindCenter.z }
        val frontCenter = centers[front.index] ?: return null
        val rearCenter = centers[rear.index] ?: return null
        val roadWheels = side.wheels.filter { it.role == TrackWheelRole.SUPPORT }
        if (roadWheels.isEmpty()) return null
        if (side.wheelReferences.isNotEmpty() && side.wheelReferences.size != roadWheels.size) return null
        val references = side.wheelReferences.associateBy { it.bone }
        val anchors = roadWheels.map { wheel ->
            val center = centers[wheel.index] ?: return null
            val offset = if (references.isEmpty()) {
                // Without an explicit reference cube, the belt centre-line anchor sits
                // directly beneath the road-wheel centre at radius + half belt thickness.
                Vec3(0.0, -side.belt.runCenterOffset(wheel.radius), 0.0)
            } else {
                val reference = references[wheel.bone] ?: return null
                // The cube rides with its wheel: keep its authored offset from the wheel pivot.
                reference.center.subtract(reference.wheelPivot)
            }
            BeltPoint(center.y + offset.y, center.z + offset.z)
        }.sortedByDescending { it.z }
        val wrapRadius = side.belt.runCenterOffset(roadWheels.first().radius)
        val supports = side.returnSupports.map { support ->
            BeltPoint(support.center.y + support.halfExtents.y + side.belt.halfThicknessM, support.center.z)
        }
        return BeltLoopSpec(
            frontGuide = BeltCircle(BeltPoint(frontCenter.y, frontCenter.z), side.belt.runCenterOffset(front.radius)),
            rearGuide = BeltCircle(BeltPoint(rearCenter.y, rearCenter.z), side.belt.runCenterOffset(rear.radius)),
            anchors = anchors,
            anchorWrapRadius = wrapRadius,
            supports = supports,
            linkCount = linkCount,
            restSagM = restSagM,
            maxSagM = maxSagM,
        )
    }
}
