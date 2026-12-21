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
        val cradleBox = NativeHullBox(
            center = Vector3d(0.0, 1.5, 2.0),
            halfExtents = Vector3d(0.5, 0.5, 4.0), // 体积 8
            rotation = Quaterniond(),
        )
        val plan = NativeTurretMountPlan.fromBindBoxes(
            hullBoxes = listOf(hullBox),
            turretBoxes = listOf(turretBox),
            cradleBoxes = listOf(cradleBox),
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
        assertEquals(1_228f, plan.cradle.massKg, 0.02f)
        assertNull(plan.yawLowerRad)
        assertNull(plan.yawUpperRad)
        assertEquals(Math.toRadians(-85.0).toFloat(), plan.pitchLowerRad, 1.0e-6f)
        assertEquals(Math.toRadians(15.0).toFloat(), plan.pitchUpperRad, 1.0e-6f)
        assertEquals(Math.toRadians(40.0).toFloat(), plan.yawMaxRateRadPerS, 1.0e-6f)
        assertEquals(Math.toRadians(40.0).toFloat(), plan.pitchMaxRateRadPerS, 1.0e-6f)
        assertEquals(200_000f, plan.yawMaxTorqueNm)
        // Bullet 以自身惯量计算三个刚体的惯量，原点必须位于各自碰撞盒的质心。
        assertEquals(1.0, plan.hull.massCenter.y, 1.0e-9)
        assertEquals(1.5, plan.cradle.massCenter.y, 1.0e-9)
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
            cradle: List<NativeHullBox> = listOf(box),
            yaw: Pair<Float, Float>? = null,
            pitch: Pair<Float, Float> = -85f to 15f,
            yawRate: Float = 2f,
        ) = NativeTurretMountPlan.fromBindBoxes(
            hullBoxes = hull, turretBoxes = turret, cradleBoxes = cradle, totalMassKg = 61_400f,
            yawPivot = Vector3d(), pitchPivot = Vector3d(0.0, 1.0, 0.0),
            yawRangeDeg = yaw, pitchRangeDeg = pitch,
            initialYawDeg = 0f, initialPitchDeg = 0f,
            yawTurnDegPerTick = yawRate, pitchTurnDegPerTick = 2f,
            yawMaxTorqueNm = 200_000f, pitchMaxTorqueNm = 200_000f,
        )
        assertNull(plan(hull = emptyList()))
        assertNull(plan(turret = emptyList()))
        assertNull(plan(cradle = emptyList()))
        assertNull(plan(pitch = 15f to -85f))
        assertNull(plan(yawRate = 0f))
        val limited = plan(yaw = -90f to 90f)
        assertNotNull(limited)
        assertEquals(Math.toRadians(-90.0).toFloat(), limited!!.yawLowerRad)
        assertEquals(Math.toRadians(90.0).toFloat(), limited!!.yawUpperRad)
        assertNull(
            NativeTurretMountPlan.fromBindBoxes(
                listOf(box), listOf(box), listOf(box), 61_400f,
                Vector3d(), Vector3d(), null, -85f to 15f, 0f, 0f, 2f, 2f,
                200_000f, 200_000f, turretMassFraction = 0.7f, cradleMassFraction = 0.4f,
            ),
        )
    }
}
