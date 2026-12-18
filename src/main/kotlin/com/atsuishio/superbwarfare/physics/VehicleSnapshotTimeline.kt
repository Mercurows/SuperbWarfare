package com.atsuishio.superbwarfare.physics

import cn.solarmoon.spark_core.physics.level.PhysicsStepProgress
import org.joml.Quaternionf

/** Decides when a server physics worker publishes an immediate game-thread snapshot flush. */
internal object SnapshotPublishPolicy {
    const val NORMAL_BATCH_STEPS = 3
    const val INTERMEDIATE_STRIDE_STEPS = 3
    const val INTERMEDIATE_WALL_INTERVAL_NANOS = 35_000_000L

    fun shouldFlush(
        progress: PhysicsStepProgress,
        lastPublishedBatchId: Long,
        lastPublishedStepIndex: Int,
        nowNanos: Long,
        lastPublishWallNanos: Long,
    ): Boolean {
        val batchSize = progress.batchSize
        if (batchSize <= 0) {
            return progress.pendingSteps <= 1
        }
        if (progress.remainingStepsInBatch <= 0) return true
        if (batchSize <= NORMAL_BATCH_STEPS) return false
        val completedInBatch = progress.stepIndexInBatch + 1
        if (completedInBatch % INTERMEDIATE_STRIDE_STEPS == 0 &&
            (progress.batchId != lastPublishedBatchId || progress.stepIndexInBatch > lastPublishedStepIndex)
        ) {
            return true
        }
        return lastPublishWallNanos > 0L && nowNanos - lastPublishWallNanos >= INTERMEDIATE_WALL_INTERVAL_NANOS
    }
}

/** Chassis and gear are published, transported and sampled as one value. */
internal data class VehicleSnapshot(
    val rigid: RigidState,
    val render: VehiclePhysicsRenderState,
    val timing: VehicleInputTiming? = null,
    val source: VehiclePresentationSource? = null,
    val receivedNanos: Long = 0,
    val worldEpoch: Long = 0L,
    val bodyGeneration: Long = 0L,
    val physicsUpdate: Long = 0L,
    val simulationSeconds: Double = Double.NaN,
    val snapshotSequence: Long = 0L,
    /** Fractional per-body update for drawing geometry on the same clock as the pose. */
    val presentationUpdate: Double = physicsUpdate.toDouble(),
) {
    val update: Long
        get() = when {
            physicsUpdate > 0L -> physicsUpdate
            render.tracked != null -> render.tracked.update
            else -> rigid.frame
        }
    val seconds: Double
        get() = when {
            simulationSeconds.isFinite() -> simulationSeconds
            render.tracked != null -> render.tracked.simulationSeconds
            else -> rigid.frame / 60.0
        }

    fun interpolate(target: VehicleSnapshot, alpha: Float): VehicleSnapshot {
        val t = alpha.coerceIn(0f, 1f)
        val interpolatedSeconds = seconds + (target.seconds - seconds) * t.toDouble()
        return VehicleSnapshot(
            rigid = target.rigid.copy(
                sequence = if (t >= 1f) target.rigid.sequence else rigid.sequence,
                position = rigid.position.lerp(target.rigid.position, t.toDouble()),
                rotation = Quaternionf(rigid.rotation).slerp(target.rigid.rotation, t),
                velocity = rigid.velocity.lerp(target.rigid.velocity, t.toDouble()),
                angularVelocity = rigid.angularVelocity.lerp(target.rigid.angularVelocity, t.toDouble()),
            ),
            render = render.interpolate(target.render, t),
            timing = if (t >= 1f) target.timing else timing,
            source = VehiclePresentationSource(timing, target.timing, seconds, target.seconds, t),
            receivedNanos = if (t >= 1f) target.receivedNanos else receivedNanos,
            worldEpoch = target.worldEpoch,
            bodyGeneration = target.bodyGeneration,
            physicsUpdate = if (t >= 1f) target.physicsUpdate else physicsUpdate,
            simulationSeconds = interpolatedSeconds,
            presentationUpdate = update + (target.update - update) * t.toDouble(),
            snapshotSequence = if (t >= 1f) target.snapshotSequence else snapshotSequence,
        )
    }
}

/**
 * Packets only enqueue completed states. The client tick advances simulation
 * time; readers sample that tick with the same partial tick, without consulting
 * packet arrival time or advancing a shared cursor.
 *
 * Defaults to a 65 ms target reserve (one 20 Hz server send interval plus 15 ms
 * phase margin) and adapts upward if network jitter starves playback. Moderate
 * backlog recovers smoothly up to 1.4x; severe client hitches (> 200 ms excess)
 * fast-forward to live reserve instead of replaying stale history for seconds.
 */
