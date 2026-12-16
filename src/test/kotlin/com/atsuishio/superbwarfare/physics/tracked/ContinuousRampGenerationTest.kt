package com.atsuishio.superbwarfare.physics.tracked

import com.atsuishio.superbwarfare.physics.wheeled.WheeledTerrain
import com.jme3.math.Vector3f
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * 通用连续坡面、悬空阶梯、多层立交、U形回转螺旋坡道、半砖/楼梯、桥洞净空、
 * 4向对称性、3D顶高隔离与网格连贯性/锚定/坡度整体回归套件。
 */
class ContinuousRampGenerationTest {

    private val trackedPolicy = CompiledTerrain(
        rampsEnabled = true,
        maxClimbM = 2.0,
        stepM = 2.0,
        windowRadiusBlocks = 12,
        verticalAboveBlocks = 8,
        verticalBelowBlocks = 10,
        runPerRise = 0.9,
    ).forVehicle(VehicleRampSettings(maxClimb = 2.0, minRun = 0.5, maxRun = 3.0, runPerRise = 2.0), tracked = true)

    private val wheeledArmoredPolicy = CompiledTerrain.compile(WheeledTerrain.DEFINITION)
        .forVehicle(VehicleRampSettings(maxRun = 3.0, runPerRise = 2.0), tracked = false)

    private val wheeledLightPolicy = CompiledTerrain.compile(WheeledTerrain.LIGHT_DEFINITION)
        .forVehicle(VehicleRampSettings(maxRun = 3.0, runPerRise = 2.0), tracked = false)

    private val policies = listOf(
        "tracked" to trackedPolicy,
        "wheeled-armored" to wheeledArmoredPolicy,
        "wheeled-light" to wheeledLightPolicy,
    )

    private fun box(x0: Int, y0: Int, z0: Int, x1: Int, y1: Int, z1: Int) =
        TerrainBox(x0.toDouble(), y0.toDouble(), z0.toDouble(), x1.toDouble(), y1.toDouble(), z1.toDouble())

    private fun boxD(x0: Double, y0: Double, z0: Double, x1: Double, y1: Double, z1: Double) =
        TerrainBox(x0, y0, z0, x1, y1, z1)

    /** 绕原点把几何体旋转到 4 个主轴朝向（0=+X, 1=-X, 2=+Z, 3=-Z），按真实 chunk (z,x,y) 升序排序以复现真实遍历序。 */
    private fun orient(boxes: List<TerrainBox>, dir: Int): List<TerrainBox> {
        val transformed = boxes.map { b ->
            when (dir) {
                0 -> b // +X
                1 -> TerrainBox(-b.maxX, b.minY, -b.maxZ, -b.minX, b.maxY, -b.minZ) // -X
                2 -> TerrainBox(-b.maxZ, b.minY, b.minX, -b.minZ, b.maxY, b.maxX)   // +Z
                else -> TerrainBox(b.minZ, b.minY, -b.maxX, b.maxZ, b.maxY, -b.minX) // -Z
            }
        }
        return transformed.sortedWith(compareBy({ it.minZ }, { it.minX }, { it.minY }))
    }

    private fun transformPoint(x: Double, z: Double, dir: Int): Pair<Double, Double> = when (dir) {
        0 -> x to z
        1 -> -x to -z
        2 -> -z to x
        else -> z to -x
    }

    private fun dirName(dir: Int) = when (dir) {
        0 -> "+X"
        1 -> "-X"
        2 -> "+Z"
        else -> "-Z"
    }

    /** 截图同款：地面 y=0，5 级 1×1 悬空木板阶梯（每级 1 格高×1 格进深，宽 5 格 z=-2..2）。 */
    private fun floating1x1Staircase(): List<TerrainBox> = buildList {
        for (x in -4..10) for (z in -5..5) add(box(x, -1, z, x + 1, 0, z + 1))
        for (step in 0 until 5) {
            for (z in -2..2) add(box(step, step, z, step + 1, step + 1, z + 1))
        }
    }

    /** 实心 1×1 连续 5 级阶梯（宽 5 格 z=-2..2）。 */
    private fun solid1x1Staircase(): List<TerrainBox> = buildList {
        for (x in -4..10) for (z in -5..5) add(box(x, -1, z, x + 1, 0, z + 1))
        for (step in 0 until 5) {
            for (z in -2..2) add(box(step, 0, z, step + 1, step + 1, z + 1))
        }
    }

    /** 悬空 2:1 缓坡桥（每 2 格升 1 格，共 4 级，桥下草地畅通）。 */
    private fun floating2to1Bridge(): List<TerrainBox> = buildList {
        for (x in -4..12) for (z in -5..5) add(box(x, -1, z, x + 1, 0, z + 1))
        for (step in 0 until 4) {
            val x0 = step * 2
            for (dx in 0 until 2) for (z in -2..2) add(box(x0 + dx, step, z, x0 + dx + 1, step + 1, z + 1))
        }
    }

    /** 实心 2:1 缓坡（每 2 格升 1 格，共 4 级）。 */
    private fun solid2to1Ramp(): List<TerrainBox> = buildList {
        for (x in -4..12) for (z in -5..5) add(box(x, -1, z, x + 1, 0, z + 1))
        for (step in 0 until 4) {
            val x0 = step * 2
            for (dx in 0 until 2) for (z in -2..2) add(box(x0 + dx, 0, z, x0 + dx + 1, step + 1, z + 1))
        }
    }

