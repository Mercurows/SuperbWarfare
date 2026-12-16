package com.atsuishio.superbwarfare.physics.tracked

import com.atsuishio.superbwarfare.physics.tracked.render.RigidBeltPath
import org.joml.Quaterniond
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import io.netty.buffer.Unpooled
import net.minecraft.network.FriendlyByteBuf
import com.atsuishio.superbwarfare.serialization.ByteBufEncoder
import com.atsuishio.superbwarfare.serialization.ByteBufDecoder

class TrackedRigidRenderTest {
    @Test fun zeroLengthHalfIsFiniteAndSkippedByMaterialSampling() {
        val zero = TrackedBeltRenderSegment("span_1_0", length = 0.0)
        val straight = TrackedBeltRenderSegment("span_2_0", z = .5, length = 1.0)
        assertTrue(zero.finite())
        assertFalse(zero.copy(length = -.001).finite())
        val path = RigidBeltPath(listOf(zero, straight))
        assertEquals(1.0, path.length)
        for (s in listOf(0.0, .2, .99999)) {
            assertEquals(straight.id, path.at(s).segment.id)
            val point = path.at(s).position(0.0, 0.0)
            assertTrue(point.x.isFinite() && point.y.isFinite() && point.z.isFinite())
        }
        assertTrue(straight.interpolate(zero, 1.0).finite())
    }
    @Test fun endRoadWheelArcIsTangentAndDoesNotRoundTerrainFoldsOrCoverGaps() {
        val angle = .5
        val a = TrackedBeltRenderSegment("span_0_0", y = sin(angle) / 2, z = -cos(angle) / 2,
            qx = sin(angle / 2), qw = cos(angle / 2), length = 1.0)
        val b = TrackedBeltRenderSegment("span_1_0", z = .5, length = 1.0)
        val wheels = listOf(TrackedWheelRenderPose(z = 0.0, radius = .5, suspended = true),
            TrackedWheelRenderPose(z = 2.0, radius = .5, suspended = true))
        val path = RigidBeltPath(listOf(a, b), wheels)
        val trim = .5 * kotlin.math.tan(angle / 2)
        val start = 1 - trim
        assertEquals(2 - 2 * trim + .5 * angle, path.length, 1e-12)
        for (s in listOf(start, start + .5 * angle)) {
            val before = path.at(s - 1e-7)
            val after = path.at(s + 1e-7)
            assertTrue(before.position(0.0, 0.0).distance(after.position(0.0, 0.0)) < 1e-6)
            assertEquals(1.0, kotlin.math.abs(before.segment.rotation().dot(after.segment.rotation())), 1e-10)
        }
        assertTrue(path.at(start + .1).segment.id.startsWith("wheel_arc_"))
        val terrain = RigidBeltPath(listOf(a.copy(id = "span_5_0"), b.copy(id = "span_6_0")), wheels)
        assertEquals(2.0, terrain.length, 1e-12)
        val broken = RigidBeltPath(listOf(a, b.copy(y = .03)), wheels)
        assertEquals(2.0, broken.length, 1e-12)
        assertTrue(broken.at(1.0 - 1e-7).position(0.0, 0.0)
            .distance(broken.at(1.0 + 1e-7).position(0.0, 0.0)) > .029)
    }