internal class VehicleSnapshotTimeline(private val bufferSeconds: Double = DEFAULT_BUFFER_SECONDS) {
    data class Observation(
        val tickStartSeconds: Double,
        val tickEndSeconds: Double,
        val newestUpdate: Long?,
        val newestSeconds: Double?,
        val frameNewestUpdate: Long?,
        val queueSize: Int,
        val starvedTicks: Long,
        val overrunSeconds: Double,
        val worldEpoch: Long = 0L,
        val bodyGeneration: Long = 0L,
        val lastResetReason: String? = null,
    )
    private val history = ArrayDeque<VehicleSnapshot>()
    private var tickStart = Double.NaN
    private var tickEnd = Double.NaN
    private var playing = false
    private var effectiveBuffer = bufferSeconds
    private var smoothTicks = 0
    /** Packet enqueue/pruning cannot alter the frame already consumed by seats or models. */
    private var frameHistory: List<VehicleSnapshot> = emptyList()
    var starvedTicks: Long = 0
        private set
    var overrunSeconds: Double = 0.0
        private set
    var lastResetReason: String? = null
        private set

    init { require(bufferSeconds.isFinite() && bufferSeconds >= 0.0) }

    @Synchronized fun observation() = Observation(
        tickStart,
        tickEnd,
        history.lastOrNull()?.update,
        history.lastOrNull()?.seconds,
        frameHistory.lastOrNull()?.update,
        history.size,
        starvedTicks,
        overrunSeconds,
        history.lastOrNull()?.worldEpoch ?: 0L,
        history.lastOrNull()?.bodyGeneration ?: 0L,
        lastResetReason,
    )

    @Synchronized fun accept(snapshot: VehicleSnapshot): Boolean {
        if (!snapshot.seconds.isFinite() || !snapshot.render.finite() || !snapshot.rigid.position.finite() ||
            !snapshot.rigid.velocity.finite() || !snapshot.rigid.angularVelocity.finite() ||
            !snapshot.rigid.rotation.isFinite || snapshot.rigid.rotation.lengthSquared() < 1e-8f) return false
        val last = history.lastOrNull()
        if (last != null) {
            // Reject stale packets from a superseded world epoch, body generation, or tracked revision.
            if (snapshot.worldEpoch < last.worldEpoch) return false
            val epochAdvanced = snapshot.worldEpoch > last.worldEpoch
            if (!epochAdvanced && snapshot.bodyGeneration < last.bodyGeneration) return false
            val generationAdvanced = epochAdvanced || snapshot.bodyGeneration > last.bodyGeneration
            val lastRev = last.render.tracked?.revision ?: 0L
            val nextRev = snapshot.render.tracked?.revision ?: 0L
            if (!generationAdvanced && nextRev < lastRev) return false
            val changedRevision = nextRev != lastRev

            if (!generationAdvanced && !changedRevision) {
                if (snapshot.update <= last.update) return false
                if (snapshot.snapshotSequence > 0L && last.snapshotSequence > 0L &&
                    snapshot.snapshotSequence <= last.snapshotSequence
                ) {
                    return false
                }
            }

            // World switches, body rebuilds, tracked revision resets, clock resets, and teleports
            // start a clean history instead of stretching or rewinding the assembly.
            val resetReason = when {
                epochAdvanced -> "world_epoch"
                generationAdvanced -> "body_generation"
                changedRevision -> "tracked_revision"
                snapshot.seconds < last.seconds -> "clock_reset"
                snapshot.rigid.position.distanceToSqr(last.rigid.position) >= 256.0 -> "teleport"
                else -> null
            }
            if (resetReason != null) {
                lastResetReason = resetReason
                history.clear()
                playing = false
                tickStart = Double.NaN
                tickEnd = Double.NaN
                effectiveBuffer = bufferSeconds
                smoothTicks = 0
                frameHistory = emptyList()
            }
        }
        history.addLast(snapshot)
        if (!tickEnd.isFinite()) {
            tickStart = snapshot.seconds
            tickEnd = snapshot.seconds
            frameHistory = listOf(snapshot)
        }
        while (history.size > 64) history.removeFirst()
        return true
    }

