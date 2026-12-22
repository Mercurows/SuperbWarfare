package com.atsuishio.superbwarfare.physics

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.float
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.joml.Quaterniond
import org.joml.Vector3d
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.cos
import kotlin.math.sin

class StaticTurretPhysicsSpecTest {

    @Test
    fun onlyExactMk42RegistryIdIsAdmitted() {
        assertTrue(StaticTurretPhysicsPolicy.admits("superbwarfare:mk_42"))

        // 其他人操固定炮台、残骸、通用载具及附加模组式命名，不得蹭用 Mk42 的
        // 原生准入。
        for (id in listOf(
            "superbwarfare:hpj_11",
            "superbwarfare:mle_1934",
            "superbwarfare:bl_132",
            "superbwarfare:annihilator",
            "superbwarfare:tow",
            "superbwarfare:type_63",
            "superbwarfare:turret_wreck",
            "superbwarfare:vehicle_assembling_table",
            "exampleaddon:mk_42",
            "superbwarfare:mk_42_clone",
            "mk_42",
            "",
            null,
        )) {
            assertFalse(StaticTurretPhysicsPolicy.admits(id), "未预期的原生准入：$id")
        }
    }

    private fun mk42AuthoredMassTonnes(): Float {
        val path = "/data/superbwarfare/sbw/vehicles/mk_42.json"
        val text = checkNotNull(javaClass.getResourceAsStream(path)).bufferedReader().use { it.readText() }
        return Json.parseToJsonElement(text).jsonObject.getValue("Mass").jsonPrimitive.float
    }

    @Test
    fun mk42ProfileUsesAuthoredTonnesAsKilograms() {
        val authoredMassTonnes = mk42AuthoredMassTonnes()
        assertEquals(61.4f, authoredMassTonnes)
        val profile = StaticTurretPhysicsPolicy.profileFor("superbwarfare:mk_42", authoredMassTonnes)
        assertNotNull(profile)
        assertEquals(61_400f, profile!!.massKg, 0.02f)
        assertEquals("superbwarfare:mk_42", profile.vehicleId)
        assertTrue(profile.friction > 0f)
        assertTrue(profile.restitution in 0f..1f)
        assertTrue(profile.linearDamping in 0f..1f)
        assertTrue(profile.angularDamping in 0f..1f)
        assertTrue(profile.linearSleepingThreshold > 0f)
        assertTrue(profile.angularSleepingThreshold > 0f)

        // 总质量随载具数据变化，不再由代码常量固定。
        val heavier = StaticTurretPhysicsPolicy.profileFor("superbwarfare:mk_42", 70f)
        assertNotNull(heavier)
        assertEquals(70_000f, heavier!!.massKg, 0.02f)
        assertNull(StaticTurretPhysicsPolicy.profileFor("superbwarfare:mk_42", 0f))
        assertNull(StaticTurretPhysicsPolicy.profileFor("superbwarfare:mk_42", Float.NaN))
        assertNull(StaticTurretPhysicsPolicy.profileFor("superbwarfare:hpj_11", 61.4f))
    }

    @Test
    fun hullPlanRecentersAroundVolumeWeightedCentroid() {
        val low = NativeHullBox(
            center = Vector3d(0.0, 1.0, 0.0),
            halfExtents = Vector3d(1.0, 0.25, 1.0),
            rotation = Quaterniond(),
        )
        val high = NativeHullBox(
            center = Vector3d(0.0, 3.0, 0.0),
            halfExtents = Vector3d(1.0, 0.25, 1.0),
            rotation = Quaterniond(),
        )
        val wide = NativeHullBox(
            center = Vector3d(2.0, 1.0, 0.0),
            halfExtents = Vector3d(2.0, 0.25, 1.0),
            rotation = Quaterniond(),
        )
        val plan = NativeHullPlan.fromBindBoxes(listOf(low, high, wide), 61_400f)
        assertNotNull(plan)
        // 体积：2、2、4。加权质心 = ((0+0+8)/8, (2+6+4)/8, 0) = (1, 1.5, 0)。
        assertEquals(1.0, plan!!.massCenter.x, 1.0e-9)
        assertEquals(1.5, plan.massCenter.y, 1.0e-9)
        assertEquals(0.0, plan.massCenter.z, 1.0e-9)
        assertEquals(3, plan.boxes.size)
        assertEquals(61_400f, plan.massKg)
        assertTrue(plan.boundingRadius > 0.0)
    }

