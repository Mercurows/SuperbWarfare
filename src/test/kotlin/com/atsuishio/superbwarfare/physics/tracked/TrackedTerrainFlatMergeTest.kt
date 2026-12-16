package com.atsuishio.superbwarfare.physics.tracked

import cn.solarmoon.spark_core.physics.NativePhysicsLoader
import com.jme3.bullet.PhysicsSpace
import com.jme3.bullet.collision.shapes.BoxCollisionShape
import com.jme3.bullet.collision.shapes.CylinderCollisionShape
import com.jme3.bullet.collision.shapes.MeshCollisionShape
import com.jme3.bullet.collision.shapes.infos.IndexedMesh
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Vector3f
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

/**
 * P1 平坦地形 4×4 m 世界瓦片内精确矩形合并回归套件（对应方案 5.6 全部 9 项回归场景）：
 * 1. 大平面纯大三角形内部中心承载；
 * 2. 大三角形外边缘与对角线承载；
 * 3. 斜向跨 4×4 m 瓦片滑动无异常跳变；
 * 4. 合并平地进入斜坡（坡脚留细分、零 T-junction、平滑过渡）；
 * 5. 连续对角线坡保留原细分；
 * 6. L 型内角保留原细分；
 * 7. 负坐标向下取整对齐 4×4 m 瓦片边界；
 * 8. 地形编辑后仅局部瓦片失效，未邻接平地瓦片签名不变；
 * 9. 不同爬坡策略隔离与按开关精准回退。
 */
class TrackedTerrainFlatMergeTest {

    companion object {
        init {
            NativePhysicsLoader.load()
        }
    }

    private val flatPolicy = CompiledTerrain(false, 1.0, 1.0, 12, 6, 8)
    private val rampPolicy = CompiledTerrain(true, 1.0, 2.0, 12, 6, 8, runPerRise = 1.0, maxGrade = 2.0)

    private fun box(x0: Int, y0: Int, z0: Int, x1: Int, y1: Int, z1: Int) =
        TerrainBox(x0.toDouble(), y0.toDouble(), z0.toDouble(), x1.toDouble(), y1.toDouble(), z1.toDouble())

    private fun flatBoxes(minX: Int, maxX: Int, minZ: Int, maxZ: Int, topY: Int = 0): List<TerrainBox> {
        val out = ArrayList<TerrainBox>((maxX - minX) * (maxZ - minZ))
        for (x in minX until maxX) {
            for (z in minZ until maxZ) {
                out += box(x, topY - 1, z, x + 1, topY, z + 1)
            }
        }
        return out
    }

    private fun buildMeshShape(plan: TerrainMeshPlan): MeshCollisionShape {
        val pts = Array(plan.vertices.size / 3) { i ->
            Vector3f(plan.vertices[i * 3], plan.vertices[i * 3 + 1], plan.vertices[i * 3 + 2])
        }
        return MeshCollisionShape(true, IndexedMesh(pts, plan.indices)).apply {
            margin = TrackedTerrainMeshProxyRuntime.MESH_MARGIN
        }
    }

    @Test
    fun fullFlatTilesCompress93Point75PercentAndSupportFallbackSwitch() {
        val boxes = flatBoxes(-12, 12, -12, 12, topY = 0)
        val region = TerrainBox(-12.0, -1.0, -12.0, 12.0, 6.0, 12.0)

        TrackedTerrainMeshPlanner.mergeFlatTilesOverride = false
        val unmerged = try {
            TrackedTerrainMeshPlanner.build(boxes, flatPolicy, -12.0, -1.0, -12.0, 1L, region = region)
        } finally {
            TrackedTerrainMeshPlanner.mergeFlatTilesOverride = null
        }

        val merged = TrackedTerrainMeshPlanner.build(boxes, flatPolicy, -12.0, -1.0, -12.0, 1L, region = region)

        // 24×24 = 36 个 4×4 m 完整平地瓦片：顶面从 1152 三角形压至 72 三角形（单瓦片 32 → 2）
        val unmergedTopTiles = unmerged.tiles.filterKeys { it.y == 0 }
        val mergedTopTiles = merged.tiles.filterKeys { it.y == 0 }
        assertEquals(36, unmergedTopTiles.size)
        assertEquals(36, mergedTopTiles.size)
        assertEquals(1152, unmergedTopTiles.values.sumOf { it.triangleCount })
        assertEquals(72, mergedTopTiles.values.sumOf { it.triangleCount })
        for (tile in mergedTopTiles.values) {
            assertEquals(2, tile.triangleCount, "瓦片 ${tile.key} 应精确合并为 2 个三角形")
        }
    }