    /** 连续 1 格高 2 格底边夹 1 格宽平台（每 3 格升 1 格，共 4 级，支持实心/悬空双版）。 */
    private fun terraceWithOneBlockPlatform(floating: Boolean): List<TerrainBox> = buildList {
        for (x in -4..15) for (z in -5..5) add(box(x, -1, z, x + 1, 0, z + 1))
        for (step in 0 until 4) {
            val x0 = step * 3
            val yMin = if (floating) step else 0
            for (dx in 0 until 3) for (z in -2..2) add(box(x0 + dx, yMin, z, x0 + dx + 1, step + 1, z + 1))
        }
    }

    /** 连续 1×1 悬空半砖阶梯（每格升 0.5 m，共 6 级）。 */
    private fun floatingHalfSlabStaircase(): List<TerrainBox> = buildList {
        for (x in -4..10) for (z in -4..4) add(box(x, -1, z, x + 1, 0, z + 1))
        for (step in 0 until 6) {
            val y0 = step * 0.5
            for (z in -1..1) add(boxD(step.toDouble(), y0, z.toDouble(), step + 1.0, y0 + 0.5, z + 1.0))
        }
    }

    /** 上下双层投影完全重叠高架立交（底层 y=0->2，上层 y=5->7）。 */
    private fun stackedOverpassRamps(): List<TerrainBox> = buildList {
        for (x in -4..10) for (z in -4..4) add(box(x, -1, z, x + 1, 0, z + 1))
        for (z in -1..1) {
            add(box(0, 0, z, 1, 1, z + 1))
            add(box(1, 0, z, 4, 2, z + 1))
        }
        for (z in -1..1) {
            add(box(-2, 4, z, 0, 5, z + 1))
            add(box(0, 5, z, 1, 6, z + 1))
            add(box(1, 6, z, 4, 7, z + 1))
        }
    }

    /**
     * U 形折返连续悬空双层停车楼坡道（1 楼与 2 楼经转弯平台完全 3D 连通且 2D 投影直接重叠！）：
     * - 1 楼沿 +X 攀升 4 级：x=0:[0,1], x=1:[1,2], x=2:[2,3], x=3:[3,4], z=0..2
     * - 转弯平台：x=4..5, z=0..2, y=[3,4]
     * - 2 楼沿 -X 折返直接回到 x=0..3 正上方继续攀升：
     *   x=3:[4,5], x=2:[5,6], x=1:[6,7], x=0:[7,8], z=0..2（注意与 1 楼净空 3~6 格且 x=0..3 投影完全重合！）
     */
    private fun connectedSwitchbackMultiDeckRamp(): List<TerrainBox> = buildList {
        for (x in -4..8) for (z in -3..5) add(box(x, -1, z, x + 1, 0, z + 1))
        // 1 楼沿 +X：x=0..3, y=1..4（x=0 坐地，x=1..3 悬空）
        for (step in 0 until 4) {
            for (z in 0..2) add(box(step, step, z, step + 1, step + 1, z + 1))
        }
        // 中间转弯平台（沿 +Z 错开或连成 U 形，此处沿 +Z 从 z=0..2 经 x=4..5 升到 y=4，再在 z=0..2 回到正上方）
        // 为保持 2 楼入口净空充足，转弯平台绕到 z=3..5，爬升两级到 y=6 后在 x=3..0, z=0..2 悬空继续沿 -X 爬升 y=6->9：
        for (x in 4..6) for (z in 0..5) add(box(x, 3, z, x + 1, 4, z + 1))
        for (z in 3..5) add(box(3, 4, z, 4, 5, z + 1))
        for (z in 3..5) add(box(2, 5, z, 3, 6, z + 1))
        for (x in 0..1) for (z in 0..5) add(box(x, 5, z, x + 1, 6, z + 1))
        // 2 楼正上方直达段（直接在 1 楼 x=2,3, z=0..2 正上方，净空 3~4 m！）
        for (z in 0..2) add(box(2, 6, z, 3, 7, z + 1))
        for (z in 0..2) add(box(3, 7, z, 4, 8, z + 1))
        for (z in 0..2) add(box(4, 7, z, 6, 8, z + 1))
    }

    /** 正常可通行隧道内台阶（顶棚在 y=[4,5]，坡顶净空 3 格）。 */
    private fun tunnelStep(): List<TerrainBox> = buildList {
        for (x in -4..6) for (z in -3..3) {
            add(box(x, -1, z, x + 1, 0, z + 1))
            add(box(x, 4, z, x + 1, 5, z + 1))
        }
        for (x in 0..3) for (z in -2..2) add(box(x, 0, z, x + 1, 1, z + 1))
    }

    /** 低矮 2 格门洞内台阶（门楣在 y=[3,4]，坡顶净空 2 格）。 */
    private fun lowArchwayStep(): List<TerrainBox> = buildList {
        for (x in -4..6) for (z in -3..3) add(box(x, -1, z, x + 1, 0, z + 1))
        for (x in -2..3) for (z in -2..2) add(box(x, 3, z, x + 1, 4, z + 1))
        for (x in 0..3) for (z in -2..2) add(box(x, 0, z, x + 1, 1, z + 1))
    }

