package com.atsuishio.superbwarfare.physics.ground

import com.atsuishio.superbwarfare.physics.terrain.SmoothTerrainContact
import org.joml.Vector3d
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TrackGripTest {
    private val left = TrackGrip(5000.0, 6)
    private val right = TrackGrip(5000.0, 6)
    private val budget = GroundContactBudget(16, 10000.0, 1.2f, trackRoadWheels = 12)

    private fun sample(leftCount: Int, rightCount: Int) {
        budget.clear()
        val contact = SmoothTerrainContact.forWheel(.3f)
        val forward = Vector3d(0.0, 0.0, 1.0)
        for ((offset, side, count) in listOf(Triple(0, left, leftCount), Triple(8, right, rightCount))) {
            side.clear()
            repeat(count) { side.touch() }
            repeat(8) { budget.sampleTrack(offset + it, contact, forward, side.loadAt(it < count), it < count) }
        }
    }

    @Test fun recoveryUsesRoadWheelCountAndResamplesPlatformSupportEveryStep() {
        fun step(count: Int): Double {
            sample(count, count)
            return budget.recoveryPush(.01, 1.0, 0.0, 10.0, false, false)
        }
        repeat(50) { assertEquals(0.0, step(6)) }
        repeat(50) { step(1) }
        assertEquals(.95, step(1), 1e-8)
        assertEquals(0.0, step(0))
    }

    @Test fun oneGuideHasTheSameTractionAsAllRoadWheelsInEitherDirection() {
        for (direction in listOf(-1.0, 1.0)) for (count in listOf(1, 2, 6, 8)) {
            sample(1, count)
            budget.prepareClimb(direction, 0.0, 0.0)
            assertEquals(1.0, budget.support, 1e-8)
            assertEquals(12000.0, budget.gripLimitN, .01)
            assertEquals(4000.0, budget.driveN(0, 8000.0), .01)
            assertEquals(4000.0, (8..15).sumOf { budget.driveN(it, 8000.0) }, .01)
            assertEquals(0.0, budget.driveN(1, 8000.0))
            assertEquals(3000.0, budget.brakeN(0, 6000.0), .01)
        }
    }

    @Test fun contactTransfersWithoutLeavingGripOnTheAirborneBelt() {
        sample(6, 6)
        assertEquals(1f, left.longitudinalScale)
        sample(0, 1)
        assertEquals(.5, budget.support)
        assertEquals(6000.0, budget.gripLimitN, .01)
        assertEquals(0.0, budget.driveN(0, 10000.0))
        assertEquals(6000.0, budget.driveN(8, 10000.0), .01)
        assertEquals(3f, right.longitudinalScale)
        sample(1, 0)
        assertEquals(0.0, budget.driveN(8, 10000.0))
        sample(0, 0)
        assertEquals(0.0, budget.support)
        assertEquals(0.0, left.loadAt(true))
    }
}
