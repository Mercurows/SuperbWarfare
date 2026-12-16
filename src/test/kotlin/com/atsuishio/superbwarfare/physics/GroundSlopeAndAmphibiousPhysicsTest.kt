package com.atsuishio.superbwarfare.physics

import cn.solarmoon.spark_core.physics.NativePhysicsLoader
import cn.solarmoon.spark_core.physics.terrain.ExactTerrainBox
import cn.solarmoon.spark_core.physics.articulation.MultiBodyAttachment
import cn.solarmoon.spark_core.physics.articulation.MultiBodyDefinition
import cn.solarmoon.spark_core.physics.articulation.MultiBodyInitialState
import cn.solarmoon.spark_core.physics.articulation.MultiBodyQueries
import cn.solarmoon.spark_core.physics.articulation.MultiBodySteps
import cn.solarmoon.spark_core.physics.articulation.Rotation3d
import cn.solarmoon.spark_core.physics.articulation.Vector3d
import com.atsuishio.superbwarfare.data.vehicle.DefaultVehicleData
import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineType
import com.atsuishio.superbwarfare.data.vehicle.subdata.OBBInfo
import com.atsuishio.superbwarfare.data.vehicle.subdata.TurretInfo
import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelRole
import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelSide
import com.atsuishio.superbwarfare.entity.vehicle.model.VehicleSkeleton
import com.atsuishio.superbwarfare.physics.tracked.CompiledTerrain
import com.atsuishio.superbwarfare.physics.tracked.RampGate
import com.atsuishio.superbwarfare.physics.tracked.ServoGains
import com.atsuishio.superbwarfare.physics.tracked.TerrainBox
import com.atsuishio.superbwarfare.physics.tracked.TerrainEnvelope
import com.atsuishio.superbwarfare.physics.tracked.TrackedContactDrive
import com.atsuishio.superbwarfare.physics.tracked.TrackedContactKernel
import com.atsuishio.superbwarfare.physics.tracked.TrackedDriveController
import com.atsuishio.superbwarfare.physics.tracked.TrackedLocalTerrainController
import com.atsuishio.superbwarfare.physics.tracked.TrackedMassProperties
import com.atsuishio.superbwarfare.physics.tracked.TrackedSide
import com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainMeshPlanner
import com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainMeshProxyRuntime
import com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainSampler
import com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainTiles
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleRuntime
import com.atsuishio.superbwarfare.physics.tracked.belt.AnimatedBeltNativePhysicsTest
import com.atsuishio.superbwarfare.physics.tracked.linkMaterial
import com.atsuishio.superbwarfare.physics.tracked.toArticulation
import com.atsuishio.superbwarfare.physics.tracked.toMinecraft
import com.atsuishio.superbwarfare.physics.water.AmphibiousWaterController
import com.atsuishio.superbwarfare.physics.water.AmphibiousWaterInput
import com.atsuishio.superbwarfare.physics.water.AmphibiousWaterSpec
import com.atsuishio.superbwarfare.physics.water.AmphibiousWaterSpecResolver
import com.atsuishio.superbwarfare.physics.wheeled.SteeringGeometry
import com.atsuishio.superbwarfare.physics.wheeled.WheelPlanPoint
import com.atsuishio.superbwarfare.physics.wheeled.WheeledTerrain
import com.atsuishio.superbwarfare.physics.wheeled.WheeledTreeRuntime
import com.atsuishio.superbwarfare.physics.wheeled.computeActiveWheeledDriveRow
import com.atsuishio.superbwarfare.physics.wheeled.staticWheelLoads
import com.atsuishio.superbwarfare.tools.OBB
import com.google.gson.JsonParser
import com.jme3.bullet.MultiBodySpace
import com.jme3.bullet.PhysicsSpace
import com.jme3.bullet.SolverMode
import com.jme3.bullet.StepFlag
import com.jme3.bullet.collision.ManifoldPoints
import com.jme3.bullet.collision.PersistentManifolds
import com.jme3.bullet.collision.PhysicsCollisionObject
import com.jme3.bullet.collision.shapes.MeshCollisionShape
import com.jme3.bullet.collision.shapes.infos.IndexedMesh
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Vector3f
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 覆盖 2026-12-14 实机反馈的 5 项地面与两栖物理回归：
 * 1. 轮式漏建坡（土径/覆雪/泥巴非整格台阶、同格局部畅通短引道、窗口提前换窗、2 格墙拒建）；
 * 2. 轮式质心标定与非对称悬挂/越顶阻尼平地零干扰；
 * 3. 履带（99A）与轮式（LAV-25）60 Hz 冲坡进坡掉速收敛、飞坡高度受控与离坡无暴走；
 * 4. 数据驱动两栖规格解析（精确匹配 `EngineInfo.Buoyancy > 0`）；
 * 5. 两栖履带（BMP-2）与两栖轮式（LAV-25）60 Hz 浮水吃水、水上前进/倒车/转向、残骸下沉与无缝爬岸。
 */
class GroundSlopeAndAmphibiousPhysicsTest {
    companion object {
        init {
            System.setProperty("spark.physics.articulation.level", "true")
            NativePhysicsLoader.load()
        }
    }

    private val harness = AnimatedBeltNativePhysicsTest()
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val vehiclesDir = File("src/main/resources/data/superbwarfare/sbw/vehicles")

    private fun vehicleJsonObject(fileName: String) =
        json.parseToJsonElement(File(vehiclesDir, fileName).readText()).jsonObject

    private fun vehiclePhysics(fileName: String): VehiclePhysicsSettings {
        val physics = vehicleJsonObject(fileName).getValue("Physics")
        return json.decodeFromJsonElement(VehiclePhysicsSettings.serializer(), physics)
    }

    @Test
    fun wheeledRampCoversThinSurfacesPartialClearanceAndRejectsTwoBlockWall() {
        val wheeledBase = CompiledTerrain.compile(WheeledTerrain.DEFINITION)
        val wheeledPolicy = wheeledBase.forVehicle(vehiclePhysics("lav_25.json").bulletRamps, tracked = false)
        assertEquals(1.0, wheeledPolicy.maxClimbM, 0.0, "public maxClimbM must remain 1.0")
        assertTrue(wheeledPolicy.maxGrade.isFinite() && wheeledPolicy.maxGrade in 1.5..2.5, "wheeled maxGrade must be finite")

        // 1. Dirt path (0.9375) -> full block (2.0): rise = 1.0625 m
        val dirtPath = buildList {
            for (x in -3..3) for (z in -4..4) {
                add(TerrainBox(x.toDouble(), -1.0, z.toDouble(), x + 1.0, if (z >= 1) 2.0 else 0.9375, z + 1.0))
            }
        }
        val pDirt = TrackedTerrainMeshPlanner.build(dirtPath, wheeledPolicy, -10.0, -1.0, -10.0, 1L, rampGate = RampGate.WORLD)
        assertTrue(pDirt.panels.isNotEmpty() && pDirt.rampTriangles.any { it }, "wheeled dirt-path 1.0625m step must build ramp")

        // 2. Ground (0.0) -> snow-covered full block (1.125): rise = 1.125 m
        val snowStep = buildList {
            for (x in -3..3) for (z in -4..4) {
                add(TerrainBox(x.toDouble(), -1.0, z.toDouble(), x + 1.0, if (z >= 1) 1.0 else 0.0, z + 1.0))
                if (z >= 1) add(TerrainBox(x.toDouble(), 1.0, z.toDouble(), x + 1.0, 1.125, z + 1.0))
            }
        }
        val pSnow = TrackedTerrainMeshPlanner.build(snowStep, wheeledPolicy, -10.0, -1.0, -10.0, 2L, rampGate = RampGate.WORLD)
        assertTrue(pSnow.panels.isNotEmpty() && pSnow.rampTriangles.any { it }, "wheeled snow-topped 1.125m step must build ramp")

        // 3. Mud/soul sand (0.875) -> full block (2.0): rise = 1.125 m
        val mudStep = buildList {
            for (x in -3..3) for (z in -4..4) {
                add(TerrainBox(x.toDouble(), -1.0, z.toDouble(), x + 1.0, if (z >= 1) 2.0 else 0.875, z + 1.0))
            }
        }
        val pMud = TrackedTerrainMeshPlanner.build(mudStep, wheeledPolicy, -10.0, -1.0, -10.0, 3L, rampGate = RampGate.WORLD)
        assertTrue(pMud.panels.isNotEmpty() && pMud.rampTriangles.any { it }, "wheeled mud/soul-sand 1.125m step must build ramp")

        // 4. 0.75 m clear approach in front of 1-block step (narrow obstacle occupies z=0.0..0.25 of the same cell)
        val partialApproach = buildList {
            for (x in -3..3) for (z in -4..4) {
                add(TerrainBox(x.toDouble(), -1.0, z.toDouble(), x + 1.0, if (z >= 1) 1.0 else 0.0, z + 1.0))
            }
            for (x in -3..3) add(TerrainBox(x.toDouble(), 0.5, 0.0, x + 1.0, 1.5, 0.25))
        }
        val pPartial = TrackedTerrainMeshPlanner.build(partialApproach, wheeledPolicy, -10.0, -1.0, -10.0, 4L, rampGate = RampGate.WORLD)
        assertTrue(pPartial.panels.isNotEmpty() && pPartial.rampTriangles.any { it }, "wheeled 0.75m partial clear approach must build ramp")

        // 5. 1.5-block step and 2-block wall MUST still be rejected for wheeled vehicles
        val step15 = buildList {
            for (x in -3..3) for (z in -4..4) {
                add(TerrainBox(x.toDouble(), -1.0, z.toDouble(), x + 1.0, if (z >= 1) 1.5 else 0.0, z + 1.0))
            }
        }
        val p15 = TrackedTerrainMeshPlanner.build(step15, wheeledPolicy, -10.0, -1.0, -10.0, 5L, rampGate = RampGate.WORLD)
        assertEquals(0, p15.panels.size, "wheeled 1.5-block step must stay rejected")

        val wall2 = buildList {
            for (x in -3..3) for (z in -4..4) {
                add(TerrainBox(x.toDouble(), -1.0, z.toDouble(), x + 1.0, if (z >= 1) 2.0 else 0.0, z + 1.0))
            }
        }
        val pWall2 = TrackedTerrainMeshPlanner.build(wall2, wheeledPolicy, -10.0, -1.0, -10.0, 6L, rampGate = RampGate.WORLD)
        assertEquals(0, pWall2.panels.size, "wheeled 2-block wall must stay rejected")

        // 6. Early window recentering triggers before 3m edge (wantsRebuild at 2m margin)
        val windowCenter = Vec3.ZERO
        val shifted = Vec3(0.0, 0.0, 2.4)
        assertTrue(TrackedTerrainSampler.covers(windowCenter, shifted), "window still covers point inside 3m margin")
        assertTrue(TrackedTerrainSampler.wantsRebuild(windowCenter, shifted), "early recenter must fire ahead of 3m cliff")
    }

    @Test
    fun wheeledVehiclesCalibratedLowCenterOfMassAndNeutralStaticCrestControl() {
        val expectedOffsets = mapOf(
            "fh_77bw.json" to -0.95,
            "truck.json" to -0.65,
            "lav_150.json" to -0.40,
            "lav_25.json" to -0.42,
            "lav_ad.json" to -0.42,
            "sodayo_pick_up.json" to -0.20,
            "sodayo_pick_up_hmg.json" to -0.20,
            "sodayo_pick_up_rocket.json" to -0.20,
            "sodayo_pick_up_tow.json" to -0.20,
        )
        for ((file, expectedY) in expectedOffsets) {
            val settings = vehiclePhysics(file)
            assertEquals(expectedY, settings.centerOfMassOffset.y, 1e-6, "$file CenterOfMassOffset.y")
        }
        val truckMass = vehicleJsonObject("truck.json")["Mass"]?.jsonPrimitive?.doubleOrNull
        assertEquals(100.0, truckMass ?: Double.NaN, 1e-6, "truck keeps authored 100t mass")

        // Crest damping must be strictly zero at rest, on flat ground, and during external impulse cooldown
        assertNull(
            GroundDynamicsControl.computeCrestDamping(
                massKg = 16_000.0, gravity = 9.81, baseInertiaX = 35_000.0, rotation = Quaternionf(),
                velWorldX = 0.0, velWorldY = 0.0, velWorldZ = 0.0,
                angVelWorldX = 0.0, angVelWorldY = 0.0, angVelWorldZ = 0.0,
                airborneSeconds = 0.0, frontGrounded = true, rearGrounded = true,
                onSlope = false, overturned = false, externalImpulseCooldownS = 0.0,
            ),
        )
        assertNull(
            GroundDynamicsControl.computeCrestDamping(
                massKg = 16_000.0, gravity = 9.81, baseInertiaX = 35_000.0, rotation = Quaternionf(),
                velWorldX = 0.0, velWorldY = 4.0, velWorldZ = 12.0,
                angVelWorldX = -1.0, angVelWorldY = 0.0, angVelWorldZ = 0.0,
                airborneSeconds = 0.1, frontGrounded = false, rearGrounded = false,
                onSlope = true, overturned = false, externalImpulseCooldownS = 0.5,
            ),
        )
    }

