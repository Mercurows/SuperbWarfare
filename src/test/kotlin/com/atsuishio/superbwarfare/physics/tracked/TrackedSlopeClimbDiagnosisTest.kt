package com.atsuishio.superbwarfare.physics.tracked

import cn.solarmoon.spark_core.physics.NativePhysicsLoader
import cn.solarmoon.spark_core.physics.articulation.MultiBodyQueries
import cn.solarmoon.spark_core.physics.articulation.Vector3d
import com.atsuishio.superbwarfare.physics.GroundDynamicsControl
import com.atsuishio.superbwarfare.physics.VehiclePhysicsSettings
import com.atsuishio.superbwarfare.physics.joml
import com.atsuishio.superbwarfare.physics.tracked.belt.AnimatedBeltNativePhysicsTest
import com.jme3.bullet.collision.ManifoldPoints
import com.jme3.bullet.collision.PersistentManifolds
import com.jme3.math.Vector3f
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * P6 履带高速上坡掉速、驱动目标变化与连续坡误下压逐帧归因与回归验证。
 */
class TrackedSlopeClimbDiagnosisTest {
    companion object {
        init {
            System.setProperty("spark.physics.articulation.level", "true")
            NativePhysicsLoader.load()
        }
    }

    private val harness = AnimatedBeltNativePhysicsTest()
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val vehiclesDir = File("src/main/resources/data/superbwarfare/sbw/vehicles")

    private fun vehiclePhysics(fileName: String): VehiclePhysicsSettings {
        val obj = json.parseToJsonElement(File(vehiclesDir, fileName).readText()).jsonObject
        return json.decodeFromJsonElement(VehiclePhysicsSettings.serializer(), obj.getValue("Physics"))
    }