    /** Minecraft 原版连续楼梯方块（实心 / 悬空）。 */
    private fun minecraftStairBlocks(floating: Boolean): List<TerrainBox> = buildList {
        for (x in -4..10) for (z in -3..3) add(box(x, -1, z, x + 1, 0, z + 1))
        for (step in 0 until 4) {
            val y0 = step.toDouble()
            for (z in -1..1) {
                if (!floating && step > 0) add(box(step, 0, z, step + 1, step, z + 1))
                add(boxD(step.toDouble(), y0, z.toDouble(), step + 1.0, y0 + 0.5, z + 1.0))
                add(boxD(step + 0.5, y0 + 0.5, z.toDouble(), step + 1.0, y0 + 1.0, z + 1.0))
            }
        }
        for (z in -1..1) add(box(4, if (floating) 3 else 0, z, 6, 4, z + 1))
    }

    /** L 形转角连续悬空阶梯：沿 +X 爬 3 级到 3x3 平台，再沿 +Z 继续爬 3 级到 y=6。 */
    private fun floatingLTurnStaircase(): List<TerrainBox> = buildList {
        for (x in -4..10) for (z in -4..10) add(box(x, -1, z, x + 1, 0, z + 1))
        for (step in 0 until 3) {
            for (z in 0..2) add(box(step, step, z, step + 1, step + 1, z + 1))
        }
        for (x in 3..5) for (z in 0..2) add(box(x, 2, z, x + 1, 3, z + 1))
        for (step in 0 until 3) {
            for (x in 3..5) add(box(x, 3 + step, 3 + step, x + 1, 4 + step, 4 + step))
        }
    }

    private fun rampHeightsAt(plan: TerrainMeshPlan, x: Double, z: Double): List<Double> {
        val out = ArrayList<Double>()
        for (tri in plan.rampTriangles.indices) {
            if (!plan.rampTriangles[tri]) continue
            val pts = (0..2).map { k ->
                val idx = plan.indices[tri * 3 + k] * 3
                Vector3f(
                    (plan.originX + plan.vertices[idx]).toFloat(),
                    (plan.originY + plan.vertices[idx + 1]).toFloat(),
                    (plan.originZ + plan.vertices[idx + 2]).toFloat(),
                )
            }
            val a = pts[0]; val b = pts[1]; val c = pts[2]
            val denom = (b.z - c.z) * (a.x - c.x) + (c.x - b.x) * (a.z - c.z)
            if (abs(denom) < 1e-6f) continue
            val u = ((b.z - c.z) * (x - c.x) + (c.x - b.x) * (z - c.z)) / denom
            val v = ((c.z - a.z) * (x - c.x) + (a.x - c.x) * (z - c.z)) / denom
            val w = 1.0 - u - v
            if (u >= -1e-3 && v >= -1e-3 && w >= -1e-3) {
                out += u * a.y + v * b.y + w * c.y
            }
        }
        return out
    }

    private fun hasExposedVerticalWall(plan: TerrainMeshPlan, dir: Int, faceCoord: Double, yMid: Double, latMid: Double): Boolean {
        val (px, pz) = transformPoint(faceCoord, latMid, dir)
        val alongX = (dir == 0 || dir == 1)
        for (tri in plan.rampTriangles.indices) {
            if (plan.rampTriangles[tri]) continue
            val pts = (0..2).map { k ->
                val idx = plan.indices[tri * 3 + k] * 3
                Vec3(
                    plan.originX + plan.vertices[idx],
                    plan.originY + plan.vertices[idx + 1],
                    plan.originZ + plan.vertices[idx + 2],
                )
            }
            val onPlane = if (alongX) pts.all { abs(it.x - px) < 1e-3 } else pts.all { abs(it.z - pz) < 1e-3 }
            if (!onPlane) continue
            val minY = pts.minOf { it.y }; val maxY = pts.maxOf { it.y }
            val minLat = if (alongX) pts.minOf { it.z } else pts.minOf { it.x }
            val maxLat = if (alongX) pts.maxOf { it.z } else pts.maxOf { it.x }
            val latCheck = if (alongX) pz else px
            if (yMid in (minY + 1e-3)..(maxY - 1e-3) && latCheck in (minLat + 1e-3)..(maxLat - 1e-3)) {
                return true
            }
        }
        return false
    }

    /** 验证整体几何不变量：1) 全部斜坡法向朝上且坡度 <= maxGrade；2) 全部顶点锚定在真实方块边/角上。 */
    private fun assertMeshIntegrity(label: String, boxes: List<TerrainBox>, plan: TerrainMeshPlan, policy: CompiledTerrain) {
        val minNormalY = 1.0 / sqrt(1.0 + policy.maxGrade * policy.maxGrade) - 1e-4
        for (tri in plan.rampTriangles.indices) {
            if (!plan.rampTriangles[tri]) continue
            val pts = (0..2).map { k ->
                val idx = plan.indices[tri * 3 + k] * 3
                Vec3(
                    plan.originX + plan.vertices[idx],
                    plan.originY + plan.vertices[idx + 1],
                    plan.originZ + plan.vertices[idx + 2],
                )
            }
            val n = pts[1].subtract(pts[0]).cross(pts[2].subtract(pts[0]))
            val len = n.length()
            assertTrue(len > 1e-8, "$label degenerate ramp triangle $tri: $pts")
            val ny = n.y / len
            assertTrue(ny >= minNormalY, "$label triangle $tri exceeds maxGrade (${policy.maxGrade}): ny=$ny min=$minNormalY pts=$pts")
        }
        for (i in plan.vertices.indices step 3) {
            val x = plan.originX + plan.vertices[i]
            val y = plan.originY + plan.vertices[i + 1]
            val z = plan.originZ + plan.vertices[i + 2]
            val anchored = boxes.any { b ->
                if (x < b.minX - 1e-4 || x > b.maxX + 1e-4 ||
                    y < b.minY - 1e-4 || y > b.maxY + 1e-4 ||
                    z < b.minZ - 1e-4 || z > b.maxZ + 1e-4
                ) {
                    false
                } else {
                    val onX = abs(x - kotlin.math.round(x)) < 1e-4 || abs(x - b.minX) < 1e-4 || abs(x - b.maxX) < 1e-4
                    val onZ = abs(z - kotlin.math.round(z)) < 1e-4 || abs(z - b.minZ) < 1e-4 || abs(z - b.maxZ) < 1e-4
                    val onY = abs(y - b.minY) < 1e-4 || abs(y - b.maxY) < 1e-4
                    listOf(onX, onZ, onY).count { it } >= 2
                }
            }
            assertTrue(anchored, "$label unanchored floating vertex ($x, $y, $z)")
        }
    }

