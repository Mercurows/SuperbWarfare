package com.atsuishio.superbwarfare.tools

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.sqrt

/** [TerrainVoxelDestruction] 纯数学换算逻辑的 JUnit 单元测试。 */
class TerrainVoxelDestructionTest {

    @Test
    fun `explosion carve radius ignores weak blasts and obsidian against grenades`() {
        // M67 手雷冲量（~4.68）对黑曜石（抗性 50）比值约 0.094 <= 0.22，不应削切
        val obsidian = TerrainVoxelDestruction.computeExplosionCarveRadius(
            originX = 0.5, originY = 64.5, originZ = 0.5,
            bx = 1, by = 64, bz = 0,
            force = 4.68f, resistance = 50f
        )
        assertNull(obsidian, "手雷爆炸不应削切黑曜石")

        // 负抗性（基岩等不可破坏方块）一律拒绝削切
        val bedrock = TerrainVoxelDestruction.computeExplosionCarveRadius(
            originX = 0.5, originY = 64.5, originZ = 0.5,
            bx = 1, by = 64, bz = 0,
            force = 999f, resistance = -1f
        )
        assertNull(bedrock, "基岩不可雕刻")
    }

    @Test
    fun `explosion carve radius scales monotonically with force and stays grounded at block face`() {
        // 爆心 (0.5, 64.5, 0.5) 到目标块 [2..3, 64..65, 0..1] 的最近点为 (2.0, 64.5, 0.5)，欧氏距离 dMin = 1.5
        val weak = TerrainVoxelDestruction.computeExplosionCarveRadius(
            originX = 0.5, originY = 64.5, originZ = 0.5,
            bx = 2, by = 64, bz = 0,
            force = 0.6f, resistance = 1.5f
        )
        val strong = TerrainVoxelDestruction.computeExplosionCarveRadius(
            originX = 0.5, originY = 64.5, originZ = 0.5,
            bx = 2, by = 64, bz = 0,
            force = 1.45f, resistance = 1.5f
        )
        assertNotNull(weak)
        assertNotNull(strong)
        assertTrue(weak!! > 1.5f + 0.09f && weak < 1.5f + 0.45f, "弱削切应咬入朝向面表层: $weak")
        assertTrue(strong!! > weak && strong <= 1.5f + 0.73f, "强削切应更深但不越界吞没后排方块: $strong")

        // 对角方块 [2..3, 65..66, 2..3] 最近角点为 (2, 65, 2)，dMin = sqrt(1.5^2 + 0.5^2 + 1.5^2)
        val expectedDMin = sqrt(1.5 * 1.5 + 0.5 * 0.5 + 1.5 * 1.5)
        val diag = TerrainVoxelDestruction.computeExplosionCarveRadius(
            originX = 0.5, originY = 64.5, originZ = 0.5,
            bx = 2, by = 65, bz = 2,
            force = 1.2f, resistance = 1.5f
        )
        assertNotNull(diag)
        assertTrue(diag!! > expectedDMin + 0.10 && diag < expectedDMin + 0.75, "对角块应基于最近角点欧氏距离计算: $diag vs $expectedDMin")
    }

    @Test
    fun `outer lip force decays smoothly across rim extension`() {
        val inner = TerrainVoxelDestruction.computeOuterLipForce(10f, 3.0, 3.0)
        val mid = TerrainVoxelDestruction.computeOuterLipForce(10f, 3.425, 3.0)
        val edge = TerrainVoxelDestruction.computeOuterLipForce(10f, 3.86, 3.0)

        assertEquals(3.5f, inner, 1e-4f)
        assertTrue(mid > 0f && mid < inner)
        assertEquals(0f, edge, 1e-6f)
    }

    @Test
    fun `armor and beam material costs respect material hardness hierarchy`() {
        val woodAp = TerrainVoxelDestruction.armorCostPerMeter(2.0f, true, false, false, false)
        val stoneAp = TerrainVoxelDestruction.armorCostPerMeter(1.5f, true, false, true, false)
        val ironAp = TerrainVoxelDestruction.armorCostPerMeter(5.0f, true, false, false, true)
        val obsidianAp = TerrainVoxelDestruction.armorCostPerMeter(50.0f, true, false, true, false)

        assertTrue(woodAp < stoneAp && stoneAp < ironAp && ironAp < obsidianAp)
        // 非完整遮挡实心块（半砖、楼梯等）也应保留正的穿甲消耗下限
        assertTrue(TerrainVoxelDestruction.armorCostPerMeter(0.0f, false, false, false, false) >= 2.0)

        val woodBeam = TerrainVoxelDestruction.beamAblationCostPerMeter(2.0f, false, false)
        val stoneBeam = TerrainVoxelDestruction.beamAblationCostPerMeter(1.5f, true, false)
        val ironBeam = TerrainVoxelDestruction.beamAblationCostPerMeter(5.0f, false, true)
        assertTrue(woodBeam < stoneBeam && stoneBeam < ironBeam)
    }

    @Test
    fun `ap retention autocannon depth and beam budget stay bounded`() {
        val r0 = TerrainVoxelDestruction.computeApRetention(0.0, 1.5f)
        val r1 = TerrainVoxelDestruction.computeApRetention(1.0, 1.5f)
        val r3 = TerrainVoxelDestruction.computeApRetention(3.0, 1.5f)
        assertEquals(1.0, r0, 1e-9)
        assertTrue(r1 in 0.8..0.95 && r3 < r1 && r3 > 0.5)

        val softDepth = TerrainVoxelDestruction.computeAutocannonConeDepth(0.5f)
        val stoneDepth = TerrainVoxelDestruction.computeAutocannonConeDepth(1.5f)
        val ironDepth = TerrainVoxelDestruction.computeAutocannonConeDepth(5.0f)
        assertTrue(softDepth > stoneDepth && stoneDepth > ironDepth && ironDepth >= 0.16)

        val hanyangLaser = TerrainVoxelDestruction.computeBeamEnergyBudget(40f, sustained = false, power = 1f)
        val annihilatorTick = TerrainVoxelDestruction.computeBeamEnergyBudget(1000f, sustained = true)
        val zeroDamage = TerrainVoxelDestruction.computeBeamEnergyBudget(0f, sustained = false)
        assertTrue(hanyangLaser in 15.0..25.0, "汉阳造高能激光单发预算应约可切 1~2 格石墙: $hanyangLaser")
        assertTrue(annihilatorTick in 35.0..48.0, "歼灭者持续光束单 tick 预算应受控平滑推进: $annihilatorTick")
        assertEquals(0.0, zeroDamage, 1e-9)
    }

    @Test
    fun `deterministic seed is stable for identical coordinates and distinct across positions`() {
        val a = TerrainVoxelDestruction.deterministicSeed(12.34, 64.5, -8.75, 0xE10)
        val b = TerrainVoxelDestruction.deterministicSeed(12.34, 64.5, -8.75, 0xE10)
        val c = TerrainVoxelDestruction.deterministicSeed(13.34, 64.5, -8.75, 0xE10)
        assertEquals(a, b)
        assertNotEquals(a, c)
    }
}
