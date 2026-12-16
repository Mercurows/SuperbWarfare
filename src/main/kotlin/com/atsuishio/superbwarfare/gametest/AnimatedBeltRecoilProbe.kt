package com.atsuishio.superbwarfare.gametest

import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import com.atsuishio.superbwarfare.physics.tracked.AnimatedBeltRuntime
import com.atsuishio.superbwarfare.physics.tracked.TrackedCollisionDebug
import org.joml.Vector3f
import java.lang.management.ManagementFactory
import kotlin.math.asin

/**
 * Per-step record of one 99A for the cannon recoil GameTest.
 *
 * [onStep] runs on the physics thread after the vehicle has published the step; every reader
 * runs on the game thread. Lengths in metres, angles in degrees, times in milliseconds.
 */
internal class AnimatedBeltRecoilProbe(
    private val vehicle: VehicleEntity,
    private val runtime: AnimatedBeltRuntime,
    private val physics: PhysicsLevel,
    private val budgetMs: Double,
) {
    class Sample(
        val recoilM: Double,
        val turretYawDeg: Double,
        val noseUpDeg: Double,
        /** Positive when the vehicle's left side is higher than level. */
        val leftUpDeg: Double,
        /** Road wheel compression, front to rear. */
        val leftCompressionM: DoubleArray,
        val rightCompressionM: DoubleArray,
        val renderUpdate: Long,
        val collision: TrackedCollisionDebug.Snapshot?,
    )

    class Performance(
        val steps: Int,
        val overBudget: Int,
        val peakBacklog: Int,
        val endBacklog: Int,
        private val text: String,
    ) {
        override fun toString() = text
    }

    private val samples = ArrayList<Sample>(2048)
    private val wallMs = ArrayList<Double>(2048)
    private val cpuMs = ArrayList<Double>(2048)
    private val backlog = ArrayList<Int>(2048)
    private val threads = ManagementFactory.getThreadMXBean()
    private var lastCpuNanos = 0L

    @Volatile
    var failure: Throwable? = null
        private set

    /** Records one solved step; a failure stops the record and is rethrown by the test. */
    fun onStep() {
        if (failure != null) return
        try {
            record()
        } catch (error: Throwable) {
            failure = error
        }
    }

    @Synchronized
    private fun record() {
        val observation = runtime.observe()
        val render = VehiclePhysics.renderState(vehicle)
        val mount = checkNotNull(render.articulation) { "99A must publish its gun mount" }
        val rotation = runtime.rotation()
        val forward = rotation.transform(Vector3f(0f, 0f, 1f))
        val left = rotation.transform(Vector3f(1f, 0f, 0f))
        samples += Sample(
            recoilM = mount.barrelRecoilM.toDouble(),
            turretYawDeg = Math.toDegrees(mount.turretYawRad.toDouble()),
            noseUpDeg = Math.toDegrees(asin(forward.y.toDouble().coerceIn(-1.0, 1.0))),
            leftUpDeg = Math.toDegrees(asin(left.y.toDouble().coerceIn(-1.0, 1.0))),
            // Droop is positive downward from the rest centre, compression is its opposite.
            leftCompressionM = DoubleArray(observation.left.droops.size) { -observation.left.droops[it] },
            rightCompressionM = DoubleArray(observation.right.droops.size) { -observation.right.droops[it] },
            renderUpdate = checkNotNull(render.tracked).update,
            collision = if (runtime.captureCollisionForDiagnostics) runtime.collisionDebugSnapshot() else null,
        )

        val frame = physics.latestFrame
        val wall = frame.stepNanos / 1.0e6 / frame.metrics.substepCount.coerceAtLeast(1)
        val cpuNanos = if (threads.isCurrentThreadCpuTimeSupported) threads.currentThreadCpuTime else 0L
        cpuMs += if (lastCpuNanos > 0L) (cpuNanos - lastCpuNanos) / 1.0e6 else 0.0
        lastCpuNanos = cpuNanos
        wallMs += wall
        backlog += physics.stepProgress.pendingSteps
    }

    @Synchronized
    fun size(): Int = samples.size

    @Synchronized
    fun latest(): Sample = samples.last()

    @Synchronized
    fun window(from: Int, count: Int): List<Sample> = ArrayList(samples.subList(from, from + count))

    /** The last [count] samples, or fewer when the record is shorter. */
    @Synchronized
    fun tail(count: Int): List<Sample> = ArrayList(samples.subList((samples.size - count).coerceAtLeast(0), samples.size))

    /**
     * Timing from step [warmUpSteps] on. Wall time is the worker batch averaged over its steps;
     * CPU time is the physics thread between two steps, so it includes this probe.
     */
    @Synchronized
    fun performance(warmUpSteps: Int): Performance {
        val wall = wallMs.drop(warmUpSteps).sorted()
        val cpu = cpuMs.drop(warmUpSteps).sorted()
        val pending = backlog.drop(warmUpSteps)
        check(wall.isNotEmpty()) { "no steps after warm-up" }
        val overBudget = wall.count { it > budgetMs }
        fun p95(values: List<Double>) = values[(values.size * 0.95).toInt()]
        val text = "steps=${wall.size} " +
            "stepWallMs(mean=${"%.3f".format(wall.average())},p95=${"%.3f".format(p95(wall))}," +
            "max=${"%.3f".format(wall.last())}) " +
            "stepCpuMs(mean=${"%.3f".format(cpu.average())},p95=${"%.3f".format(p95(cpu))}," +
            "max=${"%.3f".format(cpu.last())}) " +
            "budgetMs=${"%.3f".format(budgetMs)} overBudget=$overBudget/${wall.size} " +
            "backlog(peak=${pending.max()},end=${pending.last()})"
        return Performance(wall.size, overBudget, pending.max(), pending.last(), text)
    }
}