    /** 验证沿主坡道轴线的逐格接缝完全平滑连续（两侧高度差 < 1e-4）。 */
    private fun assertSeamContinuity(
        label: String,
        plan: TerrainMeshPlan,
        dir: Int,
        alongCoords: List<Double>,
        lateralCoords: List<Double>,
        expectedY: (Double) -> Double,
    ) {
        val delta = 0.002
        for (along in alongCoords) {
            for (lat in lateralCoords) {
                val expected = expectedY(along)
                val (lx, lz) = transformPoint(along - delta, lat, dir)
                val (rx, rz) = transformPoint(along + delta, lat, dir)
                val leftHits = rampHeightsAt(plan, lx, lz).minByOrNull { abs(it - expected) }
                val rightHits = rampHeightsAt(plan, rx, rz).minByOrNull { abs(it - expected) }
                assertTrue(leftHits != null && rightHits != null, "$label seam break at along=$along lat=$lat expected=$expected")
                assertTrue(abs(leftHits!! - rightHits!!) < 0.005,
                    "$label discontinuous step at along=$along lat=$lat left=$leftHits right=$rightHits expected=$expected")
            }
        }
    }

    @Test
    fun allContinuousRampsAreCompleteSmoothAnchoredAndDirectionSymmetric() {
        for ((pName, policy) in policies) {
            for (dir in 0..3) {
                val dn = dirName(dir)

                // 1. 截图同款：5 级悬空 1×1 木板阶梯（4 朝向全对称、零红墙、零背面钻缝、零底面穿模飞坡）
                val floatBoxes = orient(floating1x1Staircase(), dir)
                val floatPlan = TrackedTerrainMeshPlanner.build(floatBoxes, policy, 0.0, 0.0, 0.0, 1L, rampGate = RampGate.WORLD)
                for (step in 0 until 5) {
                    for (lat in listOf(-1.5, -0.5, 0.5, 1.5, 2.5)) {
                        val (px, pz) = transformPoint(step - 0.5, lat, dir)
                        val hits = rampHeightsAt(floatPlan, px, pz)
                        assertTrue(hits.any { it in (step + 0.05)..(step + 0.99) },
                            "[FLOAT-1x1|$pName|$dn] missing ramp at step=$step lat=$lat hits=$hits")
                        assertTrue(!hasExposedVerticalWall(floatPlan, dir, step.toDouble(), step + 0.5, lat),
                            "[FLOAT-1x1|$pName|$dn] residual blocking wall at step=$step lat=$lat")
                    }
                }
                // 悬空楼梯背面与底缝绝无钻缝穿模斜坡（x=1..4 下方 y in (0.05..1.8) 不得有任何地面爬升坡）
                for (backX in listOf(1.5, 2.5, 3.5)) {
                    val (bx, bz) = transformPoint(backX, 0.5, dir)
                    val illegalUnder = rampHeightsAt(floatPlan, bx, bz).filter { it in 0.05..1.95 }
                    assertTrue(illegalUnder.isEmpty(),
                        "[FLOAT-1x1|$pName|$dn] illegal under-stair clipping ramp at x=$backX: $illegalUnder")
                }
                assertMeshIntegrity("[FLOAT-1x1|$pName|$dn]", floatBoxes, floatPlan, policy)
                assertSeamContinuity("[FLOAT-1x1|$pName|$dn]", floatPlan, dir,
                    alongCoords = listOf(0.0, 1.0, 2.0, 3.0), lateralCoords = listOf(-1.5, 0.5, 2.5)) { it + 1.0 }

                // 2. 实心 5 级 1×1 阶梯
                val solidBoxes = orient(solid1x1Staircase(), dir)
                val solidPlan = TrackedTerrainMeshPlanner.build(solidBoxes, policy, 0.0, 0.0, 0.0, 2L, rampGate = RampGate.WORLD)
                for (step in 0 until 5) {
                    val (px, pz) = transformPoint(step - 0.5, 0.5, dir)
                    val hits = rampHeightsAt(solidPlan, px, pz)
                    assertTrue(hits.any { it in (step + 0.05)..(step + 0.99) },
                        "[SOLID-1x1|$pName|$dn] missing step=$step hits=$hits")
                    assertTrue(!hasExposedVerticalWall(solidPlan, dir, step.toDouble(), step + 0.5, 0.5),
                        "[SOLID-1x1|$pName|$dn] wall at step=$step")
                }
                assertMeshIntegrity("[SOLID-1x1|$pName|$dn]", solidBoxes, solidPlan, policy)
                assertSeamContinuity("[SOLID-1x1|$pName|$dn]", solidPlan, dir,
                    alongCoords = listOf(0.0, 1.0, 2.0, 3.0), lateralCoords = listOf(-1.5, 0.5, 2.5)) { it + 1.0 }

                // 3. 悬空 2:1 缓坡桥 & 实心 2:1 缓坡（4 级无缝合成 26.57° 完整大斜面）
                for ((tag, raw) in listOf("BRIDGE-2to1" to floating2to1Bridge(), "SOLID-2to1" to solid2to1Ramp())) {
                    val boxes = orient(raw, dir)
                    val plan = TrackedTerrainMeshPlanner.build(boxes, policy, 0.0, 0.0, 0.0, 3L, rampGate = RampGate.WORLD)
                    for (step in 0 until 4) {
                        val face = step * 2.0
                        val (px, pz) = transformPoint(face - 0.5, 0.5, dir)
                        val hits = rampHeightsAt(plan, px, pz)
                        assertTrue(hits.any { abs(it - (step + 0.75)) < 1e-3 },
                            "[$tag|$pName|$dn] step=$step expected=${step + 0.75} hits=$hits")
                        assertTrue(!hasExposedVerticalWall(plan, dir, face, step + 0.5, 0.5),
                            "[$tag|$pName|$dn] wall at step=$step")
                    }
                    if (tag == "BRIDGE-2to1") {
                        val (bx, bz) = transformPoint(2.5, 0.5, dir)
                        val under = rampHeightsAt(plan, bx, bz).filter { it in 0.05..1.5 }
                        assertTrue(under.isEmpty(), "[$tag|$pName|$dn] illegal under-bridge ramp: $under")
                    }
                    assertMeshIntegrity("[$tag|$pName|$dn]", boxes, plan, policy)
                    assertSeamContinuity("[$tag|$pName|$dn]", plan, dir,
                        alongCoords = listOf(0.0, 2.0, 4.0), lateralCoords = listOf(-1.5, 0.5, 2.5)) { it * 0.5 + 1.0 }
                }

                // 4. 连续 1 格高 2 格底边夹 1 格宽平台（实心 + 悬空双版）
                for (floating in listOf(false, true)) {
                    val tag = if (floating) "TERRACE-PLAT-FLOAT" else "TERRACE-PLAT-SOLID"
                    val boxes = orient(terraceWithOneBlockPlatform(floating), dir)
                    val plan = TrackedTerrainMeshPlanner.build(boxes, policy, 0.0, 0.0, 0.0, 4L, rampGate = RampGate.WORLD)
                    for (step in 0 until 4) {
                        val face = step * 3.0
                        val (px, pz) = transformPoint(face - 0.5, 0.5, dir)
                        val hits = rampHeightsAt(plan, px, pz)
                        assertTrue(hits.any { abs(it - (step + 0.75)) < 1e-3 },
                            "[$tag|$pName|$dn] step=$step hits=$hits")
                        assertTrue(!hasExposedVerticalWall(plan, dir, face, step + 0.5, 0.5),
                            "[$tag|$pName|$dn] wall at step=$step")
                    }
                    assertMeshIntegrity("[$tag|$pName|$dn]", boxes, plan, policy)
                }

                // 5. 悬空半砖 6 级连续阶梯（0.5 m / 格无缝连成 1:2 大斜面）
                val slabBoxes = orient(floatingHalfSlabStaircase(), dir)
                val slabPlan = TrackedTerrainMeshPlanner.build(slabBoxes, policy, 0.0, 0.0, 0.0, 5L, rampGate = RampGate.WORLD)
                for (step in 0 until 6) {
                    val (px, pz) = transformPoint(step - 0.5, 0.5, dir)
                    val expected = step * 0.5 + 0.25
                    val hits = rampHeightsAt(slabPlan, px, pz)
                    assertTrue(hits.any { abs(it - expected) < 1e-3 },
                        "[SLAB-FLOAT|$pName|$dn] step=$step expected=$expected hits=$hits")
                }
                val (sbx, sbz) = transformPoint(1.5, 0.5, dir)
                assertTrue(rampHeightsAt(slabPlan, sbx, sbz).none { it in 0.03..0.95 },
                    "[SLAB-FLOAT|$pName|$dn] illegal under-slab ramp")
                assertMeshIntegrity("[SLAB-FLOAT|$pName|$dn]", slabBoxes, slabPlan, policy)

                // 6. 上下双层投影完全重叠高架立交
                val overBoxes = orient(stackedOverpassRamps(), dir)
                val overPlan = TrackedTerrainMeshPlanner.build(overBoxes, policy, 0.0, 0.0, 0.0, 6L, rampGate = RampGate.WORLD)
                val (p0x, p0z) = transformPoint(-0.5, 0.5, dir)
                val (p1x, p1z) = transformPoint(0.5, 0.5, dir)
                assertTrue(rampHeightsAt(overPlan, p0x, p0z).any { it in 0.05..0.99 }, "[OVERPASS|$pName|$dn] missing low01")
                assertTrue(rampHeightsAt(overPlan, p1x, p1z).any { it in 1.05..1.99 }, "[OVERPASS|$pName|$dn] missing low12")
                assertTrue(rampHeightsAt(overPlan, p0x, p0z).any { it in 5.05..5.99 }, "[OVERPASS|$pName|$dn] missing hi56")
                assertTrue(rampHeightsAt(overPlan, p1x, p1z).any { it in 6.05..6.99 }, "[OVERPASS|$pName|$dn] missing hi67")
                assertMeshIntegrity("[OVERPASS|$pName|$dn]", overBoxes, overPlan, policy)

                // 7. 隧道与 2 格矮门洞内台阶（确认净空逻辑不误杀正常可通行结构）
                val tunPlan = TrackedTerrainMeshPlanner.build(orient(tunnelStep(), dir), policy, 0.0, 0.0, 0.0, 7L, rampGate = RampGate.WORLD)
                assertTrue(rampHeightsAt(tunPlan, p0x, p0z).any { it in 0.05..0.99 }, "[TUNNEL|$pName|$dn] missing ramp")
                val archPlan = TrackedTerrainMeshPlanner.build(orient(lowArchwayStep(), dir), policy, 0.0, 0.0, 0.0, 8L, rampGate = RampGate.WORLD)
                assertTrue(rampHeightsAt(archPlan, p0x, p0z).any { it in 0.05..0.99 }, "[ARCHWAY|$pName|$dn] missing ramp")

                // 8. MC 原版楼梯方块（实心 + 悬空）
                for (floating in listOf(false, true)) {
                    val mcBoxes = orient(minecraftStairBlocks(floating), dir)
                    val mcPlan = TrackedTerrainMeshPlanner.build(mcBoxes, policy, 0.0, 0.0, 0.0, 9L, rampGate = RampGate.WORLD)
                    for (step in 0 until 4) {
                        val (mx, mz) = transformPoint(step + 0.25, 0.5, dir)
                        val hits = rampHeightsAt(mcPlan, mx, mz)
                        assertTrue(hits.any { it in (step + 0.20)..(step + 0.99) },
                            "[MC-STAIR(float=$floating)|$pName|$dn] missing step=$step hits=$hits")
                    }
                }
            }

            // 9. L 形转角连续悬空阶梯
            val lBoxes = floatingLTurnStaircase()
            val lPlan = TrackedTerrainMeshPlanner.build(lBoxes, policy, 0.0, 0.0, 0.0, 10L, rampGate = RampGate.WORLD)
            for (step in 0 until 3) {
                assertTrue(rampHeightsAt(lPlan, step - 0.5, 1.5).any { it in (step + 0.05)..(step + 0.99) },
                    "[L-TURN-FLOAT|$pName] missing arm1 step=$step")
                assertTrue(rampHeightsAt(lPlan, 4.5, 2.5 + step).any { it in (3.0 + step + 0.05)..(3.0 + step + 0.99) },
                    "[L-TURN-FLOAT|$pName] missing arm2 step=$step")
            }
            assertMeshIntegrity("[L-TURN-FLOAT|$pName]", lBoxes, lPlan, policy)

            // 10. 3D 连通 U 形折返双层停车楼坡道（同 BFS 连通分量内上下两层 2D 投影完全重叠！）
            val multiBoxes = connectedSwitchbackMultiDeckRamp()
            val multiPlan = TrackedTerrainMeshPlanner.build(multiBoxes, policy, 0.0, 0.0, 0.0, 11L, rampGate = RampGate.WORLD)
            // 1 楼 4 级全部完整建坡
            for (step in 0 until 4) {
                assertTrue(rampHeightsAt(multiPlan, step - 0.5, 1.5).any { it in (step + 0.05)..(step + 0.99) },
                    "[MULTI-DECK-CONNECTED|$pName] missing deck1 step=$step hits=${rampHeightsAt(multiPlan, step - 0.5, 1.5)}")
            }
            // 转弯爬升段 y=4->5->6 完整建坡
            assertTrue(rampHeightsAt(multiPlan, 4.5, 4.5).any { it in 4.05..4.99 },
                "[MULTI-DECK-CONNECTED|$pName] missing turn step 4->5")
            assertTrue(rampHeightsAt(multiPlan, 3.5, 4.5).any { it in 5.05..5.99 },
                "[MULTI-DECK-CONNECTED|$pName] missing turn step 5->6")
            // 2 楼正上方重叠段（x=1..3, z=0..2，y=6->7->8）全部完整建坡，绝不被 1 楼 2D 投影吃掉！
            assertTrue(rampHeightsAt(multiPlan, 1.5, 1.5).any { it in 6.05..6.99 },
                "[MULTI-DECK-CONNECTED|$pName] missing deck2 overlapping step 6->7 hits=${rampHeightsAt(multiPlan, 1.5, 1.5)}")
            assertTrue(rampHeightsAt(multiPlan, 2.5, 1.5).any { it in 7.05..7.99 },
                "[MULTI-DECK-CONNECTED|$pName] missing deck2 overlapping step 7->8 hits=${rampHeightsAt(multiPlan, 2.5, 1.5)}")
            assertMeshIntegrity("[MULTI-DECK-CONNECTED|$pName]", multiBoxes, multiPlan, policy)
        }
    }

