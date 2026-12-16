package com.atsuishio.superbwarfare.physics.tracked

import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import cn.solarmoon.spark_core.physics.terrain.TerrainRegionSnapshot
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.Level
import net.minecraftforge.event.TickEvent
import net.minecraftforge.event.level.LevelEvent
import net.minecraftforge.eventbus.api.SubscribeEvent
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Game-thread driver and priority async worker pool for each active tracked/wheeled
 * vehicle's local terrain mesh (P3).
 *
 * 调度策略：
 * - 按剩余安全时间（TTC）与紧急分级排序：即将越窗/首次建坡 (`CRITICAL_BOUNDARY`) >
 *   接触区方块编辑 (`LOCAL_BLOCK_EDIT`) > 高速接近新窗 (`HIGH_SPEED_APPROACH`) > 普通换窗；
 * - 引入等待老化因子（aging），避免百车并发下低速载具长期饥饿（> 1.2 s）；
 * - 工作线程池按 CPU 核心数自适应配置并设为低一档线程优先级，隔离 Bullet 60 Hz 求解争抢；
 * - 队列内部按优先级排序，并在开算前检查 `isStillValid` 即时丢弃已销毁/已过期请求。
 */
object TrackedTerrainAutoSampler {

    /** Ticks a level with no tracked vehicles keeps its builder pool alive. */
    private const val BUILDER_IDLE_TICKS = 200L

    /** A mesh build slower than this, queue wait included, is logged with its split, ns. */
    private const val SLOW_BUILD_NANOS = 250_000_000L

    /** 等待超过该 tick 数后开始对普通任务进行老化提权，防止百车场景下饥饿超过 0.6 s。 */
    private const val STARVATION_AGING_TICKS = 6L

    internal fun resolvedWorkerThreads(): Int {
        val override = System.getProperty("superbwarfare.physics.terrainBuilderThreads")
            ?.trim()?.toIntOrNull()
        if (override != null && override >= 1) return override.coerceAtMost(8)
        val cpus = Runtime.getRuntime().availableProcessors()
        return (cpus / 3).coerceIn(2, 4)
    }

    internal fun maxCriticalDispatchesPerTick(workers: Int = resolvedWorkerThreads()): Int =
        (workers * 4).coerceIn(8, 24)

    internal fun maxNormalDispatchesPerTick(workers: Int = resolvedWorkerThreads()): Int =
        (workers * 3).coerceIn(8, 16)

    internal fun queueHighWatermark(workers: Int = resolvedWorkerThreads()): Int =
        (workers * 16).coerceIn(24, 96)

    private class LevelQueue {
        val lastRefresh = HashMap<TrackedLocalTerrainParticipant, Long>()
        var idleTicks = 0L
    }

    private class PrioritizedBuildTask(
        val urgencyRank: Int,
        val ttcSeconds: Double,
        val seq: Long,
        private val action: () -> Unit,
    ) : Runnable, Comparable<PrioritizedBuildTask> {
        override fun run() = action()
        override fun compareTo(other: PrioritizedBuildTask): Int {
            val r = urgencyRank.compareTo(other.urgencyRank)
            if (r != 0) return r
            val t = ttcSeconds.compareTo(other.ttcSeconds)
            if (t != 0) return t
            return seq.compareTo(other.seq)
        }
    }

    private class Builder(
        val executor: ThreadPoolExecutor,
        val queue: PriorityBlockingQueue<Runnable>,
    ) {
        val cache = TrackedTerrainSampler.SectionCache()
    }

    private val taskSequence = AtomicLong(0L)
    private val canceledStaleBuilds = AtomicLong(0L)
    private val queues = ConcurrentHashMap<Level, LevelQueue>()
    private val builders = ConcurrentHashMap<Level, Builder>()
    private val extraParticipants = ConcurrentHashMap.newKeySet<TrackedLocalTerrainParticipant>()

    internal fun register(participant: TrackedLocalTerrainParticipant) {
        extraParticipants.add(participant)
    }

    internal fun unregister(participant: TrackedLocalTerrainParticipant) {
        extraParticipants.remove(participant)
    }

    /** 诊断：工作线程开算前因请求过期/车辆销毁直接跳过的任务总数。 */
    internal fun canceledStaleBuildCount(): Long = canceledStaleBuilds.get()

