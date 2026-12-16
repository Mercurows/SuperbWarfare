package com.atsuishio.superbwarfare.physics.tracked

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.abs

/**
 * Contracts of the turret and barrel command planner, independent of any solver:
 * slew limits, stopping without overshoot, end stops, shortest arc and the slip hold.
 */
class TurretServoTest {

    private val dt = 1.0 / 60.0
    private val maxRate = Math.toRadians(40.0)
    private val maxAccel = Math.toRadians(180.0)
    private val band = Math.toRadians(2.0)

    private fun limited(lower: Double = -1.0, upper: Double = 1.0) =
        ServoLimits(lower, upper, false, maxRate, maxAccel)

    private val continuous = ServoLimits(0.0, 0.0, true, maxRate, maxAccel)

    /** Runs the planner against a joint that follows it perfectly. */
    private fun follow(planner: JointCommandPlanner, target: Double, steps: Int): List<ServoSetpoint> =
        List(steps) { planner.advance(target, planner.angle, dt) }

    @Test
    fun aSlewRespectsRateAndAccelerationAndStopsOnTheTargetWithoutOvershoot() {
        val target = Math.toRadians(50.0)
        val planner = JointCommandPlanner(limited(-2.0, 2.0), band, 0.0)
        val path = follow(planner, target, 180)
        var previousRate = 0.0
        for (point in path) {
            assertTrue(abs(point.rate) <= maxRate + 1.0e-12, "rate ${point.rate}")
            assertTrue(abs(point.rate - previousRate) <= maxAccel * dt + 1.0e-9, "accel ${point.accel}")
            assertTrue(point.angle <= target + 1.0e-9, "overshoot to ${point.angle}")
            assertFalse(point.slipped)
            previousRate = point.rate
        }
        assertTrue(path.maxOf { it.rate } > maxRate - 1.0e-9, "a 50 degree slew must reach cruise speed")
        assertEquals(target, path.last().angle, 1.0e-6)
        assertEquals(0.0, path.last().rate, 1.0e-9)
        // Trapezoid time: distance / rate + rate / accel = 1.25 s + 0.222 s.
        val arrived = path.indexOfFirst { abs(it.angle - target) < 1.0e-6 }
        assertEquals((50.0 / 40.0 + 40.0 / 180.0) / dt, arrived.toDouble(), 3.0)
    }

    @Test
    fun aTinyStepSettlesExactly() {
        val planner = JointCommandPlanner(limited(), band, 0.0)
        val path = follow(planner, 1.0e-4, 5)
        assertEquals(1.0e-4, path.last().angle, 1.0e-9)
        assertEquals(0.0, path.last().rate, 1.0e-9)
    }

    @Test
    fun aLimitedJointNeverCommandsBeyondItsStops() {
        val lower = Math.toRadians(-20.0)
        val upper = Math.toRadians(5.0)
        val planner = JointCommandPlanner(limited(lower, upper), band, 0.0)
        assertEquals(upper, follow(planner, Math.toRadians(30.0), 120).last().angle, 1.0e-6)
        assertEquals(lower, follow(planner, Math.toRadians(-90.0), 120).last().angle, 1.0e-6)
        assertEquals(upper, JointCommandPlanner(limited(lower, upper), band, 1.0).angle, 0.0)
    }

    @Test
    fun aContinuousJointTakesTheShortestArcAcrossTheSeam() {
        val planner = JointCommandPlanner(continuous, band, Math.toRadians(170.0))
        val path = follow(planner, Math.toRadians(-170.0), 120)
        assertTrue(path.first().rate > 0.0, "20 degrees forward, not 340 back")
        assertEquals(Math.toRadians(190.0), path.last().angle, 1.0e-6)
        assertEquals(0.0, abs(wrapAngle(path.last().angle - Math.toRadians(-170.0))), 1.0e-6)
        assertEquals(PI, wrapAngle(-PI), 1.0e-12)
        assertEquals(-0.5, wrapAngle(4.0 * PI - 0.5), 1.0e-12)
    }