    @Test
    fun largeTriangleInteriorCenterEdgeAndDiagonalCrossTileSupportAreStableInBullet() {
        val boxes = flatBoxes(-8, 8, -8, 8, topY = 0)
        val region = TerrainBox(-8.0, -1.0, -8.0, 8.0, 6.0, 8.0)
        val plan = TrackedTerrainMeshPlanner.build(boxes, flatPolicy, -8.0, -1.0, -8.0, 2L, region = region)
        // 验证核心 4×4 瓦片确实为 2 个大三角形
        assertEquals(2, plan.tiles.getValue(TrackedTerrainTiles.Key(0, 0, 0)).triangleCount)
        assertEquals(2, plan.tiles.getValue(TrackedTerrainTiles.Key(1, 0, 1)).triangleCount)

        val tileByBody = HashMap<Long, TrackedTerrainTiles.Tile>()
        val surface = checkNotNull(plan.surface)
        var adjustHits = 0
        val space = object : com.jme3.bullet.MultiBodySpace(
            Vector3f(-64f, -32f, -64f),
            Vector3f(64f, 32f, 64f),
            PhysicsSpace.BroadphaseType.DBVT,
        ) {
            override fun onContactConceived(
                pointId: Long,
                manifoldId: Long,
                a: com.jme3.bullet.collision.PhysicsCollisionObject,
                b: com.jme3.bullet.collision.PhysicsCollisionObject,
            ): Boolean {
                adjust(pointId, a, b)
                return true
            }

            override fun onContactProcessed(
                a: com.jme3.bullet.collision.PhysicsCollisionObject,
                b: com.jme3.bullet.collision.PhysicsCollisionObject,
                pointId: Long,
            ) {
                adjust(pointId, a, b)
            }

            private fun adjust(
                pointId: Long,
                a: com.jme3.bullet.collision.PhysicsCollisionObject,
                b: com.jme3.bullet.collision.PhysicsCollisionObject,
            ) {
                val terrainIsB = b.isStatic
                val terrainBody = if (terrainIsB) b else a
                val tile = tileByBody[terrainBody.nativeId()] ?: return
                val triIdx = if (terrainIsB) {
                    com.jme3.bullet.collision.ManifoldPoints.getIndex1(pointId)
                } else {
                    com.jme3.bullet.collision.ManifoldPoints.getIndex0(pointId)
                }
                if (triIdx in 0 until tile.triangleCount) {
                    val base = triIdx * 3
                    val normal = Vector3f(tile.normals[base], tile.normals[base + 1], tile.normals[base + 2])
                    TrackedLocalTerrainController.adjustInternalEdgeContact(normal, surface, pointId, terrainIsB)
                    adjustHits++
                }
            }
        }
        try {
            space.setGravity(Vector3f(0f, -9.81f, 0f))
            // 按生产路径安装逐 4×4 瓦片刚体（包含真实跨瓦片接缝与内部边法向修正）
            for (tile in plan.tiles.values) {
                val body = TrackedTerrainMeshProxyRuntime.createTileBody(tile)
                body.friction = 0.8f
                tileByBody[body.nativeId()] = tile
                space.addCollisionObject(body)
            }

            fun configureDynamic(body: PhysicsRigidBody) {
                body.collisionGroup = cn.solarmoon.spark_core.physics.body.CollisionGroups.CHASSIS
                body.setCollideWithGroups(TrackedTerrainCollision.TERRAIN_MESH)
            }

            // 1. 小方块完全落入单个 4×4 大三角形纯内部（远离外边与对角线）
            val smallCenterBox = PhysicsRigidBody(BoxCollisionShape(0.2f, 0.2f, 0.2f).apply { margin = 0.001f }, 200f).apply {
                configureDynamic(this)
                setPhysicsLocation(Vector3f(1.2f, 0.8f, 2.8f))
                friction = 0.8f
            }
            // 2. 负重轮圆柱精确落在大三角形对角线 (x=z) 与外边缘 (x=4.0) 上
            val wheelOnDiagonal = PhysicsRigidBody(
                CylinderCollisionShape(Vector3f(0.2f, 0.35f, 0.35f), PhysicsSpace.AXIS_X).apply { margin = 0.001f },
                900f,
            ).apply {
                configureDynamic(this)
                setPhysicsLocation(Vector3f(2.0f, 0.9f, 2.0f))
                friction = 0.8f
            }
            val wheelOnEdge = PhysicsRigidBody(
                CylinderCollisionShape(Vector3f(0.2f, 0.35f, 0.35f), PhysicsSpace.AXIS_X).apply { margin = 0.001f },
                900f,
            ).apply {
                configureDynamic(this)
                setPhysicsLocation(Vector3f(4.0f, 0.9f, 2.0f))
                friction = 0.8f
            }
            // 3. 斜向（37°）跨越多个 4×4 瓦片边界的滑块（避开测试铁轮所在区域，纯粹验证多瓦片无缝滑行）
            val diagonalSlider = PhysicsRigidBody(BoxCollisionShape(0.6f, 0.15f, 0.9f).apply { margin = 0.001f }, 1000f).apply {
                configureDynamic(this)
                setPhysicsLocation(Vector3f(-6.5f, 0.155f, -6.5f))
                friction = 0.02f
                setSleepingThresholds(0f, 0f)
                setLinearVelocity(Vector3f(4.8f, 0f, 2.4f))
            }

            space.addCollisionObject(smallCenterBox)
            space.addCollisionObject(wheelOnDiagonal)
            space.addCollisionObject(wheelOnEdge)
            space.addCollisionObject(diagonalSlider)

            val flags = com.jme3.bullet.StepFlag.contactConceived or com.jme3.bullet.StepFlag.contactProcessed
            var maxSliderBounceY = 0.0f
            var minSliderY = Float.POSITIVE_INFINITY
            var minStep = -1
            repeat(120) { s ->
                cn.solarmoon.spark_core.physics.articulation.MultiBodySteps.stepLevel(space, flags)
                val pos = diagonalSlider.getPhysicsLocation(null)
                if (pos.y > maxSliderBounceY) maxSliderBounceY = pos.y
                if (pos.y < minSliderY) {
                    minSliderY = pos.y
                    minStep = s
                }
            }
            println("[DIAG-SLIDER] minY=$minSliderY at step=$minStep maxY=$maxSliderBounceY adjustHits=$adjustHits end=${diagonalSlider.getPhysicsLocation(null)}")
            assertEquals(0.2f, smallCenterBox.getPhysicsLocation(null).y, 0.02f, "大三角形纯中心必须稳定支撑小方块")
            assertTrue(abs(smallCenterBox.getLinearVelocity(null).y) < 0.05f, "小方块不得穿透或弹跳")
            assertEquals(0.35f, wheelOnDiagonal.getPhysicsLocation(null).y, 0.025f, "大三角形对角线承载必须稳定")
            assertEquals(0.35f, wheelOnEdge.getPhysicsLocation(null).y, 0.025f, "4×4 瓦片共享边承载必须稳定")
            assertTrue(minSliderY > 0.10f && maxSliderBounceY < 0.20f,
                "斜向跨多瓦片滑行不得穿透或弹跳: min=$minSliderY max=$maxSliderBounceY")
            val endPos = diagonalSlider.getPhysicsLocation(null)
            assertTrue(endPos.x > 0.0f && endPos.z > -3.0f, "斜向滑块应成功跨越多个 4×4 瓦片到达正坐标区: $endPos")
        } finally {
            space.destroy()
        }
    }