    @Test
    fun hullPlanRejectsEmptyDegenerateOrNonFiniteInput() {
        assertNull(NativeHullPlan.fromBindBoxes(emptyList(), 61_400f))
        val good = NativeHullBox(
            center = Vector3d(0.0, 0.2, 0.0),
            halfExtents = Vector3d(0.8, 0.2, 2.0),
            rotation = Quaterniond(),
        )
        assertNull(NativeHullPlan.fromBindBoxes(listOf(good), 0f))
        assertNull(NativeHullPlan.fromBindBoxes(listOf(good), Float.NaN))
        assertNull(NativeHullPlan.fromBindBoxes(listOf(good), Float.POSITIVE_INFINITY))

        val tiny = NativeHullBox(
            center = Vector3d(0.0, 0.2, 0.0),
            halfExtents = Vector3d(0.0001, 0.2, 2.0),
            rotation = Quaterniond(),
        )
        assertNull(NativeHullPlan.fromBindBoxes(listOf(tiny), 100f))

        // 正常盒体旁的亚毫米薄片会被过滤，只保留可用盒体。
        val filtered = NativeHullPlan.fromBindBoxes(listOf(good, tiny), 100f)
        assertNotNull(filtered)
        assertEquals(1, filtered!!.boxes.size)
        assertEquals(0.0, filtered.massCenter.x, 1.0e-9)
        assertEquals(0.2, filtered.massCenter.y, 1.0e-9)
        assertEquals(0.0, filtered.massCenter.z, 1.0e-9)
    }

    @Test
    fun mk42MountPlanKeepsMassClosedAndPreservesLimitsAndServoRates() {
        val hullBox = NativeHullBox(
            center = Vector3d(0.0, 1.0, 0.0),
            halfExtents = Vector3d(2.0, 1.0, 3.0), // 体积 48
            rotation = Quaterniond(),
        )
        val turretBox = NativeHullBox(
            center = Vector3d(0.0, 1.2, 0.0),
            halfExtents = Vector3d(1.0, 1.0, 1.0), // 体积 8
            rotation = Quaterniond(),
        )
        val trunnionBox = NativeHullBox(
            center = Vector3d(0.0, 1.5, 2.0),
            halfExtents = Vector3d(0.25, 0.25, 1.0),
            rotation = Quaterniond(),
        )
        val barrelBox = NativeHullBox(
            center = Vector3d(0.0, 1.5, 4.0),
            halfExtents = Vector3d(0.2, 0.2, 3.5),
            rotation = Quaterniond(),
        )
        val plan = NativeTurretMountPlan.fromBindBoxes(
            hullBoxes = listOf(hullBox),
            turretBoxes = listOf(turretBox),
            trunnionBoxes = listOf(trunnionBox),
            barrelBoxes = listOf(barrelBox),
            totalMassKg = 61_400f,
            yawPivot = Vector3d(0.0, 1.1, 0.0),
            pitchPivot = Vector3d(0.0, 1.4, 0.8),
            yawRangeDeg = null,
            pitchRangeDeg = -85f to 15f,
            initialYawDeg = 0f,
            initialPitchDeg = 0f,
            yawTurnDegPerTick = 2f,
            pitchTurnDegPerTick = 2f,
            yawMaxTorqueNm = 200_000f,
            pitchMaxTorqueNm = 200_000f,
        )
        assertNotNull(plan)
        plan!!
        assertEquals(61_400f, plan.totalMassKg, 0.02f)
        assertEquals(55_260f, plan.hull.massKg, 0.02f)
        assertEquals(4_912f, plan.turret.massKg, 0.02f)
        assertEquals(368.4f, plan.trunnion.massKg, 0.02f)
        assertEquals(859.6f, plan.barrel.massKg, 0.02f)
        assertNull(plan.yawLowerRad)
        assertNull(plan.yawUpperRad)
        assertEquals(Math.toRadians(-85.0).toFloat(), plan.pitchLowerRad, 1.0e-6f)
        assertEquals(Math.toRadians(15.0).toFloat(), plan.pitchUpperRad, 1.0e-6f)
        assertEquals(Math.toRadians(40.0).toFloat(), plan.yawMaxRateRadPerS, 1.0e-6f)
        assertEquals(Math.toRadians(40.0).toFloat(), plan.pitchMaxRateRadPerS, 1.0e-6f)
        assertEquals(200_000f, plan.yawMaxTorqueNm)
        assertEquals("barrel", plan.recoilBone)
        assertEquals(0.55f, plan.recoilMaxStrokeM, 1.0e-6f)
        assertEquals(360_000f, plan.recoilStiffnessNPerM)
        assertEquals(38_000f, plan.recoilDampingNsPerM)
        // Bullet 以自身惯量计算四个刚体的惯量，原点必须位于各自碰撞盒的质心。
        assertEquals(1.0, plan.hull.massCenter.y, 1.0e-9)
        assertEquals(1.5, plan.trunnion.massCenter.y, 1.0e-9)
        assertEquals(2.0, plan.trunnion.massCenter.z, 1.0e-9)
        assertEquals(4.0, plan.barrel.massCenter.z, 1.0e-9)
    }