    @Test
    fun aBlockedJointHoldsTheCommandJustBeyondItInsteadOfWindingUp() {
        val planner = JointCommandPlanner(limited(-2.0, 2.0), band, 0.0)
        val blockedAt = Math.toRadians(5.0)
        var slips = 0
        var measured = 0.0
        repeat(300) {
            val point = planner.advance(Math.toRadians(60.0), measured, dt)
            if (point.slipped) slips++
            // Perfect follower up to a wall at 5 degrees.
            measured = minOf(point.angle, blockedAt)
            assertTrue(
                point.angle - measured <= band + 2.0 * maxRate * dt + maxRate * dt + 1.0e-9,
                "command ran ${Math.toDegrees(point.angle - measured)} degrees ahead",
            )
        }
        assertTrue(slips > 0, "the wall must be detected")
        // Once the obstacle is gone the command reaches the target normally.
        repeat(300) {
            measured = planner.advance(Math.toRadians(60.0), measured, dt).angle
        }
        assertEquals(Math.toRadians(60.0), measured, 1.0e-6)
    }

    @Test
    fun gainsGiveTheSameBandwidthForAnyInertiaAndInertiaHelpersAddParallelAxis() {
        val light = ServoGains.of(2_000.0, 3.0, 0.9)
        val heavy = ServoGains.of(80_000.0, 3.0, 0.9)
        val omega = 2.0 * PI * 3.0
        assertEquals(omega * omega, light.stiffness / light.effectiveInertia, 1.0e-9)
        assertEquals(omega * omega, heavy.stiffness / heavy.effectiveInertia, 1.0e-9)
        assertEquals(2.0 * 0.9 * omega, light.damping / light.effectiveInertia, 1.0e-9)
        assertEquals(8_100.0, ServoGains.pitchInertia(100.0, 8_000.0), 0.0)
        assertEquals(
            12_000.0 + 8_000.0 + 3_500.0 * 1.35 * 1.35,
            ServoGains.yawInertia(12_000.0, 8_000.0, 3_500.0, 1.35),
            1.0e-9,
        )
    }

    @Test
    fun theBlockedDirectionIsHeldAcrossTheSlipCycleAndThenReleased() {
        val latch = BlockedLatch(holdSteps = 5)
        assertEquals(0, latch.direction)

        // A push against a wall slips on one step in four.
        repeat(5) {
            latch.update(1)
            assertEquals(1, latch.direction)
            repeat(3) {
                latch.update(0)
                assertEquals(1, latch.direction, "flickered between slips")
            }
        }
        latch.update(-1)
        assertEquals(-1, latch.direction, "a new direction replaces the old one at once")
        repeat(4) { latch.update(0) }
        assertEquals(-1, latch.direction)
        latch.update(0)
        assertEquals(0, latch.direction)
    }

    @Test
    fun moving20HzCommandStoppingSuddenlyBrakesWithoutLargeOvershoot() {
        // Mirrors a 20 Hz SBW turret moving at 66 deg/s then halting instantaneously at 120 deg.
        val rateRad = Math.toRadians(66.0)
        val accelRad = Math.toRadians(660.0)
        val planner = JointCommandPlanner(ServoLimits(0.0, 0.0, true, rateRad, accelRad), band, 0.0)
        var cmdDeg = 0.0
        var maxOvershootDeg = 0.0
        val goalDeg = 120.0
        repeat(60) {
            cmdDeg = (cmdDeg + 3.3).coerceAtMost(goalDeg)
            repeat(3) {
                val sp = planner.advance(Math.toRadians(cmdDeg), planner.angle, dt)
                val deg = Math.toDegrees(sp.angle)
                if (deg > goalDeg) maxOvershootDeg = maxOf(maxOvershootDeg, deg - goalDeg)
            }
        }
        assertEquals(goalDeg, Math.toDegrees(planner.angle), 1.0e-3)
        assertTrue(maxOvershootDeg < 0.05, "sudden stop of 20 Hz command overshot by $maxOvershootDeg deg")
    }