    @Test fun wheelTransitionSkipsOnlyConnectedZeroLengthHalves() {
        val angle = .5
        val incline = TrackedBeltRenderSegment("span_0_0", y = sin(angle) / 2, z = -cos(angle) / 2,
            qx = sin(angle / 2), qw = cos(angle / 2), length = 1.0)
        val zero = TrackedBeltRenderSegment("span_1_0", length = 0.0)
        val bottom = TrackedBeltRenderSegment("span_2_0", z = .5, length = 1.0)
        val wheels = listOf(TrackedWheelRenderPose(radius = .5, suspended = true),
            TrackedWheelRenderPose(z = 2.0, radius = .5, suspended = true))
        val path = RigidBeltPath(listOf(incline, zero, bottom), wheels)
        val trim = .5 * kotlin.math.tan(angle / 2)
        assertEquals(2 - 2 * trim + .5 * angle, path.length, 1e-12)
        assertTrue(path.at(1 - trim + .1).segment.id.startsWith("wheel_arc_"))
        assertTrue(path.at(1 - trim + .5 * angle + .1).segment.id == bottom.id)
        val broken = RigidBeltPath(listOf(incline, zero.copy(y = .03), bottom), wheels)
        assertEquals(2.0, broken.length, 1e-12, "zero-length identity cannot conceal a disconnected endpoint")
    }

    @Test
    fun templatePivotBindingRoundTripsOnCurvedAndSlopedPaths() {
        val solver = com.atsuishio.superbwarfare.physics.tracked.render.TrackedBeltPath
        val path = solver.polyline(listOf(0.0, 0.7, 2.0, 1.0), listOf(-3.0, 1.0, 2.0, -2.0))!!
        for ((y, z) in listOf(0.2 to -2.4, 1.5 to 1.8, 1.1 to -1.4)) {
            for (angle in listOf(0.0, 0.6, PI, -0.8)) {
                val seat = solver.calibrate(path, y, z, sin(angle), cos(angle))
                val pose = solver.linkPose(path.at(seat.distance), seat.along, seat.normal, seat.angle)
                assertEquals(y, pose.y, 1e-10)
                assertEquals(z, pose.z, 1e-10)
            }
        }
    }

    @Test
    fun interpolationPreservesRigidLengthAndCorners() {
        val old = TrackedBeltRenderSegment("bottom_0", length = 0.546016526455)
        val q = Quaterniond().rotateX(PI / 2)
        val next = old.copy(y = 0.2, qx = q.x, qy = q.y, qz = q.z, qw = q.w)
        val middle = old.interpolate(next, 0.5)
        assertEquals(old.length, middle.point(old.length / 2).distance(middle.point(-old.length / 2)), 1e-12)
        assertEquals(0.1, middle.y, 1e-12)
        val second = next.copy(id = "bottom_1", z = 1.0)
        val path = RigidBeltPath(listOf(middle, second))
        assertEquals("bottom_0", path.at(old.length - 1e-8).segment.id)
        assertEquals("bottom_1", path.at(old.length + 1e-8).segment.id)
        // A real solver gap is not replaced with a connector or an averaged pin.
        assertTrue(path.at(old.length - 1e-8).position(0.0, 0.0)
            .distance(path.at(old.length + 1e-8).position(0.0, 0.0)) > 0.5)
    }

    @Test
    fun inclineInterpolationKeepsTheFixedEndpointWhileLengthChanges() {
        val rest = TrackedBeltRenderSegment("span_0", z = 1.0, length = 2.0)
        val extended = rest.copy(z = 1.2, length = 2.4)
        val middle = rest.interpolate(extended, .5)
        assertEquals(2.2, middle.length, 1e-12)
        assertEquals(0.0, middle.point(-middle.length / 2).z, 1e-12)
        assertEquals(2.2, middle.point(middle.length / 2).z, 1e-12)
    }

    @Test
    fun snapshotRejectsBrokenAndNonfinitePinArrays() {
        assertFalse(TrackedSideRenderState(beltY = listOf(1.0)).finite())
        assertFalse(TrackedSideRenderState(beltY = listOf(Double.NaN), beltZ = listOf(0.0)).finite())
        assertFalse(TrackedSideRenderState(segments = listOf(TrackedBeltRenderSegment(length = 1.0, qw = 0.0))).finite())
    }

