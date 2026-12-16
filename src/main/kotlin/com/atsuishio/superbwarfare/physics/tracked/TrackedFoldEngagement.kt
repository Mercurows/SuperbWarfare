package com.atsuishio.superbwarfare.physics.tracked

/** Persistent ownership. Height is deliberately absent from the ordering rule. */
internal class TrackedFoldEngagement {
    enum class Change { NONE, ACQUIRED, RETAINED, HANDED_OFF, RELEASED }
    data class Decision(val corner: TrackedTerrainSurface.Corner?, val change: Change, val sequence: Long,
                        val supported: Boolean = corner != null)
    data class Selection<C>(val candidate: C?, val change: Change, val sequence: Long, val supported: Boolean)
    private var current: TrackedEdgeIdentity? = null
    private var sequence = 0L
    private var supported = false
    data class State(val edge: TrackedEdgeIdentity?, val sequence: Long, val supported: Boolean = false)
    fun snapshot() = State(current, sequence, supported)
    fun restore(state: State) { current = state.edge; sequence = state.sequence; supported = state.supported }

    fun advance(candidates: List<TrackedTerrainSurface.Corner>, forwardAlongInterval: Boolean,
                acquireClearance: Float, releaseClearance: Float,
                supportClearance: (TrackedTerrainSurface.Corner) -> Float = { it.clearance }): Decision {
        require(acquireClearance.isFinite() && releaseClearance.isFinite() && acquireClearance >= releaseClearance)
        require(candidates.all { it.edgeId != null })
        val selection = advance(candidates, forwardAlongInterval, { checkNotNull(it.edgeId) }, { it.station }) {
                candidate, retainsSupport ->
            supportClearance(candidate) >= if (retainsSupport) releaseClearance else acquireClearance
        }
        return Decision(selection.candidate, selection.change, selection.sequence, selection.supported)
    }

    /** Select on exact identity and metre station. [supports] receives the prior support of a retained edge. */
    fun <C : Any> advance(
        candidates: List<C>,
        forwardAlongInterval: Boolean,
        identity: (C) -> TrackedEdgeIdentity,
        station: (C) -> Double,
        supports: (C, Boolean) -> Boolean,
    ): Selection<C> {
        val previous = current
        val retained = if (previous == null) null else candidates.firstOrNull {
            val edge = identity(it)
            edge == previous || previous.continues(edge)
        }
        // Identity belongs to the real edge while it remains in the interval.
        // A temporary contact gap can straighten the belt without letting a
        // later corner steal that identity. Support has its own hysteresis:
        // retaining an identity must not reactivate it at the release threshold.
        if (retained != null) {
            current = identity(retained)
            supported = supports(retained, supported)
            return Selection(retained, Change.RETAINED, sequence, supported)
        }
        // The first corner encountered is nearest the trailing end once inside
        // the interval. A newly entering leading corner cannot steal ownership.
        val eligible = candidates.filter { supports(it, false) }
        val next = if (forwardAlongInterval) eligible.minByOrNull(station) else eligible.maxByOrNull(station)
        current = next?.let(identity)
        supported = next != null
        if (current != previous) sequence++
        val change = when {
            previous == null && next == null -> Change.NONE
            previous == null -> Change.ACQUIRED
            next == null -> Change.RELEASED
            else -> Change.HANDED_OFF
        }
        return Selection(next, change, sequence, supported)
    }
}