    @Test
    fun blockedJointReleasesImmediatelyInUnblockedDirectionWithGraceWindow() {
        val planner = JointCommandPlanner(limited(-2.0, 2.0), band, 0.0)
        val wallAt = Math.toRadians(5.0)
        var measured = 0.0
        var detectedBlock = false
        repeat(60) {
            val sp = planner.advance(Math.toRadians(60.0), measured, dt)
            if (sp.blocked && sp.blockedDirection == 1) detectedBlock = true
            measured = minOf(sp.angle, wallAt)
        }
        assertTrue(detectedBlock, "must detect +1 block against wall")

        // Commanding away into the unblocked (-1) direction must clear block on the very first step.
        val release = planner.advance(Math.toRadians(-30.0), measured, dt)
        assertTrue(release.releasedFromBlock, "must flag immediate release from block")
        assertFalse(release.blocked, "must not remain blocked when turning away")
        assertEquals(0, release.blockedDirection)
        assertTrue(release.rate < 0.0, "must immediately command negative rate away from wall: ${release.rate}")

        // Even with brief inertial lag during escape, grace window prevents spurious re-locking.
        repeat(5) {
            val sp = planner.advance(Math.toRadians(-30.0), measured, dt)
            assertFalse(sp.blocked, "escape grace must prevent spurious self-lock on step $it")
            measured = sp.angle + Math.toRadians(1.5) // simulate slight mechanical lag
        }
    }

    @Test
    fun largeAngleTargetArrivalStopsWithZeroOvershoot() {
        val planner = JointCommandPlanner(continuous, band, 0.0)
        var maxAngle = 0.0
        val firstGoal = Math.toRadians(140.0)
        repeat(300) {
            val sp = planner.advance(firstGoal, planner.angle, dt)
            maxAngle = maxOf(maxAngle, sp.angle)
        }
        assertEquals(firstGoal, planner.angle, 1.0e-6)
        assertTrue(maxAngle <= firstGoal + 1.0e-9, "overshot +140 deg to ${Math.toDegrees(maxAngle)}")

        val secondGoal = Math.toRadians(-110.0)
        var minAngle = Double.POSITIVE_INFINITY
        repeat(360) {
            val sp = planner.advance(secondGoal, planner.angle, dt)
            // Shortest arc from +140 to -110 goes positive across +180 -> +250 deg
            minAngle = minOf(minAngle, sp.angle)
        }
        assertEquals(0.0, abs(wrapAngle(planner.angle - secondGoal)), 1.0e-6)
        assertEquals(0.0, planner.rate, 1.0e-9)
    }

    @Test
    fun stabilizerFeedforwardCounterRotatesWithinMotorRateLimit() {
        val planner = JointCommandPlanner(continuous, band, 0.0)
        val hullOmega = Math.toRadians(25.0) // hull yawing +25 deg/s, stabilizer needs -25 deg/s
        var target = 0.0
        var maxTrackingError = 0.0
        repeat(120) {
            target -= hullOmega * dt
            val sp = planner.advance(target, planner.angle, dt, targetVelocityRadPerS = -hullOmega)
            assertTrue(abs(sp.rate) <= maxRate + 1.0e-9, "rate exceeded motor limit: ${sp.rate}")
            if (it > 10) {
                maxTrackingError = maxOf(maxTrackingError, abs(wrapAngle(sp.angle - target)))
            }
        }
        assertTrue(
            Math.toDegrees(maxTrackingError) < 0.6,
            "stabilizer tracking error too large: ${Math.toDegrees(maxTrackingError)} deg",
        )
    }

    @Test
    fun blockedJointReleasesCleanlyWhenObstacleClearsUnderSlowCompliantCreep() {
        val planner = JointCommandPlanner(limited(-2.0, 2.0), band, 0.0)
        val wallAt = Math.toRadians(5.0)
        var measured = 0.0
        var detectedBlock = false
        repeat(60) {
            val sp = planner.advance(Math.toRadians(30.0), measured, dt)
            if (sp.blocked && sp.blockedDirection == 1) detectedBlock = true
            measured = minOf(sp.angle, wallAt)
        }
        assertTrue(detectedBlock, "must enter +1 blocked state against wall")

        // Wall disappears, and 10% compliant torque creeps only 0.06 deg/step (< 0.25 deg probe).
        // The probe angle must stay anchored so the joint catches up and unlocks cleanly instead of
        // creeping forever in blocked compliance.
        var releasedStep = -1
        for (step in 1..20) {
            measured += Math.toRadians(0.06)
            val sp = planner.advance(Math.toRadians(30.0), measured, dt)
            if (!sp.blocked) {
                releasedStep = step
                break
            }
        }
        assertTrue(releasedStep in 1..10, "blocked joint must release once obstacle clears, got step=$releasedStep")
    }
}
