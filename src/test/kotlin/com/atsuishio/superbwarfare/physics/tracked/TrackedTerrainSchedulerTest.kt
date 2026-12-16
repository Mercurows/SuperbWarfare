package com.atsuishio.superbwarfare.physics.tracked

import net.minecraft.world.level.Level
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * P3 异步建坡与高速地形调度回归套件（覆盖方案 7.5 全部退出条件）：
 * 1. 静止载具零重复建坡；
 * 2. 越窗危机 > 方块编辑 > 高速接近 > 普通换窗分级抢占；
 * 3. 百车并发持续行驶无饥饿（最大等待远低于 1.2 s / 24 ticks）；
 * 4. 队列高水位保护；
 * 5. 百车规模 SectionCache / TileCache 复用且异策略隔离；
 * 6. 过期 plan 绝不覆盖新 requestId。
 */
class TrackedTerrainSchedulerTest {

    private class StubParticipant(
        val id: String,
        var readyFlag: Boolean = true,
        var priorityProvider: () -> TerrainRefreshPriority?,
    ) : TrackedLocalTerrainParticipant {
        var dispatchCount = 0
        var lastDispatchedTick = -1L

        override fun belongsTo(world: Level): Boolean = true
        override fun maintainTerrainRequest() {}
        override fun terrainReady(): Boolean = readyFlag
        override fun refreshPriority(): TerrainRefreshPriority? = priorityProvider()
        override fun samplePublishedTerrain(world: Level, force: Boolean) {
            dispatchCount++
        }
    }

    @Test
    fun stationaryVehiclesEmitZeroRedundantRebuilds() {
        val parked = List(100) { i ->
            StubParticipant("parked_$i") { null }
        }
        val lastRefresh = HashMap<TrackedLocalTerrainParticipant, Long>()
        for (tick in 1L..60L) {
            val picked = TrackedTerrainAutoSampler.selectBatchForTick(parked, tick, lastRefresh, queuedTasks = 0, workers = 4)
            assertTrue(picked.isEmpty(), "静止无编辑载具不得产生任何重复建坡派发")
        }
    }

    @Test
    fun urgencyOrderingPreemptsLowPriorityAndRespectsHighWatermark() {
        val prewarm = StubParticipant("prewarm") { TerrainRefreshPriority(TerrainRefreshUrgency.LOW_PREWARM, 1.5) }
        val normal = StubParticipant("normal") { TerrainRefreshPriority(TerrainRefreshUrgency.NORMAL_SHIFT, 1.0) }
        val highSpeed = StubParticipant("high_speed") { TerrainRefreshPriority(TerrainRefreshUrgency.HIGH_SPEED_APPROACH, 0.4) }
        val blockEdit = StubParticipant("block_edit") { TerrainRefreshPriority(TerrainRefreshUrgency.LOCAL_BLOCK_EDIT, 0.2) }
        val critical = StubParticipant("critical") { TerrainRefreshPriority(TerrainRefreshUrgency.CRITICAL_BOUNDARY, 0.05) }
        val list = listOf(prewarm, normal, highSpeed, blockEdit, critical)
        val lastRefresh = HashMap<TrackedLocalTerrainParticipant, Long>()

        val ordered = TrackedTerrainAutoSampler.selectBatchForTick(list, nowTick = 10L, lastRefresh = lastRefresh, queuedTasks = 0, workers = 4)
        assertEquals(listOf(critical, blockEdit, highSpeed, normal, prewarm), ordered, "派发顺序必须严格遵循紧急分级与 TTC")

        // 队列高水位时仅放行紧急任务（CRITICAL_BOUNDARY & LOCAL_BLOCK_EDIT），抑制常规/预热任务防雪崩
        val throttled = TrackedTerrainAutoSampler.selectBatchForTick(
            list,
            nowTick = 11L,
            lastRefresh = lastRefresh,
            queuedTasks = TrackedTerrainAutoSampler.queueHighWatermark(4),
            workers = 4,
        )
        assertEquals(listOf(critical, blockEdit), throttled, "高水位保护期间必须仅放行紧急与局部编辑任务")
    }