    @Test
    fun flatToRampDiagonalStairsAndLCornerPreserveLocalSubdivisionWhileMergingFarFlat() {
        // 1. 平面进入斜坡（z >= 4 抬高 1 格）
        val rampBoxes = ArrayList<TerrainBox>()
        for (x in -8 until 8) {
            for (z in -8 until 8) {
                val topY = if (z >= 4) 1 else 0
                rampBoxes += box(x, -1, z, x + 1, topY, z + 1)
            }
        }
        val rampPlan = TrackedTerrainMeshPlanner.build(
            rampBoxes, rampPolicy, -8.0, -1.0, -8.0, 3L,
            region = TerrainBox(-8.0, -1.0, -8.0, 8.0, 6.0, 8.0),
            rampGate = RampGate.WORLD,
        )
        // 远端纯平瓦片 tz=-2 (z∈[-8,-4)) 合并为 2 三角形
        assertEquals(2, rampPlan.tiles.getValue(TrackedTerrainTiles.Key(0, 0, -2)).triangleCount)
        // 坡面瓦片 tz=0 (z∈[0,4)) 包含斜坡，必须有斜坡三角形且高度连续
        assertTrue(rampPlan.rampTriangles.any { it })
        val surface = checkNotNull(rampPlan.surface)
        for (z in listOf(-6.5f, -2.5f, 2.5f, 3.5f, 5.5f)) {
            val hit = surface.ray(Vector3f(1.5f, 4f, z), Vector3f(1.5f, -1f, z))
            assertTrue(hit != null, "平面进坡全路径射线必须命中 z=$z")
        }

        // 2. L 型内角：x >= 4 || z >= 4 抬高 1 格
        val lBoxes = ArrayList<TerrainBox>()
        for (x in -8 until 8) {
            for (z in -8 until 8) {
                val topY = if (x >= 4 || z >= 4) 1 else 0
                lBoxes += box(x, -1, z, x + 1, topY, z + 1)
            }
        }
        val lPlan = TrackedTerrainMeshPlanner.build(
            lBoxes, rampPolicy, -8.0, -1.0, -8.0, 4L,
            region = TerrainBox(-8.0, -1.0, -8.0, 8.0, 6.0, 8.0),
            rampGate = RampGate.WORLD,
        )
        // 远离 L 角的纯平瓦片 (-2, 0, -2) 合并为 2 三角形，L 角所在瓦片 (0, 0, 0) 保留细粒度结构与坡面
        assertEquals(2, lPlan.tiles.getValue(TrackedTerrainTiles.Key(-2, 0, -2)).triangleCount)
        assertTrue(lPlan.tiles.getValue(TrackedTerrainTiles.Key(0, 0, 0)).triangleCount > 2)

        // 3. 连续对角线坡：保留对角线坡连续性且全顶点锚定合法方块边线
        val diagBoxes = ArrayList<TerrainBox>()
        for (x in -4..8) {
            for (z in -4..8) {
                val top = Math.floorDiv(x + z, 2).coerceIn(0, 4)
                diagBoxes += box(x, -1, z, x + 1, top, z + 1)
            }
        }
        val diagPlan = TrackedTerrainMeshPlanner.build(
            diagBoxes,
            rampPolicy.forVehicle(VehicleRampSettings(2.0, 0.5, 3.0, 2.0), tracked = true),
            -4.0, -1.0, -4.0, 5L,
            rampGate = RampGate.WORLD,
        )
        assertTrue(diagPlan.rampTriangles.any { it })
        val diagSurface = checkNotNull(diagPlan.surface)
        for (k in 2..12) {
            val t = k * 0.25f
            val frac = diagSurface.ray(Vector3f(t, 6f, t), Vector3f(t, -1f, t))
            assertTrue(frac != null, "连续对角线坡射线必须命中 t=$t")
            assertEquals(t, 6f - 7f * frac!!, 0.05f, "连续对角线坡高度必须一致 t=$t")
        }
    }

