package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineType
import com.atsuishio.superbwarfare.physics.air.AirCraftKind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.joml.Quaterniond
import org.joml.Vector3d
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class AirPhysicsSpecTest {
    @Test
    fun `policy admits all built-in airships and drones and rejects unmigrated aircraft`() {
        assertTrue(AirPhysicsPolicy.admits("superbwarfare:air_sheep"))
        assertTrue(AirPhysicsPolicy.admits("superbwarfare:kirov"))
        assertTrue(AirPhysicsPolicy.admits("superbwarfare:happiest_ghast"))
        assertTrue(AirPhysicsPolicy.admits("superbwarfare:drone"))
        assertTrue(AirPhysicsPolicy.admits("superbwarfare:fpv_drone"))
        assertTrue(AirPhysicsPolicy.admits("superbwarfare:ah_6"))
        assertTrue(AirPhysicsPolicy.admits("superbwarfare:mi_28"))
        assertTrue(AirPhysicsPolicy.isDrone("superbwarfare:drone"))
        assertTrue(AirPhysicsPolicy.isDrone("superbwarfare:fpv_drone"))
        assertFalse(AirPhysicsPolicy.isDrone("superbwarfare:kirov"))
        assertTrue(AirPhysicsPolicy.isHelicopter("superbwarfare:ah_6"))
        assertTrue(AirPhysicsPolicy.isHelicopter("superbwarfare:mi_28"))
        assertFalse(AirPhysicsPolicy.isHelicopter("superbwarfare:drone"))
        assertFalse(AirPhysicsPolicy.admits("superbwarfare:a_10a"))
        assertFalse(AirPhysicsPolicy.admits("superbwarfare:ju_87"))
        assertFalse(AirPhysicsPolicy.admits("superbwarfare:turret_wreck"))
        assertFalse(AirPhysicsPolicy.admits(null))
    }

    @Test
    fun `native air plan resolves ah_6 and mi_28 helicopters from real json specs`() {
        val cases = listOf(
            Triple("ah_6", 1_200f, 46.0),
            Triple("mi_28", 12_000f, 38.0),
        )
        for ((shortId, expectedMassKg, minMaxSpeed) in cases) {
            val raw = Json.parseToJsonElement(
                File("src/main/resources/data/superbwarfare/sbw/vehicles/$shortId.json").readText(),
            ).jsonObject
            val authoredMassT = raw["Mass"]!!.jsonPrimitive.floatOrNull!!
            val engineInfo: JsonObject = raw["EngineInfo"]!!.jsonObject
            val profile = AirPhysicsPolicy.profileFor("superbwarfare:$shortId", authoredMassT)
            assertNotNull(profile, shortId)
            assertEquals(expectedMassKg, profile!!.massKg, 1.0e-2f, shortId)

            val half = if (shortId == "mi_28") Vector3d(2.0, 1.8, 7.5) else Vector3d(1.4, 1.3, 3.8)
            val boxes = listOf(
                NativeHullBox(
                    center = Vector3d(0.0, half.y, 0.0),
                    halfExtents = half,
                    rotation = Quaterniond(),
                ),
            )
            val plan = NativeAirPlan.build(
                profile = profile,
                engineType = EngineType.HELICOPTER,
                engineInfo = engineInfo,
                hullBoxes = boxes,
                fallbackHalfWidth = half.x,
                fallbackHeight = half.y * 2.0,
            )
            assertNotNull(plan, shortId)
            val p = plan!!
            assertEquals(AirCraftKind.HELICOPTER, p.airSpec.kind, shortId)
            assertEquals(expectedMassKg, p.totalMassKg, 1.0e-2f, shortId)
            assertTrue(p.airSpec.aero.maxSpeedMps >= minMaxSpeed, "$shortId maxSpeed=${p.airSpec.aero.maxSpeedMps}")
            assertTrue(p.airSpec.aero.rotorMaxThrustN > expectedMassKg * 9.81 * 1.8, shortId)
        }
    }

    @Test
    fun `native air plan resolves both drones from real json specs with 2kg mass floor`() {
        val cases = listOf(
            Triple("drone", EngineType.DRONE, AirCraftKind.DRONE),
            Triple("fpv_drone", EngineType.FPV_DRONE, AirCraftKind.FPV_DRONE),
        )
        for ((shortId, engineType, expectedKind) in cases) {
            val raw = Json.parseToJsonElement(
                File("src/main/resources/data/superbwarfare/sbw/vehicles/$shortId.json").readText(),
            ).jsonObject
            val authoredMassT = raw["Mass"]!!.jsonPrimitive.floatOrNull!!
            val engineInfo: JsonObject = raw["EngineInfo"]!!.jsonObject
            val profile = AirPhysicsPolicy.profileFor("superbwarfare:$shortId", authoredMassT)
            assertNotNull(profile, shortId)
            assertEquals(2.0f, profile!!.massKg, 1.0e-3f, shortId)

            val boxes = listOf(
                NativeHullBox(
                    center = Vector3d(0.0, 0.12, 0.0),
                    halfExtents = Vector3d(0.25, 0.12, 0.25),
                    rotation = Quaterniond(),
                ),
            )
            val plan = NativeAirPlan.build(
                profile = profile,
                engineType = engineType,
                engineInfo = engineInfo,
                hullBoxes = boxes,
                fallbackHalfWidth = 0.25,
                fallbackHeight = 0.24,
            )
            assertNotNull(plan, shortId)
            val p = plan!!
            assertEquals(expectedKind, p.airSpec.kind, shortId)
            assertEquals(2.0f, p.totalMassKg, 1.0e-3f, shortId)
            assertTrue(p.airSpec.aero.rotorMaxThrustN > 2.0 * 9.81 * 2.5, shortId)
            if (expectedKind == AirCraftKind.DRONE) {
                assertEquals(30.0, p.airSpec.aero.clampPitchDeg, 1.0e-3, shortId)
                assertEquals(1.5, p.sprintMultiplier, 1.0e-3, shortId)
            } else {
                assertEquals(0.0, p.airSpec.aero.clampPitchDeg, 1.0e-3, shortId)
            }
        }
    }

    @Test
    fun `native air plan resolves all three airships from real json specs`() {
        val cases = listOf(
            Triple("air_sheep", 50f, 0.5),
            Triple("kirov", 400_000f, 3.5),
            Triple("happiest_ghast", 4_000f, 1.0),
        )
        for ((shortId, expectedMassKg, expectedFloatH) in cases) {
            val raw = Json.parseToJsonElement(
                File("src/main/resources/data/superbwarfare/sbw/vehicles/$shortId.json").readText(),
            ).jsonObject
            val authoredMassT = raw["Mass"]!!.jsonPrimitive.floatOrNull!!
            val engineInfo: JsonObject = raw["EngineInfo"]!!.jsonObject
            val profile = AirPhysicsPolicy.profileFor("superbwarfare:$shortId", authoredMassT)
            assertNotNull(profile, shortId)
            assertEquals(expectedMassKg, profile!!.massKg, 1.0e-2f, shortId)

            val half = if (shortId == "kirov") Vector3d(11.3, 14.9, 31.8) else Vector3d(2.0, 2.0, 2.4)
            val boxes = listOf(
                NativeHullBox(
                    center = Vector3d(0.0, half.y, 0.0),
                    halfExtents = half,
                    rotation = Quaterniond(),
                ),
            )
            val plan = NativeAirPlan.build(
                profile = profile,
                engineType = EngineType.AIRSHIP,
                engineInfo = engineInfo,
                hullBoxes = boxes,
                fallbackHalfWidth = half.x,
                fallbackHeight = half.y * 2.0,
            )
            assertNotNull(plan, shortId)
            val p = plan!!
            assertEquals(AirCraftKind.AIRSHIP, p.airSpec.kind, shortId)
            assertEquals(expectedMassKg, p.totalMassKg, 1.0e-2f, shortId)
            assertEquals(expectedFloatH, p.airSpec.airshipFloatHeightM, 1.0e-3, shortId)
            assertTrue(p.airSpec.aero.maxSpeedMps > 4.0, shortId)
            assertTrue(p.airSpec.airshipMaxUpMps > 1.0, shortId)
            assertEquals(
                engineInfo["SprintMultiply"]?.jsonPrimitive?.doubleOrNull ?: 1.0,
                p.sprintMultiplier,
                1.0e-4,
                shortId,
            )
        }
    }
}