    /**
     * 纯数据调度选择器（由 [onLevelTick] 与单元测试共用）：
     * - 静止且无需刷新者返回 `refreshPriority() == null`，直接跳过（零重复建坡）；
     * - 紧急任务（越窗/首次建坡/方块编辑）按紧急等级 + TTC 优先派发；
     * - 普通换窗任务按等待老化（aging）防饥饿排序，防止百车场景下后排载具被长期饿死；
     * - 当后台待算队列达到高水位时，仅放行紧急任务避免队列雪崩。
     */
    internal fun selectBatchForTick(
        runtimes: List<TrackedLocalTerrainParticipant>,
        nowTick: Long,
        lastRefresh: MutableMap<TrackedLocalTerrainParticipant, Long>,
        queuedTasks: Int = 0,
        workers: Int = resolvedWorkerThreads(),
    ): List<TrackedLocalTerrainParticipant> {
        if (runtimes.isEmpty()) return emptyList()
        val liveSet = runtimes.toHashSet()
        lastRefresh.keys.retainAll(liveSet)

        data class Candidate(
            val participant: TrackedLocalTerrainParticipant,
            val priority: TerrainRefreshPriority,
            val waitedTicks: Long,
            val effectiveScore: Double,
        )

        val critical = ArrayList<Candidate>()
        val normal = ArrayList<Candidate>()
        val highWater = queueHighWatermark(workers)

        for (rt in runtimes) {
            val prio = rt.refreshPriority() ?: continue
            val last = lastRefresh.putIfAbsent(rt, nowTick - 1L) ?: (nowTick - 1L)
            val waited = (nowTick - last).coerceAtLeast(0L)
            val tierBias = when (prio.urgency) {
                TerrainRefreshUrgency.CRITICAL_BOUNDARY -> 0.0
                TerrainRefreshUrgency.LOCAL_BLOCK_EDIT -> 0.15
                TerrainRefreshUrgency.HIGH_SPEED_APPROACH -> 0.0
                TerrainRefreshUrgency.NORMAL_SHIFT -> 0.45
                TerrainRefreshUrgency.LOW_PREWARM -> 0.90
            }
            // 等待超过阈值后显著加速老化提权，保证低速载具绝不会被持续到达的高速载具饿死
            val agingBonus = if (waited > STARVATION_AGING_TICKS) {
                STARVATION_AGING_TICKS * 0.12 + (waited - STARVATION_AGING_TICKS) * 0.45
            } else {
                waited * 0.12
            }
            val score = tierBias + prio.timeToBoundarySeconds - agingBonus
            val item = Candidate(rt, prio, waited, score)
            if (prio.urgency.rank <= TerrainRefreshUrgency.LOCAL_BLOCK_EDIT.rank) {
                critical.add(item)
            } else {
                normal.add(item)
            }
        }

        val criticalComparator = compareBy<Candidate>(
            { it.priority.urgency.rank },
            { it.effectiveScore },
            { -it.waitedTicks },
        )
        val normalComparator = compareBy<Candidate>(
            { it.effectiveScore },
            { it.priority.urgency.rank },
            { -it.waitedTicks },
        )
        critical.sortWith(criticalComparator)
        normal.sortWith(normalComparator)

        val critLimit = maxCriticalDispatchesPerTick(workers)
        val normLimit = if (queuedTasks >= highWater) 0 else maxNormalDispatchesPerTick(workers)

        val selected = ArrayList<TrackedLocalTerrainParticipant>(
            minOf(critical.size, critLimit) + minOf(normal.size, normLimit),
        )
        for (i in 0 until minOf(critical.size, critLimit)) {
            val rt = critical[i].participant
            lastRefresh[rt] = nowTick
            selected.add(rt)
        }
        // 紧急任务没有占满额度时，将其剩余额度让给等待最久的常规/高速换窗任务，进一步提升百车吞吐
        val remainingFromCritical = (critLimit - selected.size).coerceAtLeast(0)
        val effectiveNormalLimit = if (normLimit == 0) 0 else (normLimit + remainingFromCritical / 2)
        for (i in 0 until minOf(normal.size, effectiveNormalLimit)) {
            val rt = normal[i].participant
            lastRefresh[rt] = nowTick
            selected.add(rt)
        }
        return selected
    }