    /** Exactly once before client entity ticks. Paused clients must not call it. */
    @Synchronized fun advanceTick(seconds: Double = .05, allowStarvePenalty: Boolean = true) {
        require(seconds.isFinite() && seconds > 0.0)
        val latest = history.lastOrNull() ?: return
        val earliest = history.first().seconds
        if (!playing) {
            if (latest.seconds - earliest + 1e-9 < maxOf(effectiveBuffer, seconds)) {
                frameHistory = history.toList()
                return
            }
            // Start playback so that after advancing this first tick (`+ seconds`), the reserve
            // sits at `effectiveBuffer` instead of immediately burning 50 ms of jitter margin.
            tickEnd = maxOf(tickEnd, latest.seconds - effectiveBuffer - seconds)
            playing = true
        }
        if (tickEnd < earliest) {
            // Bounded history overrun is exceptional and observable, never a
            // silent rebase every time the next packet arrives.
            overrunSeconds += earliest - tickEnd
            tickEnd = earliest
        }
        // Evaluate surplus against the post-tick reserve (`tickEnd + seconds`) so steady 20 Hz
        // playback stays at an exact 1.0x rate instead of mistaking the normal 50 ms frame step
        // for backlog and eroding the jitter reserve below 50 ms.
        val excess = (latest.seconds - (tickEnd + seconds)) - effectiveBuffer
        if (excess > SNAP_EXCESS_SECONDS) {
            // Recover immediately from large client hitches (chunk load / shader compile) so
            // playback never trails live controls by half a second for tens of seconds, while
            // strictly clamping monotonic progress so presentation never rewinds.
            val snappedEnd = maxOf(tickEnd, maxOf(earliest, latest.seconds - effectiveBuffer))
            tickStart = maxOf(tickEnd, maxOf(earliest, snappedEnd - seconds))
            tickEnd = maxOf(tickStart, snappedEnd)
            smoothTicks = 0
        } else {
            tickStart = tickEnd
            val rate = if (excess > CATCHUP_DEADBAND_SECONDS) {
                1.0 + (excess * CATCHUP_GAIN).coerceIn(MIN_CATCHUP_EXTRA, MAX_CATCHUP_EXTRA)
            } else {
                1.0
            }
            tickEnd = maxOf(tickStart, minOf(latest.seconds, tickStart + seconds * rate))
            if (tickEnd - tickStart < seconds - 1e-9) {
                if (allowStarvePenalty) {
                    starvedTicks++
                    smoothTicks = 0
                    effectiveBuffer = minOf(
                        maxOf(bufferSeconds, MAX_ADAPTIVE_BUFFER_SECONDS),
                        effectiveBuffer + STARVE_BUMP_SECONDS,
                    )
                }
            } else {
                smoothTicks++
                if (smoothTicks >= RELAX_AFTER_SMOOTH_TICKS && effectiveBuffer > bufferSeconds) {
                    effectiveBuffer = maxOf(bufferSeconds, effectiveBuffer - RELAX_STEP_SECONDS)
                }
            }
        }
        while (history.size > 2 && history.elementAt(1).seconds <= tickStart) history.removeFirst()
        frameHistory = history.toList()
    }

    companion object {
        const val DEFAULT_BUFFER_SECONDS = 0.065
        private const val MAX_ADAPTIVE_BUFFER_SECONDS = 0.12
        private const val STARVE_BUMP_SECONDS = 0.015
        private const val RELAX_AFTER_SMOOTH_TICKS = 80
        private const val RELAX_STEP_SECONDS = 0.001
        private const val CATCHUP_DEADBAND_SECONDS = 0.030
        private const val CATCHUP_GAIN = 0.65
        private const val MIN_CATCHUP_EXTRA = 0.02
        private const val MAX_CATCHUP_EXTRA = 0.14
        private const val SNAP_EXCESS_SECONDS = 0.35
    }

    /** Pure lookup: all assembly consumers use the same tick and partial tick. */
    @Synchronized fun sample(partialTick: Float = 1f): VehicleSnapshot? {
        val bracket = bracket(partialTick) ?: return null
        val to = bracket.to ?: return bracket.from.withSource()
        return bracket.from.interpolate(to, bracket.alpha)
    }

    /** The gun mount of [sample] at the same instant, without interpolating the rest of the assembly. */
    @Synchronized fun sampleArticulation(partialTick: Float = 1f): ArticulationRenderState? {
        val bracket = bracket(partialTick) ?: return null
        return VehiclePhysicsRenderState.interpolateArticulation(
            bracket.from.render.articulation, (bracket.to ?: bracket.from).render.articulation, bracket.alpha,
        )
    }

    /** The two states around the presented instant; [to] is null when [from] is shown as it is. */
    private class Bracket(val from: VehicleSnapshot, val to: VehicleSnapshot?, val alpha: Float)

    private fun bracket(partialTick: Float): Bracket? {
        val latest = frameHistory.lastOrNull() ?: return null
        val t = if (partialTick.isFinite()) partialTick.coerceIn(0f, 1f).toDouble() else 1.0
        val time = tickStart + (tickEnd - tickStart) * t
        var previous = frameHistory.first()
        if (time <= previous.seconds) return Bracket(previous, null, 1f)
        for (next in frameHistory) {
            if (time <= next.seconds) {
                val dt = next.seconds - previous.seconds
                return Bracket(previous, next, if (dt > 0.0) ((time - previous.seconds) / dt).toFloat() else 1f)
            }
            previous = next
        }
        return Bracket(latest, null, 1f)
    }

    private fun VehicleSnapshot.withSource() = if (timing == null) this
        else copy(source = VehiclePresentationSource(timing, timing, seconds, seconds, 1f))
}
