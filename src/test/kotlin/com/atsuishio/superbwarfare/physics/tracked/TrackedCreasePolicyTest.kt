package com.atsuishio.superbwarfare.physics.tracked

import cn.solarmoon.spark_core.physics.terrain.ExactTerrainBox
import com.atsuishio.superbwarfare.physics.tracked.TrackedArticulationLayout.Crease
import com.atsuishio.superbwarfare.physics.tracked.TrackedCreasePolicy.Support
import com.atsuishio.superbwarfare.physics.tracked.TrackedFoldGeometry.Section
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The 99A straight-lay fixture uses a chord of about 1.13 m and a minimum half
 * length of 0.05 m. Lengths are in metres and speeds in m/s.
 */
class TrackedCreasePolicyTest {
    private val chordM = 1.1328125
    private val minimum = TrackedArticulationLayout.MIN_HALF_LENGTH_M / chordM
    private val halfHeight = 0.048828125
    private val halfWidth = 0.25

    @Test
    fun forwardTravelGathersTheCreaseAtTheFrontEnd() {
        val next = TrackedCreasePolicy.straight(Crease(0.5, 0.0), chordM, 2.0)
        assertEquals(Crease(minimum, 0.0), next)
    }

    @Test
    fun reverseTravelGathersTheCreaseAtTheRearEnd() {
        val next = TrackedCreasePolicy.straight(Crease(0.5, 0.0), chordM, -0.4)
        assertEquals(Crease(1.0 - minimum, 0.0), next)
    }

    @Test
    fun restKeepsThePreviousFractionAndAlwaysLaysStraight() {
        val previous = Crease(0.3, 0.07)
        for (speed in listOf(0.0, TrackedCreasePolicy.STILL_SPEED_MPS, -TrackedCreasePolicy.STILL_SPEED_MPS)) {
            assertEquals(Crease(0.3, 0.0), TrackedCreasePolicy.straight(previous, chordM, speed))
        }
    }

    @Test
    fun aKeptFractionStaysInsideTheMinimumHalves() {
        // A longer previous chord allowed a fraction that the current chord no longer admits.
        val next = TrackedCreasePolicy.straight(Crease(0.01, 0.0), chordM, 0.0)
        assertEquals(Crease(minimum, 0.0), next)
    }

    @Test
    fun aChordShorterThanTwoMinimumHalvesKeepsTheMiddle() {
        val next = TrackedCreasePolicy.straight(Crease(0.2, 0.0), 0.08, 3.0)
        assertEquals(Crease(0.5, 0.0), next)
    }

    @Test
    fun groundCornersMeetBothLowerFacesOfTheInstalledSection() {
        val start = Vec3.ZERO
        val end = Vec3(1.0, 0.0, 0.0)
        for (directorSign in listOf(1.0, -1.0)) {
            val director = Vec3(0.0, 0.0, directorSign)
            val section = Section(start, end, director)
            // Two raised crests and a flush point from the original 1 m native probe.
            for (ground in listOf(Vec3(0.225, 0.08, 0.0), Vec3(0.5, 0.08, 0.0), Vec3(0.225, -halfHeight, 0.0))) {
                val target = TrackedCreasePolicy.supportedCrease(section, ground, halfHeight, halfWidth)
                assertNotNull(target)
                val fold = section.center(target!!)
                // Evaluate each lower face independently from its actual centreline and native signed normal.
                val first = director.cross(fold.subtract(start)).normalize().scale(directorSign)
                val second = director.cross(end.subtract(fold)).normalize().scale(directorSign)
                assertEquals(-halfHeight, ground.subtract(start).dot(first), 2e-16)
                assertEquals(-halfHeight, ground.subtract(end).dot(second), 2e-16)
            }
        }
    }

    @Test
    fun anUnrepresentableCrestDoesNotSnapToTheMinimumStation() {
        val section = Section(Vec3.ZERO, Vec3(1.0, 0.0, 0.0), Vec3(0.0, 0.0, 1.0))
        val short = Vec3(0.02, -0.048, 0.0)
        assertEquals(0.018953244941531885, section.miter(short, halfHeight, halfWidth)!!.fraction, 2e-16)
        assertNull(TrackedCreasePolicy.supportedCrease(section, short, halfHeight, halfWidth))
        assertNull(section.miter(Vec3(0.02, 0.005, 0.0), halfHeight, halfWidth))
    }

    @Test
    fun anUpwardWitnessSelectsOnlyItsActualRidge() {
        val section = alongZ()
        val crest = ExactTerrainBox(-1.0, -0.5, 0.25, 1.0, 0.08, 0.5)
        // The original overhead control has more than 0.2 m of empty space above the straight belt.
        val overhead = ExactTerrainBox(-1.0, 0.25, 0.625, 1.0, 0.5, 0.875)
        val boxes = listOf(overhead, crest)
        val interiorTop = Support(crest, Vec3(0.0, 0.08, 0.375))
        val underside = Support(overhead, Vec3(0.0, 0.25, 0.875))
        val engagement = TrackedFoldEngagement()
        fun select(witnesses: List<Support>) = TrackedCreasePolicy.select(section, boxes, witnesses, engagement, false)

        assertNull(select(listOf(interiorTop, underside)).candidate)
        val active = select(listOf(Support(crest, Vec3(0.0, 0.08, 0.25)), underside))
        assertTrue(active.supported)
        assertEquals(0.25, active.candidate!!.point.z)
        assertEquals(TrackedFoldEngagement.Change.ACQUIRED, active.change)
    }

    @Test
    fun aNewHigherRidgeCannotTakeAnOwnedIntervalUntilTheFirstLeaves() {
        val section = alongZ()
        val first = ExactTerrainBox(-1.0, -0.5, 0.25, 1.0, 0.08, 0.375)
        val next = ExactTerrainBox(-1.0, -0.5, 0.5, 1.0, 0.125, 0.625)
        val firstContact = Support(first, Vec3(0.0, 0.08, 0.25))
        val nextContact = Support(next, Vec3(0.0, 0.125, 0.5))
        val engagement = TrackedFoldEngagement()
        val initial = TrackedCreasePolicy.select(section, listOf(first, next), listOf(firstContact), engagement, true)
        val retained = TrackedCreasePolicy.select(section, listOf(next, first), listOf(nextContact), engagement, true)
        assertEquals(initial.candidate!!.edgeId, retained.candidate!!.edgeId)
        assertFalse(retained.supported)
        assertEquals(TrackedFoldEngagement.Change.RETAINED, retained.change)
        val handed = TrackedCreasePolicy.select(section, listOf(next), listOf(nextContact), engagement, true)
        assertEquals(0.5, handed.candidate!!.point.z)
        assertTrue(handed.supported)
        assertEquals(TrackedFoldEngagement.Change.HANDED_OFF, handed.change)
        assertEquals(initial.sequence + 1, handed.sequence)
    }

    private fun alongZ() = Section(Vec3(0.5, 0.0, 0.0), Vec3(0.5, 0.0, 1.0), Vec3(1.0, 0.0, 0.0))
}