    @Test
    fun mk42MountPlanRejectsMissingPartsOrInvalidRanges() {
        val box = NativeHullBox(
            center = Vector3d(0.0, 1.0, 0.0),
            halfExtents = Vector3d(1.0, 1.0, 1.0),
            rotation = Quaterniond(),
        )
        fun plan(
            hull: List<NativeHullBox> = listOf(box),
            turret: List<NativeHullBox> = listOf(box),
            trunnion: List<NativeHullBox> = listOf(box),
            barrel: List<NativeHullBox> = listOf(box),
            yaw: Pair<Float, Float>? = null,
            pitch: Pair<Float, Float> = -85f to 15f,
            yawRate: Float = 2f,
            turretMassFraction: Float = 0.08f,
            trunnionMassFraction: Float = 0.006f,
            barrelMassFraction: Float = 0.014f,
            recoilBone: String = "barrel",
            recoilMaxStrokeM: Float = 0.55f,
            recoilStiffnessNPerM: Float = 360_000f,
            recoilDampingNsPerM: Float = 38_000f,
        ) = NativeTurretMountPlan.fromBindBoxes(
            hullBoxes = hull, turretBoxes = turret,
            trunnionBoxes = trunnion, barrelBoxes = barrel, totalMassKg = 61_400f,
            yawPivot = Vector3d(), pitchPivot = Vector3d(0.0, 1.0, 0.0),
            yawRangeDeg = yaw, pitchRangeDeg = pitch,
            initialYawDeg = 0f, initialPitchDeg = 0f,
            yawTurnDegPerTick = yawRate, pitchTurnDegPerTick = 2f,
            yawMaxTorqueNm = 200_000f, pitchMaxTorqueNm = 200_000f,
            turretMassFraction = turretMassFraction,
            trunnionMassFraction = trunnionMassFraction,
            barrelMassFraction = barrelMassFraction,
            recoilBone = recoilBone,
            recoilMaxStrokeM = recoilMaxStrokeM,
            recoilStiffnessNPerM = recoilStiffnessNPerM,
            recoilDampingNsPerM = recoilDampingNsPerM,
        )
        assertNull(plan(hull = emptyList()))
        assertNull(plan(turret = emptyList()))
        assertNull(plan(trunnion = emptyList()))
        assertNull(plan(barrel = emptyList()))
        assertNull(plan(pitch = 15f to -85f))
        assertNull(plan(yawRate = 0f))
        assertNull(plan(recoilMaxStrokeM = 0f))
        assertNull(plan(recoilStiffnessNPerM = Float.NaN))
        assertNull(plan(recoilDampingNsPerM = -1f))
        assertNull(plan(recoilDampingNsPerM = Float.POSITIVE_INFINITY))
        assertNull(plan(recoilBone = " "))
        val limited = plan(yaw = -90f to 90f)
        assertNotNull(limited)
        assertEquals(Math.toRadians(-90.0).toFloat(), limited!!.yawLowerRad)
        assertEquals(Math.toRadians(90.0).toFloat(), limited!!.yawUpperRad)
        assertNull(plan(turretMassFraction = 0.7f, trunnionMassFraction = 0.2f, barrelMassFraction = 0.2f))
        assertNull(plan(turretMassFraction = Float.NaN))
        assertNull(plan(trunnionMassFraction = 0f))
        assertNull(plan(barrelMassFraction = -0.01f))
        assertNull(plan(turretMassFraction = 0.9f, trunnionMassFraction = 0.05f, barrelMassFraction = 0.05f))
    }