    /**
     * Build [snapshot] off the game thread and deliver the plan to [sink].
     *
     * The build is pure data: it reads only the detached snapshot, so it cannot
     * touch the level, and it cannot race a block edit — a stale result carries an
     * old revision token and is discarded on install.
     */
    internal fun buildAsync(
        level: PhysicsLevel,
        snapshot: TerrainRegionSnapshot,
        terrain: CompiledTerrain,
        requestId: Long,
        runtimeGeneration: Long,
        rampGate: RampGate? = null,
        traceRegionId: Long? = null,
        priority: TerrainRefreshPriority = TerrainRefreshPriority(TerrainRefreshUrgency.NORMAL_SHIFT, 1.0),
        isStillValid: () -> Boolean = { true },
        sink: (TrackedTerrainSampleResult) -> Unit,
    ) {
        val builder = builders.computeIfAbsent(level.mcLevel) {
            val workers = resolvedWorkerThreads()
            val counter = AtomicInteger(0)
            val queue = PriorityBlockingQueue<Runnable>(64)
            val pool = ThreadPoolExecutor(
                workers,
                workers,
                30L,
                TimeUnit.SECONDS,
                queue,
            ) { runnable ->
                Thread(runnable, "SBW-TrackedTerrain-${level.name}-${counter.incrementAndGet()}").apply {
                    isDaemon = true
                    // 略低于普通线程优先级，让位于 60 Hz 物理主线程与 Bullet 原生求解线程
                    this.priority = (Thread.NORM_PRIORITY - 1).coerceAtLeast(Thread.MIN_PRIORITY)
                }
            }
            Builder(pool, queue)
        }
        val submitted = System.nanoTime()
        val task = PrioritizedBuildTask(
            urgencyRank = priority.urgency.rank,
            ttcSeconds = priority.timeToBoundarySeconds,
            seq = taskSequence.incrementAndGet(),
        ) {
            if (!isStillValid()) {
                canceledStaleBuilds.incrementAndGet()
                sink(TrackedTerrainSampleResult.Missing("canceled stale mesh build #$requestId"))
                return@PrioritizedBuildTask
            }
            val started = System.nanoTime()
            var times: TrackedTerrainSampler.BuildTimes? = null
            val result = try {
                TrackedTerrainSampler.sample(
                    snapshot, terrain, requestId, runtimeGeneration, rampGate, builder.cache,
                ) { times = it }
            } catch (error: Throwable) {
                TrackedTerrainSampleResult.Missing("mesh build failed: ${error.message}")
            }
            val finished = System.nanoTime()
            if (traceRegionId != null) {
                com.atsuishio.superbwarfare.Mod.LOGGER.info(
                    "[ground-mesh] region={} request={} stage=built atNs={} queueNs={} computeNs={} phases={} ready={}",
                    traceRegionId, requestId, finished, started - submitted, finished - started,
                    times,
                    result is TrackedTerrainSampleResult.Ready,
                )
            }
            if (finished - submitted > SLOW_BUILD_NANOS) {
                val triangles = (result as? TrackedTerrainSampleResult.Ready)?.plan?.triangleCount ?: -1
                com.atsuishio.superbwarfare.Mod.LOGGER.warn(
                    "[tracked-terrain] slow mesh build #{}: queueWait={} ms compute={} ms triangles={} sections={} phases={}",
                    requestId,
                    (started - submitted) / 1_000_000,
                    (finished - started) / 1_000_000,
                    triangles,
                    snapshot.sections.size,
                    times,
                )
            }
            sink(result)
        }
        try {
            builder.executor.execute(task)
        } catch (error: Throwable) {
            // Never perform geometry planning on the tick thread after rejection.
            sink(TrackedTerrainSampleResult.Missing("mesh executor unavailable: ${error.message}"))
        }
    }

    @SubscribeEvent
    fun onLevelTick(event: TickEvent.LevelTickEvent) {
        if (event.phase != TickEvent.Phase.END) return
        val world = event.level as? ServerLevel ?: return
        val runtimes = buildList<TrackedLocalTerrainParticipant> {
            for (runtime in TrackedVehicleRuntime.ACTIVE_RUNTIMES) {
                if (runtime.belongsTo(world)) add(runtime)
            }
            for (participant in extraParticipants) {
                if (participant.belongsTo(world)) add(participant)
            }
        }
        if (runtimes.isEmpty()) {
            val idle = queues[world] ?: return
            idle.lastRefresh.clear()
            idle.idleTicks += 1
            if (idle.idleTicks > BUILDER_IDLE_TICKS) {
                queues.remove(world)
                builders.remove(world)?.executor?.shutdown()
            }
            return
        }
        val queue = queues.computeIfAbsent(world) { LevelQueue() }
        queue.idleTicks = 0

        // Every runtime must renew its region request every tick, even when it is
        // not picked for a rebuild: the cache retires sections nobody asked for.
        runtimes.forEach { it.maintainTerrainRequest() }

        val queuedTasks = builders[world]?.queue?.size ?: 0
        val batch = selectBatchForTick(
            runtimes = runtimes,
            nowTick = world.gameTime,
            lastRefresh = queue.lastRefresh,
            queuedTasks = queuedTasks,
        )
        for (runtime in batch) {
            runtime.samplePublishedTerrain(world)
        }
    }

    /** Drop a level's builder thread; called when the level closes. */
    @SubscribeEvent
    fun onLevelUnload(event: LevelEvent.Unload) {
        (event.level as? Level)?.let(::shutdownLevel)
    }

    fun shutdownLevel(world: Level) {
        queues.remove(world)
        builders.remove(world)?.executor?.shutdown()
    }

    /** Diagnostics: builder thread pools currently alive. */
    fun activeBuilderCount(): Int = builders.size
}