    @Test
    fun motionFootprintUnderOverpassDoesNotDeleteUpperDeckRamps() {
        val env = TerrainEnvelope(-1.8, 1.8, -1.0, 1.0, -3.5, 3.5)
        // 车辆位于底层 (x=0.5, y=1.0, z=0.5)，车顶高度 y=2.0；正上方 y=5..7 为高架桥斜坡
        val gate = RampGate.forVehicleMotion(
            windowOriginX = 0.0, windowOriginZ = 0.0,
            centerX = 0.5, centerZ = 0.5,
            forwardX = 1.0, forwardZ = 0.0,
            velX = 0.0, velZ = 0.0,
            envelope = env, lateralHalfWidthM = 2.8,
            centerY = 1.0, up = Vec3(0.0, 1.0, 0.0),
        )
        for ((pName, policy) in policies) {
            val overPlan = TrackedTerrainMeshPlanner.build(
                stackedOverpassRamps(), policy, 0.0, 0.0, 0.0, 20L, rampGate = gate,
            )
            val hi56 = rampHeightsAt(overPlan, -0.5, 0.5).any { it in 5.05..5.99 }
            val hi67 = rampHeightsAt(overPlan, 0.5, 0.5).any { it in 6.05..6.99 }
            assertTrue(hi56 && hi67, "[OVERPASS-MOTION|$pName] vehicle below must not delete upper deck ramps: hi56=$hi56 hi67=$hi67")
        }
    }

