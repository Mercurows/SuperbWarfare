package com.atsuishio.superbwarfare.physics.ground

import com.atsuishio.superbwarfare.physics.terrain.GroundContactDecision
import com.atsuishio.superbwarfare.physics.terrain.GroundContactResponse
import com.atsuishio.superbwarfare.physics.terrain.SmoothTerrainContactMath
import com.jme3.math.Vector3f
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class GroundRampProbeTest {
    // A four-block staircase starting at z=0, with a flat landing.
    private fun stairs(x: Int, y: Int, z: Int): Double =
        if (y < (z + 1).coerceIn(0, 4)) y + 1.0 else Double.NaN

    private fun path(front: Double) = RampPath(.5, 0.0, front - 4.0, .5, 0.0, front)

    @Test fun slabStairsReduceVerticalAssistWithoutReducingDrive() {
        fun scan(rise: Double, spacing: Int) = path(.2).scan(1.2, 7.5, 2.05) { _, y, z ->
            val top = if (z < 0) 0.0 else (1 + z / spacing) * rise
            if (y < top) minOf(y + 1.0, top) else Double.NaN
        }!!
        val slabs = scan(.5, 1)
        val blocks = scan(1.0, 1)
        assertTrue(slabs.continuous && blocks.continuous)
        assertEquals(.5, slabs.riseScale)
        assertEquals(1.0, blocks.riseScale)
        assertTrue(scan(.5, 2).riseScale < slabs.riseScale)
        fun effort(ramp: RampClearance) = GroundStepAssist().step(.016, 1.0, 18.0, 1.0,
            true, 0.0, 0.0, 5.0, 0.0, ramp)!!
        val gentle = effort(slabs)
        val steep = effort(blocks)
        assertTrue(gentle.lift in 0.01..steep.lift * .5)
        assertTrue(gentle.pitch > steep.pitch && gentle.pitch < 0.0)
        assertEquals(steep.push, gentle.push, 1e-6)
        fun recovery(scale: Double, depth: Double) =
            slabs.copy(riseScale = scale, embeddedM = depth).recoveryLift(0.0, 0.0, 9.81)
        assertTrue(recovery(.5, .12) < recovery(1.0, .12))
        assertEquals(recovery(1.0, .35), recovery(.5, .35))
    }

    @Test fun speedAndOverhangStartPitchBeforeContact() {
        val approach = path(-2.5)
        assertNull(approach.scan(1.2, 0.0, 2.05, ::stairs))
        val ramp = approach.scan(1.2, 7.5, 2.05, ::stairs)!!
        assertTrue(ramp.continuous && ramp.leading > 0.0)
        assertEquals(0.0, ramp.trailing)
        assertEquals(0.0, ramp.recoveryLift(0.0, 4.0, 9.81))
        val assist = GroundStepAssist()
        val effort = assist.step(.016, 1.0, 18.0, 0.0, true, 0.0, 0.0, 7.5, 0.0, ramp)!!
        assertTrue(effort.pitch < 0.0 && effort.lift in 0.01..0.86)
        val slow = assist.step(.016, 1.0, 18.0, 1.0, true, .1, 0.0, 1.0, 0.0, ramp)!!
        assertTrue(slow.push > .4)
        assertNull(assist.step(.016, 1.0, 18.0, 1.0, false, .1, 0.0, 7.5, 0.0, ramp))
    }

    @Test fun curbWallFlatAndDropDoNotEngageContinuousRampMode() {
        for (rise in listOf(-1, 0, 1, 2, 4)) {
            val ramp = path(-.6).scan(1.2, 7.5, 2.05) { _, y, z ->
                if (y < (if (z < 0) 0 else rise)) y.toDouble() + 1 else Double.NaN
            }
            if (rise == 1) assertFalse(ramp!!.continuous) else assertNull(ramp)
        }
        assertNull(path(-.6).scan(1.2, 7.5, .5, ::stairs))
    }

    @Test fun isolatedStepDoesNotStartAssistanceBeforeImpact() {
        val curb = RampClearance(1.0, 0.0, false)
        val budget = GroundContactBudget(1, 10000.0, 1f)
        budget.record(0, true, 10000.0, 0.0, 9.0, 9.0)
        budget.prepareClimb(1.0, 0.0, 0.0, curb)
        assertEquals(0.0, budget.stepContact)
        assertNull(GroundStepAssist().step(.016, 1.0, 18.0, 0.0, true, 0.0, 0.0, 9.0, 0.0, curb))
    }

    @Test fun obliqueApproachKeepsTheCrestOnTheCorrectGridLine() {
        val lane = RampPath(-3.5, 0.0, -2.0, -1.5, 1.0, 1.0)
        val ramp = lane.scan(1.2, 6.0, 2.05, ::stairs)!!
        assertTrue(ramp.continuous)
        assertEquals(0.0, lane.crests[2])
        assertEquals(-3.5 + 4.0 / 3.0, lane.crests[0], 1e-8)
    }

    @Test fun uphillAndReverseProbesPinCrestsToWorldEdges() {
        val lane = RampPath(.5, 0.0, -1.8, .5, 2.0, 1.2)
        val forward = lane.scan(1.0, 4.0, 2.05, ::stairs)!!
        assertTrue(forward.continuous)
        assertEquals(listOf(.5, 1.0, 0.0, .5, 2.0, 1.0, .5, 3.0, 2.0), lane.crests)
        val mirrored = RampPath(.5, 0.0, 1.8, .5, 2.0, -1.2)
        val reverse = mirrored.scan(1.0, -4.0, 2.05) { x, y, z -> stairs(x, y, -1 - z) }
        assertEquals(forward, reverse)
    }

    @Test fun embeddedBellyRecoversEvenAtRestWithoutLaunchingAtTheCrest() {
        // Leading wheel beyond the landing, middle of the belt 35 cm below the stair edges.
        val lane = RampPath(.5, .15, -.5, .5, 4.15, 3.5)
        val ramp = lane.scan(1.0, 0.0, 2.05, ::stairs)!!
        assertEquals(.35, ramp.embeddedM, 1e-6)
        assertTrue(ramp.recoveryLift(0.0, 0.0, 9.81) > 1.0)
        assertEquals(0.0, ramp.recoveryLift(3.0, 0.0, 9.81))
        assertEquals(0.0, ramp.copy(continuous = false).recoveryLift(0.0, 0.0, 9.81))
        for (hz in listOf(60, 100, 120)) {
            var speed = 0.0
            var depth = ramp.embeddedM
            repeat(hz / 3) {
                val lift = ramp.copy(embeddedM = depth).recoveryLift(speed, 0.0, 9.81)
                speed += (lift - 1.0) * 9.81 / hz
                depth -= speed / hz
                assertTrue(speed < 1.85)
            }
            assertTrue(depth in 0.0..0.10, "depth at $hz Hz: $depth")
        }
    }

    @Test fun trailingSupportTakesOverAtTheCrest() {
        val lane = RampPath(.5, 1.5, 1.3, .5, 4.15, 4.5)
        val ramp = lane.scan(1.0, 4.0, 2.05, ::stairs)!!
        assertTrue(ramp.continuous && ramp.trailing > ramp.leading)
        val effort = GroundStepAssist().step(.016, 1.0, 18.0, 1.0, true, .64, .3, 3.0, 1.0, ramp)!!
        assertTrue(effort.pitch > 0.0)
    }

    @Test fun risingWheelsGetLessAdditionalLiftOnSpacedSteps() {
        val center = Vector3f(0f, 1f, 0f)
        val pad = GroundContactDecision(GroundContactResponse.PAD, Vector3f.UNIT_Y, distance = -.04f)
        val rising = Vector3f(0f, 1.8f, 6f)
        assertSame(pad, SmoothTerrainContactMath.rampEntry(pad, Vector3f.ZERO, center, .4f))
        val eased = SmoothTerrainContactMath.rampEntry(pad, rising, center, .4f)
        assertEquals(-.014f, eased.distance, 1e-5f)
        val ramp = GroundContactDecision(GroundContactResponse.HEIGHT_FIELD,
            Vector3f(0f, 1f, -1f).normalize(), distance = -.04f)
        val normal = SmoothTerrainContactMath.rampEntry(ramp, rising, center, .4f).normalTowardBody!!
        assertTrue(-normal.dot(rising) / normal.y in 0f..0.31f)
        assertEquals(0.0, RampClearance(.2, .2, true, .04).recoveryLift(0.0, 3.0, 9.81))
    }

    @Test fun entryReducesFrontalImpulseAndPreservesWallAndSettledContacts() {
        val original = GroundContactDecision(GroundContactResponse.HEIGHT_FIELD,
            Vector3f(0f, 1f, -1f).normalize(), distance = -.03f)
        val center = Vector3f(0f, 1f, 0f)
        val approach = Vector3f(0f, 0f, 7.5f)
        val softened = SmoothTerrainContactMath.rampEntry(original, approach, center, .4f)
        assertTrue(softened.normalTowardBody!!.dot(approach) >= -1.65f)
        val slab = SmoothTerrainContactMath.rampEntry(original, approach, center, .4f, .5f)
        assertTrue(slab.normalTowardBody!!.dot(approach) > softened.normalTowardBody!!.dot(approach))
        assertEquals(.4f, center.distance(softened.actionPointWorld!!), 1e-5f)
        assertEquals(original.distance, softened.distance)
        val deep = SmoothTerrainContactMath.rampEntry(original.copy(slopeDepthM = .25f), approach, center, .4f)
        assertTrue(deep.normalTowardBody!!.dot(approach) < softened.normalTowardBody!!.dot(approach))
        assertTrue(deep.normalTowardBody!!.dot(approach) >= -3.1f)
        assertEquals(original.distance, deep.distance)
        val wall = original.copy(response = GroundContactResponse.WALL)
        assertSame(wall, SmoothTerrainContactMath.rampEntry(wall, approach, center, .4f))
        assertSame(original, SmoothTerrainContactMath.rampEntry(original, Vector3f(0f, 4f, 4f), center, .4f))
    }
}
