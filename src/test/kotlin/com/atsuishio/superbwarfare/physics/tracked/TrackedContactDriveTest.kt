package com.atsuishio.superbwarfare.physics.tracked

import cn.solarmoon.spark_core.physics.articulation.Vector3d
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import net.minecraft.world.phys.Vec3
import kotlin.math.abs

class TrackedContactDriveTest {
    @Test
    fun loadedBeltSpeedUsesEachContactLeverArmAndTangent() {
        val motion = TrackedContactDrive.SupportMotion()
        val origin = Vec3(8000.0, -60.0, 12000.0)
        val velocity = Vector3d(0.0, 0.3, 2.0)
        val rotation = Vector3d(-0.25, 0.1, 0.0)
        motion.begin(origin)
        motion.record(origin.add(1.5, -1.0, -2.0), Vec3(0.0, 0.0, 1.0), 3.0)
        motion.record(origin.add(1.5, -0.5, 2.0), Vec3(0.0, 0.6, 0.8), 1.0)
        val flatSpeed = 2.0 + 0.25 - 0.15
        val rampSpeed = (0.3 + 0.5) * 0.6 + (2.0 + 0.125 - 0.15) * 0.8
        assertEquals((3 * flatSpeed + rampSpeed) / 4, motion.speedMps(velocity, rotation, 1.85), 1e-9)
        motion.begin(origin)
        motion.record(origin, Vec3(0.0, 0.0, 1.0), 0.0)
        assertEquals(1.85, motion.speedMps(velocity, rotation, 1.85), 1e-9)
    }

    @Test fun feedbackUsesOnlyResolvedSupportAndRetainsItsExactSubstep() {
        val dt = (1f / 240).toDouble()
        val first = cn.solarmoon.spark_core.physics.level.SubstepStamp(0, 1, 0, 4, 1, dt, 0.0)
        val second = first.copy(subdivision = 1, substep = 2, simulationSeconds = dt)
        val accumulator = TrackedContactKernel.Accumulator()
        accumulator.begin(dt, first)
        // Both pre-solve phases may report one point; neither is a resolved load.
        repeat(2) { accumulator.command(.25, .5) }
        assertEquals(0, accumulator.snapshot().feedback.count)
        val normal = Vec3(0.0, .8, .6)
        val tangent = Vec3(0.0, -.6, .8)
        val forward = Vec3(0.0, 0.0, 1.0)
        accumulator.resolved(100.0, normal, normal.scale(100.0).add(tangent.scale(-5.0)), forward, first)
        assertNull(accumulator.resolved(0.0, normal, Vec3.ZERO, forward, first))
        assertNull(accumulator.resolved(10.0, forward, forward.scale(10.0), forward, first))
        val window = accumulator.snapshot()
        assertEquals(first, window.stamp)
        assertEquals(1, window.feedback.count)
        assertEquals(100.0, window.feedback.normalImpulseNs)
        assertEquals(-4.0, window.feedback.tractionImpulseNs, 1e-9)
        assertEquals(.25, window.tangentialSpeedMps)
        assertEquals(.5, window.targetSpeedMps)
        assertThrows(IllegalArgumentException::class.java) {
            accumulator.resolved(100.0, normal, normal.scale(100.0), forward, second)
        }
        accumulator.begin(dt, second)
        assertEquals(0, accumulator.snapshot().feedback.count)
        assertEquals(1, window.feedback.count, "completed window is detached from the next solve")
    }
    @Test fun slopeNormalSupportIsNotReportedAsSignedTraction() {
        val normal = Vec3(0.0, .8, .6)
        val tangent = Vec3(0.0, -.6, .8)
        val forward = Vec3(0.0, 0.0, 1.0)
        assertEquals(0.0, TrackedContactKernel.traction(normal.scale(100.0), normal, forward), 1e-10)
        for (j in listOf(-5.0, 5.0)) {
            assertEquals(j * .8, TrackedContactKernel.traction(normal.scale(100.0).add(tangent.scale(j)), normal, forward), 1e-10)
        }
    }
    @Test fun beltTargetFollowsAxleCrossNormalAndRefusesSidewallsAndHeadOnRisers() {
        val axle = Vec3(1.0, 0.0, 0.0)
        val forward = Vec3(0.0, 0.0, 1.0)
        for (normal in listOf(Vec3(0.0, 1.0, 0.0), Vec3(.2, .8, .5))) {
            val direction = TrackedContactDrive.beltDirection(normal, axle, forward)!!
            assertEquals(0.0, direction.dot(axle), 1e-9)
            assertEquals(0.0, direction.dot(normal), 1e-9)
            assertTrue(direction.dot(forward) > 0.0)
            assertTrue(direction.subtract(TrackedContactDrive.beltDirection(normal.scale(-1.0), axle, forward)!!).length() < 1e-9)
        }
        assertNull(TrackedContactDrive.beltDirection(axle, axle, forward))
        assertNull(TrackedContactDrive.beltDirection(forward, axle, forward))
    }
    @Test
    fun slidingRowsShareTheAuthoredResultantBudgetInBothDirections() {
        val normal = Vec3(0.0, 0.8, 0.6)
        val forward = Vec3(0.0, 0.0, 1.0)
        val velocity = Vec3(0.3, 0.0, 0.1)
        for (speed in listOf(-2.0, 0.0, 2.0)) {
            val frame = TrackedContactDrive.slidingFrame(normal, forward, speed, velocity)!!
            assertEquals(1.0, frame.dir1.length(), 1e-9)
            assertEquals(1.0, frame.dir2.length(), 1e-9)
            assertEquals(0.0, frame.dir1.dot(frame.dir2), 1e-9)
            assertEquals(0.0, frame.dir1.dot(normal), 1e-9)
            assertEquals(0.0, frame.dir2.dot(normal), 1e-9)
            val target = TrackedContactDrive.projectOntoPlane(normal, forward)!!.scale(speed)
            val reconstructed = frame.dir1.scale(target.dot(frame.dir1)).add(frame.dir2.scale(target.dot(frame.dir2)))
            assertTrue(reconstructed.subtract(target).length() < 1e-9)
            val rowLimit = 0.8 / kotlin.math.sqrt(2.0)
            for (a in listOf(-rowLimit, rowLimit)) for (b in listOf(-rowLimit, rowLimit)) {
                assertTrue(frame.dir1.scale(a).add(frame.dir2.scale(b)).length() <= 0.8 + 1e-9)
            }
        }
    }