    @Test
    fun negativeCoordinatesMovingWindowLocalEditAndPolicyIsolation() {
        // 1. 负坐标 4×4 瓦片对齐与移动窗口完全复用
        val negA = TrackedTerrainMeshPlanner.build(
            flatBoxes(-20, -4, -20, -4, topY = 0),
            flatPolicy, -20.0, -1.0, -20.0, 10L,
            region = TerrainBox(-20.0, -1.0, -20.0, -4.0, 4.0, -4.0),
        )
        val negB = TrackedTerrainMeshPlanner.build(
            flatBoxes(-18, -2, -18, -2, topY = 0),
            flatPolicy, -18.0, -1.0, -18.0, 11L,
            region = TerrainBox(-18.0, -1.0, -18.0, -2.0, 4.0, -2.0),
        )
        val sharedKey = TrackedTerrainTiles.Key(-3, 0, -3) // x∈[-12,-8), z∈[-12,-8)
        assertEquals(2, negA.tiles.getValue(sharedKey).triangleCount)
        assertEquals(2, negB.tiles.getValue(sharedKey).triangleCount)
        assertTrue(negA.tiles.getValue(sharedKey).sameGeometry(negB.tiles.getValue(sharedKey)),
            "负坐标移动窗口内未变平地瓦片必须逐顶点完全一致")

        // 2. 局部地形编辑：在 (1, 1) 放置半砖，仅影响瓦片 (0,0,0)，远端 (-2,0,-2) / (1,0,1) 不变
        val baseBoxes = flatBoxes(-8, 8, -8, 8, topY = 0)
        val editedBoxes = baseBoxes + TerrainBox(1.0, 0.0, 1.0, 2.0, 0.5, 2.0)
        val region = TerrainBox(-8.0, -1.0, -8.0, 8.0, 6.0, 8.0)
        val beforeEdit = TrackedTerrainMeshPlanner.build(baseBoxes, flatPolicy, -8.0, -1.0, -8.0, 12L, region = region)
        val afterEdit = TrackedTerrainMeshPlanner.build(editedBoxes, flatPolicy, -8.0, -1.0, -8.0, 13L, region = region)
        assertFalse(
            beforeEdit.tiles.getValue(TrackedTerrainTiles.Key(0, 0, 0))
                .sameGeometry(afterEdit.tiles.getValue(TrackedTerrainTiles.Key(0, 0, 0))),
            "含编辑半砖的瓦片必须局部失效并细分",
        )
        assertTrue(afterEdit.tiles.getValue(TrackedTerrainTiles.Key(0, 0, 0)).triangleCount > 2)
        assertTrue(
            beforeEdit.tiles.getValue(TrackedTerrainTiles.Key(-2, 0, -2))
                .sameGeometry(afterEdit.tiles.getValue(TrackedTerrainTiles.Key(-2, 0, -2))),
            "未受编辑影响的平地瓦片必须保持完全一致",
        )
        assertEquals(2, afterEdit.tiles.getValue(TrackedTerrainTiles.Key(-2, 0, -2)).triangleCount)

        // 3. 不同爬坡策略隔离：台阶瓦片按策略产生不同几何，纯平远端瓦片保持完全一致以便共享
        val stepBoxes = ArrayList<TerrainBox>()
        for (x in -8 until 8) {
            for (z in -8 until 8) {
                stepBoxes += box(x, -1, z, x + 1, if (x >= 4) 1 else 0, z + 1)
            }
        }
        val trackedPolicy = CompiledTerrain(true, 1.0, 2.0, 12, 6, 8, runPerRise = 0.90, maxGrade = 2.0)
        val wheeledPolicy = CompiledTerrain(true, 1.0, 2.0, 12, 6, 8, runPerRise = 1.50, maxGrade = 2.0)
        val planTracked = TrackedTerrainMeshPlanner.build(stepBoxes, trackedPolicy, -8.0, -1.0, -8.0, 14L, region = region, rampGate = RampGate.WORLD)
        val planWheeled = TrackedTerrainMeshPlanner.build(stepBoxes, wheeledPolicy, -8.0, -1.0, -8.0, 15L, region = region, rampGate = RampGate.WORLD)
        assertFalse(
            planTracked.tiles.getValue(TrackedTerrainTiles.Key(0, 0, 0))
                .sameGeometry(planWheeled.tiles.getValue(TrackedTerrainTiles.Key(0, 0, 0))),
            "不同坡比策略在斜坡瓦片必须保持隔离",
        )
        assertTrue(
            planTracked.tiles.getValue(TrackedTerrainTiles.Key(-2, 0, -2))
                .sameGeometry(planWheeled.tiles.getValue(TrackedTerrainTiles.Key(-2, 0, -2))),
            "不同策略在无坡纯平瓦片应输出一致几何以共享瓦片池",
        )
    }

