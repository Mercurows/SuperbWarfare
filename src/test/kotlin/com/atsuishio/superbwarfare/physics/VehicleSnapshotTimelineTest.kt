package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.physics.tracked.*
import com.atsuishio.superbwarfare.client.debug.TrackedTerrainDebugClient
import com.atsuishio.superbwarfare.network.message.receive.TrackedCollisionDebugMessage
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class VehicleSnapshotTimelineTest {
    private fun snapshot(update: Long, seconds: Double, position: Double = seconds): VehicleSnapshot = VehicleSnapshot(
        RigidState(1, 0, Vec3(position, 0.0, 0.0), Quaternionf(), Vec3.ZERO, Vec3.ZERO, true),
        VehiclePhysicsRenderState(physicsFrame = 1, tracked = TrackedRenderState(update = update, simulationSeconds = seconds,
            left = TrackedSideRenderState(wheels = listOf(TrackedWheelRenderPose(index = 1, y = position)),
                segments = listOf(TrackedBeltRenderSegment("bottom_0", y = position, length = .5))))))

    @Test fun readersDoNotAdvanceTimeAndAssemblySharesOneTickPair() {
        val timeline = VehicleSnapshotTimeline(bufferSeconds = .1)
        for (i in 0..2) assertTrue(timeline.accept(snapshot(i.toLong(), i * .05)))
        timeline.advanceTick()
        val sample = timeline.sample(.5f)!!
        assertEquals(.025, sample.rigid.position.x, 1e-7)
        repeat(10) { assertEquals(sample, timeline.sample(.5f)) }
        assertEquals(sample.rigid.position.x, sample.render.tracked!!.left.wheels.single().y, 1e-7)
        assertEquals(sample.rigid.position.x, sample.render.tracked.left.segments.single().y, 1e-7)
        assertFalse(timeline.accept(snapshot(1, .05, 8.0)))
        assertFalse(timeline.accept(snapshot(2, .1, 8.0)))
    }

    @Test fun alternatingEightyTwentyMillisecondArrivalsDoNotFreezeOrAcceleratePlayback() {
        val timeline = VehicleSnapshotTimeline(bufferSeconds = .1)
        timeline.accept(snapshot(0, 0.0))
        var nextPacket = 1
        var previous = 0.0
        var samples = 0
        for (millis in 5..2000 step 5) {
            while (nextPacket <= 40) {
                val arrival = nextPacket * 50 + if (nextPacket % 2 == 1) 30 else 0
                if (arrival > millis) break
                timeline.accept(snapshot(nextPacket.toLong(), nextPacket * .05))
                nextPacket++
            }
            if (millis % 50 == 0) timeline.advanceTick()
            val partial = (millis % 50) / 50f
            val current = timeline.sample(partial)!!.rigid.position.x
            if (millis >= 155) {
                assertEquals(.005, current - previous, 2e-7, "playback at $millis ms")
                samples++
            }
            previous = current
        }
        assertTrue(samples > 300)
        assertEquals(0, timeline.starvedTicks)
    }

    @Test fun steadyTwentyHzPlaybackStaysLowLatencyWithoutStarving() {
        val timeline = VehicleSnapshotTimeline()
        timeline.accept(snapshot(0, 0.0))
        var nextPacket = 1
        var worstLagSeconds = 0.0
        for (tick in 1..40) {
            timeline.accept(snapshot(nextPacket.toLong(), nextPacket * .05))
            nextPacket++
            timeline.advanceTick()
            val obs = timeline.observation()
            if (tick >= 3) {
                val lag = (obs.newestSeconds ?: 0.0) - obs.tickEndSeconds
                if (lag > worstLagSeconds) worstLagSeconds = lag
            }
        }
        assertEquals(0, timeline.starvedTicks)
        assertTrue(worstLagSeconds <= 0.075, "steady playback lag must stay <= 75 ms, was ${worstLagSeconds * 1000} ms")
    }

    @Test fun starvationResumesAtTheHeldPositionAndDoesNotRewind() {
        val timeline = VehicleSnapshotTimeline()
        for (i in 0..2) timeline.accept(snapshot(i.toLong(), i * .05))
        repeat(10) { timeline.advanceTick() }
        assertEquals(.1, timeline.sample()!!.rigid.position.x, 1e-7)
        assertTrue(timeline.starvedTicks > 0)
        timeline.accept(snapshot(3, .15))
        assertEquals(.1, timeline.sample()!!.rigid.position.x, 1e-7, "enqueue cannot move presentation")
        timeline.advanceTick()
        assertEquals(.1, timeline.sample(0f)!!.rigid.position.x, 1e-7)
        assertEquals(.125, timeline.sample(.5f)!!.rigid.position.x, 1e-7)
    }

    @Test fun changedRevisionResetsTheWholeAssemblyAndAcceptsAnUpdateCounterReset() {
        val timeline = VehicleSnapshotTimeline()
        timeline.accept(snapshot(100, 5.0))
        val reset = snapshot(1, 0.0, 3.0).let { it.copy(render = it.render.copy(
            tracked = it.render.tracked!!.copy(revision = 1))) }
        assertTrue(timeline.accept(reset))
        assertEquals(3.0, timeline.sample()!!.rigid.position.x)
        assertEquals(3.0, timeline.sample()!!.render.tracked!!.left.segments.single().y)
        assertFalse(timeline.accept(snapshot(101, 5.05)))
    }

    @Test fun pauseDoesNotConsumeReserveModerateBacklogRecoversSmoothlyAndLargeHitchSnaps() {
        val timeline = VehicleSnapshotTimeline()
        for (i in 0..5) timeline.accept(snapshot(i.toLong(), i * .05))
        timeline.advanceTick()
        val held = timeline.sample(.4f)
        repeat(100) { assertEquals(held, timeline.sample(.4f)) }
        // Moderate backlog (~115 ms excess): smoothly accelerates within [1.05x, 1.40x].
        for (i in 6..8) timeline.accept(snapshot(i.toLong(), i * .05))
        val beforeModerate = timeline.sample()!!.rigid.position.x
        timeline.advanceTick()
        val step = timeline.sample()!!.rigid.position.x - beforeModerate
        assertTrue(step > 0.052 && step <= 0.070 + 1e-7, "expected bounded smooth catch-up, got $step s")
        // Severe hitch backlog (~800 ms excess): fast-forwards back to live reserve instead of replaying stale history.
        for (i in 9..24) timeline.accept(snapshot(i.toLong(), i * .05))
        timeline.advanceTick()
        val obs = timeline.observation()
        val lagAfterSnap = (obs.newestSeconds ?: 0.0) - obs.tickEndSeconds
        assertEquals(VehicleSnapshotTimeline.DEFAULT_BUFFER_SECONDS, lagAfterSnap, 1e-6)
    }

    @Test fun teleportStartsANewHistoryWithoutInterpolatingAcrossTheMap() {
        val timeline = VehicleSnapshotTimeline()
        for (i in 0..2) timeline.accept(snapshot(i.toLong(), i * .05))
        timeline.advanceTick()
        timeline.accept(snapshot(3, .15, 30.0))
        assertEquals(30.0, timeline.sample(.5f)!!.rigid.position.x)
    }

    @Test fun enqueuingAndPruningPacketsCannotChangeTheCurrentPresentationFrame() {
        val timeline = VehicleSnapshotTimeline()
        for (i in 0..2) timeline.accept(snapshot(i.toLong(), i * .05))
        timeline.advanceTick()
        val before = listOf(0f, .25f, .5f, 1f).map { timeline.sample(it) }
        for (i in 3..100) timeline.accept(snapshot(i.toLong(), i * .05))
        assertEquals(before, listOf(0f, .25f, .5f, 1f).map { timeline.sample(it) })
        assertEquals(0.0, timeline.overrunSeconds)
        timeline.advanceTick()
        assertTrue(timeline.overrunSeconds > 0.0, "history overrun becomes visible only on a tick boundary")
    }

    @Test fun invalidChassisValuesCannotPoisonAnOtherwiseFiniteGearFrame() {
        val timeline = VehicleSnapshotTimeline()
        val good = snapshot(0, 0.0)
        assertTrue(timeline.accept(good))
        assertFalse(timeline.accept(snapshot(1, .05).let {
            it.copy(rigid = it.rigid.copy(position = Vec3(Double.NaN, 0.0, 0.0)))
        }))
        assertEquals(good, timeline.sample())
    }

    private fun nonTrackedSnapshot(
        update: Long,
        seconds: Double,
        positionX: Double,
        worldEpoch: Long = 0L,
        bodyGeneration: Long = 1L,
        snapshotSequence: Long = update,
    ): VehicleSnapshot = VehicleSnapshot(
        rigid = RigidState(update, 0, Vec3(positionX, 0.0, 0.0), Quaternionf(), Vec3.ZERO, Vec3.ZERO, true),
        render = VehiclePhysicsRenderState(physicsFrame = update),
        worldEpoch = worldEpoch,
        bodyGeneration = bodyGeneration,
        physicsUpdate = update,
        simulationSeconds = seconds,
        snapshotSequence = snapshotSequence,
    )

    @Test fun debugWheelFollowsFractionalBodyUpdateEvenWhenWorldFrameIsAhead() {
        val client = TrackedTerrainDebugClient
        val entityId = 711
        fun frame(update: Long, y: Float): VehicleSnapshot {
            val edge = floatArrayOf(0f, y, 0f, 1f, y, 0f, TrackedCollisionDebug.KIND_WHEEL, 0f)
            val shape = TrackedCollisionDebug.Snapshot(update, edge, false, update = update)
            TrackedCollisionDebugMessage.chunks(entityId, shape).forEach(client::acceptShapes)
            return nonTrackedSnapshot(update, update / 60.0, y.toDouble()).copy(
                render = VehiclePhysicsRenderState(physicsFrame = 9000 + update),
            )
        }
        try {
            val start = frame(120L, 0f)
            val end = frame(123L, 1f)
            for (fraction in listOf(0f, .25f, .5f, .75f, 1f)) {
                val sample = start.interpolate(end, fraction)
                val shape = client.sampleShapesFor(entityId, sample.presentationUpdate)!!
                assertEquals(sample.rigid.position.x, shape.segments[1].toDouble(), 1e-6)
            }
        } finally {
            client.acceptShapes(TrackedCollisionDebugMessage.clear(entityId))
        }
    }

    @Test fun normalThreeStepBatchFlushesOnlyEndStateEvenWhenNextTickIsAlreadyPending() {
        var lastBatch = Long.MIN_VALUE
        var lastStep = -1
        var lastWall = 0L
        val emitted = ArrayList<Int>()
        for (step in 0 until 3) {
            val progress = cn.solarmoon.spark_core.physics.level.PhysicsStepProgress(
                requestedSteps = 6L,
                completedNanos = (step * 1_000_000_000L) / 60L,
                pendingSteps = 3, // Next tick already queued: old `pendingSteps <= 1` silently starved here!
                baseStepsPerSecond = 60,
                batchId = 1L,
                batchSize = 3,
                stepIndexInBatch = step,
                remainingStepsInBatch = 2 - step,
                completedSteps = step.toLong(),
            )
            val now = (step + 1) * 8_000_000L
            if (SnapshotPublishPolicy.shouldFlush(progress, lastBatch, lastStep, now, lastWall)) {
                emitted += step
                lastBatch = progress.batchId
                lastStep = progress.stepIndexInBatch
                lastWall = now
            }
        }
        assertEquals(listOf(2), emitted, "3-step batch must publish once at its final step (index 2)")
    }

    @Test fun twelveStepCatchUpBatchEmitsIntermediateSnapshotsWithZeroClientStarvationAcrossTenPhases() {
        val stepWallMs = 14.5
        val dt = 1.0 / 60.0
        var totalStarvedWithPolicy = 0L
        for (phase in 0 until 10) {
            val timeline = VehicleSnapshotTimeline()
            // Warm up 6 steady 20 Hz ticks (18 physics steps)
            var simUpdate = 0L
            var simTime = 0.0
            timeline.accept(nonTrackedSnapshot(simUpdate, simTime, 0.0))
            for (tick in 1..6) {
                simUpdate += 3
                simTime += 3 * dt
                timeline.accept(nonTrackedSnapshot(simUpdate, simTime, simTime * 10.0))
                timeline.advanceTick()
            }
            val startStarved = timeline.starvedTicks
            // Simulate a 12-step catch-up batch (12 * 14.5 ms = 174 ms wall clock) across 10 arrival phases.
            val batchStartMs = phase * 5.0
            var lastBatch = Long.MIN_VALUE
            var lastStep = -1
            var lastWall = 0L
            val delivered = ArrayList<Pair<Double, VehicleSnapshot>>()
            for (i in 0 until 12) {
                simUpdate++
                simTime += dt
                val wallMs = batchStartMs + (i + 1) * stepWallMs
                val nowNs = (wallMs * 1_000_000.0).toLong()
                val progress = cn.solarmoon.spark_core.physics.level.PhysicsStepProgress(
                    requestedSteps = simUpdate + 3,
                    completedNanos = (simTime * 1e9).toLong(),
                    pendingSteps = 3,
                    baseStepsPerSecond = 60,
                    batchId = 10L,
                    batchSize = 12,
                    stepIndexInBatch = i,
                    remainingStepsInBatch = 11 - i,
                    completedSteps = simUpdate,
                )
                if (SnapshotPublishPolicy.shouldFlush(progress, lastBatch, lastStep, nowNs, lastWall)) {
                    delivered += wallMs to nonTrackedSnapshot(simUpdate, simTime, simTime * 10.0)
                    lastBatch = progress.batchId
                    lastStep = progress.stepIndexInBatch
                    lastWall = nowNs
                }
            }
            assertEquals(4, delivered.size, "12-step batch must publish at steps 3, 6, 9, 12")
            var cursor = 0
            for (tickMs in 50..250 step 50) {
                while (cursor < delivered.size && delivered[cursor].first <= tickMs) {
                    timeline.accept(delivered[cursor].second)
                    cursor++
                }
                if (tickMs <= 200) timeline.advanceTick()
            }
            totalStarvedWithPolicy += timeline.starvedTicks - startStarved
        }
        assertEquals(0L, totalStarvedWithPolicy, "Intermediate 3-step flushing must eliminate starvation across all 10 phases")
    }

    @Test fun burstArrivalJitterDuplicateAndStalePacketsNeverRewindPosition() {
        val timeline = VehicleSnapshotTimeline()
        assertTrue(timeline.accept(nonTrackedSnapshot(0, 0.0, 0.0)))
        assertTrue(timeline.accept(nonTrackedSnapshot(3, 0.05, 0.5)))
        assertTrue(timeline.accept(nonTrackedSnapshot(6, 0.10, 1.0)))
        timeline.advanceTick()
        var prevX = timeline.sample(1f)!!.rigid.position.x

        // Duplicate and out-of-order stale snapshots must be rejected.
        assertFalse(timeline.accept(nonTrackedSnapshot(6, 0.10, 99.0)))
        assertFalse(timeline.accept(nonTrackedSnapshot(3, 0.05, 0.0)))

        // Burst arrival of 4 packets at once followed by jittered single packets.
        for (k in 3..6) {
            assertTrue(timeline.accept(nonTrackedSnapshot(k * 3L, k * 0.05, k * 0.5)))
        }
        for (tick in 1..6) {
            if (tick == 4) {
                assertTrue(timeline.accept(nonTrackedSnapshot(21, 0.35, 3.5)))
                assertTrue(timeline.accept(nonTrackedSnapshot(24, 0.40, 4.0)))
            }
            timeline.advanceTick()
            for (pt in listOf(0f, 0.25f, 0.5f, 0.75f, 1f)) {
                val x = timeline.sample(pt)!!.rigid.position.x
                assertTrue(x >= prevX - 1e-9, "position rewound from $prevX to $x at tick=$tick pt=$pt")
                prevX = x
            }
        }
    }

    @Test fun nonTrackedBodyRebuildAndWorldEpochSwitchResetCleanlyAndRejectOldGeneration() {
        val timeline = VehicleSnapshotTimeline()
        assertTrue(timeline.accept(nonTrackedSnapshot(10, 0.50, 10.0, worldEpoch = 1L, bodyGeneration = 1L)))
        assertTrue(timeline.accept(nonTrackedSnapshot(13, 0.55, 11.0, worldEpoch = 1L, bodyGeneration = 1L)))
        timeline.advanceTick()

        // Vehicle body rebuilds (bodyGeneration 1 -> 2) with fresh pose at x = 2.0.
        assertTrue(timeline.accept(nonTrackedSnapshot(14, 0.60, 2.0, worldEpoch = 1L, bodyGeneration = 2L)))
        assertEquals("body_generation", timeline.lastResetReason)
        assertEquals(2.0, timeline.sample(0.5f)!!.rigid.position.x, 1e-9)
        // Late in-flight packet from old bodyGeneration = 1 must be dropped.
        assertFalse(timeline.accept(nonTrackedSnapshot(15, 0.65, 12.0, worldEpoch = 1L, bodyGeneration = 1L)))

        // World/dimension switch (worldEpoch 1 -> 2) immediately resets timeline and drops old epoch packets.
        assertTrue(timeline.accept(nonTrackedSnapshot(1, 0.05, 50.0, worldEpoch = 2L, bodyGeneration = 1L)))
        assertEquals("world_epoch", timeline.lastResetReason)
        assertEquals(50.0, timeline.sample(0.5f)!!.rigid.position.x, 1e-9)
        assertFalse(timeline.accept(nonTrackedSnapshot(20, 0.90, 3.0, worldEpoch = 1L, bodyGeneration = 9L)))
    }

    @Test fun continuousAccelDecelAndNormalReverseStayMonotonicWithinLatencyContract() {
        // 1. Accelerate 0 -> 18 m/s then decelerate 18 -> 0 m/s: position strictly non-decreasing.
        run {
            val timeline = VehicleSnapshotTimeline()
            var pos = 0.0
            var vel = 0.0
            timeline.accept(nonTrackedSnapshot(0, 0.0, pos))
            var prevPresented = 0.0
            var worstLag = 0.0
            for (tick in 1..60) {
                val acc = if (tick <= 30) 12.0 else -12.0
                vel = (vel + acc * 0.05).coerceAtLeast(0.0)
                pos += vel * 0.05
                assertTrue(timeline.accept(nonTrackedSnapshot(tick * 3L, tick * 0.05, pos)))
                timeline.advanceTick()
                val obs = timeline.observation()
                if (tick >= 3) worstLag = maxOf(worstLag, (obs.newestSeconds ?: 0.0) - obs.tickEndSeconds)
                for (pt in listOf(0f, 0.5f, 1f)) {
                    val cur = timeline.sample(pt)!!.rigid.position.x
                    assertTrue(cur >= prevPresented - 1e-9, "accel/decel rewound $prevPresented -> $cur at tick $tick")
                    prevPresented = cur
                }
            }
            assertEquals(0L, timeline.starvedTicks)
            assertTrue(worstLag <= 0.075, "steady accel/decel lag <= 75 ms, was ${worstLag * 1000} ms")
        }

        // 2. Normal reverse driving (-6 m/s): position smoothly and monotonically decreases without spurious resets.
        run {
            val timeline = VehicleSnapshotTimeline()
            var pos = 20.0
            timeline.accept(nonTrackedSnapshot(0, 0.0, pos))
            var prevPresented = pos
            for (tick in 1..40) {
                pos -= 6.0 * 0.05
                assertTrue(timeline.accept(nonTrackedSnapshot(tick * 3L, tick * 0.05, pos)))
                timeline.advanceTick()
                for (pt in listOf(0f, 0.5f, 1f)) {
                    val cur = timeline.sample(pt)!!.rigid.position.x
                    assertTrue(cur <= prevPresented + 1e-9, "reverse jumped forward $prevPresented -> $cur at tick $tick")
                    prevPresented = cur
                }
            }
            assertNull(timeline.lastResetReason, "normal reverse must never trigger a false timeline reset")
            assertEquals(0L, timeline.starvedTicks)
            assertTrue(prevPresented < 10.0)
        }
    }
}
