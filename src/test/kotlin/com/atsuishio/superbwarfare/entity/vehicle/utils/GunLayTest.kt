package com.atsuishio.superbwarfare.entity.vehicle.utils

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Contracts of the gun laying shared by the server tick and the client's per-frame prediction.
 * Rates are the 99A's: 48 deg/s, which is 2.4 deg per 20 Hz tick.
 */
class GunLayTest {
    private val perTick = GunLayStep(yawDeg = 2.4f, pitchDeg = 2.4f, pitchGain = 1f)
    private val limits = GunLayLimits(minYawDeg = -514f, maxYawDeg = 514f, minPitchDeg = -20f, maxPitchDeg = 5f)

    /** Lays toward [goal] in the turret's own convention for [seconds] at [framesPerSecond]. */
    private fun lay(goal: GunAngles, seconds: Float, framesPerSecond: Int, from: GunAngles = GunAngles(0f, 0f)): GunAngles {
        var current = from
        val step = perTick.scaled(20f / framesPerSecond)
        repeat((seconds * framesPerSecond).toInt()) {
            // Yaw error is current minus goal, pitch error is goal minus current.
            current = stepGunLay(current, current.yawDeg - goal.yawDeg, goal.pitchDeg - current.pitchDeg, step, limits)
        }
        return current
    }

    @Test
    fun theFirstFrameAlreadyMovesAtTheFullTraverseRate() {
        val first = stepGunLay(GunAngles(0f, 0f), -30f, -10f, perTick.scaled(20f / 60f), limits)

        assertEquals(0.8f, first.yawDeg, 1.0e-5f)
        assertEquals(-0.8f, first.pitchDeg, 1.0e-5f)
    }

    @Test
    fun theTraverseRateDoesNotDependOnTheFrameRate() {
        for (framesPerSecond in listOf(20, 60, 144, 240)) {
            val after = lay(GunAngles(90f, -15f), seconds = 0.25f, framesPerSecond = framesPerSecond)

            assertEquals(12f, after.yawDeg, 1.0e-3f, "at $framesPerSecond fps")
            assertEquals(-12f, after.pitchDeg, 1.0e-3f, "at $framesPerSecond fps")
        }
    }

    @Test
    fun aSmallCorrectionLandsExactlyAndStays() {
        val goal = GunAngles(2f, -1f)
        var current = GunAngles(0f, 0f)
        var highest = 0f
        repeat(30) {
            current = lay(goal, seconds = 1f / 60f, framesPerSecond = 60, from = current)
            highest = maxOf(highest, current.yawDeg)
        }

        assertEquals(goal.yawDeg, current.yawDeg, 1.0e-5f)
        assertEquals(goal.pitchDeg, current.pitchDeg, 1.0e-5f)
        assertEquals(goal.yawDeg, highest, 1.0e-5f, "overshot")
    }

    @Test
    fun commandsStayInsideTheTravelLimits() {
        val after = lay(GunAngles(0f, 40f), seconds = 2f, framesPerSecond = 60)
        val raised = lay(GunAngles(0f, -60f), seconds = 2f, framesPerSecond = 60)

        assertEquals(5f, after.pitchDeg, 0f)
        assertEquals(-20f, raised.pitchDeg, 0f)
    }

    @Test
    fun aLeadWithinTheAllowanceIsKeptAndALargerOneIsCut() {
        val mount = GunAngles(10f, 0f)

        val kept = reconcileGunLay(GunAngles(25f, -3f), mount, 0, 0, leadDeg = 30f)
        val cut = reconcileGunLay(GunAngles(55f, -3f), mount, 0, 0, leadDeg = 30f)
        val behind = reconcileGunLay(GunAngles(-55f, -3f), mount, 0, 0, leadDeg = 30f)

        assertEquals(GunAngles(25f, -3f), kept)
        assertEquals(40f, cut.yawDeg, 1.0e-4f)
        assertEquals(-20f, behind.yawDeg, 1.0e-4f)
    }

    @Test
    fun aContinuousTurretKeepsItsTurnCount() {
        // 350 and -10 are the same direction: nothing to correct.
        val same = reconcileGunLay(GunAngles(350f, 0f), GunAngles(-10f, 0f), 0, 0, leadDeg = 30f)
        val across = reconcileGunLay(GunAngles(-179f, 0f), GunAngles(179f, 0f), 0, 0, leadDeg = 30f)

        assertEquals(350f, same.yawDeg, 1.0e-4f)
        assertEquals(-179f, across.yawDeg, 1.0e-4f)
    }

    @Test
    fun noLeadGoesIntoABlockButPullingAwayIsImmediate() {
        val mount = GunAngles(20f, -5f)

        val pushing = reconcileGunLay(GunAngles(22f, -7f), mount, 1, -1, leadDeg = 30f)
        val pullingAway = reconcileGunLay(GunAngles(18f, -3f), mount, 1, -1, leadDeg = 30f)

        assertEquals(mount.yawDeg, pushing.yawDeg, 1.0e-4f)
        assertEquals(mount.pitchDeg, pushing.pitchDeg, 1.0e-4f)
        assertEquals(18f, pullingAway.yawDeg, 1.0e-4f)
        assertEquals(-3f, pullingAway.pitchDeg, 1.0e-4f)
    }

    @Test
    fun delayedSnapshotCannotCarryTheDisplayBeyondANewTarget() {
        val target = GunAngles(90f, -5f)
        val from = GunAngles(88f, -3f)
        val solved = GunAngles(140f, -60f)
        assertEquals(target, reconcileGunLay(target, solved, 0, 0, 12f, target, from))
        assertEquals(target, reconcileGunLay(target, solved, 0, 0, 12f, target, target))
        val pullingBack = reconcileGunLay(target, GunAngles(50f, 0f), 0, 0, 12f, target, from)
        assertEquals(62f, pullingBack.yawDeg)
    }

    @Test
    fun yawWrapsLikeTheEntityTick() {
        val cases = listOf(361f to -359f, 360f to 360f, -360f to 360f, -361f to 359f, 45f to 45f, 1530f to 90f)
        for ((raw, wrapped) in cases) {
            assertEquals(wrapped, wrapGunYaw(raw), 1.0e-4f, "from $raw")
        }
    }
}
