package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.data.StringOrVec3
import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineType
import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelInfo
import com.atsuishio.superbwarfare.physics.air.AirCraftKind
import com.atsuishio.superbwarfare.physics.air.FlightControlScheme
import com.atsuishio.superbwarfare.physics.air.LandingGearLayout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.minecraft.world.phys.Vec3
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
        assertTrue(AirPhysicsPolicy.admits("superbwarfare:tom_6"))
        assertTrue(AirPhysicsPolicy.admits("superbwarfare:kv_16"))
        assertTrue(AirPhysicsPolicy.admits("superbwarfare:ju_87"))
        assertTrue(AirPhysicsPolicy.admits("superbwarfare:a_10a"))
        assertTrue(AirPhysicsPolicy.admits("superbwarfare:ac_130h"))
        assertTrue(AirPhysicsPolicy.isFixedWing("superbwarfare:a_10a"))
        assertTrue(AirPhysicsPolicy.isFixedWing("superbwarfare:tom_6"))
        assertFalse(AirPhysicsPolicy.isFixedWing("superbwarfare:ah_6"))
        assertFalse(AirPhysicsPolicy.admits("superbwarfare:vehicle_assembling_table"))
        assertFalse(AirPhysicsPolicy.admits("superbwarfare:turret_wreck"))
        assertFalse(AirPhysicsPolicy.admits(null))
    }

    @Test
    fun `native air plan resolves all five fixed-wing aircraft with landing gear mass conservation`() {
        data class Case(
            val shortId: String,
            val engineType: EngineType,
            val expectedMassKg: Float,
            val expectedWheels: Int,
            val expectedRetractable: Boolean,
            val expectedScheme: FlightControlScheme,
        )
        val cases = listOf(
            Case("tom_6", EngineType.TOM6, 20f, 4, false, FlightControlScheme.FOLLOW_LOOK),
            Case("kv_16", EngineType.AIRCRAFT, 200f, 4, false, FlightControlScheme.MANUAL_STICK),
            Case("ju_87", EngineType.AIRCRAFT, 5_000f, 3, false, FlightControlScheme.MANUAL_STICK),
            Case("a_10a", EngineType.AIRCRAFT, 20_000f, 3, true, FlightControlScheme.MANUAL_STICK),
            Case("ac_130h", EngineType.AIRCRAFT, 60_000f, 6, true, FlightControlScheme.MANUAL_STICK),
        )
        val syntheticBones = mapOf(
            "wheel_fr" to Vec3(-1.3, 0.36, 1.5),
            "wheel_fl" to Vec3(1.3, 0.36, 1.5),
            "wheel_b" to Vec3(0.0, 0.16, -4.5),
            "bone75" to Vec3(-0.3, 0.17, 4.5),
            "bone79" to Vec3(-2.1, 0.17, -0.5),
            "bone77" to Vec3(2.1, 0.17, -0.5),
            "wl" to Vec3(2.4, 0.62, -1.8),
            "wl3" to Vec3(-2.4, 0.62, -1.8),
            "wl2" to Vec3(2.4, 0.62, -3.5),
            "wl4" to Vec3(-2.4, 0.62, -3.5),
        )
        for (c in cases) {
            val raw = Json.parseToJsonElement(
                File(System.getProperty("sbw.projectDir", "."), "src/main/resources/data/superbwarfare/sbw/vehicles/${c.shortId}.json").readText(),
            ).jsonObject
            val authoredMassT = raw.getValue("OBB").jsonArray.sumOf { it.jsonObject.getValue("Mass").jsonPrimitive.content.toDouble() }.toFloat()
            val engineInfo: JsonObject = raw["EngineInfo"]!!.jsonObject
            val rawWheels: JsonArray = raw["Wheels"]!!.jsonArray
            val wheels = rawWheels.map { el ->
                val obj = el.jsonObject
                WheelInfo().apply {
                    val posEl = obj["Position"]!!
                    position = if (posEl is JsonArray) {
                        StringOrVec3(
                            Vec3(
                                posEl[0].jsonPrimitive.doubleOrNull!!,
                                posEl[1].jsonPrimitive.doubleOrNull!!,
                                posEl[2].jsonPrimitive.doubleOrNull!!,
                            ),
                        )
                    } else {
                        StringOrVec3(posEl.jsonPrimitive.content)
                    }
                    radius = obj["Radius"]?.jsonPrimitive?.doubleOrNull ?: 0.3
                    width = obj["Width"]?.jsonPrimitive?.doubleOrNull ?: 0.15
                }
            }
            val profile = AirPhysicsPolicy.profileFor("superbwarfare:${c.shortId}", authoredMassT)
            assertNotNull(profile, c.shortId)
            assertEquals(c.expectedMassKg, profile!!.massKg, 1.0e-2f, c.shortId)

            val half = when (c.shortId) {
                "ac_130h" -> Vector3d(18.0, 3.5, 14.0)
                "a_10a" -> Vector3d(8.0, 1.8, 7.5)
                "ju_87" -> Vector3d(6.0, 1.3, 4.8)
                "kv_16" -> Vector3d(2.0, 0.6, 2.2)
                else -> Vector3d(0.64, 0.4, 0.7)
            }
            val boxes = listOf(
                NativeHullBox(
                    center = Vector3d(0.0, half.y + 0.5, 0.0),
                    halfExtents = half,
                    rotation = Quaterniond(),
                ),
            )
            val gear = raw.getValue("OBB").jsonArray.map { it.jsonObject }
                .filter { it["MassBody"]?.jsonPrimitive?.content?.startsWith("Wheel:") == true }
                .map { it.getValue("Mass").jsonPrimitive.content.toFloat() * 1000f }
            val plan = NativeAirPlan.build(
                profile = profile,
                engineType = c.engineType,
                engineInfo = engineInfo,
                wheels = wheels,
                gearMasses = gear,
                hullBoxes = boxes.withMassKg((profile.massKg - gear.sum()).toDouble()),
                fallbackHalfWidth = half.x,
                fallbackHeight = half.y * 2.0,
                bonePosition = { name -> syntheticBones[name] },
            )
            assertNotNull(plan, c.shortId)
            val p = plan!!
            assertEquals(AirCraftKind.FIXED_WING, p.airSpec.kind, c.shortId)
            assertEquals(c.expectedScheme, p.airSpec.controlScheme, c.shortId)
            assertEquals(c.expectedWheels, p.gearWheels.size, c.shortId)
            assertEquals(c.expectedRetractable, p.airSpec.hasGear, c.shortId)
            val expectedLayout = if (c.expectedRetractable) {
                LandingGearLayout.RETRACTABLE_WHEEL
            } else {
                LandingGearLayout.FIXED_WHEEL
            }
            assertEquals(expectedLayout, p.airSpec.gearLayout, c.shortId)
            val gearMassSum = p.gearWheels.sumOf { it.massKg.toDouble() }.toFloat()
            assertEquals(c.expectedMassKg, p.hullMassKg + gearMassSum, 1.0e-1f, c.shortId)
            assertTrue(p.airSpec.aero.maxThrustN > c.expectedMassKg * 9.81 * 0.45, c.shortId)
        }
    }

    @Test
    fun `native air plan resolves ah_6 and mi_28 helicopters from real json specs`() {
        val cases = listOf(
            Triple("ah_6", 1_200f, 46.0),
            Triple("mi_28", 12_000f, 38.0),
        )
        for ((shortId, expectedMassKg, minMaxSpeed) in cases) {
            val raw = Json.parseToJsonElement(
                File(System.getProperty("sbw.projectDir", "."), "src/main/resources/data/superbwarfare/sbw/vehicles/$shortId.json").readText(),
            ).jsonObject
            val authoredMassT = raw.getValue("OBB").jsonArray.sumOf { it.jsonObject.getValue("Mass").jsonPrimitive.content.toDouble() }.toFloat()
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
                hullBoxes = boxes.withMassKg(profile.massKg.toDouble()),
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
    fun `native air plan resolves both drones from real json specs with authored mass`() {
        val cases = listOf(
            Triple("drone", EngineType.DRONE, AirCraftKind.DRONE),
            Triple("fpv_drone", EngineType.FPV_DRONE, AirCraftKind.FPV_DRONE),
        )
        for ((shortId, engineType, expectedKind) in cases) {
            val raw = Json.parseToJsonElement(
                File(System.getProperty("sbw.projectDir", "."), "src/main/resources/data/superbwarfare/sbw/vehicles/$shortId.json").readText(),
            ).jsonObject
            val authoredMassT = raw.getValue("OBB").jsonArray.sumOf { it.jsonObject.getValue("Mass").jsonPrimitive.content.toDouble() }.toFloat()
            val engineInfo: JsonObject = raw["EngineInfo"]!!.jsonObject
            val profile = AirPhysicsPolicy.profileFor("superbwarfare:$shortId", authoredMassT)
            assertNotNull(profile, shortId)
            assertEquals(0.5f, profile!!.massKg, 1.0e-3f, shortId)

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
                hullBoxes = boxes.withMassKg(profile.massKg.toDouble()),
                fallbackHalfWidth = 0.25,
                fallbackHeight = 0.24,
            )
            assertNotNull(plan, shortId)
            val p = plan!!
            assertEquals(expectedKind, p.airSpec.kind, shortId)
            assertEquals(0.5f, p.totalMassKg, 1.0e-3f, shortId)
            assertTrue(p.airSpec.aero.rotorMaxThrustN > p.totalMassKg * 9.81 * 2.5, shortId)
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
                File(System.getProperty("sbw.projectDir", "."), "src/main/resources/data/superbwarfare/sbw/vehicles/$shortId.json").readText(),
            ).jsonObject
            val authoredMassT = raw.getValue("OBB").jsonArray.sumOf { it.jsonObject.getValue("Mass").jsonPrimitive.content.toDouble() }.toFloat()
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
                hullBoxes = boxes.withMassKg(profile.massKg.toDouble()),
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
