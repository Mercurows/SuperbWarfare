package com.atsuishio.superbwarfare.physics.tracked.render

import com.atsuishio.superbwarfare.physics.tracked.TrackedRenderState
import com.atsuishio.superbwarfare.physics.tracked.TrackedSide
import com.atsuishio.superbwarfare.physics.tracked.TrackedSideRenderState
import kotlin.math.hypot

/** Per-vehicle client tick history. Solve each visible side once, even across multiple render passes. */
internal class ClientBeltTrack(initial: TrackedRenderState) {
    private class Frame(val state: TrackedRenderState) {
        private var left: TrackedBeltPath.Path? = null
        private var right: TrackedBeltPath.Path? = null

        fun path(side: TrackedSide, solve: (TrackedSideRenderState) -> TrackedBeltPath.Path?) =
            when (side) {
                TrackedSide.LEFT -> left ?: solve(state.left)?.also { left = it }
                TrackedSide.RIGHT -> right ?: solve(state.right)?.also { right = it }
            }
    }

    private var current = Frame(initial)
    private var previous = current
    private var older = current

    fun advance(next: TrackedRenderState) {
        val old = current.state
        if (old.revision != next.revision || old.left.visibleCount != next.left.visibleCount ||
            old.right.visibleCount != next.right.visibleCount) {
            current = Frame(next)
            previous = current
            older = current
            return
        }
        older = previous
        previous = current
        if (next !== old) current = Frame(next)
    }

    fun shape(
        side: TrackedSide, partialTick: Float, solve: (TrackedSideRenderState) -> TrackedBeltPath.Path?,
    ): BeltShape? {
        if (current.state.side(side).animated == null) return null
        val c = current.path(side, solve) ?: return null
        val b = previous.path(side, solve) ?: c
        val a = older.path(side, solve) ?: b
        return BeltShape(a, b, c, partialTick.toDouble().coerceIn(0.0, 1.0))
    }
}

/**
 * A quadratic B-spline over three solved contours keeps both position and velocity
 * continuous when an obstacle appears or a wheel starts wrapping the belt.
 * Only shape lags by half a tick. All paths use the same live scroll phase.
 */
internal class BeltShape(
    private val older: TrackedBeltPath.Path,
    private val previous: TrackedBeltPath.Path,
    val current: TrackedBeltPath.Path,
    t: Double,
) {
    private val a = 0.5 * (1.0 - t) * (1.0 - t)
    private val c = 0.5 * t * t
    private val b = 1.0 - a - c

    /** Fractional distance around the loop from the fixed front guide, independent of total length. */
    fun sample(fraction: Double, pitchFraction: Double = 0.0): TrackedBeltPath.Sample {
        val mid = previous.plateAt(fraction * previous.length, pitchFraction * previous.length)
        if (older === previous && previous === current) return mid
        val start = if (older === previous || a == 0.0) mid else
            older.plateAt(fraction * older.length, pitchFraction * older.length)
        val end = if (previous === current || c == 0.0) mid else
            current.plateAt(fraction * current.length, pitchFraction * current.length)
        val dy = a * start.tangentY + b * mid.tangentY + c * end.tangentY
        val dz = a * start.tangentZ + b * mid.tangentZ + c * end.tangentZ
        val norm = hypot(dy, dz)
        return TrackedBeltPath.Sample(
            a * start.y + b * mid.y + c * end.y,
            a * start.z + b * mid.z + c * end.z,
            if (norm > 1e-8) dy / norm else mid.tangentY,
            if (norm > 1e-8) dz / norm else mid.tangentZ,
        )
    }
}
