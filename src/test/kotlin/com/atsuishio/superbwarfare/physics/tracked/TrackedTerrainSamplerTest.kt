package com.atsuishio.superbwarfare.physics.tracked

import cn.solarmoon.spark_core.physics.terrain.SectionSnapshot
import cn.solarmoon.spark_core.physics.terrain.TerrainRegionSnapshot
import cn.solarmoon.spark_core.physics.terrain.TerrainRevisionToken
import net.minecraft.core.SectionPos
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TrackedTerrainSamplerTest {
    @Test
    fun vehicleMotionKeepsTheSharedRampUnderItsCurrentFootprint() {
        val cache = TrackedTerrainSampler.SectionCache()
        val pos = SectionPos.of(0, 0, 0)
        val cube = AABB(0.0, 0.0, 0.0, 1.0, 1.0, 1.0)
        val blocks = buildList {
            for (x in 0..11) for (z in 0..11) {
                add(SectionSnapshot.BlockShapeSnapshot(x, 0, z, listOf(cube), true))
                if (z >= 8) add(SectionSnapshot.BlockShapeSnapshot(x, 1, z, listOf(cube), true))
            }
        }
        val snapshot = TerrainRegionSnapshot(AABB(0.0, 0.0, 0.0, 12.0, 4.0, 12.0),
            listOf(SectionSnapshot(pos, 1, blocks)), TerrainRevisionToken.of(mapOf(pos to 1L)))
        val terrain = CompiledTerrain(true, 2.0, 3.0, 12, 4, 4, 2.0, 0.5, 2.0, true)
        val envelope = TerrainEnvelope(-0.5, 0.5, -0.5, 0.5, -1.0, 1.0)
        fun gate(z: Double, angle: Double, speed: Double) = RampGate.forVehicleMotion(
            6.0, 6.0, 6.0, z, kotlin.math.sin(angle), kotlin.math.cos(angle), 0.0, speed, envelope, 2.0,
            driveInput = kotlin.math.sign(speed), centerY = 1.5, up = Vec3(0.0, 1.0, 0.0),
        )
        fun sample(id: Long, gate: RampGate, policy: CompiledTerrain = terrain): TerrainMeshPlan =
            (TrackedTerrainSampler.sample(snapshot, policy, id, 1, gate, cache, null) as TrackedTerrainSampleResult.Ready).plan

        val approach = gate(3.0, 0.0, 0.0)
        val world = sample(1, approach)
        assertTrue(world.panels.isNotEmpty())
        assertSame(world.geometry, sample(2, gate(3.0, Math.PI / 2, 16.0)).geometry)
        val reversing = gate(6.0, Math.PI * 0.75, -8.0)
        assertFalse(reversing.clears(world))
        val underVehicle = sample(3, reversing)
        assertSame(world.geometry, underVehicle.geometry)
        assertTrue(underVehicle.panels.isNotEmpty(), "the shared ramp remains installed under the vehicle")
        assertSame(world.geometry, sample(4, reversing.copy(installedPanels = world.panels)).geometry)
        assertSame(world.geometry, sample(5, approach).geometry)
        assertNotSame(world.geometry, sample(6, approach, terrain.copy(runPerRise = 1.0)).geometry)
        val repeated = sample(7, reversing)
        assertSame(world.geometry, repeated.geometry)
        assertEquals(7L, repeated.requestId)
    }

    @Test
    fun sharedPlanRetainsRequestIdentityAndInvalidatesOnCollisionChange() {
        val cache = TrackedTerrainSampler.SectionCache()
        val cube = AABB(0.0, 0.0, 0.0, 1.0, 1.0, 1.0)
        val pos = SectionPos.of(0, 0, 0)
        val terrain = CompiledTerrain(true, 2.0, 3.0, 12, 4, 4)
        fun sample(id: Long, filled: Boolean): TerrainMeshPlan {
            val blocks = if (filled) listOf(SectionSnapshot.BlockShapeSnapshot(0, 0, 0, listOf(cube), true)) else emptyList()
            val snapshot = TerrainRegionSnapshot(cube, listOf(SectionSnapshot(pos, id, blocks)),
                TerrainRevisionToken.of(mapOf(pos to id)))
            return (TrackedTerrainSampler.sample(snapshot, terrain, id, id, null, cache, null) as TrackedTerrainSampleResult.Ready).plan
        }
        val first = sample(1, true)
        val second = sample(2, true)
        assertSame(first.geometry, second.geometry)
        assertEquals(2L, second.requestId)
        assertEquals(2L, second.runtimeGeneration)
        assertEquals(2L, second.terrainRevision?.sectionRevisions?.get(pos))
        assertTrue(sample(3, false).isEmpty)
    }

    @Test
    fun cachedColumnsRetainDecksAndPartialShapesAcrossEdits() {
        val cache = TrackedTerrainSampler.SectionCache()
        val cube = AABB(0.0, 0.0, 0.0, 1.0, 1.0, 1.0)
        val slab = AABB(0.0, 0.0, 0.0, 1.0, 0.5, 1.0)
        val blocks = listOf(0, 1, 5, 15).map { SectionSnapshot.BlockShapeSnapshot(0, it, 0, listOf(cube), true) } +
            SectionSnapshot.BlockShapeSnapshot(0, 6, 0, listOf(slab), false)
        val section = SectionSnapshot(SectionPos.of(-1, -4, 2), 1, blocks)
        val first = cache.columns(section)
        assertSame(first, cache.columns(section.copy()))
        assertEquals(listOf(-64.0 to -62.0, -59.0 to -58.0, -58.0 to -57.5, -49.0 to -48.0),
            first.boxes.sortedBy { it.minY }.map { it.minY to it.maxY })
        assertTrue(first.boxes.all { it.minX == -16.0 && it.minZ == 32.0 })
        val edited = section.copy(revision = 2, blocks = blocks.filter { it.y != 1 })
        assertEquals(-63.0, cache.columns(edited).boxes.minBy { it.minY }.maxY)
        assertTrue(cache.columns(edited.copy(blocks = emptyList())).boxes.isEmpty())
    }

    @Test
    fun previewUsesTravelDirectionAndStaysInsideTheCoverageSlack() {
        val center = Vec3.ZERO
        assertEquals(center, TrackedTerrainSampler.predictedCenter(center, 0.0, 0.0, 0.5))
        assertEquals(-1.5, TrackedTerrainSampler.predictedCenter(center, 0.0, -10.0, 0.10).z, 1e-6)
        assertEquals(TrackedTerrainSampler.COVER_DISTANCE,
            TrackedTerrainSampler.predictedCenter(center, 30.0, 40.0, 0.5).length(), 1e-6)
    }

    @Test
    fun previewUsesAvailableWindowCoverageBeforeAHighSpeedRampArrival() {
        val envelope = TerrainEnvelope(-2.0, 2.0, -0.5, 1.0, -3.0, 3.0)
        val terrain = CompiledTerrain(true, 1.0, 2.0, 12, 4, 4, runPerRise = 2.0)
        val speed = 30.0
        val latency = 0.290
        val start = 14.1
        val arrival = (start - envelope.halfZ - terrain.stepM) / speed
        for (direction in listOf(-1.0, 1.0)) {
            val floor = TerrainBox(-8.0, -1.0, -30.0, 8.0, 0.0, 30.0)
            val step = TerrainBox(-6.0, 0.0, minOf(0.0, direction * 2.0),
                6.0, 1.0, maxOf(0.0, direction * 2.0))
            fun installationTime(maxShift: Double): Double {
                var lastWindow: Vec3? = null
                for (tick in 0..4) {
                    val time = tick / 20.0
                    val center = Vec3(0.0, 1.0, direction * (speed * time - start))
                    val preview = TrackedTerrainSampler.predictedCenter(center, 0.0, direction * speed, latency, maxShift)
                    if (lastWindow?.let { !TrackedTerrainSampler.wantsRebuild(it, preview) } == true) continue
                    lastWindow = TrackedTerrainSampler.snap(preview)
                    val window = TrackedTerrainSampler.window(lastWindow, envelope, terrain)
                    assertTrue(TrackedTerrainSampler.coversAssembly(window, center, envelope))
                    if (window.minZ >= step.maxZ || window.maxZ <= step.minZ) continue
                    val mesh = TrackedTerrainMeshPlanner.build(listOf(floor, step), terrain, 0.0, 0.0, 0.0, 1)
                    val front = if (direction > 0) RampDirection.SOUTH else RampDirection.NORTH
                    if (mesh.ramps.any { it.direction == front && it.runM == 2.0 }) return time + latency
                }
                return Double.POSITIVE_INFINITY
            }
            val before = arrival - installationTime(TrackedTerrainSampler.COVER_DISTANCE)
            val after = arrival - installationTime(TrackedTerrainSampler.maxPreviewShift(envelope, terrain))
            println("[RAMP_PREVIEW] direction=$direction beforeMs=${before * 1000} afterMs=${after * 1000}")
            assertTrue(before < 0.0 && after > 0.0)
        }
    }

    @Test
    fun yawRotatesAndNeverShrinksTheRunningGearWindow() {
        val envelope = TerrainEnvelope(-3.0, 3.0, -1.0, 1.0, -1.0, 1.0)
        val terrain = CompiledTerrain(false, 1.0, 1.0, 10, 3, 4)
        val straight = TrackedTerrainSampler.window(Vec3.ZERO, envelope, terrain)
        val shifted = TrackedTerrainSampler.window(Vec3(0.1, 0.0, -0.1), envelope, terrain)
        assertTrue(straight.minX <= envelope.minX && straight.maxX >= envelope.maxX)
        assertTrue(straight.minZ <= envelope.minZ && straight.maxZ >= envelope.maxZ)
        assertEquals(straight, shifted, "small movements inside the snap cell keep the same mesh window")
    }

    @Test
    fun anEnvelopeThatExceedsWindowRadiusIsRejectedInsteadOfClipped() {
        val envelope = TerrainEnvelope(-7.0, 7.0, -1.0, 1.0, -1.0, 1.0)
        val terrain = CompiledTerrain(false, 1.0, 1.0, 6, 3, 4)
        val error = org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException::class.java) {
            TrackedTerrainSampler.window(Vec3.ZERO, envelope, terrain)
        }
        assertTrue(error.message.orEmpty().contains("WindowRadius"))
    }

    /**
     * While [TrackedTerrainSampler.covers] holds, the installed window still
     * contains the whole running gear plus the ramp look-ahead in every yaw.
     */
    @Test
    fun aCoveringWindowContainsTheGearAndTheRampLookahead() {
        val envelope = TerrainEnvelope(-2.2, 2.2, -1.2, 1.2, -4.3, 4.3)
        val terrain = CompiledTerrain(true, 1.0, 3.0, 12, 3, 4)
        val window = TrackedTerrainSampler.window(Vec3.ZERO, envelope, terrain)
        val reach = kotlin.math.hypot(2.2, 4.3 + 3.0 + TrackedTerrainSampler.RAMP_LOOKAHEAD)
        val limit = TrackedTerrainSampler.COVER_DISTANCE
        for (step in 0 until 16) {
            val angle = step * Math.PI / 8.0
            val center = Vec3(kotlin.math.cos(angle) * limit, 0.0, kotlin.math.sin(angle) * limit)
            assertTrue(TrackedTerrainSampler.covers(Vec3.ZERO, center))
            assertTrue(window.minX <= center.x - reach && window.maxX >= center.x + reach)
            assertTrue(window.minZ <= center.z - reach && window.maxZ >= center.z + reach)
        }
        assertTrue(window.minY <= envelope.minY - TrackedTerrainSampler.COVER_HEIGHT)
    }

    /** The window moves only after a real displacement, and never freezes before coverage ends. */
    @Test
    fun rebuildIsRequestedBeforeCoverageEnds() {
        val origin = Vec3.ZERO
        assertTrue(!TrackedTerrainSampler.wantsRebuild(origin, Vec3(1.5, 0.3, 0.5)))
        assertTrue(TrackedTerrainSampler.wantsRebuild(origin, Vec3(2.1, 0.0, 0.0)))
        assertTrue(TrackedTerrainSampler.covers(origin, Vec3(2.1, 0.0, 0.0)))
        assertTrue(!TrackedTerrainSampler.covers(origin, Vec3(3.1, 0.0, 0.0)))
        assertTrue(TrackedTerrainSampler.REBUILD_DISTANCE < TrackedTerrainSampler.COVER_DISTANCE)
        assertTrue(TrackedTerrainSampler.REBUILD_HEIGHT < TrackedTerrainSampler.COVER_HEIGHT)
    }

    @Test
    fun exhaustingRefreshSlackDoesNotDiscardGroundThatStillCoversTheGear() {
        val envelope = TerrainEnvelope(-2.2, 2.2, -1.2, 1.2, -4.3, 4.3)
        val terrain = CompiledTerrain(true, 1.0, 3.0, 12, 3, 4)
        val window = TrackedTerrainSampler.window(Vec3.ZERO, envelope, terrain)
        assertTrue(!TrackedTerrainSampler.covers(Vec3.ZERO, Vec3(4.0, 0.0, 0.0)))
        assertTrue(TrackedTerrainSampler.coversAssembly(window, Vec3(4.0, 0.0, 0.0), envelope))
        assertTrue(!TrackedTerrainSampler.coversAssembly(window, Vec3(8.0, 0.0, 0.0), envelope))
        assertTrue(!TrackedTerrainSampler.coversAssembly(window, Vec3(0.0, 8.0, 0.0), envelope))
    }
}