    @Test
    fun slidingFrameFollowsFullPointSlipWithoutFabricatingASupportDirection() {
        val normal = Vec3(0.0, 1.0, 0.0)
        val forward = Vec3(0.0, 0.0, 1.0)
        val velocity = Vec3(0.5, -2.0, 0.25)
        val slip = TrackedContactDrive.projectOntoPlane(normal, forward.scale(2.0).subtract(velocity))!!
        val frame = TrackedContactDrive.slidingFrame(normal, forward, 2.0, velocity)!!
        assertTrue(frame.dir1.add(frame.dir2).normalize().subtract(slip).length() < 1e-9)
        assertNotNull(TrackedContactDrive.slidingFrame(normal, forward, 0.0, Vec3.ZERO))
        assertNull(TrackedContactDrive.slidingFrame(normal, normal, 1.0, Vec3.ZERO))
        assertNull(TrackedContactDrive.slidingFrame(normal, forward, Double.NaN, Vec3.ZERO))
    }

    @Test
    fun torqueCanLowerTheAuthoredFriction() {
        val mu = TrackedContactDrive.frictionCoefficient(
            authoredFriction = 0.8,
            torqueNm = 1_000.0,
            radiusM = 0.5,
            supportedMassKg = 10_000.0,
        )
        assertEquals(1_000.0 / 0.5 / (10_000.0 * 9.81), mu, 1e-9)
    }

    @Test
    fun aLargeTorqueDoesNotExceedAuthoredFriction() {
        val mu = TrackedContactDrive.frictionCoefficient(
            authoredFriction = 0.8,
            torqueNm = 160_000.0,
            radiusM = 0.3,
            supportedMassKg = 27_500.0,
        )
        assertEquals(0.8, mu, 1e-9)
    }

    @Test
    fun nonFiniteTorqueKeepsTheAuthoredCoefficient() {
        assertEquals(
            0.8,
            TrackedContactDrive.frictionCoefficient(0.8, Double.NaN, 0.3, 1_000.0),
            0.0,
        )
    }

    @Test
    fun rollingLossDecaysTheFreeRollTargetWithoutReversingIt() {
        val target = TrackedContactDrive.coastTarget(10.0, 0.015, 60.0)
        assertTrue(target < 10.0, "a positive rolling loss must decay the target")
        assertTrue(target > 0.0, "one substep may not reverse the belt")
        assertEquals(10.0 * kotlin.math.exp(-0.015 / 60.0), target, 1e-12)
    }