    @Test
    fun tracked99AOnMergedFlatTilesMatchesUnmergedSpeedWithHalfWheelContacts() {
        val harness = com.atsuishio.superbwarfare.physics.tracked.belt.AnimatedBeltNativePhysicsTest()
        val spec = harness.compile99A()
        val rigData = harness.loadUpstreamTrackedRig("ztz_99a", spec)
        val boxes = flatBoxes(-10, 11, -10, 50, topY = 0)
        val region = TerrainBox(-10.0, -1.0, -10.0, 11.0, 6.0, 50.0)
        var unmergedEndZ = 0.0; var unmergedAvgPts = 0.0
        var mergedEndZ = 0.0; var mergedAvgPts = 0.0
        for (merge in listOf(false, true)) {
            TrackedTerrainMeshPlanner.mergeFlatTilesOverride = merge
            val plan = try {
                TrackedTerrainMeshPlanner.build(boxes, spec.terrain, -10.0, -1.0, -10.0, 777L, region = region, rampGate = RampGate.WORLD)
            } finally {
                TrackedTerrainMeshPlanner.mergeFlatTilesOverride = null
            }
            com.atsuishio.superbwarfare.physics.tracked.belt.AnimatedBeltNativePhysicsTest.Rig(
                spec, emptyList(), terrainPlan = plan, gun = rigData.gun, hullParts = rigData.hullParts,
            ).use { rig ->
                repeat(30) { rig.step() }
                rig.driveSpeedMps = 15.6
                rig.steadyDriveSpeedMps = 15.6
                rig.assistPathTraction = true
                var wheelContacts = 0L
                for (step in 1..150) {
                    rig.step()
                    for (mId in rig.space.listManifoldIds()) {
                        val bA = com.jme3.bullet.collision.PersistentManifolds.getBodyAId(mId)
                        val bB = com.jme3.bullet.collision.PersistentManifolds.getBodyBId(mId)
                        if (rig.colliderToSide[bA] != null || rig.colliderToSide[bB] != null) {
                            wheelContacts += com.jme3.bullet.collision.PersistentManifolds.listPointIds(mId).size
                        }
                    }
                }
                val base = rig.query.point(
                    cn.solarmoon.spark_core.physics.articulation.MultiBodyQueries.Point(
                        -1, cn.solarmoon.spark_core.physics.articulation.Vector3d.ZERO,
                    ),
                )
                if (merge) {
                    mergedEndZ = base.position().z()
                    mergedAvgPts = wheelContacts / 150.0
                } else {
                    unmergedEndZ = base.position().z()
                    unmergedAvgPts = wheelContacts / 150.0
                }
            }
        }
        assertEquals(unmergedEndZ, mergedEndZ, 0.25, "99A 平地推进位移在合并前后必须一致")
        assertTrue(mergedAvgPts <= unmergedAvgPts * 0.60, "合并后轮地接触点应显著降低: merged=$mergedAvgPts unmerged=$unmergedAvgPts")
    }
}