    @Test
    fun hundredMovingVehiclesAvoidStarvationWellUnderOnePointTwoSeconds() {
        val vehicles = List(100) { i ->
            val isFast = i < 20
            StubParticipant("veh_$i") {
                if (isFast) {
                    TerrainRefreshPriority(TerrainRefreshUrgency.HIGH_SPEED_APPROACH, 0.35)
                } else {
                    TerrainRefreshPriority(TerrainRefreshUrgency.NORMAL_SHIFT, 1.1)
                }
            }
        }
        val lastRefresh = HashMap<TrackedLocalTerrainParticipant, Long>()
        val firstServedTick = IntArray(100) { -1 }
        val maxGapTicks = IntArray(100) { 0 }
        val lastServedTick = IntArray(100) { 0 }

        for (tick in 1..120) {
            val batch = TrackedTerrainAutoSampler.selectBatchForTick(
                runtimes = vehicles,
                nowTick = tick.toLong(),
                lastRefresh = lastRefresh,
                queuedTasks = 0,
                workers = 4,
            )
            assertTrue(batch.isNotEmpty())
            for (v in batch) {
                val idx = (v as StubParticipant).id.removePrefix("veh_").toInt()
                if (firstServedTick[idx] < 0) firstServedTick[idx] = tick
                val gap = tick - lastServedTick[idx]
                if (gap > maxGapTicks[idx]) maxGapTicks[idx] = gap
                lastServedTick[idx] = tick
            }
        }

        val worstFirstWait = firstServedTick.max()
        val worstGap = maxGapTicks.max()
        assertTrue(firstServedTick.all { it > 0 }, "100 辆活动载具必须全部获得调度")
        assertTrue(worstFirstWait <= 12, "百车首轮全覆盖应在 <= 12 ticks (0.6 s) 内完成，实测=$worstFirstWait ticks")
        assertTrue(worstGap < 24, "任何车辆的刷新最大间隔必须严格低于 24 ticks (1.2 s)，实测=$worstGap ticks")
    }

    @Test
    fun sectionCacheSharesIdenticalPlansAtFleetScaleAndIsolatesDistinctPolicies() {
        val boxes = buildList {
            for (x in -8 until 8) {
                for (z in -8 until 8) {
                    add(TerrainBox(x.toDouble(), -1.0, z.toDouble(), x + 1.0, if (x >= 4) 1.0 else 0.0, z + 1.0))
                }
            }
        }
        val region = TerrainBox(-8.0, -1.0, -8.0, 8.0, 6.0, 8.0)
        val trackedPolicy = CompiledTerrain(true, 1.0, 2.0, 12, 6, 8, runPerRise = 0.90, maxGrade = 2.0)
        val wheeledPolicy = CompiledTerrain(true, 1.0, 2.0, 12, 6, 8, runPerRise = 1.50, maxGrade = 2.0)

        val cache = TrackedTerrainSampler.SectionCache()
        val first = TrackedTerrainMeshPlanner.build(boxes, trackedPolicy, -8.0, -1.0, -8.0, 100L, region = region, requestId = 1L, runtimeGeneration = 1L, rampGate = RampGate.WORLD)
            .also(cache::attachGeometry)
        val second = TrackedTerrainMeshPlanner.build(boxes, trackedPolicy, -8.0, -1.0, -8.0, 100L, region = region, requestId = 2L, runtimeGeneration = 1L, rampGate = RampGate.WORLD)
            .also(cache::attachGeometry)
        val otherPolicy = TrackedTerrainMeshPlanner.build(boxes, wheeledPolicy, -8.0, -1.0, -8.0, 200L, region = region, requestId = 3L, runtimeGeneration = 1L, rampGate = RampGate.WORLD)
            .also(cache::attachGeometry)

        assertSame(first.geometry, second.geometry, "相同策略与相同地形应共享不可变几何与瓦片表")
        assertFalse(first.tiles.getValue(TrackedTerrainTiles.Key(0, 0, 0)).sameGeometry(otherPolicy.tiles.getValue(TrackedTerrainTiles.Key(0, 0, 0))),
            "不同爬坡策略斜坡瓦片必须保持隔离")
        assertTrue(first.isSupersededBy(second), "更高 requestId 应覆盖旧请求")
        assertFalse(second.isSupersededBy(first), "过期旧请求绝不得覆盖新请求")
    }
}