    @Test
    fun zeroRollingLossLeavesTheFreeRollTargetAlone() {
        assertEquals(10.0, TrackedContactDrive.coastTarget(10.0, 0.0, 60.0), 0.0)
        assertEquals(10.0, TrackedContactDrive.coastTarget(10.0, Double.NaN, 60.0), 0.0)
    }

    @Test
    fun rollingLossCannotExceedOneSubstepDecay() {
        val target = TrackedContactDrive.coastTarget(10.0, 1.0, 60.0)
        assertTrue(target in 0.0..10.0)
        assertTrue(target < 10.0)
    }

    @Test
    fun aNegativeFreeRollSpeedKeepsItsSign() {
        val target = TrackedContactDrive.coastTarget(-8.0, 0.015, 60.0)
        assertTrue(target < 0.0, "reverse coast must stay reverse")
        assertTrue(target > -8.0, "reverse coast must lose speed toward zero")
    }

    @Test
    fun aFlatContactKeepsTheForwardDirection() {
        val frame = TrackedContactDrive.contactFrame(
            normal = Vec3(0.0, 1.0, 0.0),
            preferred = Vec3(0.0, 0.0, -1.0),
        )
        assertNotNull(frame, "a floor contact has a legal frame")
        assertEquals(-1.0, frame!!.dir1.z, 1.0e-9)
        assertEquals(0.0, frame.dir1.y, 1.0e-9)
        assertTrue(abs(frame.dir1.dot(frame.dir2)) < 1.0e-9, "the rows must be perpendicular")
        assertTrue(abs(frame.dir1.dot(Vec3(0.0, 1.0, 0.0))) < 1.0e-9, "dir1 must stay in the plane")
        assertTrue(abs(frame.dir2.dot(Vec3(0.0, 1.0, 0.0))) < 1.0e-9, "dir2 must stay in the plane")
    }

    @Test
    fun aRiserWithAnAssistTangentGetsAValidFrame() {
        // A vertical face: the chassis forward is parallel to the normal, so a
        // naive projection is zero. The assist tangent is the uphill direction
        // and must produce a usable orthonormal frame.
        val normal = Vec3(0.0, 0.0, -1.0)
        assertNull(
            TrackedContactDrive.projectOntoPlane(normal, Vec3(0.0, 0.0, -1.0)),
            "driving straight at a face has no in-plane projection",
        )
        val frame = TrackedContactDrive.contactFrame(normal, Vec3(0.0, 1.0, 0.0))
        assertNotNull(frame, "the uphill tangent is a legal friction row")
        assertEquals(1.0, frame!!.dir1.y, 1.0e-9)
        assertTrue(abs(frame.dir1.dot(normal)) < 1.0e-9)
        assertTrue(abs(frame.dir1.dot(frame.dir2)) < 1.0e-9)
        assertTrue(frame.dir2.lengthSqr() > 0.9, "the second row must not collapse")
    }

    @Test
    fun aPreferredDirectionParallelToTheNormalIsRefused() {
        // This is the defect this API exists to prevent: writing a friction row
        // along the normal itself. No direction may be fabricated.
        assertNull(TrackedContactDrive.contactFrame(Vec3(0.0, 0.0, -1.0), Vec3(0.0, 0.0, -1.0)))
        assertNull(TrackedContactDrive.contactFrame(Vec3(0.0, 0.0, -1.0), Vec3(0.0, 0.0, 1.0)))
        assertNull(TrackedContactDrive.contactFrame(Vec3.ZERO, Vec3(1.0, 0.0, 0.0)))
        assertNull(TrackedContactDrive.contactFrame(Vec3(0.0, 1.0, 0.0), Vec3(Double.NaN, 0.0, 0.0)))
    }

    @Test
    fun aSlopeProducesTwoUnitRows() {
        // Rises toward -Z, so its normal tilts toward +Z and driving toward -Z
        // is uphill.
        val normal = Vec3(0.0, 0.8, 0.6).normalize()
        val frame = TrackedContactDrive.contactFrame(normal, Vec3(0.0, 0.0, -1.0))
        assertNotNull(frame)
        assertEquals(1.0, frame!!.dir1.length(), 1.0e-9)
        assertEquals(1.0, frame.dir2.length(), 1.0e-9)
        assertTrue(frame.dir1.y > 0.0, "an uphill slope projection must point up the slope")
    }
}
