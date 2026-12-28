package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.physics.air.HelicopterDynamics
import com.atsuishio.superbwarfare.physics.tracked.render.ClientBeltTrack

/** Client thread only. Only advance() changes the interpolation endpoints. */
internal class ClientRenderTrack(initial: VehicleSnapshot) {
    var latest = initial
        private set
    var belts = initial.render.tracked?.let(::ClientBeltTrack)
        private set
    private var previous = initial
    private var current = initial
    private val pending = ArrayDeque<VehicleSnapshot>(6)
    private var staleTicks = 0
    private var cachedAlpha = Float.NaN
    private var cached = initial.render

    fun receive(state: VehicleSnapshot) {
        if (state === latest) return
        if (state.bodyGeneration != latest.bodyGeneration) {
            pending.clear()
        } else if (state.seconds <= latest.seconds) return
        latest = state
        if (pending.size == 6) pending.removeFirst()
        pending.addLast(state)
    }

    fun advance() {
        val before = current
        advanceSnapshots()
        val tracked = current.render.tracked
        // A discontinuity resets both endpoints. Even a missing packet must advance
        // the contour history once so the last half-tick settles without replaying.
        val history = belts
        if (tracked == null || history == null || previous !== before) {
            belts = tracked?.let(::ClientBeltTrack)
        } else {
            history.advance(tracked)
        }
    }

    private fun advanceSnapshots() {
        previous = current
        cachedAlpha = Float.NaN
        if (pending.isEmpty()) {
            staleTicks++
            return
        }
        staleTicks = 0
        val lead = latest.seconds - current.seconds
        if (current.bodyGeneration != latest.bodyGeneration || lead > .30 ||
            current.rigid.position.distanceToSqr(pending.first().rigid.position) > 256.0) {
            previous = latest
            current = latest
            pending.clear()
            return
        }

        // One tick of reserve absorbs a late packet. Correct clock drift gradually.
        val drift = lead - lead.coerceIn(.09, .11)
        val step = .05 + (drift * .15).coerceIn(-.005, .01)
        val time = minOf(current.seconds + step, latest.seconds)
        var from = current
        while (pending.isNotEmpty() && pending.first().seconds <= time + 1e-7) {
            from = pending.removeFirst()
        }
        current = if (pending.isEmpty() || from.seconds >= time) from else {
            val to = pending.first()
            from.interpolate(to, ((time - from.seconds) / (to.seconds - from.seconds)).toFloat())
        }
    }

    fun pose(): VehicleSnapshot? = current.takeIf { staleTicks < 4 && latest.simulationSeconds.isFinite() }

    /** Integrate speed once per presentation tick, independent of packet count. */
    private fun meanRotorRpm(): Float {
        if (staleTicks >= 4) return 0f
        val end = current.render.air?.rotorRpm ?: return 0f
        val start = previous.render.air?.rotorRpm ?: end
        return ((start + end) * .5f).coerceIn(-1f, 1f)
    }

    fun shipPropellerStep() = meanRotorRpm() * ShipPropellerSpin.CLIENT_TICK_RADIANS

    fun aircraftPropellerStep() = meanRotorRpm().coerceAtLeast(0f) * (42f / 20f)

    fun helicopterRotorStep() = meanRotorRpm().coerceAtLeast(0f) * (HelicopterDynamics.MAX_ROTOR_RAD_PER_S / 20).toFloat()

    fun sample(partialTick: Float): VehiclePhysicsRenderState {
        val t = partialTick.coerceIn(0f, 1f)
        if (previous === current || t == 1f) return current.render
        if (t == 0f) return previous.render
        if (cachedAlpha == t) return cached
        cached = previous.render.interpolate(current.render, t)
        cachedAlpha = t
        return cached
    }
}