    @Test
    fun collisionAndMovingMaterialPosesRoundTripInTheSamePacket() {
        val collision = TrackedCollisionDebug.Snapshot(9L, floatArrayOf(0f,0f,0f,1f,0f,0f,1f,0f), false, update = 42L)
        val state = TrackedRenderState(update = 42L, collision = collision,
            left = TrackedSideRenderState(wheels = listOf(TrackedWheelRenderPose(halfWidth = .39, qx = .2, qw = .98)),
                segments = listOf(TrackedBeltRenderSegment("material_0", length = .23307,
                    startShear = .2, endShear = -.3))))
        val buffer = FriendlyByteBuf(Unpooled.buffer())
        try {
            ByteBufEncoder(buffer).encodeSerializableValue(TrackedRenderState.serializer(), state)
            val decoded = ByteBufDecoder(buffer).decodeSerializableValue(TrackedRenderState.serializer())
            assertTrue(decoded.finite())
            assertEquals(state.left, decoded.left)
            assertEquals(decoded.update, decoded.collision!!.update)
            assertArrayEquals(collision.segments, decoded.collision.segments)
            assertEquals(0, buffer.readableBytes())
        } finally { buffer.release() }
    }

    @Test fun fixedEnvelopeWheelSpinFollowsMeasuredTravelAndStaysStillAtZeroTravel() {
        fun side(travel: Double) = TrackedSideRenderState(visibleCount = 79, restPitch = .23,
            travelM = travel, segments = listOf(TrackedBeltRenderSegment("span_1_0", length = .6)),
            wheels = listOf(TrackedWheelRenderPose(index = 1, radius = .5, spin = -travel / .5)))
        val a = TrackedRenderState(left = side(0.0))
        val stopped = a.interpolate(a.copy(frame = 10), .7f)
        assertEquals(0.0, stopped.left.wheels.single().spin, 1e-12)
        val moving = a.interpolate(TrackedRenderState(left = side(.3)), .5f)
        assertEquals(-.3, moving.left.wheels.single().spin, 1e-12)
        val reverse = a.interpolate(TrackedRenderState(left = side(-.2)), .5f)
        assertEquals(.2, reverse.left.wheels.single().spin, 1e-12)
    }

    @Test
    fun rigidTemplateFrameMatchesExistingPlanarCalibrationAndRoundTrips() {
        for (pitch in listOf(0.0, 0.6, PI, -0.5)) {
            val q = Quaterniond().rotateX(pitch)
            val segment = TrackedBeltRenderSegment("bottom_0", x = 1.8, y = 0.2, z = -0.3,
                qx = q.x, qw = q.w, length = 0.546, wheelIndex = 3)
            val sample = RigidBeltPath(listOf(segment)).at(0.273)
            val old = com.atsuishio.superbwarfare.physics.tracked.render.TrackedBeltPath.linkPose(
                com.atsuishio.superbwarfare.physics.tracked.render.TrackedBeltPath.Sample(0.2, -0.3, -sin(pitch), cos(pitch)),
                0.01, 0.02, 0.15)
            val position = sample.position(0.01, 0.02)
            assertEquals(old.y, position.y, 1e-12)
            assertEquals(old.z, position.z, 1e-12)
            val expected = Quaterniond().rotateX(old.rotationX.toDouble())
            val actual = Quaterniond().rotateY(PI).mul(q).rotateZ(PI).rotateX(0.15)
            assertEquals(1.0, kotlin.math.abs(expected.dot(actual)), 1e-7)
            val state = TrackedRenderState(update = 42, simulationSeconds = 0.35,
                left = TrackedSideRenderState(segments = listOf(segment)))
            val buffer = FriendlyByteBuf(Unpooled.buffer())
            try {
                ByteBufEncoder(buffer).encodeSerializableValue(TrackedRenderState.serializer(), state)
                assertEquals(state, ByteBufDecoder(buffer).decodeSerializableValue(TrackedRenderState.serializer()))
                assertEquals(0, buffer.readableBytes())
            } finally { buffer.release() }
        }
    }
}