    @Test
    fun floatingStaircaseHasIdenticalRampPanelCountAcrossAllFourOrientations() {
        for ((pName, policy) in policies) {
            val counts = (0..3).map { dir ->
                val plan = TrackedTerrainMeshPlanner.build(
                    orient(floating1x1Staircase(), dir), policy, 0.0, 0.0, 0.0, 30L + dir, rampGate = RampGate.WORLD,
                )
                plan.panels.size
            }
            assertEquals(1, counts.distinct().size, "[$pName] 4 orientations must yield identical panel count: $counts")
        }
    }

    @Test
    fun narrowFloatingStairsArchBridgeHalfBlockAlternatingAndWallHuggingStairsStayContinuous() {
        // 魔鬼场景 D：1 格宽 & 2 格宽极窄悬空 1×1 阶梯
        for (width in listOf(1, 2)) {
            val narrowBoxes = buildList {
                for (x in -4..8) for (z in -4..5) add(box(x, -1, z, x + 1, 0, z + 1))
                for (step in 0 until 5) {
                    for (z in 0 until width) add(box(step, step, z, step + 1, step + 1, z + 1))
                }
            }
            for ((pName, policy) in policies) {
                for (dir in 0..3) {
                    val oriented = orient(narrowBoxes, dir)
                    val plan = TrackedTerrainMeshPlanner.build(oriented, policy, 0.0, 0.0, 0.0, 40L + width, rampGate = RampGate.WORLD)
                    for (step in 0 until 5) {
                        val (px, pz) = transformPoint(step - 0.5, 0.5, dir)
                        assertTrue(rampHeightsAt(plan, px, pz).any { it in (step + 0.05)..(step + 0.99) },
                            "[NARROW-w$width|$pName|${dirName(dir)}] missing step=$step")
                        assertTrue(!hasExposedVerticalWall(plan, dir, step.toDouble(), step + 0.5, 0.5),
                            "[NARROW-w$width|$pName|${dirName(dir)}] residual wall at step=$step")
                    }
                    assertMeshIntegrity("[NARROW-w$width|$pName|${dirName(dir)}]", oriented, plan, policy)
                }
            }
        }

        // 魔鬼场景 E：对称悬空拱桥（y=0->1->2->3->2->1->0，桥下草地全通）
        val archBridge = buildList {
            for (x in -4..12) for (z in -4..5) add(box(x, -1, z, x + 1, 0, z + 1))
            val heights = listOf(1, 2, 3, 3, 2, 1) // x = 0..5
            for ((i, h) in heights.withIndex()) {
                for (z in 0..2) add(box(i, h - 1, z, i + 1, h, z + 1))
            }
        }
        for ((pName, policy) in policies) {
            for (dir in 0..3) {
                val oriented = orient(archBridge, dir)
                val plan = TrackedTerrainMeshPlanner.build(oriented, policy, 0.0, 0.0, 0.0, 50L, rampGate = RampGate.WORLD)
                // 上坡 0->1, 1->2, 2->3
                for (step in 0 until 3) {
                    val (px, pz) = transformPoint(step - 0.5, 1.5, dir)
                    assertTrue(rampHeightsAt(plan, px, pz).any { it in (step + 0.05)..(step + 0.99) },
                        "[ARCH-BRIDGE-UP|$pName|${dirName(dir)}] missing step=$step")
                }
                // 下坡（反向爬升）0->1(x=6.5), 1->2(x=5.5), 2->3(x=4.5)
                for (step in 0 until 3) {
                    val (px, pz) = transformPoint(6.5 - step, 1.5, dir)
                    assertTrue(rampHeightsAt(plan, px, pz).any { it in (step + 0.05)..(step + 0.99) },
                        "[ARCH-BRIDGE-DOWN|$pName|${dirName(dir)}] missing step=$step")
                }
                // 桥洞底部（x=1.5..4.5, y=0..1.9）严禁钻缝穿模斜坡
                for (underX in listOf(1.5, 2.5, 3.5, 4.5)) {
                    val (ux, uz) = transformPoint(underX, 1.5, dir)
                    assertTrue(rampHeightsAt(plan, ux, uz).none { it in 0.05..1.95 },
                        "[ARCH-BRIDGE|$pName|${dirName(dir)}] illegal under-arch ramp at x=$underX")
                }
                assertMeshIntegrity("[ARCH-BRIDGE|$pName|${dirName(dir)}]", oriented, plan, policy)
            }
        }

        // 魔鬼场景 C：半砖与全方块交替搭设的 0.5 m 级差悬空超缓坡（y=0->0.5->1.0->1.5->2.0->2.5->3.0）
        val mixedSlabBlock = buildList {
            for (x in -4..10) for (z in -3..4) add(box(x, -1, z, x + 1, 0, z + 1))
            for (z in 0..2) {
                add(boxD(0.0, 0.0, z.toDouble(), 1.0, 0.5, z + 1.0))
                add(boxD(1.0, 0.0, z.toDouble(), 2.0, 1.0, z + 1.0))
                add(boxD(2.0, 1.0, z.toDouble(), 3.0, 1.5, z + 1.0))
                add(boxD(3.0, 1.0, z.toDouble(), 4.0, 2.0, z + 1.0))
                add(boxD(4.0, 2.0, z.toDouble(), 5.0, 2.5, z + 1.0))
                add(boxD(5.0, 2.0, z.toDouble(), 6.0, 3.0, z + 1.0))
            }
        }
        for ((pName, policy) in policies) {
            for (dir in 0..3) {
                val oriented = orient(mixedSlabBlock, dir)
                val plan = TrackedTerrainMeshPlanner.build(oriented, policy, 0.0, 0.0, 0.0, 60L, rampGate = RampGate.WORLD)
                for (step in 0 until 6) {
                    val (px, pz) = transformPoint(step - 0.5, 1.5, dir)
                    val expected = step * 0.5 + 0.25
                    val hits = rampHeightsAt(plan, px, pz)
                    assertTrue(hits.any { abs(it - expected) < 1e-3 },
                        "[MIXED-SLAB-BLOCK|$pName|${dirName(dir)}] step=$step expected=$expected hits=$hits")
                }
                assertMeshIntegrity("[MIXED-SLAB-BLOCK|$pName|${dirName(dir)}]", oriented, plan, policy)
            }
        }

        // 魔鬼场景 F：紧贴城墙一侧搭设的连续悬空 1×1 阶梯
        // 1) 8 格不可攀高城墙：所有车道（含贴墙内侧 lat=0.5）严格沿楼梯单坡攀升、零红墙；
        // 2) 5 格矮城墙（到第 3 级起进入履带 2 m 爬坡范围）：双坡平滑交汇、零断层、零红墙、全锚定。
        for (wallHeight in listOf(8, 5)) {
            val wallHugging = buildList {
                for (x in -4..9) for (z in -4..5) add(box(x, -1, z, x + 1, 0, z + 1))
                for (x in -2..7) add(box(x, 0, -1, x + 1, wallHeight, 0))
                for (step in 0 until 5) {
                    for (z in 0..2) add(box(step, step, z, step + 1, step + 1, z + 1))
                }
            }
            for ((pName, policy) in policies) {
                for (dir in 0..3) {
                    val oriented = orient(wallHugging, dir)
                    val plan = TrackedTerrainMeshPlanner.build(oriented, policy, 0.0, 0.0, 0.0, 70L + wallHeight, rampGate = RampGate.WORLD)
                    for (step in 0 until 5) {
                        for (lat in listOf(0.5, 1.5, 2.5)) {
                            val (px, pz) = transformPoint(step - 0.5, lat, dir)
                            val hits = rampHeightsAt(plan, px, pz)
                            val upper = if (wallHeight == 5 && lat < 1.0 && wallHeight - step <= policy.maxClimbM + 1.0) {
                                step + policy.maxClimbM + 0.01
                            } else {
                                step + 0.99
                            }
                            assertTrue(hits.any { it in (step + 0.05)..upper },
                                "[WALL-HUG-h$wallHeight|$pName|${dirName(dir)}] missing step=$step lat=$lat hits=$hits")
                            assertTrue(!hasExposedVerticalWall(plan, dir, step.toDouble(), step + 0.5, lat),
                                "[WALL-HUG-h$wallHeight|$pName|${dirName(dir)}] residual wall at step=$step lat=$lat")
                        }
                    }
                    assertMeshIntegrity("[WALL-HUG-h$wallHeight|$pName|${dirName(dir)}]", oriented, plan, policy)
                }
            }
        }

        // 魔鬼场景 B：斜向二维同时升高悬空锯齿台地（x+z 每增 1 升 1 格，底部悬空！）
        val floatingDiagonal = buildList {
            for (x in -3..8) for (z in -3..8) add(box(x, -1, z, x + 1, 0, z + 1))
            for (x in 0..3) for (z in 0..3) {
                val h = x + z + 1
                add(box(x, h - 1, z, x + 1, h, z + 1))
            }
        }
        for ((pName, policy) in policies) {
            val plan = TrackedTerrainMeshPlanner.build(floatingDiagonal, policy, 0.0, 0.0, 0.0, 80L, rampGate = RampGate.WORLD)
            for (x in 0..2) for (z in 0..2) {
                val baseH = (x + z + 1).toDouble()
                val hits = rampHeightsAt(plan, x + 0.5, z + 0.5)
                assertTrue(hits.any { it > baseH + 0.05 && it < baseH + 2.0 },
                    "[FLOAT-DIAG|$pName] missing diagonal ramp at ($x,$z) baseH=$baseH hits=$hits")
            }
            assertMeshIntegrity("[FLOAT-DIAG|$pName]", floatingDiagonal, plan, policy)
        }
    }
}
