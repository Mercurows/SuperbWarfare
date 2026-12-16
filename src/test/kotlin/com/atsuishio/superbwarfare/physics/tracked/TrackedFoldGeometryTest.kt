package com.atsuishio.superbwarfare.physics.tracked

import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class TrackedFoldGeometryTest {
    private val a = Vec3.ZERO
    private val b = Vec3(0.0, 0.0, 1.0)
    private val axle = Vec3(1.0, 0.0, 0.0)

    @Test fun unsupportedDirectionHasOneExactlyZeroHalfAndFiniteDirections() {
        for (endB in listOf(false, true)) {
            val span = TrackedFoldGeometry.solve(a, b, null, axle, endB, 2.0, 2.0, 1.5).span!!
            assertEquals(0.0, minOf(span.firstLength, span.secondLength))
            assertEquals(1.0, maxOf(span.firstLength, span.secondLength))
            assertEquals(b, span.firstDirection)
            assertEquals(b, span.secondDirection)
        }
    }

    @Test fun actualUnequalLengthsAndBothSupportDirectionsReachTheSameCorner() {
        val corner = Vec3(0.0, .1, .25)
        val span = TrackedFoldGeometry.solve(a, b, corner, axle, true, 2.0, 2.0, 1.5).span!!
        assertTrue(kotlin.math.abs(span.firstLength - span.secondLength) > .1)
        assertEquals(0.0, a.add(span.firstDirection.scale(span.firstLength)).distanceTo(corner), 1e-12)
        assertEquals(0.0, b.subtract(span.secondDirection.scale(span.secondLength)).distanceTo(corner), 1e-12)
        assertEquals(0.0, TrackedFoldGeometry.fixedDirectionGap(a, b, span.firstDirection, span.secondDirection, b, .25), 1e-12)
        assertEquals(.2666666667, TrackedFoldGeometry.fixedDirectionGap(a, b, span.firstDirection, span.secondDirection, b, .75), 1e-9)
    }

    @Test fun impossibleRequestsAreDiagnosedWithoutChangingTopologyOrChoosingAnotherCorner() {
        assertEquals(TrackedFoldGeometry.Failure.NON_PLANAR,
            TrackedFoldGeometry.solve(a, b, Vec3(.1, .1, .25), axle, true, 2.0, 2.0, 1.5).failure)
        assertEquals(TrackedFoldGeometry.Failure.OUTSIDE_INTERVAL,
            TrackedFoldGeometry.solve(a, b, Vec3(0.0, .1, 1.2), axle, true, 2.0, 2.0, 1.5).failure)
        assertEquals(TrackedFoldGeometry.Failure.LENGTH_LIMIT,
            TrackedFoldGeometry.solve(a, b, null, axle, true, .5, .5, 1.5).failure)
        assertEquals(TrackedFoldGeometry.Failure.ANGLE_LIMIT,
            TrackedFoldGeometry.solve(a, b, Vec3(0.0, .5, .25), axle, true, 2.0, 2.0, .1).failure)
    }
}