    private fun terraceWithShortPlatform(startZ: Int): List<TerrainBox> = buildList {
        for (x in -8..8) for (z in -10..90) {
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

    private fun continuousRampNoPlatform(startZ: Int): List<TerrainBox> = buildList {
        for (x in -8..8) for (z in -10..90) {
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

    private fun singleStep(startZ: Int): List<TerrainBox> = buildList {
        for (x in -6..6) for (z in -10..70) {
            add(TerrainBox(x.toDouble(), -1.0, z.toDouble(), x + 1.0, if (z >= startZ) 1.0 else 0.0, z + 1.0))
        }
    }

    @Test
    fun diagnose99ASingleStepAndFiveTierTerraceMomentumAndTargets() {
        val spec = harness.compile99A()
        val rigData = harness.loadUpstreamTrackedRig("ztz_99a", spec)
        val terrain = spec.terrain.forVehicle(vehiclePhysics("ztz_99a.json").bulletRamps, tracked = true)

        data class ClimbTraceSummary(
            val preSpd: Double,
            val minClimbHoriz: Double,
            val minClimbFwd: Double,
            val maxPost: Double,
            val maxPostAcc: Double,
            val jumpAbove: Double,
            val maxVy: Double,
            val midCrestDownSteps: Int,
            val midCrestUnloadSteps: Int,
        )

        fun runTrace(label: String, boxes: List<TerrainBox>, startZ: Int, totalSteps: Int, climbEndZ: Double): ClimbTraceSummary {
            val plan = TrackedTerrainMeshPlanner.build(boxes, terrain, -10.0, -1.0, -12.0, 601L, rampGate = RampGate.WORLD)
            AnimatedBeltNativePhysicsTest.Rig(spec, emptyList(), terrainPlan = plan, gun = rigData.gun, hullParts = rigData.hullParts).use { rig ->
                rig.tree.baseCollider.friction = 0.05f
                val dt = rig.dt
                val baseInertiaX = linkMaterial(rig.tree.baseCollider.collisionShape, spec.sprungAssemblyMassKg.toFloat()).inertia().x()
                repeat(30) { rig.step() }
                val restY = rig.query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO)).position().y()
                val controller = TrackedDriveController.Controller()
                val leftMotion = TrackedContactDrive.SupportMotion()
                val rightMotion = TrackedContactDrive.SupportMotion()
                var frontGrounded = true; var rearGrounded = true; var airborneS = 0.0
                var preSpd = 0.0; var minClimbHoriz = Double.POSITIVE_INFINITY; var minClimbFwd = Double.POSITIVE_INFINITY
                var maxPost = 0.0; var maxPostAcc = 0.0; var maxY = restY; var maxVy = 0.0
                var crestDownSteps = 0; var crestUnloadSteps = 0; var maxDownG = 0.0
                var midCrestDownSteps = 0; var midCrestUnloadSteps = 0
                val spdRing = DoubleArray(9)
                var worstDrop = 0.0; var worstDropLine = ""
                var worstSurgeAcc = 0.0; var worstSurgeLine = ""

                for (step in 0 until totalSteps) {
                    rig.tree.clearForcesAndTorques()
                    val kin = rig.query.kinematics()
                    val base = kin.point(-1, Vector3d.ZERO)
                    val prePos = base.position()
                    val preVel = base.velocity()
                    val preAng = base.angularVelocity()
                    val fwd = kin.direction(-1, Vector3d(0.0, 0.0, 1.0))
                    val axle = kin.direction(-1, Vector3d(1.0, 0.0, 0.0))
                    val up = kin.direction(-1, Vector3d(0.0, 1.0, 0.0))
                    val centerSpeed = preVel.dot(fwd)
                    val axleSpeed = preAng.cross(axle).dot(fwd)
                    val rawRise = leftMotion.combinedRise(rightMotion)
                    val aheadRise = plan.surface?.aheadTerrainRise(
                        prePos.x(), prePos.y() - 0.85, prePos.z(), fwd.x(), fwd.z(),
                    ) ?: 0.0
                    val crestUnload = GroundDynamicsControl.shouldCrestUnload(
                        throttle = 1.0,
                        centerSpeedMps = centerSpeed,
                        velWorldY = preVel.y(),
                        frontGrounded = frontGrounded,
                        rearGrounded = rearGrounded,
                        supportRise = rawRise,
                        aheadTerrainRise = aheadRise,
                    )
                    if (crestUnload) {
                        crestUnloadSteps++
                        if (prePos.z() in startZ.toDouble()..(climbEndZ - 5.0)) midCrestUnloadSteps++
                    }

                    val lSpdFull = leftMotion.speedMps(preVel, preAng, centerSpeed + axleSpeed * spec.side(TrackedSide.LEFT).belt.centerPlaneX)
                    val rSpdFull = rightMotion.speedMps(preVel, preAng, centerSpeed + axleSpeed * spec.side(TrackedSide.RIGHT).belt.centerPlaneX)
                    val lSpdNoPitch = leftMotion.speedMps(preVel, preAng, centerSpeed + axleSpeed * spec.side(TrackedSide.LEFT).belt.centerPlaneX, up)
                    val rSpdNoPitch = rightMotion.speedMps(preVel, preAng, centerSpeed + axleSpeed * spec.side(TrackedSide.RIGHT).belt.centerPlaneX, up)
                    val pitchRate = preAng.dot(axle)
                    val lCtrl = TrackedContactDrive.conservativeDriveSpeed(1f, lSpdNoPitch, lSpdFull, pitchRate)
                    val rCtrl = TrackedContactDrive.conservativeDriveSpeed(1f, rSpdNoPitch, rSpdFull, pitchRate)
                    val demand = TrackedContactKernel.resolve(
                        controller,
                        TrackedVehicleRuntime.DriveCommand(throttle = 1f, steer = 0f, brake = false, powered = true),
                        spec.drivetrain, dt, lCtrl to rCtrl, supportRise = if (crestUnload) 0.0 else rawRise, hullSpeedMps = centerSpeed,
                        unilateralDrive = true,
                    )
                    val flatHsCap = (spec.drivetrain.accelMps2 ?: 3.5) * dt
                    val flatHs = abs(rawRise) <= 0.06 && abs(centerSpeed) > 10.0
                    rig.driveSpeedMps = demand.targetSpeedMps
                    rig.steadyDriveSpeedMps = demand.leftSteadySpeedMps
                    rig.assistPathTraction = !crestUnload
                    rig.pathMaxStepDeltaMps = if (flatHs) flatHsCap else Double.POSITIVE_INFINITY

                    val rot = rig.tree.baseCollider.getPhysicsRotation(null).joml().normalize()
                    var downForceN = 0.0
                    GroundDynamicsControl.computeCrestDamping(
                        rig.totalMassKg, 9.81, baseInertiaX, rot,
                        preVel.x(), preVel.y(), preVel.z(),
                        preAng.x(), preAng.y(), preAng.z(),
                        airborneS, frontGrounded, rearGrounded, abs(rawRise) > 0.10, false, 0.0,
                        aheadTerrainRise = aheadRise, supportSlopeRise = rawRise,
                    )?.let { w ->
                        downForceN = -w.forceWorld.y.toDouble()
                        if (downForceN > 100.0) {
                            crestDownSteps++
                            if (prePos.z() in startZ.toDouble()..(climbEndZ - 6.0) && downForceN > rig.totalMassKg * 9.81 * 1.5) {
                                midCrestDownSteps++
                            }
                            maxDownG = max(maxDownG, downForceN / (rig.totalMassKg * 9.81))
                        }
                        if (w.forceWorld.lengthSquared() > 0f) rig.tree.addBaseForce(w.forceWorld)
                        if (w.torqueWorld.lengthSquared() > 0f) rig.tree.addBaseTorque(w.torqueWorld)
                    }
                    leftMotion.begin(prePos.toMinecraft())
                    rightMotion.begin(prePos.toMinecraft())
                    rig.step()

                    // Decompose contact impulses along +Z and normal/tangential axes
                    var normalZNs = 0.0
                    var tangentZNs = 0.0
                    var totalNormalNs = 0.0
                    var pathNs = (rig.sides[TrackedSide.LEFT]?.path?.appliedNs ?: 0.0) +
                        (rig.sides[TrackedSide.RIGHT]?.path?.appliedNs ?: 0.0)
                    frontGrounded = false; rearGrounded = false
                    val fwdMc = fwd.toMinecraft(); val axleMc = axle.toMinecraft()
                    val normalB = Vector3f(); val dir1 = Vector3f(); val dir2 = Vector3f(); val posA = Vector3f()
                    val postBase = rig.query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO))
                    val postPos = postBase.position(); val postVel = postBase.velocity()
                    val basePosMc = postPos.toMinecraft()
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
                            totalNormalNs += imp
                            normalZNs += imp * n.z
                            ManifoldPoints.getLateralFrictionDir1(ptId, dir1)
                            ManifoldPoints.getLateralFrictionDir2(ptId, dir2)
                            val j1 = ManifoldPoints.getAppliedImpulseLateral1(ptId).toDouble() * sign
                            val j2 = ManifoldPoints.getAppliedImpulseLateral2(ptId).toDouble() * sign
                            val ptTz = j1 * dir1.z + j2 * dir2.z
                            tangentZNs += ptTz
                            if (false) {
                                if (abs(ptTz) > 50.0 || imp > 100.0) {
                                    val wIdx = sideRig.wheels.indexOfFirst { it.collider?.nativeId() == (if (sideA != null) bA else bB) }
                                    val m1 = ManifoldPoints.getContactMotion1(ptId)
                                    val mu = ManifoldPoints.getCombinedFriction(ptId)
                                    println("    [PT $label #$step ${sideRig.side} w$wIdx] n=(${"%.3f".format(n.x)},${"%.3f".format(n.y)},${"%.3f".format(n.z)}) N=${"%.0f".format(imp)} nZ=${"%.0f".format(imp * n.z)} dir1=(${"%.2f".format(dir1.x)},${"%.2f".format(dir1.y)},${"%.2f".format(dir1.z)}) j1=${"%.0f".format(j1)} ptTz=${"%.0f".format(ptTz)} mot1=${"%.2f".format(m1)} mu=${"%.2f".format(mu)}")
                                }
                            }
                            if (!TrackedContactDrive.hasSupport(n.y, 0f)) continue
                            if (sideA != null) ManifoldPoints.getPositionWorldOnA(ptId, posA) else ManifoldPoints.getPositionWorldOnB(ptId, posA)
                            val pt = Vec3(posA.x.toDouble(), posA.y.toDouble(), posA.z.toDouble())
                            if (pt.subtract(basePosMc).dot(fwdMc) >= 0.0) frontGrounded = true else rearGrounded = true
                            val t = TrackedContactDrive.beltDirection(n, axleMc, fwdMc) ?: continue
                            motion.record(pt, t, imp)
                        }
                    }
                    if (frontGrounded || rearGrounded) airborneS = 0.0 else airborneS += dt

                    val preSpdH = hypot(preVel.x(), preVel.z())
                    val postSpdH = hypot(postVel.x(), postVel.z())
                    val dVz = postVel.z() - preVel.z()
                    val dpZ = rig.totalMassKg * dVz
                    val winAcc = if (step >= spdRing.size) (postSpdH - spdRing[step % spdRing.size]) / (spdRing.size * dt) else 0.0
                    spdRing[step % spdRing.size] = postSpdH

                    if (postPos.z() in (startZ - 8.0)..(startZ - 5.0)) preSpd = max(preSpd, postSpdH)
                    if (postPos.z() in (startZ - 4.5)..climbEndZ) {
                        minClimbHoriz = min(minClimbHoriz, postSpdH)
                        minClimbFwd = min(minClimbFwd, postVel.dot(fwd))
                    }
                    if (postPos.z() in startZ.toDouble()..(climbEndZ + 14.0)) {
                        maxPost = max(maxPost, postSpdH)
                        maxPostAcc = max(maxPostAcc, winAcc)
                    }
                    if (postPos.y() > maxY) maxY = postPos.y()
                    if (postVel.y() > maxVy) maxVy = postVel.y()

                    val pitchDeg = Math.toDegrees(asin(fwd.y().coerceIn(-1.0, 1.0)))
                    val logDetailed = false
                    if (logDetailed) {
                        println("  [STEP $label #$step] z=${"%.2f".format(postPos.z())} vz=${"%.2f".format(preVel.z())}->${"%.2f".format(postVel.z())} vy=${"%.2f".format(postVel.y())} pitch=${"%.1f".format(pitchDeg)}deg lFull=${"%.2f".format(lSpdFull)} lNoP=${"%.2f".format(lSpdNoPitch)} tgt=${"%.2f".format(demand.targetSpeedMps)} rise=${"%.3f".format(rawRise)} fg=$frontGrounded rg=$rearGrounded cu=$crestUnload dG=${"%.2f".format(downForceN / (rig.totalMassKg * 9.81))} dpZ=${"%.0f".format(dpZ)} nZ=${"%.0f".format(normalZNs)} tZ=${"%.0f".format(tangentZNs)} path=${"%.0f".format(pathNs)} winAcc=${"%.2f".format(winAcc)}")
                    }
                    if (dVz < worstDrop && postPos.z() in (startZ - 5.0)..climbEndZ) {
                        worstDrop = dVz
                        worstDropLine = "step=$step z=${"%.2f".format(postPos.z())} vz=${"%.2f".format(preVel.z())}->${"%.2f".format(postVel.z())} vy=${"%.2f".format(postVel.y())} pitch=${"%.1f".format(pitchDeg)}deg " +
                            "lFull=${"%.2f".format(lSpdFull)} lNoPitch=${"%.2f".format(lSpdNoPitch)} tgt=${"%.2f".format(demand.targetSpeedMps)} rise=${"%.3f".format(rawRise)} " +
                            "fg=$frontGrounded rg=$rearGrounded cu=$crestUnload downG=${"%.2f".format(downForceN / (rig.totalMassKg * 9.81))} " +
                            "dpZ=${"%.0f".format(dpZ)} nZ=${"%.0f".format(normalZNs)} tZ=${"%.0f".format(tangentZNs)} path=${"%.0f".format(pathNs)}"
                    }
                    if (postPos.z() in startZ.toDouble()..(climbEndZ + 14.0) && winAcc > worstSurgeAcc) {
                        worstSurgeAcc = winAcc
                        worstSurgeLine = "step=$step z=${"%.2f".format(postPos.z())} vz=${"%.2f".format(preVel.z())}->${"%.2f".format(postVel.z())} vy=${"%.2f".format(postVel.y())} pitch=${"%.1f".format(pitchDeg)}deg " +
                            "lFull=${"%.2f".format(lSpdFull)} lNoPitch=${"%.2f".format(lSpdNoPitch)} tgt=${"%.2f".format(demand.targetSpeedMps)} rise=${"%.3f".format(rawRise)} " +
                            "winAcc=${"%.2f".format(winAcc)} dpZ=${"%.0f".format(dpZ)} nZ=${"%.0f".format(normalZNs)} tZ=${"%.0f".format(tangentZNs)} path=${"%.0f".format(pathNs)}"
                    }
                }
                val topH = if (label.contains("1blk")) 1.0 else 5.0
                val dropPct = if (preSpd > 0.1) (preSpd - minClimbHoriz) / preSpd * 100.0 else 0.0
                println("[P6-DIAG|$label] pre=${"%.2f".format(preSpd)} minH=${"%.2f".format(minClimbHoriz)} (drop=${"%.1f".format(dropPct)}%) minFwd=${"%.2f".format(minClimbFwd)} maxPost=${"%.2f".format(maxPost)} maxAcc=${"%.2f".format(maxPostAcc)} jump=${"%.3f".format(maxY - (restY + topH))} maxVy=${"%.2f".format(maxVy)} downSteps=$crestDownSteps midDownSteps=$midCrestDownSteps maxDownG=${"%.2f".format(maxDownG)} cuSteps=$crestUnloadSteps midCuSteps=$midCrestUnloadSteps")
                return ClimbTraceSummary(
                    preSpd = preSpd,
                    minClimbHoriz = minClimbHoriz,
                    minClimbFwd = minClimbFwd,
                    maxPost = maxPost,
                    maxPostAcc = maxPostAcc,
                    jumpAbove = maxY - (restY + topH),
                    maxVy = maxVy,
                    midCrestDownSteps = midCrestDownSteps,
                    midCrestUnloadSteps = midCrestUnloadSteps,
                )
            }
        }

        val single = runTrace("99a-1blk-32m", singleStep(32), 32, 340, 35.0)
        val short30 = runTrace("99a-terrace-shortPlat-30m", terraceWithShortPlatform(30), 30, 420, 46.0)
        val noPlat30 = runTrace("99a-terrace-noPlat-30m", continuousRampNoPlatform(30), 30, 420, 42.0)
        val short16 = runTrace("99a-terrace-shortPlat-16m", terraceWithShortPlatform(16), 16, 380, 32.0)
        val short0 = runTrace("99a-terrace-shortPlat-0m", terraceWithShortPlatform(6), 6, 420, 22.0)

        // P6 永久硬回归断言：
        // 1. 99A 高速单坡掉速显著收敛（minClimbHoriz >= 10.0 m/s，较修复前 9.07 m/s 大幅提升），且无离坡飞天/暴走
        assertTrue(single.minClimbHoriz >= 10.0, "99A single-step min climb speed must stay >=10.0 m/s, got ${single.minClimbHoriz}")
        assertTrue(single.jumpAbove <= 0.85, "99A single-step crest jump must stay <=0.85 m, got ${single.jumpAbove}")
        assertTrue(single.maxVy <= 4.15, "99A single-step maxVy must stay <=4.15 m/s, got ${single.maxVy}")
        assertTrue(single.maxPost <= single.preSpd + 0.5, "99A single-step must not surge post-crest: pre=${single.preSpd} post=${single.maxPost}")

        // 2. 连续 5 级 1 格平台缓坡：中段零 1.5g+ 误下压、零误断电，最低爬坡速度 >= 9.8 m/s 且与无平台差距 <= 1.0 m/s（原 3.76 m/s）
        assertTrue(short30.midCrestDownSteps == 0, "shortPlat-30m mid-ramp must have 0 >1.5g false crest downforce steps, got ${short30.midCrestDownSteps}")
        assertTrue(short30.midCrestUnloadSteps == 0, "shortPlat-30m mid-ramp must have 0 false crestUnload steps, got ${short30.midCrestUnloadSteps}")
        assertTrue(short30.minClimbHoriz >= 9.8, "shortPlat-30m min climb speed must stay >=9.8 m/s (was 7.70), got ${short30.minClimbHoriz}")
        assertTrue(abs(noPlat30.minClimbHoriz - short30.minClimbHoriz) <= 1.0,
            "shortPlat vs noPlat gap must stay <=1.0 m/s (was 3.76): short=${short30.minClimbHoriz} noPlat=${noPlat30.minClimbHoriz}")
        assertTrue(short30.jumpAbove <= 0.85, "shortPlat-30m final crest jump must stay <=0.85 m, got ${short30.jumpAbove}")
        assertTrue(short16.minClimbHoriz >= 6.0 && short16.midCrestDownSteps == 0, "shortPlat-16m regressed: $short16")
        assertTrue(short0.minClimbHoriz >= 2.0 && short0.midCrestDownSteps == 0, "shortPlat-0m regressed: $short0")
    }
}
