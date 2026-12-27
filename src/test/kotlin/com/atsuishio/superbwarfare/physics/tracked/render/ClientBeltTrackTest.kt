package com.atsuishio.superbwarfare.physics.tracked.render

import com.atsuishio.superbwarfare.physics.tracked.AnimatedBeltRenderData
import com.atsuishio.superbwarfare.physics.tracked.TrackedRenderState
import com.atsuishio.superbwarfare.physics.tracked.TrackedSide
import com.atsuishio.superbwarfare.physics.tracked.TrackedSideRenderState
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import kotlin.math.hypot

class ClientBeltTrackTest {
    private var solves = 0

    private fun frame(height: Double, revision: Long = 1) = TrackedRenderState(
        revision = revision,
        left = TrackedSideRenderState(visibleCount = 40, animated = AnimatedBeltRenderData(
            worldCrestXYZ = if (height > 0) listOf(0.0, height, 0.0) else emptyList(),
        )),
        right = TrackedSideRenderState(visibleCount = 40, animated = AnimatedBeltRenderData()),
    )

    // Change both the number of pieces and the length when the crest arrives.
    private fun solve(state: TrackedSideRenderState): TrackedBeltPath.Path {
        solves++
        val h = state.animated!!.worldCrestXYZ.getOrNull(1) ?: 0.0
        return if (h == 0.0) TrackedBeltPath.polyline(
            listOf(0.0, 0.0, 1.0, 1.0), listOf(2.0, -2.0, -2.0, 2.0),
        )!! else TrackedBeltPath.polyline(
            listOf(0.0, h, 0.0, 1.0, 1.0), listOf(2.0, 0.0, -2.0, -2.0, 2.0),
        )!!
    }

    @Test fun crestAppearsAndDisappearsWithoutPositionOrHeadingJumps() {
        val flat = frame(0.0)
        val track = ClientBeltTrack(flat)
        fun at(t: Float) = track.shape(TrackedSide.LEFT, t, ::solve)!!.sample(.16, .025)
        track.advance(frame(.4))
        assertEquals(0.0, at(0f).y)
        val middle = at(.5f)
        val end = at(1f)
        assertTrue(middle.y > 0.0 && middle.y < end.y)
        val before = at(.999f)
        track.advance(flat)
        assertEquals(end, at(0f))
        val after = at(.001f)
        assertEquals(end.y - before.y, after.y - end.y, 1e-6)
        assertEquals(end.tangentY - before.tangentY, after.tangentY - end.tangentY, 1e-6)
        val last = at(1f)
        track.advance(flat)
        assertEquals(last, at(0f))
        assertEquals(0.0, at(1f).y)
        assertEquals(3, solves)
    }

    @Test fun sidesAreIndependentAndRollingUsesTheSamePhaseOnEveryContour() {
        val track = ClientBeltTrack(frame(0.0))
        track.advance(frame(.35))
        val left = track.shape(TrackedSide.LEFT, .7f, ::solve)!!
        val right = track.shape(TrackedSide.RIGHT, .7f, ::solve)!!
        assertTrue(left.sample(.1).y > 0)
        assertEquals(0.0, right.sample(.1).y)
        for (i in 0..40) {
            val u = i / 40.0
            val p = left.sample(u, .025)
            val wrapped = left.sample(u - 1.0, .025)
            assertEquals(p.y, wrapped.y, 1e-8)
            assertEquals(p.z, wrapped.z, 1e-8)
            assertEquals(1.0, hypot(p.tangentY, p.tangentZ), 1e-8)
        }
        repeat(5) { track.shape(TrackedSide.LEFT, .9f, ::solve) }
        assertEquals(4, solves)
    }

    @Test fun assemblyReplacementDiscardsOldContours() {
        val track = ClientBeltTrack(frame(.4))
        track.advance(frame(0.0, revision = 2))
        assertEquals(0.0, track.shape(TrackedSide.LEFT, 0f, ::solve)!!.sample(.16).y)
        assertEquals(1, solves)
    }
}
