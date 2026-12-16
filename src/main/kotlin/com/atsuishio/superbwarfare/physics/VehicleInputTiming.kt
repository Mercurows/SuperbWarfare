package com.atsuishio.superbwarfare.physics

import kotlinx.serialization.Serializable
import kotlin.math.ceil

/** Client timestamps are echoed, never subtracted from a server clock. */
@Serializable
data class VehicleInputTiming(
    val sequence: Long = 0,
    val controllerEpoch: Long = 0,
    val sampledNanos: Long = 0,
    val receivedNanos: Long = 0,
    val handledNanos: Long = 0,
    val publishedNanos: Long = 0,
    val consumedNanos: Long = 0,
    val solvedNanos: Long = 0,
    val snapshotNanos: Long = 0,
    val sentNanos: Long = 0,
    val simulationLagSeconds: Double = 0.0,
)

/** Metadata about the two solved states that actually contributed to a draw. */
internal data class VehiclePresentationSource(
    val previous: VehicleInputTiming?, val next: VehicleInputTiming?,
    val previousSeconds: Double, val nextSeconds: Double, val alpha: Float,
) {
    fun contributingInputs(): List<VehicleInputTiming> = when {
        alpha <= 0f -> listOfNotNull(previous)
        alpha >= 1f -> listOfNotNull(next)
        else -> listOfNotNull(previous, next)
    }
}

/** Fixed retention and once-per-input draw reporting; no per-substep log I/O. */
internal class VehicleLatencyWindow(private val capacity: Int = 4096) {
    data class Draw(val sequence: Long, val elapsedMs: Double, val complete: Boolean)
    data class Distribution(val count: Int, val p50: Double, val p95: Double, val max: Double)
    private val arrivals = LinkedHashMap<Pair<Long, Long>, Long>()
    private val firstDraw = LinkedHashSet<Pair<Long, Long>>()
    private val completeDraw = LinkedHashSet<Pair<Long, Long>>()
    private val samples = LinkedHashMap<Long, Long>()
    private val drawMs = ArrayDeque<Double>()
    private val completeMs = ArrayDeque<Double>()
    private val arrivalMs = ArrayDeque<Double>()
    private val playbackMs = ArrayDeque<Double>()
    private var expiredSamples = 0L

    @Synchronized fun sampled(sequence: Long, now: Long) {
        samples[sequence] = now
        while (samples.size > capacity) { samples.remove(samples.keys.first()); expiredSamples++ }
    }

    @Synchronized fun arrived(timing: VehicleInputTiming?, now: Long) {
        timing ?: return
        val first = arrivals.putIfAbsent(timing.controllerEpoch to timing.sequence, now) == null
        if (first && samples[timing.sequence] == timing.sampledNanos && now >= timing.sampledNanos) {
            arrivalMs.addLast((now - timing.sampledNanos) / 1e6)
            while (arrivalMs.size > capacity) arrivalMs.removeFirst()
        }
        while (arrivals.size > capacity) arrivals.remove(arrivals.keys.first())
    }

    @Synchronized fun drawn(source: VehiclePresentationSource, now: Long): List<Draw> {
        val result = ArrayList<Draw>(2)
        for (timing in source.contributingInputs().distinctBy { it.controllerEpoch to it.sequence }) {
            val key = timing.controllerEpoch to timing.sequence
            // Both timestamps belong to this client. Reject invalid/foreign echoes.
            if (samples[timing.sequence] != timing.sampledNanos || timing.sampledNanos <= 0 ||
                now < timing.sampledNanos || key !in arrivals) continue
            if (firstDraw.add(key)) {
                result += Draw(timing.sequence, (now - timing.sampledNanos) / 1e6, false)
                playbackMs.addLast((now - arrivals.getValue(key)) / 1e6)
                while (playbackMs.size > capacity) playbackMs.removeFirst()
            }
            fun VehicleInputTiming?.matches() = this?.controllerEpoch == timing.controllerEpoch &&
                this.sequence == timing.sequence
            val complete = when {
                source.alpha <= 0f -> source.previous.matches()
                source.alpha >= 1f -> source.next.matches()
                else -> source.previous.matches() && source.next.matches()
            }
            if (complete && completeDraw.add(key)) result += Draw(timing.sequence, (now - timing.sampledNanos) / 1e6, true)
        }
        while (firstDraw.size > capacity) firstDraw.remove(firstDraw.first())
        while (completeDraw.size > capacity) completeDraw.remove(completeDraw.first())
        for (draw in result) {
            val times = if (draw.complete) completeMs else drawMs
            times.addLast(draw.elapsedMs)
            while (times.size > capacity) times.removeFirst()
        }
        return result
    }

    @Synchronized fun distribution(complete: Boolean = false): Distribution? {
        return distributionOf(if (complete) completeMs else drawMs)
    }

    @Synchronized fun arrivalDistribution() = distributionOf(arrivalMs)
    @Synchronized fun playbackDistribution() = distributionOf(playbackMs)
    @Synchronized fun retention() = "capacity=$capacity samples=${samples.size} expired=$expiredSamples"

    private fun distributionOf(values: Collection<Double>): Distribution? {
        val times = values.sorted()
        if (times.isEmpty()) return null
        return Distribution(times.size, times[(times.lastIndex * .5).toInt()],
            times[ceil(times.lastIndex * .95).toInt()], times.last())
    }
}
