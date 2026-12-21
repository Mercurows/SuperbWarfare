package com.atsuishio.superbwarfare.physics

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

    @Test
    fun mk42ProfileUsesAuthoredTonnesAsKilograms() {
        val profile = StaticTurretPhysicsPolicy.profileFor("superbwarfare:mk_42")
        assertNotNull(profile)
        assertEquals(61_400f, profile!!.massKg)
        assertEquals("superbwarfare:mk_42", profile.vehicleId)
        assertTrue(profile.friction > 0f)
        assertTrue(profile.restitution in 0f..1f)
        assertTrue(profile.linearDamping in 0f..1f)
        assertTrue(profile.angularDamping in 0f..1f)
        assertTrue(profile.linearSleepingThreshold > 0f)
        assertTrue(profile.angularSleepingThreshold > 0f)
        assertNull(StaticTurretPhysicsPolicy.profileFor("superbwarfare:hpj_11"))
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
}