    @Test
    fun mk42BindsTwoBarrelBoxesToSeparateTrunnionAndBarrelBodies() {
        val modelPath = "/assets/superbwarfare/models/bedrock/vehicle/mk_42.geo.json"
        val text = checkNotNull(javaClass.getResourceAsStream(modelPath)).bufferedReader().use { it.readText() }
        val geometry = Json.parseToJsonElement(text).jsonObject.getValue("minecraft:geometry")
            .let { it as kotlinx.serialization.json.JsonArray }[0].jsonObject
        val bones = geometry.getValue("bones") as kotlinx.serialization.json.JsonArray
        val barrelBone = bones.first { it.jsonObject.getValue("name").jsonPrimitive.content == "obb_barrel" }
        val cubes = barrelBone.jsonObject.getValue("cubes") as kotlinx.serialization.json.JsonArray
        assertEquals(2, cubes.size)
        val boxes = cubes.map { cube ->
            val obj = cube.jsonObject
            val origin = obj.getValue("origin") as kotlinx.serialization.json.JsonArray
            val size = obj.getValue("size") as kotlinx.serialization.json.JsonArray
            val o = origin.map { it.jsonPrimitive.float }
            val s = size.map { it.jsonPrimitive.float }
            NativeHullBox(
                center = Vector3d(o[0] + s[0] / 2.0, o[1] + s[1] / 2.0, o[2] + s[2] / 2.0),
                halfExtents = Vector3d(s[0] / 2.0, s[1] / 2.0, s[2] / 2.0),
                rotation = Quaterniond(),
            )
        }
        val (trunnion, barrel) = splitBarrelAssemblyBoxes(boxes)!!
        // 靠枢轴的短耳轴/炮架段 8×8×20，长管身 5×5×73。
        assertEquals(1, trunnion.size)
        assertEquals(1, barrel.size)
        assertEquals(20.0, trunnion[0].halfExtents.z * 2.0, 1.0e-4)
        assertEquals(73.0, barrel[0].halfExtents.z * 2.0, 1.0e-4)
        assertTrue(trunnion[0].center.z > barrel[0].center.z)
        assertNull(splitBarrelAssemblyBoxes(emptyList()))
        assertNull(splitBarrelAssemblyBoxes(listOf(boxes[0])))
    }

    @Test
    fun recoilSpringDampsMotionAndRestoresTowardBattery() {
        // 向后行程与向后速度为正，弹簧阻尼力应沿耳轴 +Z（炮口方向）把炮管推回零位。
        val compressing = recoilSpringForceN(200_000f, 25_000f, 0.12, 0.8)
        assertEquals(200_000.0 * 0.12 + 25_000.0 * 0.8, compressing, 1.0e-9)
        assertTrue(compressing > 0.0)
        // 复进时速度为负，阻尼项阻碍复进，但行程仍提供正向恢复力。
        val returning = recoilSpringForceN(200_000f, 25_000f, 0.12, -0.4)
        assertEquals(200_000.0 * 0.12 - 25_000.0 * 0.4, returning, 1.0e-9)
        assertTrue(returning > 0.0 && returning < compressing)
        assertEquals(0.0, recoilSpringForceN(200_000f, 25_000f, 0.0, 0.0), 0.0)
        assertTrue(recoilSpringForceN(200_000f, 25_000f, Double.NaN, 0.0).isNaN())
        assertTrue(recoilSpringForceN(200_000f, 25_000f, 0.1, Double.POSITIVE_INFINITY).isNaN())
    }

    @Test
    fun recoilOffsetFollowsBoreAxisInsteadOfTurretHorizontalAxis() {
        val travel = 0.36
        for (thetaDeg in listOf(-85.0, -30.0, 0.0, 15.0)) {
            val theta = Math.toRadians(thetaDeg).toFloat()
            val offset = recoilBoneOffset(theta, travel)
            // 父骨骼系中的位移必须是局部 (0,0,travel) 经 Rx(theta) 旋转后的结果。
            assertEquals(0.0, offset.x, 1.0e-12)
            assertEquals(-travel * sin(theta.toDouble()), offset.y, 1.0e-9)
            assertEquals(travel * cos(theta.toDouble()), offset.z, 1.0e-9)
            assertEquals(travel, kotlin.math.sqrt(offset.y * offset.y + offset.z * offset.z), 1.0e-9)
        }
        val level = recoilBoneOffset(0f, travel)
        assertEquals(0.0, level.y, 0.0)
        assertEquals(travel, level.z, 0.0)
        // 抬炮口时，沿炮管指向炮尾的行程应向后下方，且父系 Z 分量缩短，
        // 不再沿炮塔水平前后整段平移。
        val elevated = recoilBoneOffset(Math.toRadians(30.0).toFloat(), travel)
        assertTrue(elevated.y < -0.15)
        assertTrue(elevated.z < travel)
        assertEquals(0.0, recoilBoneOffset(0.3f, 0.0).y, 0.0)
        assertEquals(0.0, recoilBoneOffset(Float.NaN, travel).z, 0.0)
    }
}