    @Test
    fun trackedAndWheeledSlopeTraversalPreventsExcessiveJumpAndPostCrestSurge() {
        // 1. 55t ZTZ-99A over 1-block 2:1 step at 60 Hz
        run {
            val spec = harness.compile99A()
            val rigData = harness.loadUpstreamTrackedRig("ztz_99a", spec)
            val terrain = spec.terrain.forVehicle(vehiclePhysics("ztz_99a.json").bulletRamps, tracked = true)
            val boxes = buildList {
                for (x in -6..6) for (z in -10..70) {
                    add(TerrainBox(x.toDouble(), -1.0, z.toDouble(), x + 1.0, if (z >= 32) 1.0 else 0.0, z + 1.0))
                }
            }
            val plan = TrackedTerrainMeshPlanner.build(boxes, terrain, -7.0, -1.0, -11.0, 501L, rampGate = RampGate.WORLD)
            AnimatedBeltNativePhysicsTest.Rig(spec, emptyList(), terrainPlan = plan, gun = rigData.gun, hullParts = rigData.hullParts).use { rig ->
                rig.tree.baseCollider.friction = 0.05f
                val dt = rig.dt
                val baseInertiaX = linkMaterial(rig.tree.baseCollider.collisionShape, spec.sprungAssemblyMassKg.toFloat()).inertia().x()
                repeat(30) { rig.step() }
                val restY = rig.query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO)).position().y()
                val controller = TrackedDriveController.Controller()
                val leftMotion = TrackedContactDrive.SupportMotion()
                val rightMotion = TrackedContactDrive.SupportMotion()
                var preSpd = 0.0; var minRamp = Double.POSITIVE_INFINITY
                var maxPostCrest = 0.0; var maxPost = 0.0; var maxPostAcc = 0.0
                val spdRing = DoubleArray(9)
                var maxY = restY; var maxVy = 0.0
                var frontGrounded = true; var rearGrounded = true; var airborneS = 0.0

                for (step in 0 until 340) {
                    rig.tree.clearForcesAndTorques()
                    val kin = rig.query.kinematics()
                    val base = kin.point(-1, Vector3d.ZERO)
                    val fwd = kin.direction(-1, Vector3d(0.0, 0.0, 1.0))
                    val axle = kin.direction(-1, Vector3d(1.0, 0.0, 0.0))
                    val up = kin.direction(-1, Vector3d(0.0, 1.0, 0.0))
                    val centerSpeed = base.velocity().dot(fwd)
                    val axleSpeed = base.angularVelocity().cross(axle).dot(fwd)
                    val rawRise = leftMotion.combinedRise(rightMotion)
                    val aheadRise = plan.surface?.aheadTerrainRise(
                        base.position().x(), base.position().y() - 0.85, base.position().z(), fwd.x(), fwd.z(),
                    ) ?: 0.0
                    val crestUnload = GroundDynamicsControl.shouldCrestUnload(
                        throttle = 1.0,
                        centerSpeedMps = centerSpeed,
                        velWorldY = base.velocity().y(),
                        frontGrounded = frontGrounded,
                        rearGrounded = rearGrounded,
                        supportRise = rawRise,
                        aheadTerrainRise = aheadRise,
                    )
                    val pitchRate = base.angularVelocity().dot(axle)
                    val lSpdFull = leftMotion.speedMps(base.velocity(), base.angularVelocity(), centerSpeed + axleSpeed * spec.side(TrackedSide.LEFT).belt.centerPlaneX)
                    val rSpdFull = rightMotion.speedMps(base.velocity(), base.angularVelocity(), centerSpeed + axleSpeed * spec.side(TrackedSide.RIGHT).belt.centerPlaneX)
                    val lSpd = TrackedContactDrive.conservativeDriveSpeed(
                        1f,
                        leftMotion.speedMps(base.velocity(), base.angularVelocity(), centerSpeed + axleSpeed * spec.side(TrackedSide.LEFT).belt.centerPlaneX, up),
                        lSpdFull,
                        pitchRate,
                    )
                    val rSpd = TrackedContactDrive.conservativeDriveSpeed(
                        1f,
                        rightMotion.speedMps(base.velocity(), base.angularVelocity(), centerSpeed + axleSpeed * spec.side(TrackedSide.RIGHT).belt.centerPlaneX, up),
                        rSpdFull,
                        pitchRate,
                    )
                    val demand = TrackedContactKernel.resolve(
                        controller,
                        TrackedVehicleRuntime.DriveCommand(throttle = 1f, steer = 0f, brake = false, powered = true),
                        spec.drivetrain, dt, lSpd to rSpd, supportRise = if (crestUnload) 0.0 else rawRise, hullSpeedMps = centerSpeed,
                        unilateralDrive = true,
                    )
                    val flatHsCap = (spec.drivetrain.accelMps2 ?: 3.5) * dt
                    val flatHs = abs(rawRise) <= 0.06 && abs(centerSpeed) > 10.0
                    rig.driveSpeedMps = demand.targetSpeedMps
                    rig.steadyDriveSpeedMps = demand.leftSteadySpeedMps
                    rig.assistPathTraction = !crestUnload
                    rig.pathMaxStepDeltaMps = if (flatHs) flatHsCap else Double.POSITIVE_INFINITY
                    val rot = rig.tree.baseCollider.getPhysicsRotation(null).joml().normalize()
                    GroundDynamicsControl.computeCrestDamping(
                        rig.totalMassKg, 9.81, baseInertiaX, rot,
                        base.velocity().x(), base.velocity().y(), base.velocity().z(),
                        base.angularVelocity().x(), base.angularVelocity().y(), base.angularVelocity().z(),
                        airborneS, frontGrounded, rearGrounded, abs(rawRise) > 0.10, false, 0.0,
                        aheadTerrainRise = aheadRise, supportSlopeRise = rawRise,
                    )?.let { w ->
                        if (w.forceWorld.lengthSquared() > 0f) rig.tree.addBaseForce(w.forceWorld)
                        if (w.torqueWorld.lengthSquared() > 0f) rig.tree.addBaseTorque(w.torqueWorld)
                    }
                    leftMotion.begin(base.position().toMinecraft())
                    rightMotion.begin(base.position().toMinecraft())
                    rig.step()

                    frontGrounded = false; rearGrounded = false
                    val fwdMc = fwd.toMinecraft(); val axleMc = axle.toMinecraft()
                    val normalB = Vector3f(); val posA = Vector3f()
                    val basePos = rig.query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO)).position().toMinecraft()
                    for (mId in rig.space.listManifoldIds()) {
                        val bA = PersistentManifolds.getBodyAId(mId); val bB = PersistentManifolds.getBodyBId(mId)
                        val sideA = rig.colliderToSide[bA]; val sideB = rig.colliderToSide[bB]
                        val sideRig = sideA ?: sideB ?: continue
                        val sign = if (sideA != null) 1.0 else -1.0
                        val motion = if (sideRig.side == TrackedSide.LEFT) leftMotion else rightMotion
                        for (ptId in PersistentManifolds.listPointIds(mId)) {
                            val imp = ManifoldPoints.getAppliedImpulse(ptId).toDouble()
                            if (imp <= 0.0) continue
                            ManifoldPoints.getNormalWorldOnB(ptId, normalB)
                            val n = Vec3(normalB.x * sign, normalB.y * sign, normalB.z * sign)
                            if (!TrackedContactDrive.hasSupport(n.y, 0f)) continue
                            if (sideA != null) ManifoldPoints.getPositionWorldOnA(ptId, posA) else ManifoldPoints.getPositionWorldOnB(ptId, posA)
                            val pt = Vec3(posA.x.toDouble(), posA.y.toDouble(), posA.z.toDouble())
                            if (pt.subtract(basePos).dot(fwdMc) >= 0.0) frontGrounded = true else rearGrounded = true
                            val t = TrackedContactDrive.beltDirection(n, axleMc, fwdMc) ?: continue
                            motion.record(pt, t, imp)
                        }
                    }
                    if (frontGrounded || rearGrounded) airborneS = 0.0 else airborneS += dt
                    val post = rig.query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO))
                    val p = post.position(); val v = post.velocity()
                    val spd = hypot(v.x(), v.z())
                    val winAcc = if (step >= spdRing.size) (spd - spdRing[step % spdRing.size]) / (spdRing.size * dt) else 0.0
                    spdRing[step % spdRing.size] = spd
                    if (p.z() in 24.0..27.0) preSpd = max(preSpd, spd)
                    if (p.z() in 27.5..35.0) minRamp = min(minRamp, spd)
                    if (p.z() in 30.0..38.0) maxPostCrest = max(maxPostCrest, spd)
                    if (p.z() in 32.0..48.0) {
                        maxPost = max(maxPost, spd)
                        maxPostAcc = max(maxPostAcc, winAcc)
                    }
                    if (p.y() > maxY) maxY = p.y()
                    if (v.y() > maxVy) maxVy = v.y()
                }
                val jumpAbove = maxY - (restY + 1.0)
                println("[99a-hs-1blk] pre=${"%.2f".format(preSpd)} minRamp=${"%.2f".format(minRamp)} jumpAbove=${"%.3f".format(jumpAbove)} maxVy=${"%.2f".format(maxVy)} maxPostCrest=${"%.2f".format(maxPostCrest)} maxPost=${"%.2f".format(maxPost)} maxPostAcc=${"%.2f".format(maxPostAcc)}")
                assertTrue(preSpd >= 12.0, "99A approach speed expected >=12 m/s, was $preSpd")
                assertTrue(minRamp >= 9.0, "99A ramp speed must stay healthy (>=9.0 m/s), was $minRamp")
                assertTrue(jumpAbove <= 0.85, "99A crest jump must stay <=0.85 m (was 2.28m before fix), got $jumpAbove")
                assertTrue(maxVy <= 4.15, "99A max vertical velocity must stay <=4.15 m/s (was 5.53 m/s), got $maxVy")
                assertTrue(maxPostCrest <= preSpd + 0.5, "99A must not surge above entry speed right after crest: pre=$preSpd postCrest=$maxPostCrest")
                assertTrue(maxPost <= preSpd + 0.5, "99A must not surge above entry speed after crest: pre=$preSpd post=$maxPost")
            }
        }

        // 2. 16t LAV-25 over 1-block 2:1 step at 60 Hz
        run {
            val wheeledBase = CompiledTerrain.compile(WheeledTerrain.DEFINITION)
            val policy = wheeledBase.forVehicle(vehiclePhysics("lav_25.json").bulletRamps, tracked = false)
            val boxes = buildList {
                for (x in -6..6) for (z in -10..90) {
                    add(TerrainBox(x.toDouble(), -1.0, z.toDouble(), x + 1.0, if (z >= 30) 1.0 else 0.0, z + 1.0))
                }
            }
            val plan = TrackedTerrainMeshPlanner.build(boxes, policy, -7.0, -1.0, -11.0, 502L, rampGate = RampGate.WORLD)
            val lavResult = runLavSlopeCheck(plan)
            assertTrue(lavResult.preSpd >= 12.0, "LAV-25 approach speed expected >=12 m/s, was ${lavResult.preSpd}")
            assertTrue(lavResult.minRamp >= 8.0, "LAV-25 ramp speed expected >=8.0 m/s, was ${lavResult.minRamp}")
            assertTrue(lavResult.jumpAbove <= 0.85, "LAV-25 crest jump must stay <=0.85 m (was 3.59m before fix), got ${lavResult.jumpAbove}")
            assertTrue(lavResult.maxPitchDeg <= 27.0, "LAV-25 max pitch must stay <=27 deg (was 34.9 deg), got ${lavResult.maxPitchDeg}")
            assertTrue(lavResult.maxAccPost <= 5.5, "LAV-25 post-crest accel must stay <=5.5 m/s^2 (was 11.3 m/s^2), got ${lavResult.maxAccPost}")
        }
    }

    @Test
    fun amphibiousSpecResolutionMatchesAuthoredBuoyancyData() {
        val expectedAmphibious = setOf("bmp_2", "bradley", "lav_150", "lav_25", "lav_ad", "wheel_chair")
        val nonAmphibiousGround = setOf(
            "ztz_99a", "m_1a_2", "t_90a", "plz_05", "prism_tank", "yx_100",
            "truck", "fh_77bw", "sodayo_pick_up", "sodayo_pick_up_hmg", "sodayo_pick_up_rocket", "sodayo_pick_up_tow",
        )
        for (name in expectedAmphibious + nonAmphibiousGround) {
            val obj = vehicleJsonObject("$name.json")
            val engineInfo = obj.getValue("EngineInfo").jsonObject
            val settings = obj["Physics"]?.let { json.decodeFromJsonElement(VehiclePhysicsSettings.serializer(), it) }
                ?: VehiclePhysicsSettings()
            val coll = obj["OBB"]?.jsonArray?.firstOrNull { it.jsonObject["Part"]?.jsonPrimitive?.content == "Collision" }?.jsonObject
            val info = coll?.let {
                val sz = it.getValue("Size").jsonArray
                val pos = it.getValue("Position").jsonArray
                OBBInfo().apply {
                    size = Vec3(sz[0].jsonPrimitive.doubleOrNull!!, sz[1].jsonPrimitive.doubleOrNull!!, sz[2].jsonPrimitive.doubleOrNull!!)
                    position = Vec3(pos[0].jsonPrimitive.doubleOrNull!!, pos[1].jsonPrimitive.doubleOrNull!!, pos[2].jsonPrimitive.doubleOrNull!!)
                }
            }
            val spec = AmphibiousWaterSpecResolver.resolve(
                vehicleId = "superbwarfare:$name",
                engineInfo = engineInfo,
                collisionInfo = info,
                settings = settings,
                hullParts = emptyList(),
                wheelStations = emptyList(),
                trackedSpec = null,
                fallbackHalfWidth = 1.4,
                fallbackHeight = 2.0,
            )
            if (name in expectedAmphibious) {
                assertNotNull(spec, "$name has Buoyancy > 0 and must resolve an AmphibiousWaterSpec")
                assertEquals(5, spec!!.buoyancyPointsLocal.size, "$name must have 5 buoyancy points")
                assertTrue(spec.designDraftM in 0.20..1.20, "$name designDraftM out of range: ${spec.designDraftM}")
                assertTrue(spec.maxForwardSpeedMps in 2.5..9.5, "$name water forward speed out of range: ${spec.maxForwardSpeedMps}")
                // 验证右手系横滚负反馈符号：右倾 +35°（绕 +Z 正转）必须产生严格为负的局部 τ_z 扶正力矩
                val rightListRot = Quaternionf().rotateZ(Math.toRadians(35.0).toFloat())
                val waterIn = AmphibiousWaterInput().apply {
                    waterSurfaceY.fill(10.0)
                    refreshHasWater()
                }
                val ctrl = AmphibiousWaterController(spec)
                val stepOut = ctrl.step(
                    input = waterIn,
                    basePosX = 0.0,
                    basePosY = 10.0 - spec.buoyancyPointsLocal.first().y - spec.designDraftM,
                    basePosZ = 0.0,
                    rotation = rightListRot,
                    velWorldX = 0.0, velWorldY = 0.0, velWorldZ = 0.0,
                    angVelWorldX = 0.0, angVelWorldY = 0.0, angVelWorldZ = 0.0,
                    totalMassKg = 12_000.0, gravity = 9.81,
                    inertiaX = 24_000.0, inertiaY = 26_000.0, inertiaZ = 14_000.0,
                    throttleInput = 0.0, steerInput = 0.0, powered = false,
                    groundSupported = false, overturned = false, dt = 1.0 / 60.0,
                )
                assertTrue(stepOut.inWater, "$name must detect water when right-listed")
                val localTorque = org.joml.Vector3f(stepOut.torqueWorld.x, stepOut.torqueWorld.y, stepOut.torqueWorld.z)
                    .rotate(Quaternionf(rightListRot).conjugate())
                assertTrue(
                    localTorque.z < -1_000.0f,
                    "$name right-listed hull must receive negative local tau_z restoring torque, got ${localTorque.z}",
                )
            } else {
                assertNull(spec, "$name has Buoyancy == 0 and must NOT resolve an AmphibiousWaterSpec")
            }
        }
    }

    @Test
    fun amphibiousTrackedAndWheeledFloatDriveTurnAndClimbAshoreAt60Hz() {
        // 1. 14.6t Tracked BMP-2: deep-water float, forward/reverse/steer navigation, wreck sink, and shore climb-out
        run {
            val spec = harness.compileTracked("superbwarfare:bmp_2")
            val rigData = harness.loadUpstreamTrackedRig("bmp_2", spec)
            val bmpEngineInfo = vehicleJsonObject("bmp_2.json").getValue("EngineInfo").jsonObject
            val amphibSpec = checkNotNull(
                AmphibiousWaterSpecResolver.resolve(
                    vehicleId = "superbwarfare:bmp_2",
                    engineInfo = bmpEngineInfo,
                    collisionInfo = null,
                    settings = vehiclePhysics("bmp_2.json"),
                    hullParts = rigData.hullParts,
                    wheelStations = emptyList(),
                    trackedSpec = spec,
                    fallbackHalfWidth = 2.0,
                    fallbackHeight = 2.36,
                ),
            )
            // 1a. Deep water (surface y=10.0, floor y=0.0): float, drive forward, steer, reverse, then wreck sink
            val deepFloor = listOf(
                ExactTerrainBox(-60.0, -2.0, -60.0, 60.0, 0.0, 60.0),
            )
            AnimatedBeltNativePhysicsTest.Rig(spec, deepFloor, gun = rigData.gun, hullParts = rigData.hullParts, initialHeightOffsetM = 9.0).use { rig ->
                val dt = rig.dt
                val baseInertia = linkMaterial(rig.tree.baseCollider.collisionShape, spec.sprungAssemblyMassKg.toFloat()).inertia()
                val controller = AmphibiousWaterController(amphibSpec)
                val waterInput = AmphibiousWaterInput()
                waterInput.waterSurfaceY.fill(10.0)
                waterInput.refreshHasWater()

                fun stepWater(throttle: Double, steer: Double, powered: Boolean, wrecked: Boolean = false) {
                    rig.tree.clearForcesAndTorques()
                    waterInput.wrecked = wrecked
                    val kin = rig.query.kinematics()
                    val base = kin.point(-1, Vector3d.ZERO)
                    val p = base.position(); val v = base.velocity(); val w = base.angularVelocity()
                    val rot = rig.tree.baseCollider.getPhysicsRotation(null).joml().normalize()
                    val out = controller.step(
                        input = waterInput,
                        basePosX = p.x(), basePosY = p.y(), basePosZ = p.z(),
                        rotation = rot,
                        velWorldX = v.x(), velWorldY = v.y(), velWorldZ = v.z(),
                        angVelWorldX = w.x(), angVelWorldY = w.y(), angVelWorldZ = w.z(),
                        totalMassKg = rig.totalMassKg, gravity = 9.81,
                        inertiaX = baseInertia.x(), inertiaY = baseInertia.y(), inertiaZ = baseInertia.z(),
                        throttleInput = throttle, steerInput = steer, powered = powered,
                        groundSupported = false, overturned = false, dt = dt,
                    )
                    if (out.inWater) {
                        if (out.forceWorld.lengthSquared() > 0f) rig.tree.addBaseForce(out.forceWorld)
                        if (out.torqueWorld.lengthSquared() > 0f) rig.tree.addBaseTorque(out.torqueWorld)
                    }
                    rig.step()
                }

                // Settle on water for 3 seconds (180 steps)
                repeat(180) { stepWater(0.0, 0.0, powered = false) }
                val settled = rig.query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO))
                val settledUp = rig.query.direction(-1, Vector3d(0.0, 1.0, 0.0))
                val expectedEquilY = 10.0 - amphibSpec.buoyancyPointsLocal.first().y - amphibSpec.designDraftM
                assertTrue(controller.floating, "BMP-2 must stably float in deep water")
                assertTrue(abs(settled.position().y() - expectedEquilY) <= 0.25, "BMP-2 draft mismatch: y=${settled.position().y()} expected=$expectedEquilY")
                assertTrue(settled.position().y() > 8.5, "BMP-2 must stay well above deep lake floor, y=${settled.position().y()}")
                assertTrue(settledUp.y() > 0.985, "BMP-2 must float upright, up.y=${settledUp.y()}")

                // Drive forward for 3 seconds (180 steps)
                val zBeforeFwd = settled.position().z()
                repeat(180) { stepWater(1.0, 0.0, powered = true) }
                val afterFwd = rig.query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO))
                val fwdSpd = afterFwd.velocity().z()
                assertTrue(fwdSpd in 4.5..9.0, "BMP-2 water forward speed should be 4.5..9.0 m/s, got $fwdSpd")
                assertTrue(afterFwd.position().z() - zBeforeFwd > 10.0, "BMP-2 must advance across water")

                // Steer right for 1.5 seconds (90 steps)
                val fwdDirBefore = rig.query.direction(-1, Vector3d(0.0, 0.0, 1.0))
                val yawBefore = atan2(fwdDirBefore.x(), fwdDirBefore.z())
                repeat(90) { stepWater(0.5, 1.0, powered = true) }
                val fwdDirAfter = rig.query.direction(-1, Vector3d(0.0, 0.0, 1.0))
                val yawAfter = atan2(fwdDirAfter.x(), fwdDirAfter.z())
                val deltaYawDeg = Math.toDegrees(abs(atan2(kotlin.math.sin(yawAfter - yawBefore), kotlin.math.cos(yawAfter - yawBefore))))
                assertTrue(deltaYawDeg >= 30.0, "BMP-2 must steer cleanly in water (>=30 deg), got $deltaYawDeg")

                // Reverse for 2.5 seconds (150 steps)
                repeat(150) { stepWater(-1.0, 0.0, powered = true) }
                val revFwd = rig.query.direction(-1, Vector3d(0.0, 0.0, 1.0))
                val revSpeed = rig.query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO)).velocity().dot(revFwd)
                assertTrue(revSpeed <= -2.0, "BMP-2 must reverse cleanly in water (<=-2.0 m/s), got $revSpeed")

                // Wrecked hull must begin sinking
                val yBeforeWreck = rig.query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO)).position().y()
                repeat(120) { stepWater(0.0, 0.0, powered = false, wrecked = true) }
                val yAfterWreck = rig.query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO)).position().y()
                assertTrue(yAfterWreck < yBeforeWreck - 1.5, "wrecked BMP-2 must sink: before=$yBeforeWreck after=$yAfterWreck")
            }

            // 1b. Water-to-shore seamless climb-out: water surface y=1.35 for z < 14, shallow bottom y=0.0, bank step y=1.0 at z >= 14
            val terrain = spec.terrain.forVehicle(vehiclePhysics("bmp_2.json").bulletRamps, tracked = true)
            val shoreBoxes = buildList {
                for (x in -6..6) for (z in -8..36) {
                    add(TerrainBox(x.toDouble(), -1.0, z.toDouble(), x + 1.0, if (z >= 14) 1.0 else 0.0, z + 1.0))
                }
            }
            val shorePlan = TrackedTerrainMeshPlanner.build(shoreBoxes, terrain, -7.0, -1.0, -9.0, 503L, rampGate = RampGate.WORLD)
            AnimatedBeltNativePhysicsTest.Rig(spec, emptyList(), terrainPlan = shorePlan, gun = rigData.gun, hullParts = rigData.hullParts, initialHeightOffsetM = 0.4).use { rig ->
                rig.tree.baseCollider.friction = 0.05f
                val dt = rig.dt
                val baseInertia = linkMaterial(rig.tree.baseCollider.collisionShape, spec.sprungAssemblyMassKg.toFloat()).inertia()
                val waterCtrl = AmphibiousWaterController(amphibSpec)
                val waterInput = AmphibiousWaterInput()
                val driveCtrl = TrackedDriveController.Controller()
                val leftMotion = TrackedContactDrive.SupportMotion()
                val rightMotion = TrackedContactDrive.SupportMotion()
                var grounded = false
                val normalB = Vector3f(); val posA = Vector3f()

                repeat(300) {
                    rig.tree.clearForcesAndTorques()
                    val kin = rig.query.kinematics()
                    val base = kin.point(-1, Vector3d.ZERO)
                    val p = base.position(); val v = base.velocity(); val w = base.angularVelocity()
                    val fwd = kin.direction(-1, Vector3d(0.0, 0.0, 1.0))
                    val axle = kin.direction(-1, Vector3d(1.0, 0.0, 0.0))
                    val rot = rig.tree.baseCollider.getPhysicsRotation(null).joml().normalize()

                    // Water exists in lake z < 14.0 at surface y = 1.35
                    val ptScratch = org.joml.Vector3f()
                    for (i in amphibSpec.buoyancyPointsLocal.indices) {
                        val lp = amphibSpec.buoyancyPointsLocal[i]
                        ptScratch.set(lp.x.toFloat(), lp.y.toFloat(), lp.z.toFloat()).rotate(rot)
                        val wz = p.z() + ptScratch.z.toDouble()
                        waterInput.waterSurfaceY[i] = if (wz < 14.0) 1.35 else Double.NaN
                    }
                    waterInput.refreshHasWater()

                    val out = waterCtrl.step(
                        input = waterInput,
                        basePosX = p.x(), basePosY = p.y(), basePosZ = p.z(),
                        rotation = rot,
                        velWorldX = v.x(), velWorldY = v.y(), velWorldZ = v.z(),
                        angVelWorldX = w.x(), angVelWorldY = w.y(), angVelWorldZ = w.z(),
                        totalMassKg = rig.totalMassKg, gravity = 9.81,
                        inertiaX = baseInertia.x(), inertiaY = baseInertia.y(), inertiaZ = baseInertia.z(),
                        throttleInput = 1.0, steerInput = 0.0, powered = true,
                        groundSupported = grounded, overturned = false, dt = dt,
                    )
                    if (out.inWater) {
                        if (out.forceWorld.lengthSquared() > 0f) rig.tree.addBaseForce(out.forceWorld)
                        if (out.torqueWorld.lengthSquared() > 0f) rig.tree.addBaseTorque(out.torqueWorld)
                    }

                    val centerSpeed = v.dot(fwd)
                    val axleSpeed = w.cross(axle).dot(fwd)
                    val lSpd = leftMotion.speedMps(v, w, centerSpeed + axleSpeed * spec.side(TrackedSide.LEFT).belt.centerPlaneX)
                    val rSpd = rightMotion.speedMps(v, w, centerSpeed + axleSpeed * spec.side(TrackedSide.RIGHT).belt.centerPlaneX)
                    val demand = TrackedContactKernel.resolve(
                        driveCtrl, TrackedVehicleRuntime.DriveCommand(throttle = 1f, steer = 0f, brake = false, powered = true),
                        spec.drivetrain, dt, lSpd to rSpd, leftMotion.combinedRise(rightMotion), centerSpeed,
                    )
                    rig.driveSpeedMps = demand.targetSpeedMps
                    leftMotion.begin(p.toMinecraft()); rightMotion.begin(p.toMinecraft())
                    rig.step()

                    grounded = false
                    val fwdMc = fwd.toMinecraft(); val axleMc = axle.toMinecraft()
                    for (mId in rig.space.listManifoldIds()) {
                        val bA = PersistentManifolds.getBodyAId(mId); val bB = PersistentManifolds.getBodyBId(mId)
                        val sideA = rig.colliderToSide[bA]; val sideB = rig.colliderToSide[bB]
                        val sideRig = sideA ?: sideB ?: continue
                        val sign = if (sideA != null) 1.0 else -1.0
                        val motion = if (sideRig.side == TrackedSide.LEFT) leftMotion else rightMotion
                        for (ptId in PersistentManifolds.listPointIds(mId)) {
                            val imp = ManifoldPoints.getAppliedImpulse(ptId).toDouble()
                            if (imp <= 0.0) continue
                            ManifoldPoints.getNormalWorldOnB(ptId, normalB)
                            val n = Vec3(normalB.x * sign, normalB.y * sign, normalB.z * sign)
                            if (!TrackedContactDrive.hasSupport(n.y, 0f)) continue
                            grounded = true
                            if (sideA != null) ManifoldPoints.getPositionWorldOnA(ptId, posA) else ManifoldPoints.getPositionWorldOnB(ptId, posA)
                            val pt = Vec3(posA.x.toDouble(), posA.y.toDouble(), posA.z.toDouble())
                            val t = TrackedContactDrive.beltDirection(n, axleMc, fwdMc) ?: continue
                            motion.record(pt, t, imp)
                        }
                    }
                }
                val endPos = rig.query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO)).position()
                assertTrue(endPos.z() >= 18.0, "BMP-2 must seamlessly climb from water onto dry shore (z>=18), got z=${endPos.z()}")
                assertTrue(endPos.y() >= 2.0, "BMP-2 must reach top of shore bank (y>=2.0), got y=${endPos.y()}")
                assertFalse(waterCtrl.inWater, "BMP-2 must exit water state cleanly after climbing ashore")
            }
        }

        // 2. 16t Wheeled LAV-25: deep-water float, forward drive & steer at 60 Hz
        run {
            val stations = lavWheelStations()
            val lavEngineInfo = vehicleJsonObject("lav_25.json").getValue("EngineInfo").jsonObject
            val amphibSpec = checkNotNull(
                AmphibiousWaterSpecResolver.resolve(
                    vehicleId = "superbwarfare:lav_25",
                    engineInfo = lavEngineInfo,
                    collisionInfo = null,
                    settings = vehiclePhysics("lav_25.json"),
                    hullParts = lavHullParts(),
                    wheelStations = stations,
                    trackedSpec = null,
                    fallbackHalfWidth = 1.56,
                    fallbackHeight = 2.44,
                ),
            )
            val dt = 1.0 / MultiBodySteps.LEVEL_STEP_HZ
            val settings = vehiclePhysics("lav_25.json")
            val space = MultiBodySpace(Vector3f(-100f, -100f, -100f), Vector3f(100f, 100f, 100f), PhysicsSpace.BroadphaseType.DBVT)
            space.solverInfo.setNumIterations(20)
            space.setGravity(Vector3f(0f, -9.81f, 0f))
            val hullShape = compoundBoxShape(lavHullParts())!!
            val vPlan = VehicleMassPlan.wheeled(16_000f, settings, false, true, null, null)
            val baseMat = linkMaterial(hullShape, vPlan.chassisMassKg)
            val links = ArrayList<MultiBodyDefinition.Link>()
            val nWheels = stations.size
            val suspLinks = IntArray(nWheels)
            for ((idx, st) in stations.withIndex()) {
                val m = vPlan.wheelMassKg.toDouble() / nWheels
                val prop = TrackedMassProperties.cylinder("w$idx", m, st.contactRadius, st.halfWidth, Vec3(1.0, 0.0, 0.0))
                suspLinks[idx] = links.size
                links += MultiBodyDefinition.Link(
                    MultiBodyDefinition.Material(prop.massKg, prop.inertiaKgM2.toArticulation()),
                    MultiBodyDefinition.Joint.PRISMATIC, -1, Rotation3d.IDENTITY,
                    Vector3d(0.0, 1.0, 0.0), st.center.toArticulation(), Vector3d.ZERO, true,
                )
            }
            val tree = MultiBodyDefinition(MultiBodyDefinition.Material(vPlan.chassisMassKg.toDouble(), baseMat.inertia()), false, true, links).create(0.0, 0.0)
            MultiBodyInitialState.initialize(tree, Vector3d(0.0, 10.0, 0.0), Rotation3d.IDENTITY, Vector3d.ZERO, Vector3d.ZERO, DoubleArray(tree.countPositionVariables()), DoubleArray(tree.countDofs()))
            tree.addBaseCollider(hullShape)
            space.addMultiBody(tree)
            val attachments = ArrayList<AutoCloseable>()
            val query = MultiBodyQueries(space, tree).also { attachments += it }
            for (i in 0 until nWheels) {
                attachments += MultiBodyAttachment.suspension(space, tree, suspLinks[i], 45_000.0, 4_500.0, -0.1, 120_000.0)
                attachments += MultiBodyAttachment.prismaticLimit(space, tree, suspLinks[i], -0.25, 0.30, 120_000.0 * dt)
            }
            val waterCtrl = AmphibiousWaterController(amphibSpec)
            val waterInput = AmphibiousWaterInput().apply {
                waterSurfaceY.fill(10.0)
                refreshHasWater()
            }
            try {
                fun stepLavWater(throttle: Double, steer: Double, powered: Boolean) {
                    tree.clearForcesAndTorques()
                    val kin = query.kinematics()
                    val base = kin.point(-1, Vector3d.ZERO)
                    val p = base.position(); val v = base.velocity(); val w = base.angularVelocity()
                    val rot = tree.baseCollider.getPhysicsRotation(null).joml().normalize()
                    val out = waterCtrl.step(
                        input = waterInput,
                        basePosX = p.x(), basePosY = p.y(), basePosZ = p.z(),
                        rotation = rot,
                        velWorldX = v.x(), velWorldY = v.y(), velWorldZ = v.z(),
                        angVelWorldX = w.x(), angVelWorldY = w.y(), angVelWorldZ = w.z(),
                        totalMassKg = 16_000.0, gravity = 9.81,
                        inertiaX = baseMat.inertia().x(), inertiaY = baseMat.inertia().y(), inertiaZ = baseMat.inertia().z(),
                        throttleInput = throttle, steerInput = steer, powered = powered,
                        groundSupported = false, overturned = false, dt = dt,
                    )
                    if (out.inWater) {
                        query.wakeUp()
                        if (out.forceWorld.lengthSquared() > 0f) tree.addBaseForce(out.forceWorld)
                        if (out.torqueWorld.lengthSquared() > 0f) tree.addBaseTorque(out.torqueWorld)
                    }
                    MultiBodySteps.stepLevel(space, 0)
                }

                repeat(180) { stepLavWater(0.0, 0.0, powered = false) }
                val settled = query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO))
                val up = query.direction(-1, Vector3d(0.0, 1.0, 0.0))
                assertTrue(waterCtrl.floating, "LAV-25 must float stably in deep water")
                assertTrue(settled.position().y() > 8.5, "LAV-25 must not sink, y=${settled.position().y()}")
                assertTrue(up.y() > 0.985, "LAV-25 must stay upright on water, up.y=${up.y()}")

                repeat(180) { stepLavWater(1.0, 0.0, powered = true) }
                val fwdSpd = query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO)).velocity().z()
                assertTrue(fwdSpd in 5.0..9.5, "LAV-25 water forward speed should be 5.0..9.5 m/s, got $fwdSpd")

                val dirBefore = query.direction(-1, Vector3d(0.0, 0.0, 1.0))
                val yawBefore = atan2(dirBefore.x(), dirBefore.z())
                repeat(90) { stepLavWater(0.6, 1.0, powered = true) }
                val dirAfter = query.direction(-1, Vector3d(0.0, 0.0, 1.0))
                val yawAfter = atan2(dirAfter.x(), dirAfter.z())
                val deltaYawDeg = Math.toDegrees(abs(atan2(kotlin.math.sin(yawAfter - yawBefore), kotlin.math.cos(yawAfter - yawBefore))))
                assertTrue(deltaYawDeg >= 25.0, "LAV-25 must turn cleanly in water (>=25 deg), got $deltaYawDeg")
            } finally {
                attachments.reversed().forEach { it.close() }
                space.removeMultiBody(tree)
                space.destroy()
            }
        }
    }

    private fun lavWheelStations() = listOf(
        WheelStationSpec(0, WheelSide.LEFT, WheelRole.SUPPORT, Vec3(1.25, -0.25, 2.2), 0.55, 0.25, 0.55, true, 0.55),
        WheelStationSpec(1, WheelSide.LEFT, WheelRole.SUPPORT, Vec3(1.25, -0.25, 0.8), 0.55, 0.25, 0.55, true, 0.55),
        WheelStationSpec(2, WheelSide.LEFT, WheelRole.SUPPORT, Vec3(1.25, -0.25, -0.8), 0.55, 0.25, 0.55, false, 0.55),
        WheelStationSpec(3, WheelSide.LEFT, WheelRole.SUPPORT, Vec3(1.25, -0.25, -2.2), 0.55, 0.25, 0.55, false, 0.55),
        WheelStationSpec(0, WheelSide.RIGHT, WheelRole.SUPPORT, Vec3(-1.25, -0.25, 2.2), 0.55, 0.25, 0.55, true, 0.55),
        WheelStationSpec(1, WheelSide.RIGHT, WheelRole.SUPPORT, Vec3(-1.25, -0.25, 0.8), 0.55, 0.25, 0.55, true, 0.55),
        WheelStationSpec(2, WheelSide.RIGHT, WheelRole.SUPPORT, Vec3(-1.25, -0.25, -0.8), 0.55, 0.25, 0.55, false, 0.55),
        WheelStationSpec(3, WheelSide.RIGHT, WheelRole.SUPPORT, Vec3(-1.25, -0.25, -2.2), 0.55, 0.25, 0.55, false, 0.55),
    )

    private fun lavHullParts() = listOf(
        CollisionPart(Vec3(1.35, 0.41, 3.47), Vec3(0.0, 0.30, -0.03)),
        CollisionPart(Vec3(1.30, 0.47, 3.19), Vec3(0.0, 1.17, -0.56)),
        CollisionPart(Vec3(1.25, 0.44, 0.59), Vec3(0.0, 0.83, 3.30)),
    )

    private data class LavSlopeResult(
        val preSpd: Double,
        val minRamp: Double,
        val jumpAbove: Double,
        val maxPitchDeg: Double,
        val maxAccPost: Double,
    )

    private fun runLavSlopeCheck(plan: com.atsuishio.superbwarfare.physics.tracked.TerrainMeshPlan): LavSlopeResult {
        val stations = lavWheelStations()
        val settings = VehiclePhysicsSettings()
        val dt = 1.0 / MultiBodySteps.LEVEL_STEP_HZ
        val nWheels = stations.size
        val tileByCollider = HashMap<Long, TrackedTerrainTiles.Tile>()
        val groundImpulses = DoubleArray(nWheels)
        val gnX = DoubleArray(nWheels); val gnY = DoubleArray(nWheels); val gnZ = DoubleArray(nWheels)
        val colliderToWheel = HashMap<Long, Int>()
        var hullColliderId = 0L

        val space = object : MultiBodySpace(Vector3f(-100f, -100f, -100f), Vector3f(100f, 100f, 100f), PhysicsSpace.BroadphaseType.DBVT) {
            override fun needsCollision(a: PhysicsCollisionObject?, b: PhysicsCollisionObject?) = a != null && b != null && a.isStatic != b.isStatic
            override fun onContactConceived(pointId: Long, manifoldId: Long, a: PhysicsCollisionObject, b: PhysicsCollisionObject): Boolean { handle(pointId, a, b); return true }
            override fun onContactProcessed(a: PhysicsCollisionObject, b: PhysicsCollisionObject, pointId: Long) { handle(pointId, a, b) }
            private fun handle(pointId: Long, a: PhysicsCollisionObject, b: PhysicsCollisionObject) {
                val objIsA = !a.isStatic
                val terrainBody = if (objIsA) b else a
                val tile = tileByCollider[terrainBody.nativeId()]
                val surf = plan.surface
                if (tile != null && surf != null) {
                    val triIndex = if (objIsA) ManifoldPoints.getIndex1(pointId) else ManifoldPoints.getIndex0(pointId)
                    if (triIndex in 0 until tile.triangleCount) {
                        val idx = triIndex * 3
                        val fn = Vector3f(tile.normals[idx], tile.normals[idx + 1], tile.normals[idx + 2])
                        if (fn.lengthSquared() > 1e-6f) TrackedLocalTerrainController.adjustInternalEdgeContact(fn, surf, pointId, objIsA)
                    }
                }
                val selfObj = if (objIsA) a else b
                when {
                    colliderToWheel.containsKey(selfObj.nativeId()) -> ManifoldPoints.setCombinedFriction(pointId, 0f)
                    selfObj.nativeId() == hullColliderId -> ManifoldPoints.setCombinedFriction(pointId, WheeledTreeRuntime.HULL_TERRAIN_FRICTION)
                }
            }
        }
        space.solverInfo.setMode(SolverMode.SIMD or SolverMode.WarmStart or SolverMode.CacheFriendly or SolverMode.CacheDirection or SolverMode.ArticulatedWarmStart or SolverMode.Interleave or SolverMode.Use2Directions)
        space.solverInfo.setNumIterations(20)
        space.setGravity(Vector3f(0f, -9.81f, 0f))
        for (tile in plan.tiles.values) {
            val count = tile.vertices.size / 3
            val pts = Array(count) { i -> Vector3f(tile.vertices[i * 3], tile.vertices[i * 3 + 1], tile.vertices[i * 3 + 2]) }
            val shape = MeshCollisionShape(true, IndexedMesh(pts, IntArray(count) { it })).apply { margin = TrackedTerrainMeshProxyRuntime.MESH_MARGIN }
            val body = PhysicsRigidBody(shape, 0f).apply { friction = 0.5f; restitution = 0f; setPhysicsLocation(Vector3f(tile.key.originX.toFloat(), tile.key.originY.toFloat(), tile.key.originZ.toFloat())) }
            space.addCollisionObject(body); tileByCollider[body.nativeId()] = tile
        }
        val hullShape = compoundBoxShape(lavHullParts())!!
        val vPlan = VehicleMassPlan.wheeled(16_000f, settings, false, true, null, null)
        val links = ArrayList<MultiBodyDefinition.Link>()
        val pts = stations.map { WheelPlanPoint(it.center.x, it.center.z) }
        val steerGeom = SteeringGeometry.of(pts)!!
        val suspLinks = IntArray(nWheels); val wheelLinks = IntArray(nWheels)
        val staticLoads = staticWheelLoads(pts, vPlan.chassisMassKg.toDouble() * 9.81, 0.0, 0.0)
        for ((idx, st) in stations.withIndex()) {
            val steered = idx in steerGeom.steered
            val m = vPlan.wheelMassKg.toDouble() / nWheels
            val sMass = if (steered) m * 0.3 else m
            val sProp = TrackedMassProperties.cylinder("w$idx", sMass, st.contactRadius, st.halfWidth, Vec3(1.0, 0.0, 0.0))
            val sLink = links.size
            links += MultiBodyDefinition.Link(MultiBodyDefinition.Material(sProp.massKg, sProp.inertiaKgM2.toArticulation()), MultiBodyDefinition.Joint.PRISMATIC, -1, Rotation3d.IDENTITY, Vector3d(0.0, 1.0, 0.0), st.center.toArticulation(), Vector3d.ZERO, true)
            suspLinks[idx] = sLink
            if (steered) {
                val rProp = TrackedMassProperties.cylinder("rw$idx", m * 0.7, st.contactRadius, st.halfWidth, Vec3(1.0, 0.0, 0.0))
                val wLink = links.size
                links += MultiBodyDefinition.Link(MultiBodyDefinition.Material(rProp.massKg, rProp.inertiaKgM2.toArticulation()), MultiBodyDefinition.Joint.REVOLUTE, sLink, Rotation3d.IDENTITY, Vector3d(0.0, 1.0, 0.0), Vector3d.ZERO, Vector3d.ZERO, true)
                wheelLinks[idx] = wLink
            } else wheelLinks[idx] = sLink
        }
        val baseMat = linkMaterial(hullShape, vPlan.chassisMassKg)
        val tree = MultiBodyDefinition(MultiBodyDefinition.Material(vPlan.chassisMassKg.toDouble(), baseMat.inertia()), false, true, links).create(0.0, 0.0)
        MultiBodyInitialState.initialize(tree, Vector3d(0.0, 0.85, 0.0), Rotation3d.IDENTITY, Vector3d.ZERO, Vector3d.ZERO, DoubleArray(tree.countPositionVariables()), DoubleArray(tree.countDofs()))
        val hullCol = tree.addBaseCollider(hullShape).apply { friction = settings.friction; restitution = 0f }
        hullColliderId = hullCol.nativeId()
        val omega = 2.0 * PI * settings.wheelSuspensionFrequency
        val maxSafeTravel = 0.55 * 0.72
        val limitUpM = min(max(settings.suspensionTravelUp.toDouble(), WheeledTreeRuntime.MIN_SAFE_COMPRESS_TRAVEL_M), maxSafeTravel)
        val limitDownM = min(settings.suspensionTravelDown.toDouble(), maxSafeTravel)
        val sagM = min(9.81 / (omega * omega), limitDownM * 0.55)
        val attachments = ArrayList<AutoCloseable>()
        for (i in 0 until nWheels) {
            val col = tree.getLink(wheelLinks[i]).addCollider(WheeledTreeRuntime.crownedWheelShape(stations[i].contactRadius, stations[i].halfWidth, 24)).apply { friction = 0f; restitution = 0f }
            colliderToWheel[col.nativeId()] = i
        }
        space.addMultiBody(tree)
        val ks = DoubleArray(nWheels); val extraDs = DoubleArray(nWheels); val mfs = DoubleArray(nWheels)
        for (i in 0 until nWheels) {
            val k = staticLoads[i] / sagM
            val d = 2.0 * settings.wheelSuspensionDampingRatio * sqrt(k * (staticLoads[i] / 9.81))
            val mf = max(settings.suspensionMaxForce.toDouble(), staticLoads[i] * 3.0)
            ks[i] = k; extraDs[i] = 2.0 * WheeledTreeRuntime.EXTRA_REBOUND_DAMPING_RATIO * sqrt(k * (staticLoads[i] / 9.81)); mfs[i] = mf
            attachments += MultiBodyAttachment.suspension(space, tree, suspLinks[i], k, d, -sagM, mf)
            attachments += MultiBodyAttachment.prismaticLimit(space, tree, suspLinks[i], -limitDownM, limitUpM, mf * dt)
        }
        val damperRows = Array(nWheels) { MultiBodyAttachment.weightedRow(space, tree).also { attachments += it } }
        val driveRows = Array(nWheels) { MultiBodyAttachment.weightedRow(space, tree).also { attachments += it } }
        val latRows = Array(nWheels) { MultiBodyAttachment.weightedRow(space, tree).also { attachments += it } }
        val steerRows = Array(nWheels) { i -> if (i in steerGeom.steered) MultiBodyAttachment.weightedRow(space, tree).also { attachments += it } else null }
        val query = MultiBodyQueries(space, tree).also { attachments += it }
        val unitW = doubleArrayOf(1.0)
        val steerGains = com.atsuishio.superbwarfare.physics.tracked.ServoGains.of(50.0, 6.0, 1.0)
        val normalB = Vector3f()

        try {
            repeat(30) { MultiBodySteps.stepLevel(space, StepFlag.contactConceived or StepFlag.contactProcessed) }
            val restY = query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO)).position().y()
            var preSpd = 0.0; var minRamp = Double.POSITIVE_INFINITY
            var maxY = restY; var prevSpd = 0.0; var maxAccAfterCrest = 0.0; var maxPitch = 0.0
            var airborneS = 0.0
            val frontThresholdZ = 0.5 * (steerGeom.frontZ + steerGeom.pivotZ)

            for (step in 0 until 380) {
                tree.clearForcesAndTorques()
                val kin = query.kinematics()
                val base = kin.point(-1, Vector3d.ZERO)
                val up = kin.direction(-1, Vector3d(0.0, 1.0, 0.0))
                val fwd = kin.direction(-1, Vector3d(0.0, 0.0, 1.0)).toMinecraft()
                val baseFwdSpd = base.velocity().toMinecraft().dot(fwd)
                val positions = kin.jointPositions(); val velocities = kin.jointVelocities()
                var frontG = false; var rearG = false; var frontOnSlope = false; var rearOnSlope = false; var onSlope = false
                val lavHSpd = hypot(base.velocity().x(), base.velocity().z())
                for (i in 0 until nWheels) {
                    GroundDynamicsControl.updateAsymmetricSuspensionRow(
                        damperRows[i], suspLinks[i], positions[suspLinks[i]], velocities[suspLinks[i]],
                        limitUpM, ks[i], extraDs[i], mfs[i], dt, lavHSpd,
                    )
                    if (groundImpulses[i] > 0.0) {
                        val gn = Vec3(gnX[i], gnY[i], gnZ[i]).normalize()
                        if (gn.y >= 0.45) {
                            val isF = pts[i].z >= frontThresholdZ
                            if (isF) frontG = true else rearG = true
                            if (gn.y < 0.96) {
                                onSlope = true
                                if (isF) frontOnSlope = true else rearOnSlope = true
                            }
                        }
                    }
                }
                if (frontG || rearG) airborneS = 0.0 else airborneS += dt
                val crestUnload = baseFwdSpd > 8.0 && !frontG && rearG && base.velocity().y() > max(2.2, baseFwdSpd * 0.28)
                val demand = 19.0
                var totalEffLoad = 0.0
                for (i in 0 until nWheels) {
                    if (groundImpulses[i] > 0.0) {
                        val gn = Vec3(gnX[i], gnY[i], gnZ[i]).normalize()
                        if (gn.y >= WheeledTreeRuntime.SUPPORT_NORMAL_Y) {
                            val staticImp = staticLoads[i] * dt
                            totalEffLoad += min(groundImpulses[i], staticImp * WheeledTreeRuntime.MAX_EFFECTIVE_DRIVE_LOAD_MULTIPLE)
                        }
                    }
                }
                for (i in 0 until nWheels) {
                    steerRows[i]?.updateJointRow(intArrayOf(wheelLinks[i]), unitW, positions[wheelLinks[i]], steerGains.stiffness, steerGains.damping, -5000.0, 5000.0, 0.0)
                    if (groundImpulses[i] > 0.0) {
                        val gn = Vec3(gnX[i], gnY[i], gnZ[i]).normalize()
                        val heading = kin.direction(wheelLinks[i], Vector3d(0.0, 0.0, 1.0)).toMinecraft()
                        val tangent = heading.subtract(gn.scale(heading.dot(gn))).normalize()
                        val across = gn.cross(tangent).normalize()
                        val offset = gn.scale(-stations[i].contactRadius)
                        val local = Vector3d(offset.dot(kin.direction(wheelLinks[i], Vector3d(1.0, 0.0, 0.0)).toMinecraft()), offset.dot(kin.direction(wheelLinks[i], Vector3d(0.0, 1.0, 0.0)).toMinecraft()), offset.dot(heading))
                        val cs = kin.point(wheelLinks[i], local)
                        val at = cs.position()
                        val contactSpd = cs.velocity().toMinecraft().dot(tangent)
                        val upMc = up.toMinecraft()
                        val yawRate = base.angularVelocity().dot(up)
                        val rW = at.subtract(base.position()).toMinecraft()
                        val chassisTangSpd = base.velocity().toMinecraft().add(upMc.cross(rW).scale(yawRate)).dot(tangent)
                        val staticImp = staticLoads[i] * dt
                        val load = min(groundImpulses[i], staticImp * WheeledTreeRuntime.MAX_EFFECTIVE_DRIVE_LOAD_MULTIPLE)
                        val latLoad = min(groundImpulses[i], staticImp * WheeledTreeRuntime.MAX_EFFECTIVE_LAT_LOAD_MULTIPLE)
                        val tyreImpulse = settings.wheelTyreFriction.toDouble() * load
                        val minTorqueForWeight = staticLoads[i] * settings.wheelTyreFriction.toDouble() * WheeledTreeRuntime.MAX_EFFECTIVE_DRIVE_LOAD_MULTIPLE * stations[i].contactRadius
                        val torqueImpulse = max(settings.wheelDriveTorque.toDouble(), minTorqueForWeight) / stations[i].contactRadius * dt
                        val bound = min(tyreImpulse, torqueImpulse)
                        val cornerMass = (load / dt) / 9.81
                        val sharedMass = if (totalEffLoad > 1e-6) 16_000.0 * (load / totalEffLoad) else cornerMass
                        val rollingB = settings.wheelRollingResistance.toDouble() * load
                        val cmd = computeActiveWheeledDriveRow(
                            contactSpeed = contactSpd,
                            chassisSpeed = chassisTangSpd,
                            baseForwardSpeed = baseFwdSpd,
                            demand = demand,
                            tangentY = tangent.y,
                            hullForwardY = fwd.y,
                            normalY = gn.y,
                            gravity = 9.81,
                            accel = settings.wheelAcceleration.toDouble(),
                            brake = settings.wheelBrakeDeceleration.toDouble(),
                            dt = dt,
                            cornerMassKg = cornerMass,
                            sharedMassKg = sharedMass,
                            boundNs = bound,
                            rollingBoundNs = rollingB,
                            staticImpulseNs = staticImp,
                            onSlope = onSlope,
                            crestingUnload = crestUnload,
                            trailingAxle = pts[i].z < frontThresholdZ,
                            leadGroundedOnSlope = frontOnSlope,
                        )
                        driveRows[i].updatePointRow(intArrayOf(suspLinks[i]), doubleArrayOf(at.x(), at.y(), at.z()), unitW, tangent.toArticulation(), 0.0, 1e-6, (cornerMass / dt) * WheeledTreeRuntime.DRIVE_SLIP_COMPLIANCE_GAIN, cmd.lowerBoundNs, cmd.upperBoundNs, cmd.targetSpeedMps)
                        val latBound = settings.wheelLateralFriction.toDouble() * latLoad
                        latRows[i].updatePointRow(intArrayOf(suspLinks[i]), doubleArrayOf(at.x(), at.y(), at.z()), unitW, across.toArticulation(), 0.0, 1e-6, ((latLoad / dt) / 9.81 / dt) * 8.0, -latBound, latBound, 0.0)
                    } else {
                        driveRows[i].deactivateRow(); latRows[i].deactivateRow()
                    }
                }
                val rot = tree.baseCollider.getPhysicsRotation(null).joml().normalize()
                GroundDynamicsControl.computeCrestDamping(
                    16_000.0, 9.81, baseMat.inertia().x(), rot,
                    base.velocity().x(), base.velocity().y(), base.velocity().z(),
                    base.angularVelocity().x(), base.angularVelocity().y(), base.angularVelocity().z(),
                    airborneS, frontG, rearG, onSlope, false, 0.0,
                )?.let { w ->
                    if (w.forceWorld.lengthSquared() > 0f) tree.addBaseForce(w.forceWorld)
                    if (w.torqueWorld.lengthSquared() > 0f) tree.addBaseTorque(w.torqueWorld)
                }

                MultiBodySteps.stepLevel(space, StepFlag.contactConceived or StepFlag.contactProcessed)
                groundImpulses.fill(0.0); gnX.fill(0.0); gnY.fill(0.0); gnZ.fill(0.0)
                for (mId in space.listManifoldIds()) {
                    val bA = PersistentManifolds.getBodyAId(mId); val bB = PersistentManifolds.getBodyBId(mId)
                    val idxA = colliderToWheel[bA]; val idxB = colliderToWheel[bB]
                    val wIdx = idxA ?: idxB ?: continue
                    val sign = if (idxA != null) 1.0 else -1.0
                    for (ptId in PersistentManifolds.listPointIds(mId)) {
                        val imp = ManifoldPoints.getAppliedImpulse(ptId).toDouble()
                        if (imp <= 0.0) continue
                        ManifoldPoints.getNormalWorldOnB(ptId, normalB)
                        val ny = normalB.y * sign
                        if (ny >= 0.40) {
                            groundImpulses[wIdx] += imp
                            gnX[wIdx] += normalB.x * sign * imp; gnY[wIdx] += ny * imp; gnZ[wIdx] += normalB.z * sign * imp
                        }
                    }
                }
                val post = query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO))
                val p = post.position(); val v = post.velocity()
                val spd = hypot(v.x(), v.z())
                val acc = (spd - prevSpd) / dt
                val fNow = query.direction(-1, Vector3d(0.0, 0.0, 1.0))
                val pitchDeg = Math.toDegrees(asin(fNow.y().coerceIn(-1.0, 1.0)))
                if (p.z() in 22.0..25.0) preSpd = max(preSpd, spd)
                if (p.z() in 25.5..33.0) minRamp = min(minRamp, spd)
                if (p.z() in 30.0..48.0 && acc > maxAccAfterCrest) maxAccAfterCrest = acc
                if (p.y() > maxY) maxY = p.y()
                if (pitchDeg > maxPitch) maxPitch = pitchDeg
                prevSpd = spd
            }
            return LavSlopeResult(preSpd, minRamp, maxY - (restY + 1.0), maxPitch, maxAccAfterCrest)
        } finally {
            attachments.reversed().forEach { it.close() }
            space.removeMultiBody(tree)
            space.destroy()
        }
    }

    @Test
    fun trackedVehiclesClimbContinuousGentleTerracesWithOneBlockLandingsAndSingleStepsStrongly() {
        data class ClimbMetrics(
            val endZ: Double,
            val endY: Double,
            val maxY: Double,
            val restY: Double,
            val minClimbV: Double,
            val avgClimbV: Double,
            val slowSteps: Int,
            val maxV: Double,
            val maxSpeedMps: Double,
        )

        fun runProductionTrackedClimb(
            vehicleName: String,
            boxes: List<TerrainBox>,
            climbWindowZ: ClosedFloatingPointRange<Double>,
            steps: Int = 420,
        ): ClimbMetrics {
            val spec = harness.compileTracked("superbwarfare:$vehicleName")
            val rigData = harness.loadUpstreamTrackedRig(vehicleName, spec)
            val terrain = spec.terrain.forVehicle(vehiclePhysics("$vehicleName.json").bulletRamps, tracked = true)
            val plan = TrackedTerrainMeshPlanner.build(boxes, terrain, -10.0, -1.0, -12.0, 910L, rampGate = RampGate.WORLD)
            AnimatedBeltNativePhysicsTest.Rig(spec, emptyList(), terrainPlan = plan, gun = rigData.gun, hullParts = rigData.hullParts).use { rig ->
                rig.tree.baseCollider.friction = 0.05f
                val dt = rig.dt
                val baseInertiaX = linkMaterial(rig.tree.baseCollider.collisionShape, spec.sprungAssemblyMassKg.toFloat()).inertia().x()
                repeat(45) { rig.step() }
                val restY = rig.query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO)).position().y()
                val controller = TrackedDriveController.Controller()
                val leftMotion = TrackedContactDrive.SupportMotion()
                val rightMotion = TrackedContactDrive.SupportMotion()
                var frontGrounded = true; var rearGrounded = true; var airborneS = 0.0
                var maxY = restY; var minClimbV = Double.POSITIVE_INFINITY; var maxV = 0.0
                var climbVSum = 0.0; var climbVCount = 0; var slowSteps = 0

                for (step in 0 until steps) {
                    rig.tree.clearForcesAndTorques()
                    val kin = rig.query.kinematics()
                    val base = kin.point(-1, Vector3d.ZERO)
                    val fwd = kin.direction(-1, Vector3d(0.0, 0.0, 1.0))
                    val axle = kin.direction(-1, Vector3d(1.0, 0.0, 0.0))
                    val up = kin.direction(-1, Vector3d(0.0, 1.0, 0.0))
                    val centerSpeed = base.velocity().dot(fwd)
                    val axleSpeed = base.angularVelocity().cross(axle).dot(fwd)
                    val rawRise = leftMotion.combinedRise(rightMotion)
                    val aheadRise = plan.surface?.aheadTerrainRise(
                        base.position().x(), base.position().y() - 0.85, base.position().z(), fwd.x(), fwd.z(),
                    ) ?: 0.0
                    val crestUnload = GroundDynamicsControl.shouldCrestUnload(
                        throttle = 1.0,
                        centerSpeedMps = centerSpeed,
                        velWorldY = base.velocity().y(),
                        frontGrounded = frontGrounded,
                        rearGrounded = rearGrounded,
                        supportRise = rawRise,
                        aheadTerrainRise = aheadRise,
                    )
                    val pitchRate = base.angularVelocity().dot(axle)
                    val lSpdFull = leftMotion.speedMps(base.velocity(), base.angularVelocity(), centerSpeed + axleSpeed * spec.side(TrackedSide.LEFT).belt.centerPlaneX)
                    val rSpdFull = rightMotion.speedMps(base.velocity(), base.angularVelocity(), centerSpeed + axleSpeed * spec.side(TrackedSide.RIGHT).belt.centerPlaneX)
                    val lSpd = TrackedContactDrive.conservativeDriveSpeed(
                        1f,
                        leftMotion.speedMps(base.velocity(), base.angularVelocity(), centerSpeed + axleSpeed * spec.side(TrackedSide.LEFT).belt.centerPlaneX, up),
                        lSpdFull,
                        pitchRate,
                    )
                    val rSpd = TrackedContactDrive.conservativeDriveSpeed(
                        1f,
                        rightMotion.speedMps(base.velocity(), base.angularVelocity(), centerSpeed + axleSpeed * spec.side(TrackedSide.RIGHT).belt.centerPlaneX, up),
                        rSpdFull,
                        pitchRate,
                    )
                    val demand = TrackedContactKernel.resolve(
                        controller,
                        TrackedVehicleRuntime.DriveCommand(throttle = 1f, steer = 0f, brake = false, powered = true),
                        spec.drivetrain, dt, lSpd to rSpd, supportRise = if (crestUnload) 0.0 else rawRise, hullSpeedMps = centerSpeed,
                        unilateralDrive = true,
                    )
                    val flatHsCap = (spec.drivetrain.accelMps2 ?: 3.5) * dt
                    val flatHs = abs(rawRise) <= 0.06 && abs(centerSpeed) > 10.0
                    rig.driveSpeedMps = demand.targetSpeedMps
                    rig.steadyDriveSpeedMps = demand.leftSteadySpeedMps
                    rig.assistPathTraction = !crestUnload
                    rig.pathMaxStepDeltaMps = if (flatHs) flatHsCap else Double.POSITIVE_INFINITY

                    val rot = rig.tree.baseCollider.getPhysicsRotation(null).joml().normalize()
                    GroundDynamicsControl.computeCrestDamping(
                        rig.totalMassKg, 9.81, baseInertiaX, rot,
                        base.velocity().x(), base.velocity().y(), base.velocity().z(),
                        base.angularVelocity().x(), base.angularVelocity().y(), base.angularVelocity().z(),
                        airborneS, frontGrounded, rearGrounded, abs(rawRise) > 0.10, false, 0.0,
                        aheadTerrainRise = aheadRise, supportSlopeRise = rawRise,
                    )?.let { w ->
                        if (w.forceWorld.lengthSquared() > 0f) rig.tree.addBaseForce(w.forceWorld)
                        if (w.torqueWorld.lengthSquared() > 0f) rig.tree.addBaseTorque(w.torqueWorld)
                    }
                    leftMotion.begin(base.position().toMinecraft())
                    rightMotion.begin(base.position().toMinecraft())
                    rig.step()

                    frontGrounded = false; rearGrounded = false
                    val fwdMc = fwd.toMinecraft(); val axleMc = axle.toMinecraft()
                    val normalB = Vector3f(); val posA = Vector3f()
                    val basePos = rig.query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO)).position().toMinecraft()
                    for (mId in rig.space.listManifoldIds()) {
                        val bA = PersistentManifolds.getBodyAId(mId); val bB = PersistentManifolds.getBodyBId(mId)
                        val sideA = rig.colliderToSide[bA]; val sideB = rig.colliderToSide[bB]
                        val sideRig = sideA ?: sideB ?: continue
                        val sign = if (sideA != null) 1.0 else -1.0
                        val motion = if (sideRig.side == TrackedSide.LEFT) leftMotion else rightMotion
                        for (ptId in PersistentManifolds.listPointIds(mId)) {
                            val imp = ManifoldPoints.getAppliedImpulse(ptId).toDouble()
                            if (imp <= 0.0) continue
                            ManifoldPoints.getNormalWorldOnB(ptId, normalB)
                            val n = Vec3(normalB.x * sign, normalB.y * sign, normalB.z * sign)
                            if (!TrackedContactDrive.hasSupport(n.y, 0f)) continue
                            if (sideA != null) ManifoldPoints.getPositionWorldOnA(ptId, posA) else ManifoldPoints.getPositionWorldOnB(ptId, posA)
                            val pt = Vec3(posA.x.toDouble(), posA.y.toDouble(), posA.z.toDouble())
                            if (pt.subtract(basePos).dot(fwdMc) >= 0.0) frontGrounded = true else rearGrounded = true
                            val t = TrackedContactDrive.beltDirection(n, axleMc, fwdMc) ?: continue
                            motion.record(pt, t, imp)
                        }
                    }
                    if (frontGrounded || rearGrounded) airborneS = 0.0 else airborneS += dt
                    val post = rig.query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO))
                    val p = post.position(); val v = post.velocity()
                    val spd = hypot(v.x(), v.z())
                    if (p.y() > maxY) maxY = p.y()
                    if (spd > maxV) maxV = spd
                    if (step >= 30 && p.z() in climbWindowZ) {
                        minClimbV = min(minClimbV, spd)
                        climbVSum += spd
                        climbVCount++
                        if (spd < 1.0) slowSteps++
                    }
                }
                val end = rig.query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO)).position()
                val avgClimbV = if (climbVCount > 0) climbVSum / climbVCount else 0.0
                return ClimbMetrics(end.z(), end.y(), maxY, restY, minClimbV, avgClimbV, slowSteps, maxV, spec.drivetrain.maxSpeedMps)
            }
        }

        // 1 格高度连续缓坡夹 1 格宽平台（每 3 格升高 1 格：2 格底边缓坡 + 1 格宽平平台，连升 5 级，顶平台延伸至 z=85）
        fun gentleTerraceWith1BlockLanding(startZ: Int): List<TerrainBox> = buildList {
            for (x in -5..5) for (z in -8..85) {
                val h = when {
                    z < startZ -> 0.0
                    z < startZ + 3 -> 1.0
                    z < startZ + 6 -> 2.0
                    z < startZ + 9 -> 3.0
                    z < startZ + 12 -> 4.0
                    else -> 5.0
                }
                add(TerrainBox(x.toDouble(), -1.0, z.toDouble(), x + 1.0, h, z + 1.0))
            }
        }
        // 连续无平台 2:1 缓坡（每 2 格升高 1 格，连升 5 级，顶平台延伸至 z=85）
        fun continuous2to1Terrace(startZ: Int): List<TerrainBox> = buildList {
            for (x in -5..5) for (z in -8..85) {
                val h = when {
                    z < startZ -> 0.0
                    z < startZ + 2 -> 1.0
                    z < startZ + 4 -> 2.0
                    z < startZ + 6 -> 3.0
                    z < startZ + 8 -> 4.0
                    else -> 5.0
                }
                add(TerrainBox(x.toDouble(), -1.0, z.toDouble(), x + 1.0, h, z + 1.0))
            }
        }
        val step1Close = buildList {
            for (x in -5..5) for (z in -8..55) {
                add(TerrainBox(x.toDouble(), -1.0, z.toDouble(), x + 1.0, if (z >= 5) 1.0 else 0.0, z + 1.0))
            }
        }

        val gentleRest = gentleTerraceWith1BlockLanding(5)
        val gentleRunup = gentleTerraceWith1BlockLanding(16)
        val cont21Runup = continuous2to1Terrace(16)

        val failures = ArrayList<String>()
        // 全部 8 款履带载具在「1 格高度连续缓坡夹 1 格宽平台」静止贴坡起步全覆盖
        for (veh in listOf("bmp_2", "bradley", "ztz_99a", "m_1a_2", "t_90a", "plz_05", "prism_tank", "yx_100")) {
            val rest = runProductionTrackedClimb(veh, gentleRest, 2.0..18.0, steps = 420)
            val restJump = rest.maxY - (rest.restY + 5.0)
            println("[tracked-climb|$veh|gentle-1blk-plat-rest] endZ=${"%.2f".format(rest.endZ)} endY=${"%.2f".format(rest.endY)} jumpAboveTop=${"%.3f".format(restJump)} minClimbV=${"%.2f".format(rest.minClimbV)} avgClimbV=${"%.2f".format(rest.avgClimbV)} slowSteps=${rest.slowSteps} maxV=${"%.2f".format(rest.maxV)}/${"%.1f".format(rest.maxSpeedMps)}")
            if (rest.endZ < 25.0 || rest.endY < 5.8) failures += "$veh rest failed to crest: $rest"
            if (rest.avgClimbV < 3.0) failures += "$veh rest avgClimbV too low: ${rest.avgClimbV}"
            if (rest.slowSteps > 15) failures += "$veh rest stalled too long (${rest.slowSteps} steps < 1 m/s)"
            if (restJump > 0.75) failures += "$veh rest jumped too high: $restJump"
            if (rest.maxV > rest.maxSpeedMps + 0.6) failures += "$veh rest exceeded maxSpeed: ${rest.maxV} > ${rest.maxSpeedMps}"
        }
        // 三款主力代表车型（轻型步战/中型主战/重型主战）中高速助跑驶入连续缓坡夹 1 格宽平台
        for (veh in listOf("bmp_2", "ztz_99a", "m_1a_2")) {
            val runup = runProductionTrackedClimb(veh, gentleRunup, 14.0..30.0, steps = 420)
            val runupJump = runup.maxY - (runup.restY + 5.0)
            println("[tracked-climb|$veh|gentle-1blk-plat-runup] endZ=${"%.2f".format(runup.endZ)} endY=${"%.2f".format(runup.endY)} jumpAboveTop=${"%.3f".format(runupJump)} minClimbV=${"%.2f".format(runup.minClimbV)} avgClimbV=${"%.2f".format(runup.avgClimbV)} slowSteps=${runup.slowSteps} maxV=${"%.2f".format(runup.maxV)}/${"%.1f".format(runup.maxSpeedMps)}")
            if (runup.endZ < 36.0 || runup.endY < 5.8) failures += "$veh runup failed to crest: $runup"
            if (runup.minClimbV < 3.0 || runup.avgClimbV < 4.5) failures += "$veh runup speed too low: min=${runup.minClimbV} avg=${runup.avgClimbV}"
            if (runup.slowSteps > 0) failures += "$veh runup unexpectedly stalled (${runup.slowSteps} steps)"
            if (runupJump > 0.75) failures += "$veh runup jumped too high: $runupJump"
            if (runup.maxV > runup.maxSpeedMps + 0.6) failures += "$veh runup exceeded maxSpeed: ${runup.maxV} > ${runup.maxSpeedMps}"
        }

        val s1Bmp = runProductionTrackedClimb("bmp_2", step1Close, 2.0..8.0, steps = 300)
        println("[tracked-climb|bmp_2|1blk-rest] endZ=${"%.2f".format(s1Bmp.endZ)} endY=${"%.2f".format(s1Bmp.endY)} minClimbV=${"%.2f".format(s1Bmp.minClimbV)} avgClimbV=${"%.2f".format(s1Bmp.avgClimbV)}")
        if (s1Bmp.endZ < 22.0 || s1Bmp.endY < 1.9 || s1Bmp.minClimbV < 2.2) failures += "bmp_2 1blk rest too slow: $s1Bmp"

        val cont99a = runProductionTrackedClimb("ztz_99a", cont21Runup, 14.0..28.0, steps = 360)
        val contJump = cont99a.maxY - (cont99a.restY + 5.0)
        println("[tracked-climb|ztz_99a|cont-2to1-runup] endZ=${"%.2f".format(cont99a.endZ)} endY=${"%.2f".format(cont99a.endY)} jumpAboveTop=${"%.3f".format(contJump)} minClimbV=${"%.2f".format(cont99a.minClimbV)} avgClimbV=${"%.2f".format(cont99a.avgClimbV)}")
        if (cont99a.endZ < 45.0 || cont99a.endY < 5.8 || cont99a.minClimbV < 7.0) failures += "ztz_99a cont 2:1 too slow: $cont99a"
        if (contJump > 1.35) failures += "ztz_99a cont 2:1 jump too high: $contJump"
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    @Test
    fun trackedVehiclesReverseDownGentleTerracesAndClimbHighSpeedWithoutStallOrTailBounce() {
        // 永久回归：连续 1 格高 2 格底边夹 1 格宽平台缓坡（每 3 格升 1 格，连升 5 级）
        // 覆盖：1) 坡中段停稳全倒档/半倒档退过最低一阶回到地板（严禁尾轮双边摩擦反刹锁死）；
        //      2) 顶平台倒车下坡退回地板（严禁 computeCrestDamping 倒车砸头撬尾弹跳）；
        //      3) 30 m 高速助跑正向冲该缓坡（保持高速通过性，消除 1 格平台误断电掉速）。
        fun terrace(startZ: Int): List<TerrainBox> = buildList {
            for (x in -10..10) for (z in -85..85) {
                val h = when {
                    z < startZ -> 0.0
                    z < startZ + 3 -> 1.0
                    z < startZ + 6 -> 2.0
                    z < startZ + 9 -> 3.0
                    z < startZ + 12 -> 4.0
                    else -> 5.0
                }
                add(TerrainBox(x.toDouble(), -1.0, z.toDouble(), x + 1.0, h, z + 1.0))
            }
        }

        data class TerraceRunResult(
            val endX: Double,
            val endZ: Double,
            val endY: Double,
            val revDampCount: Int,
            val revCrestUnloadCount: Int,
            val fwdMinClimbV: Double,
            val fwdMaxJump: Double,
            val maxV: Double,
            val maxSpeedMps: Double,
        )

        fun runPhases(
            veh: String,
            boxes: List<TerrainBox>,
            phases: List<Pair<Int, Float>>,
            fwdClimbWindowZ: ClosedFloatingPointRange<Double> = 28.5..46.0,
        ): TerraceRunResult {
            val spec = harness.compileTracked("superbwarfare:$veh")
            val rigData = harness.loadUpstreamTrackedRig(veh, spec)
            val terrain = spec.terrain.forVehicle(vehiclePhysics("$veh.json").bulletRamps, tracked = true)
            val plan = TrackedTerrainMeshPlanner.build(boxes, terrain, -12.0, -1.0, -90.0, 991L, rampGate = RampGate.WORLD)
            AnimatedBeltNativePhysicsTest.Rig(spec, emptyList(), terrainPlan = plan, gun = rigData.gun, hullParts = rigData.hullParts).use { rig ->
                rig.tree.baseCollider.friction = 0.05f
                val dt = rig.dt
                val baseInertiaX = linkMaterial(rig.tree.baseCollider.collisionShape, spec.sprungAssemblyMassKg.toFloat()).inertia().x()
                repeat(45) { rig.step() }
                val restY = rig.query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO)).position().y()
                val controller = TrackedDriveController.Controller()
                val leftMotion = TrackedContactDrive.SupportMotion()
                val rightMotion = TrackedContactDrive.SupportMotion()
                var frontGrounded = true; var rearGrounded = true; var airborneS = 0.0
                var revDampCount = 0; var revCuCount = 0
                var fwdMinClimbV = Double.POSITIVE_INFINITY
                var maxY = restY; var maxV = 0.0

                for ((phaseSteps, throttle) in phases) {
                    for (ps in 0 until phaseSteps) {
                        rig.tree.clearForcesAndTorques()
                        val kin = rig.query.kinematics()
                        val base = kin.point(-1, Vector3d.ZERO)
                        val fwd = kin.direction(-1, Vector3d(0.0, 0.0, 1.0))
                        val axle = kin.direction(-1, Vector3d(1.0, 0.0, 0.0))
                        val up = kin.direction(-1, Vector3d(0.0, 1.0, 0.0))
                        val centerSpeed = base.velocity().dot(fwd)
                        val axleSpeed = base.angularVelocity().cross(axle).dot(fwd)
                        val rawRise = leftMotion.combinedRise(rightMotion)
                        val aheadRise = plan.surface?.aheadTerrainRise(
                            base.position().x(), base.position().y() - 0.85, base.position().z(), fwd.x(), fwd.z(),
                        ) ?: 0.0
                        val crestUnload = GroundDynamicsControl.shouldCrestUnload(
                            throttle = throttle.toDouble(),
                            centerSpeedMps = centerSpeed,
                            velWorldY = base.velocity().y(),
                            frontGrounded = frontGrounded,
                            rearGrounded = rearGrounded,
                            supportRise = rawRise,
                            aheadTerrainRise = aheadRise,
                        )
                        if (throttle < 0f && crestUnload) revCuCount++
                        val pitchRate = base.angularVelocity().dot(axle)
                        val lSpdFull = leftMotion.speedMps(base.velocity(), base.angularVelocity(), centerSpeed + axleSpeed * spec.side(TrackedSide.LEFT).belt.centerPlaneX)
                        val rSpdFull = rightMotion.speedMps(base.velocity(), base.angularVelocity(), centerSpeed + axleSpeed * spec.side(TrackedSide.RIGHT).belt.centerPlaneX)
                        val lSpd = TrackedContactDrive.conservativeDriveSpeed(
                            throttle,
                            leftMotion.speedMps(base.velocity(), base.angularVelocity(), centerSpeed + axleSpeed * spec.side(TrackedSide.LEFT).belt.centerPlaneX, up),
                            lSpdFull,
                            pitchRate,
                        )
                        val rSpd = TrackedContactDrive.conservativeDriveSpeed(
                            throttle,
                            rightMotion.speedMps(base.velocity(), base.angularVelocity(), centerSpeed + axleSpeed * spec.side(TrackedSide.RIGHT).belt.centerPlaneX, up),
                            rSpdFull,
                            pitchRate,
                        )
                        val demand = TrackedContactKernel.resolve(
                            controller,
                            TrackedVehicleRuntime.DriveCommand(throttle = throttle, steer = 0f, brake = throttle == 0f, powered = true),
                            spec.drivetrain, dt, lSpd to rSpd, supportRise = if (crestUnload) 0.0 else rawRise, hullSpeedMps = centerSpeed,
                            unilateralDrive = true,
                        )
                        val flatHsCap = (spec.drivetrain.accelMps2 ?: 3.5) * dt
                        val flatHs = abs(rawRise) <= 0.06 && abs(centerSpeed) > 10.0
                        rig.driveSpeedMps = demand.leftTargetSpeedMps
                        rig.steadyDriveSpeedMps = demand.leftSteadySpeedMps
                        rig.assistPathTraction = !crestUnload && throttle != 0f
                        rig.pathMaxStepDeltaMps = if (flatHs) flatHsCap else Double.POSITIVE_INFINITY

                        val rot = rig.tree.baseCollider.getPhysicsRotation(null).joml().normalize()
                        GroundDynamicsControl.computeCrestDamping(
                            rig.totalMassKg, 9.81, baseInertiaX, rot,
                            base.velocity().x(), base.velocity().y(), base.velocity().z(),
                            base.angularVelocity().x(), base.angularVelocity().y(), base.angularVelocity().z(),
                            airborneS, frontGrounded, rearGrounded, abs(rawRise) > 0.10, false, 0.0,
                            aheadTerrainRise = aheadRise, supportSlopeRise = rawRise,
                        )?.let { w ->
                            if (throttle < 0f && centerSpeed < -0.5) revDampCount++
                            if (w.forceWorld.lengthSquared() > 0f) rig.tree.addBaseForce(w.forceWorld)
                            if (w.torqueWorld.lengthSquared() > 0f) rig.tree.addBaseTorque(w.torqueWorld)
                        }
                        leftMotion.begin(base.position().toMinecraft())
                        rightMotion.begin(base.position().toMinecraft())
                        rig.step()

                        frontGrounded = false; rearGrounded = false
                        val fwdMc = fwd.toMinecraft(); val axleMc = axle.toMinecraft()
                        val normalB = Vector3f(); val posA = Vector3f()
                        val basePos = rig.query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO)).position().toMinecraft()
                        for (mId in rig.space.listManifoldIds()) {
                            val bA = PersistentManifolds.getBodyAId(mId); val bB = PersistentManifolds.getBodyBId(mId)
                            val sideA = rig.colliderToSide[bA]; val sideB = rig.colliderToSide[bB]
                            val sideRig = sideA ?: sideB ?: continue
                            val sign = if (sideA != null) 1.0 else -1.0
                            val motion = if (sideRig.side == TrackedSide.LEFT) leftMotion else rightMotion
                            for (ptId in PersistentManifolds.listPointIds(mId)) {
                                val imp = ManifoldPoints.getAppliedImpulse(ptId).toDouble()
                                if (imp <= 0.0) continue
                                ManifoldPoints.getNormalWorldOnB(ptId, normalB)
                                val n = Vec3(normalB.x * sign, normalB.y * sign, normalB.z * sign)
                                if (!TrackedContactDrive.hasSupport(n.y, 0f)) continue
                                if (sideA != null) ManifoldPoints.getPositionWorldOnA(ptId, posA) else ManifoldPoints.getPositionWorldOnB(ptId, posA)
                                val pt = Vec3(posA.x.toDouble(), posA.y.toDouble(), posA.z.toDouble())
                                if (pt.subtract(basePos).dot(fwdMc) >= 0.0) frontGrounded = true else rearGrounded = true
                                val t = TrackedContactDrive.beltDirection(n, axleMc, fwdMc) ?: continue
                                motion.record(pt, t, imp)
                            }
                        }
                        if (frontGrounded || rearGrounded) airborneS = 0.0 else airborneS += dt
                        val post = rig.query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO))
                        val p = post.position(); val v = post.velocity()
                        val spd = hypot(v.x(), v.z())
                        if (p.y() > maxY) maxY = p.y()
                        if (spd > maxV) maxV = spd
                        if (throttle > 0f && p.z() in fwdClimbWindowZ) {
                            fwdMinClimbV = min(fwdMinClimbV, v.dot(fwd))
                        }
                    }
                }
                val end = rig.query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO)).position()
                return TerraceRunResult(end.x(), end.z(), end.y(), revDampCount, revCuCount, fwdMinClimbV, maxY - (restY + 5.0), maxV, spec.drivetrain.maxSpeedMps)
            }
        }

        val t10 = terrace(10)
        val t30 = terrace(30)
        val failures = ArrayList<String>()

        for (veh in listOf("ztz_99a", "m_1a_2", "bmp_2", "bradley")) {
            val midFull = runPhases(veh, t10, listOf(140 to 1f, 20 to 0f, 300 to -1f))
            println("[terrace-rev|$veh|mid-rev1.0] endX=${"%.2f".format(midFull.endX)} endZ=${"%.2f".format(midFull.endZ)} endY=${"%.2f".format(midFull.endY)} revDamp=${midFull.revDampCount} revCu=${midFull.revCrestUnloadCount}")
            if (midFull.endZ > -12.0 || midFull.endY !in 0.85..1.30 || abs(midFull.endX) > 9.5) failures += "$veh mid-rev1.0 stalled or drifted: $midFull"
            if (midFull.revDampCount > 0 || midFull.revCrestUnloadCount > 0) failures += "$veh mid-rev1.0 triggered crest damping/unload in reverse: $midFull"

            val midHalf = runPhases(veh, t10, listOf(220 to 1f, 30 to 0f, 360 to -0.5f))
            println("[terrace-rev|$veh|mid-rev0.5] endX=${"%.2f".format(midHalf.endX)} endZ=${"%.2f".format(midHalf.endZ)} endY=${"%.2f".format(midHalf.endY)} revDamp=${midHalf.revDampCount} revCu=${midHalf.revCrestUnloadCount}")
            if (midHalf.endZ > 0.0 || midHalf.endY !in 0.85..1.30 || abs(midHalf.endX) > 9.5) failures += "$veh mid-rev0.5 stalled or drifted: $midHalf"
            if (midHalf.revDampCount > 0 || midHalf.revCrestUnloadCount > 0) failures += "$veh mid-rev0.5 triggered crest damping/unload in reverse: $midHalf"

            val topFull = runPhases(veh, t10, listOf(360 to 1f, 30 to 0f, 420 to -1f))
            println("[terrace-rev|$veh|top-rev1.0] endX=${"%.2f".format(topFull.endX)} endZ=${"%.2f".format(topFull.endZ)} endY=${"%.2f".format(topFull.endY)} revDamp=${topFull.revDampCount} revCu=${topFull.revCrestUnloadCount}")
            if (topFull.endZ > -15.0 || topFull.endY !in 0.85..1.30 || abs(topFull.endX) > 9.5) failures += "$veh top-rev1.0 failed to descend cleanly onto floor: $topFull"
            if (topFull.revDampCount > 0 || topFull.revCrestUnloadCount > 0) failures += "$veh top-rev1.0 triggered crest damping/unload in reverse: $topFull"
        }

        for (veh in listOf("ztz_99a", "m_1a_2", "bmp_2")) {
            val hs = runPhases(veh, t30, listOf(420 to 1f), fwdClimbWindowZ = 28.5..46.0)
            println("[terrace-hs30|$veh|fwd] endZ=${"%.2f".format(hs.endZ)} endY=${"%.2f".format(hs.endY)} fwdMinClimbV=${"%.2f".format(hs.fwdMinClimbV)} jumpAboveTop=${"%.3f".format(hs.fwdMaxJump)} maxV=${"%.2f".format(hs.maxV)}/${"%.1f".format(hs.maxSpeedMps)}")
            val minV = if (veh == "bmp_2") 6.4 else 7.2
            if (hs.endZ < 60.0 || hs.endY < 5.8) failures += "$veh HS30 failed to crest strongly: $hs"
            if (hs.fwdMinClimbV < minV) failures += "$veh HS30 dropped speed too much on gentle terrace: ${hs.fwdMinClimbV}"
            if (hs.fwdMaxJump > 1.05) failures += "$veh HS30 jumped too high: ${hs.fwdMaxJump}"
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    @Test
    fun wheeledVehiclesClimbSingleStepsAndGentleTerracesStronglyAndReverseCleanly() {
        val modelsDir = File("src/main/resources/assets/superbwarfare/models/bedrock/vehicle")
        data class LoadedWheeled(
            val id: String,
            val massKg: Float,
            val topSpeedMps: Double,
            val revSpeedMps: Double,
            val settings: VehiclePhysicsSettings,
            val hullParts: List<CollisionPart>,
            val stations: List<WheelStationSpec>,
        )
        data class WheeledRunResult(
            val endX: Double,
            val endZ: Double,
            val endY: Double,
            val restY: Double,
            val maxY: Double,
            val minClimbV: Double,
            val avgClimbV: Double,
            val maxPitchDeg: Double,
            val revDampCount: Int,
            val revCuCount: Int,
        )

        fun loadWheeled(shortId: String): LoadedWheeled {
            val root = vehicleJsonObject("$shortId.json")
            val obb = root["OBB"]?.let { json.decodeFromJsonElement(ListSerializer(OBBInfo.serializer()), it) } ?: emptyList()
            val turrets = root["Turrets"]?.let { json.decodeFromJsonElement(ListSerializer(TurretInfo.serializer()), it) } ?: emptyList()
            val engineType = json.decodeFromJsonElement(EngineType.serializer(), root.getValue("EngineType"))
            val settings = root["Physics"]?.let { json.decodeFromJsonElement(VehiclePhysicsSettings.serializer(), it) }
                ?: VehiclePhysicsSettings()
            val engInfo = root.getValue("EngineInfo").jsonObject
            val maxFwd = (engInfo["MaxForwardSpeedRate"]?.jsonPrimitive?.doubleOrNull ?: 1.0) * 20.0
            val maxRev = (engInfo["MaxBackwardSpeedRate"]?.jsonPrimitive?.doubleOrNull ?: 0.5) * 20.0
            val massKg = (root["Mass"]?.jsonPrimitive?.doubleOrNull ?: 3.0).toFloat() * 1000f
            val terrainCompat = root["TerrainCompat"]?.jsonArray?.map { arr ->
                val a = arr.jsonArray
                Vec3(a[0].jsonPrimitive.doubleOrNull!!, a[1].jsonPrimitive.doubleOrNull!!, a[2].jsonPrimitive.doubleOrNull!!)
            } ?: emptyList()
            val geoFile = File(modelsDir, "$shortId.geo.json")
            val skeleton = if (geoFile.exists()) VehicleSkeleton(JsonParser.parseString(geoFile.readText()).asJsonObject, null) else null
            val collision = obb.firstOrNull { it.part == OBB.Part.COLLISION }
            val layout = GroundVehicleLayouts.resolve(
                engine = engineType,
                collision = collision,
                obb = obb,
                com = settings.centerOfMassOffset,
                terrainCompat = terrainCompat,
                fallbackOrigin = Vec3(0.0, 0.45, 0.0),
                boneCubes = { skeleton?.bindCubes(it) },
            ).layout ?: error("Failed wheeled layout for $shortId")
            val hullParts = VehiclePhysics.resolveLocalCollisionParts(
                obbSource = obb,
                engineType = engineType,
                turrets = turrets,
                collision = collision,
                settings = settings,
                vehicleId = "superbwarfare:$shortId",
                fallbackWidth = 0.9,
                fallbackHeight = 0.9,
                bindCubes = { skeleton?.bindCubes(it) },
                isBoneUnder = { b, a -> skeleton?.isDescendantOf(b, a) == true },
            )
            return LoadedWheeled(shortId, massKg, maxFwd, maxRev, settings, hullParts, layout.stations)
        }

        fun runWheeledPhases(
            veh: LoadedWheeled,
            boxes: List<TerrainBox>,
            phases: List<Pair<Int, Double>>,
            windowZ: ClosedFloatingPointRange<Double>,
        ): WheeledRunResult {
            val baseDef = WheeledTerrain.definitionFor(veh.massKg, veh.stations.size)
            val policy = CompiledTerrain.compile(baseDef).forVehicle(veh.settings.bulletRamps, tracked = false)
            val plan = TrackedTerrainMeshPlanner.build(boxes, policy, -12.0, -1.0, -80.0, 995L, rampGate = RampGate.WORLD)
            val settings = veh.settings
            val stations = veh.stations
            val dt = 1.0 / MultiBodySteps.LEVEL_STEP_HZ
            val nWheels = stations.size
            val tileByCollider = HashMap<Long, TrackedTerrainTiles.Tile>()
            val groundImpulses = DoubleArray(nWheels)
            val gnX = DoubleArray(nWheels); val gnY = DoubleArray(nWheels); val gnZ = DoubleArray(nWheels)
            val colliderToWheel = HashMap<Long, Int>()
            var hullColliderId = 0L

            val space = object : MultiBodySpace(Vector3f(-120f, -100f, -120f), Vector3f(120f, 100f, 120f), PhysicsSpace.BroadphaseType.DBVT) {
                override fun needsCollision(a: PhysicsCollisionObject?, b: PhysicsCollisionObject?) = a != null && b != null && a.isStatic != b.isStatic
                override fun onContactConceived(pointId: Long, manifoldId: Long, a: PhysicsCollisionObject, b: PhysicsCollisionObject): Boolean { handle(pointId, a, b); return true }
                override fun onContactProcessed(a: PhysicsCollisionObject, b: PhysicsCollisionObject, pointId: Long) { handle(pointId, a, b) }
                private fun handle(pointId: Long, a: PhysicsCollisionObject, b: PhysicsCollisionObject) {
                    val objIsA = !a.isStatic
                    val terrainBody = if (objIsA) b else a
                    val tile = tileByCollider[terrainBody.nativeId()]
                    val surf = plan.surface
                    if (tile != null && surf != null) {
                        val triIndex = if (objIsA) ManifoldPoints.getIndex1(pointId) else ManifoldPoints.getIndex0(pointId)
                        if (triIndex in 0 until tile.triangleCount) {
                            val idx = triIndex * 3
                            val fn = Vector3f(tile.normals[idx], tile.normals[idx + 1], tile.normals[idx + 2])
                            if (fn.lengthSquared() > 1e-6f) TrackedLocalTerrainController.adjustInternalEdgeContact(fn, surf, pointId, objIsA)
                        }
                    }
                    val selfObj = if (objIsA) a else b
                    when {
                        colliderToWheel.containsKey(selfObj.nativeId()) -> ManifoldPoints.setCombinedFriction(pointId, 0f)
                        selfObj.nativeId() == hullColliderId -> ManifoldPoints.setCombinedFriction(pointId, WheeledTreeRuntime.HULL_TERRAIN_FRICTION)
                    }
                }
            }
            space.solverInfo.setMode(SolverMode.SIMD or SolverMode.WarmStart or SolverMode.CacheFriendly or SolverMode.CacheDirection or SolverMode.ArticulatedWarmStart or SolverMode.Interleave or SolverMode.Use2Directions)
            space.solverInfo.setNumIterations(20)
            space.setGravity(Vector3f(0f, -9.81f, 0f))

            for (tile in plan.tiles.values) {
                val count = tile.vertices.size / 3
                val pts = Array(count) { i -> Vector3f(tile.vertices[i * 3], tile.vertices[i * 3 + 1], tile.vertices[i * 3 + 2]) }
                val shape = MeshCollisionShape(true, IndexedMesh(pts, IntArray(count) { it })).apply { margin = TrackedTerrainMeshProxyRuntime.MESH_MARGIN }
                val body = PhysicsRigidBody(shape, 0f).apply { friction = 0.5f; restitution = 0f; setPhysicsLocation(Vector3f(tile.key.originX.toFloat(), tile.key.originY.toFloat(), tile.key.originZ.toFloat())) }
                space.addCollisionObject(body); tileByCollider[body.nativeId()] = tile
            }

            val hullShape = compoundBoxShape(veh.hullParts)!!
            val vPlan = VehicleMassPlan.wheeled(veh.massKg, settings, false, true, null, null)
            val links = ArrayList<MultiBodyDefinition.Link>()
            val pts = stations.map { WheelPlanPoint(it.center.x, it.center.z) }
            val steerGeom = SteeringGeometry.of(pts)!!
            val suspLinks = IntArray(nWheels); val wheelLinks = IntArray(nWheels)
            val staticLoads = staticWheelLoads(pts, vPlan.chassisMassKg.toDouble() * 9.81, 0.0, 0.0)
            for ((idx, st) in stations.withIndex()) {
                val steered = idx in steerGeom.steered
                val m = vPlan.wheelMassKg.toDouble() / nWheels
                val sMass = if (steered) m * 0.3 else m
                val sProp = TrackedMassProperties.cylinder("w$idx", sMass, st.contactRadius, st.halfWidth, Vec3(1.0, 0.0, 0.0))
                val sLink = links.size
                links += MultiBodyDefinition.Link(MultiBodyDefinition.Material(sProp.massKg, sProp.inertiaKgM2.toArticulation()), MultiBodyDefinition.Joint.PRISMATIC, -1, Rotation3d.IDENTITY, Vector3d(0.0, 1.0, 0.0), st.center.toArticulation(), Vector3d.ZERO, true)
                suspLinks[idx] = sLink
                if (steered) {
                    val rProp = TrackedMassProperties.cylinder("rw$idx", m * 0.7, st.contactRadius, st.halfWidth, Vec3(1.0, 0.0, 0.0))
                    val wLink = links.size
                    links += MultiBodyDefinition.Link(MultiBodyDefinition.Material(rProp.massKg, rProp.inertiaKgM2.toArticulation()), MultiBodyDefinition.Joint.REVOLUTE, sLink, Rotation3d.IDENTITY, Vector3d(0.0, 1.0, 0.0), Vector3d.ZERO, Vector3d.ZERO, true)
                    wheelLinks[idx] = wLink
                } else wheelLinks[idx] = sLink
            }
            val baseMat = linkMaterial(hullShape, vPlan.chassisMassKg)
            val tree = MultiBodyDefinition(MultiBodyDefinition.Material(vPlan.chassisMassKg.toDouble(), baseMat.inertia()), false, true, links).create(settings.linearDamping.toDouble(), settings.angularDamping.toDouble())
            val lowestBottom = stations.minOf { it.center.y - it.contactRadius }
            MultiBodyInitialState.initialize(tree, Vector3d(0.0, -lowestBottom + 0.06, 0.0), Rotation3d.IDENTITY, Vector3d.ZERO, Vector3d.ZERO, DoubleArray(tree.countPositionVariables()), DoubleArray(tree.countDofs()))
            val hullCol = tree.addBaseCollider(hullShape).apply { friction = settings.friction; restitution = 0f }
            hullColliderId = hullCol.nativeId()

            val omega = 2.0 * PI * settings.wheelSuspensionFrequency
            val minWheelRadius = stations.minOf { it.contactRadius }
            val maxSafeTravel = (minWheelRadius * 0.72).coerceAtLeast(0.06)
            val limitUpM = min(max(settings.suspensionTravelUp.toDouble(), WheeledTreeRuntime.MIN_SAFE_COMPRESS_TRAVEL_M), maxSafeTravel)
            val limitDownM = min(settings.suspensionTravelDown.toDouble(), maxSafeTravel)
            val sagM = min(9.81 / (omega * omega), limitDownM * 0.55)
            val attachments = ArrayList<AutoCloseable>()
            for (i in 0 until nWheels) {
                val col = tree.getLink(wheelLinks[i]).addCollider(WheeledTreeRuntime.crownedWheelShape(stations[i].contactRadius, stations[i].halfWidth, 24)).apply { friction = 0f; restitution = 0f }
                colliderToWheel[col.nativeId()] = i
            }
            space.addMultiBody(tree)
            val ks = DoubleArray(nWheels); val extraDs = DoubleArray(nWheels); val mfs = DoubleArray(nWheels)
            for (i in 0 until nWheels) {
                val k = staticLoads[i] / sagM
                val d = 2.0 * settings.wheelSuspensionDampingRatio * sqrt(k * (staticLoads[i] / 9.81))
                val mf = max(settings.suspensionMaxForce.toDouble(), staticLoads[i] * 3.0)
                ks[i] = k; extraDs[i] = 2.0 * WheeledTreeRuntime.EXTRA_REBOUND_DAMPING_RATIO * sqrt(k * (staticLoads[i] / 9.81)); mfs[i] = mf
                attachments += MultiBodyAttachment.suspension(space, tree, suspLinks[i], k, d, -sagM, mf)
                attachments += MultiBodyAttachment.prismaticLimit(space, tree, suspLinks[i], -limitDownM, limitUpM, mf * dt)
            }
            val damperRows = Array(nWheels) { MultiBodyAttachment.weightedRow(space, tree).also { attachments += it } }
            val driveRows = Array(nWheels) { MultiBodyAttachment.weightedRow(space, tree).also { attachments += it } }
            val latRows = Array(nWheels) { MultiBodyAttachment.weightedRow(space, tree).also { attachments += it } }
            val steerRows = Array(nWheels) { i -> if (i in steerGeom.steered) MultiBodyAttachment.weightedRow(space, tree).also { attachments += it } else null }
            val query = MultiBodyQueries(space, tree).also { attachments += it }
            val unitW = doubleArrayOf(1.0)
            val steerGains = ServoGains.of(50.0, 6.0, 1.0)
            val normalB = Vector3f()

            try {
                repeat(40) { MultiBodySteps.stepLevel(space, StepFlag.contactConceived or StepFlag.contactProcessed) }
                val restY = query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO)).position().y()
                var minClimbV = Double.POSITIVE_INFINITY; var sumV = 0.0; var cntV = 0
                var maxY = restY; var maxPitch = 0.0; var revDamp = 0; var revCu = 0
                var airborneS = 0.0
                val frontThresholdZ = 0.5 * (steerGeom.frontZ + steerGeom.pivotZ)

                for ((phaseSteps, throttle) in phases) {
                    for (ps in 0 until phaseSteps) {
                        tree.clearForcesAndTorques()
                        val kin = query.kinematics()
                        val base = kin.point(-1, Vector3d.ZERO)
                        val up = kin.direction(-1, Vector3d(0.0, 1.0, 0.0))
                        val fwd = kin.direction(-1, Vector3d(0.0, 0.0, 1.0)).toMinecraft()
                        val baseFwdSpd = base.velocity().toMinecraft().dot(fwd)
                        val positions = kin.jointPositions(); val velocities = kin.jointVelocities()
                        var frontG = false; var rearG = false; var frontOnSlope = false; var rearOnSlope = false; var onSlope = false
                        val hSpd = hypot(base.velocity().x(), base.velocity().z())
                        for (i in 0 until nWheels) {
                            GroundDynamicsControl.updateAsymmetricSuspensionRow(
                                damperRows[i], suspLinks[i], positions[suspLinks[i]], velocities[suspLinks[i]],
                                limitUpM, ks[i], extraDs[i], mfs[i], dt, hSpd,
                            )
                            if (groundImpulses[i] > 0.0) {
                                val gn = Vec3(gnX[i], gnY[i], gnZ[i]).normalize()
                                if (gn.y >= WheeledTreeRuntime.SUPPORT_NORMAL_Y) {
                                    val isF = pts[i].z >= frontThresholdZ
                                    if (isF) frontG = true else rearG = true
                                    if (gn.y < 0.96) {
                                        onSlope = true
                                        if (isF) frontOnSlope = true else rearOnSlope = true
                                    }
                                }
                            }
                        }
                        if (frontG || rearG) airborneS = 0.0 else airborneS += dt
                        val crestUnload = throttle > WheeledTreeRuntime.COAST_THROTTLE &&
                            baseFwdSpd > 8.0 && !frontG && rearG &&
                            base.velocity().y() > max(2.2, baseFwdSpd * 0.28)
                        if (throttle < 0.0 && crestUnload) revCu++
                        val demand = if (throttle >= 0.0) throttle * veh.topSpeedMps else throttle * veh.revSpeedMps

                        var totalEffLoad = 0.0
                        for (i in 0 until nWheels) {
                            if (groundImpulses[i] > 0.0) {
                                val gn = Vec3(gnX[i], gnY[i], gnZ[i]).normalize()
                                if (gn.y >= WheeledTreeRuntime.SUPPORT_NORMAL_Y) {
                                    val staticImp = staticLoads[i] * dt
                                    totalEffLoad += min(groundImpulses[i], staticImp * WheeledTreeRuntime.MAX_EFFECTIVE_DRIVE_LOAD_MULTIPLE)
                                }
                            }
                        }
                        for (i in 0 until nWheels) {
                            steerRows[i]?.updateJointRow(intArrayOf(wheelLinks[i]), unitW, positions[wheelLinks[i]], steerGains.stiffness, steerGains.damping, -50000.0, 50000.0, 0.0)
                            if (groundImpulses[i] > 0.0) {
                                val gn = Vec3(gnX[i], gnY[i], gnZ[i]).normalize()
                                val heading = kin.direction(wheelLinks[i], Vector3d(0.0, 0.0, 1.0)).toMinecraft()
                                val tangent = heading.subtract(gn.scale(heading.dot(gn))).normalize()
                                val across = gn.cross(tangent).normalize()
                                val offset = gn.scale(-stations[i].contactRadius)
                                val local = Vector3d(offset.dot(kin.direction(wheelLinks[i], Vector3d(1.0, 0.0, 0.0)).toMinecraft()), offset.dot(kin.direction(wheelLinks[i], Vector3d(0.0, 1.0, 0.0)).toMinecraft()), offset.dot(heading))
                                val cs = kin.point(wheelLinks[i], local)
                                val at = cs.position()
                                val contactSpd = cs.velocity().toMinecraft().dot(tangent)
                                val upMc = up.toMinecraft()
                                val yawRate = base.angularVelocity().dot(up)
                                val rW = at.subtract(base.position()).toMinecraft()
                                val chassisTangSpd = base.velocity().toMinecraft().add(upMc.cross(rW).scale(yawRate)).dot(tangent)
                                val staticImp = staticLoads[i] * dt
                                val load = min(groundImpulses[i], staticImp * WheeledTreeRuntime.MAX_EFFECTIVE_DRIVE_LOAD_MULTIPLE)
                                val latLoad = min(groundImpulses[i], staticImp * WheeledTreeRuntime.MAX_EFFECTIVE_LAT_LOAD_MULTIPLE)
                                val tyreImpulse = settings.wheelTyreFriction.toDouble() * load
                                val minTorqueForWeight = staticLoads[i] * settings.wheelTyreFriction.toDouble() * WheeledTreeRuntime.MAX_EFFECTIVE_DRIVE_LOAD_MULTIPLE * stations[i].contactRadius
                                val torqueImpulse = max(settings.wheelDriveTorque.toDouble(), minTorqueForWeight) / stations[i].contactRadius * dt
                                val bound = min(tyreImpulse, torqueImpulse)
                                val cornerMass = (load / dt) / 9.81
                                val sharedMass = if (totalEffLoad > 1e-6) veh.massKg.toDouble() * (load / totalEffLoad) else cornerMass
                                val rollingB = settings.wheelRollingResistance.toDouble() * load
                                if (abs(throttle) < WheeledTreeRuntime.COAST_THROTTLE) {
                                    val brkTarget = com.atsuishio.superbwarfare.physics.wheeled.slewSurfaceSpeed(contactSpd, 0.0, settings.wheelAcceleration.toDouble(), settings.wheelBrakeDeceleration.toDouble(), dt)
                                    driveRows[i].updatePointRow(intArrayOf(suspLinks[i]), doubleArrayOf(at.x(), at.y(), at.z()), unitW, tangent.toArticulation(), 0.0, 1e-6, (cornerMass / dt) * WheeledTreeRuntime.DRIVE_SLIP_COMPLIANCE_GAIN, -bound, bound, brkTarget)
                                } else {
                                    val isFront = pts[i].z >= frontThresholdZ
                                    val cmd = computeActiveWheeledDriveRow(
                                        contactSpeed = contactSpd,
                                        chassisSpeed = chassisTangSpd,
                                        baseForwardSpeed = baseFwdSpd,
                                        demand = demand,
                                        tangentY = tangent.y,
                                        hullForwardY = fwd.y,
                                        normalY = gn.y,
                                        gravity = 9.81,
                                        accel = settings.wheelAcceleration.toDouble(),
                                        brake = settings.wheelBrakeDeceleration.toDouble(),
                                        dt = dt,
                                        cornerMassKg = cornerMass,
                                        sharedMassKg = sharedMass,
                                        boundNs = bound,
                                        rollingBoundNs = rollingB,
                                        staticImpulseNs = staticImp,
                                        onSlope = onSlope,
                                        crestingUnload = crestUnload,
                                        trailingAxle = if (demand >= 0.0) !isFront else isFront,
                                        leadGroundedOnSlope = if (demand >= 0.0) frontOnSlope else rearOnSlope,
                                    )
                                    driveRows[i].updatePointRow(intArrayOf(suspLinks[i]), doubleArrayOf(at.x(), at.y(), at.z()), unitW, tangent.toArticulation(), 0.0, 1e-6, (cornerMass / dt) * WheeledTreeRuntime.DRIVE_SLIP_COMPLIANCE_GAIN, cmd.lowerBoundNs, cmd.upperBoundNs, cmd.targetSpeedMps)
                                }
                                val latBound = settings.wheelLateralFriction.toDouble() * latLoad
                                latRows[i].updatePointRow(intArrayOf(suspLinks[i]), doubleArrayOf(at.x(), at.y(), at.z()), unitW, across.toArticulation(), 0.0, 1e-6, ((latLoad / dt) / 9.81 / dt) * 8.0, -latBound, latBound, 0.0)
                            } else {
                                driveRows[i].deactivateRow(); latRows[i].deactivateRow()
                            }
                        }
                        val rot = tree.baseCollider.getPhysicsRotation(null).joml().normalize()
                        GroundDynamicsControl.computeCrestDamping(
                            veh.massKg.toDouble(), 9.81, baseMat.inertia().x(), rot,
                            base.velocity().x(), base.velocity().y(), base.velocity().z(),
                            base.angularVelocity().x(), base.angularVelocity().y(), base.angularVelocity().z(),
                            airborneS, frontG, rearG, onSlope, false, 0.0,
                        )?.let { w ->
                            if (throttle < 0.0 && baseFwdSpd < -0.5) revDamp++
                            if (w.forceWorld.lengthSquared() > 0f) tree.addBaseForce(w.forceWorld)
                            if (w.torqueWorld.lengthSquared() > 0f) tree.addBaseTorque(w.torqueWorld)
                        }
                        MultiBodySteps.stepLevel(space, StepFlag.contactConceived or StepFlag.contactProcessed)
                        groundImpulses.fill(0.0); gnX.fill(0.0); gnY.fill(0.0); gnZ.fill(0.0)
                        for (mId in space.listManifoldIds()) {
                            val bA = PersistentManifolds.getBodyAId(mId); val bB = PersistentManifolds.getBodyBId(mId)
                            val idxA = colliderToWheel[bA]; val idxB = colliderToWheel[bB]
                            val wIdx = idxA ?: idxB ?: continue
                            val sign = if (idxA != null) 1.0 else -1.0
                            for (ptId in PersistentManifolds.listPointIds(mId)) {
                                val imp = ManifoldPoints.getAppliedImpulse(ptId).toDouble()
                                if (imp <= 0.0) continue
                                ManifoldPoints.getNormalWorldOnB(ptId, normalB)
                                val ny = normalB.y * sign
                                if (ny >= WheeledTreeRuntime.WALL_CONTACT_MAX_NORMAL_Y) {
                                    groundImpulses[wIdx] += imp
                                    gnX[wIdx] += normalB.x * sign * imp; gnY[wIdx] += ny * imp; gnZ[wIdx] += normalB.z * sign * imp
                                }
                            }
                        }
                        val post = query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO))
                        val p = post.position(); val v = post.velocity()
                        val spd = hypot(v.x(), v.z())
                        val fNow = query.direction(-1, Vector3d(0.0, 0.0, 1.0))
                        val pitchDeg = Math.toDegrees(asin(fNow.y().coerceIn(-1.0, 1.0)))
                        if (p.y() > maxY) maxY = p.y()
                        if (pitchDeg > maxPitch) maxPitch = pitchDeg
                        if (throttle > 0.0 && p.z() in windowZ) {
                            minClimbV = min(minClimbV, spd); sumV += spd; cntV++
                        }
                    }
                }
                val end = query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO)).position()
                return WheeledRunResult(end.x(), end.z(), end.y(), restY, maxY, minClimbV, if (cntV > 0) sumV / cntV else 0.0, maxPitch, revDamp, revCu)
            } finally {
                attachments.reversed().forEach { it.close() }
                space.removeMultiBody(tree)
                space.destroy()
            }
        }

        val single25 = buildList {
            for (x in -6..6) for (z in -10..80) {
                add(TerrainBox(x.toDouble(), -1.0, z.toDouble(), x + 1.0, if (z >= 26) 1.0 else 0.0, z + 1.0))
            }
        }
        fun terrace(startZ: Int): List<TerrainBox> = buildList {
            for (x in -8..8) for (z in -75..85) {
                val h = when {
                    z < startZ -> 0.0
                    z < startZ + 3 -> 1.0
                    z < startZ + 6 -> 2.0
                    z < startZ + 9 -> 3.0
                    z < startZ + 12 -> 4.0
                    else -> 5.0
                }
                add(TerrainBox(x.toDouble(), -1.0, z.toDouble(), x + 1.0, h, z + 1.0))
            }
        }
        val tRest = terrace(7)
        val t30 = terrace(28)
        val tRev = terrace(10)
        val failures = ArrayList<String>()

        for (id in listOf("sodayo_pick_up", "lav_150", "lav_25", "truck", "fh_77bw", "wheel_chair")) {
            val veh = loadWheeled(id)
            val s1 = runWheeledPhases(veh, single25, listOf(360 to 1.0), 22.0..30.0)
            val s1Jump = s1.maxY - (s1.restY + 1.0)
            println("[wheeled-climb|$id|single25] minV=${"%.2f".format(s1.minClimbV)} avgV=${"%.2f".format(s1.avgClimbV)} jump=${"%.3f".format(s1Jump)} pitch=${"%.1f".format(s1.maxPitchDeg)}")
            val minS1 = if (id == "wheel_chair") 8.0 else 9.0
            if (s1.minClimbV < minS1 || s1.endY < s1.restY + 0.8) failures += "$id single25 dropped too much: $s1"
            if (s1Jump > 0.85) failures += "$id single25 jumped too high: $s1Jump"

            val rest = runWheeledPhases(veh, tRest, listOf(420 to 1.0), 5.0..22.0)
            val restJump = rest.maxY - (rest.restY + 5.0)
            println("[wheeled-climb|$id|terrace-rest] endZ=${"%.1f".format(rest.endZ)} endY=${"%.2f".format(rest.endY)} minV=${"%.2f".format(rest.minClimbV)} avgV=${"%.2f".format(rest.avgClimbV)} jump=${"%.3f".format(restJump)} pitch=${"%.1f".format(rest.maxPitchDeg)}")
            val minRest = if (id == "wheel_chair") 2.2 else 4.2
            if (rest.endZ < 24.0 || rest.endY < rest.restY + 4.7 || rest.minClimbV < minRest) failures += "$id terrace-rest weak climb: $rest"
            if (rest.maxPitchDeg > 50.0) failures += "$id terrace-rest excessive pitch/wheelie: ${rest.maxPitchDeg}"

            val hs = runWheeledPhases(veh, t30, listOf(420 to 1.0), 25.0..43.0)
            val hsJump = hs.maxY - (hs.restY + 5.0)
            println("[wheeled-climb|$id|terrace30-hs] endZ=${"%.1f".format(hs.endZ)} endY=${"%.2f".format(hs.endY)} minV=${"%.2f".format(hs.minClimbV)} avgV=${"%.2f".format(hs.avgClimbV)} jump=${"%.3f".format(hsJump)} pitch=${"%.1f".format(hs.maxPitchDeg)}")
            val minHs = if (id == "wheel_chair") 4.0 else 6.0
            if (hs.endZ < 44.0 || hs.endY < hs.restY + 4.7 || hs.minClimbV < minHs) failures += "$id terrace30-hs dropped speed too much: $hs"
            if (hs.maxPitchDeg > 50.0) failures += "$id terrace30-hs excessive pitch/wheelie: ${hs.maxPitchDeg}"
        }

        // 轮式倒车下连续缓坡退回地板：零卡滞、零倒车误压头弹跳、直线不跑偏
        for (id in listOf("sodayo_pick_up", "lav_150", "lav_25", "truck")) {
            val veh = loadWheeled(id)
            val rev = runWheeledPhases(veh, tRev, listOf(160 to 1.0, 20 to 0.0, 320 to -1.0), 10.0..25.0)
            println("[wheeled-rev|$id|mid-rev1.0] endX=${"%.2f".format(rev.endX)} endZ=${"%.2f".format(rev.endZ)} endY=${"%.2f".format(rev.endY)} restY=${"%.2f".format(rev.restY)} revDamp=${rev.revDampCount} revCu=${rev.revCuCount}")
            if (rev.endZ > -8.0 || abs(rev.endY - rev.restY) > 0.25 || abs(rev.endX) > 4.0) failures += "$id mid-rev1.0 stalled or drifted: $rev"
            if (rev.revDampCount > 0 || rev.revCuCount > 0) failures += "$id mid-rev1.0 triggered crest damping/unload in reverse: $rev"
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }
}
