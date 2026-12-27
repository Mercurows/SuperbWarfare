package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineInfo
import com.atsuishio.superbwarfare.physics.ground.GroundDriveConfig
import com.atsuishio.superbwarfare.physics.water.SparkFluidSampler
import com.atsuishio.superbwarfare.physics.water.FluidSampleBuffer
import org.joml.Quaternionf
import org.joml.Vector3f
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.joml.Quaterniond
import org.joml.Vector3d
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class ShipPhysicsSpecTest {
    @Test fun planingSettlesWithoutLaunchingAndReturnsToRestDraft() {
        val kg = 1500.0
        val plan = requireNotNull(NativeShipPlan.build(
            listOf(NativeHullBox(Vector3d(), Vector3d(1.0, .5, 2.4), Quaterniond(), massKg = kg)),
            Vector3d(), kg.toFloat(), 0f, boat("speedboat").getValue("EngineInfo").jsonObject))
        for (hz in listOf(60, 100)) {
            val solver = ShipHydrodynamics(plan)
            val water = solver.water
            val samples = FluidSampleBuffer(plan.buoyancyPointsComLocal.size)
            samples.surfaceY.fill(0f)
            samples.densityScale.fill(1f)
            val rest = -plan.buoyancyPointsComLocal.first().y - plan.designDraftM
            val ix = kg * (.25 + 2.4 * 2.4) / 3
            var y = rest
            var angle = 0.0
            val v = Vector3f()
            val omega = Vector3f()
            val dt = 1.0 / hz
            repeat(hz * 14) { step ->
                val q = Quaternionf().rotationX(angle.toFloat())
                water.locateSamples(samples, 0.0, y, 0.0, q)
                for (i in samples.fluidIds.indices) samples.fluidIds[i] = if (samples.points[3*i+1] < 0) 1 else -1
                val throttle = when {
                    step < hz * 7 -> 1.0
                    v.z > .1f -> -1.0
                    else -> 0.0
                }
                solver.solve(samples, q, v, omega, Vector3f((1 / ix).toFloat(), 0f, 0f), throttle, 0.0, false, false)
                v.y += ((water.force.y / kg - plan.gravityMps2) * dt).toFloat()
                v.z += (water.force.z / kg * dt).toFloat()
                omega.x += (water.torque.x / ix * dt).toFloat()
                y += v.y * dt
                angle += omega.x * dt
                assertTrue(water.wetPoints > 0 && kotlin.math.abs(angle) < .25)
                if (step == hz * 7) {
                    assertTrue(y > rest + .04 && angle < -.05 && v.z > plan.handling.fullMps)
                    assertTrue(kotlin.math.abs(omega.x) < .02 && kotlin.math.abs(v.y) < .02)
                }
            }
            assertEquals(rest, y, .01)
            assertEquals(0.0, angle, .01)
        }
    }

    private fun boat(id: String) = Json.parseToJsonElement(
        File("src/main/resources/data/superbwarfare/sbw/vehicles/$id.json").readText()).jsonObject

    @Test fun speedboatAudioEventsResolveToFourRealClips() {
        val data = boat("speedboat")
        val sounds = Json.parseToJsonElement(File("src/generated/resources/assets/superbwarfare/sounds.json").readText()).jsonObject
        val clips = listOf("EngineStartSound", "EngineIdleSound", "EngineStopSound").map {
            data.getValue("EngineInfo").jsonObject.getValue(it)
        } + data.getValue("EngineSound")
        val files = clips.map {
            val event = sounds.getValue(it.jsonPrimitive.content.substringAfter(':')).jsonObject
            val name = event.getValue("sounds").jsonArray.single().jsonObject.getValue("name").jsonPrimitive.content
            File("src/main/resources/assets/superbwarfare/sounds/${name.substringAfter(':')}.ogg")
        }
        assertEquals(4, files.distinct().size)
        assertTrue(files.all { it.length() > 0 })
    }

    @Test fun shipLiftAndTrimFollowForwardWaterSpeedAndDisappearOnExit() {
        for ((id, kg) in listOf("speedboat" to 1500f, "tiny_speedboat" to 70f)) {
            val plan = requireNotNull(NativeShipPlan.build(
                listOf(NativeHullBox(Vector3d(), Vector3d(1.0, .5, 2.0), Quaterniond(), massKg = kg.toDouble())),
                Vector3d(), kg, 0f, boat(id).getValue("EngineInfo").jsonObject))
            val solver = ShipHydrodynamics(plan)
            val water = solver.water
            val samples = FluidSampleBuffer(plan.buoyancyPointsComLocal.size)
            val q = Quaternionf()
            val weight = kg * plan.gravityMps2
            water.locateSamples(samples, 0.0, 0.0, 0.0, q)
            samples.surfaceY.fill((plan.buoyancyPointsComLocal.first().y + plan.designDraftM).toFloat())
            samples.fluidIds.fill(1)
            samples.densityScale.fill(1f)
            fun run(speed: Double, throttle: Double = 0.0, steer: Double = 0.0, wreck: Boolean = false) {
                solver.solve(samples, q, Vector3f(0f, 0f, speed.toFloat()), Vector3f(), Vector3f(),
                    throttle, steer, false, wreck)
            }
            val h = plan.handling
            run(0.0, 1.0)
            assertEquals(1.0, water.force.y / weight, 1e-5)
            assertTrue(water.force.z > 0)
            run(-h.fullMps)
            assertEquals(1.0, water.force.y / weight, 1e-5)
            assertEquals(0f, water.torque.x, .001f)
            run((h.startMps + h.fullMps) / 2)
            assertEquals(1.0 + h.lift / 2, water.force.y / weight, 1e-5)
            run(h.fullMps, steer = 1.0)
            assertEquals(1.0 + h.lift, water.force.y / weight, 1e-5)
            assertTrue(water.torque.x < 0 && water.torque.y > 0 && water.torque.z < 0)
            run(h.fullMps, 1.0, wreck = true)
            assertTrue(water.force.y < weight && water.force.z < 0)
            samples.fluidIds.fill(-1)
            run(h.fullMps, 1.0)
            assertEquals(0f, water.force.lengthSquared())
            assertEquals(0f, water.torque.lengthSquared())
        }
    }

    @Test
    fun `policy admits both built-in ships and rejects unmigrated aircraft and wrecks`() {
        assertTrue(ShipPhysicsPolicy.admits("superbwarfare:tiny_speedboat"))
        assertTrue(ShipPhysicsPolicy.admits("superbwarfare:speedboat"))
        assertFalse(ShipPhysicsPolicy.admits("superbwarfare:a_10a"))
        assertFalse(ShipPhysicsPolicy.admits("superbwarfare:turret_wreck"))
        assertFalse(ShipPhysicsPolicy.admits(null))

        val tiny = ShipPhysicsPolicy.profileFor("superbwarfare:tiny_speedboat", 0.07f)
        assertNotNull(tiny)
        assertEquals(70f, tiny!!.massKg, 1.0e-3f)

        val boat = ShipPhysicsPolicy.profileFor("superbwarfare:speedboat", 1.5f)
        assertNotNull(boat)
        assertEquals(1500f, boat!!.massKg, 1.0e-3f)
    }

    @Test
    fun `fluid sampler helper respects buoyancy flag surface bias and density scaling`() {
        val water = SparkFluidSampler.resolveEffectiveFluid(
            baseSurfaceY = 62.875f,
            surfaceBias = 0f,
            densityKgM3 = 1000f,
            buoyancyEnabled = true,
        )
        assertNotNull(water)
        assertEquals(62.875f, water!!.effectiveSurfaceY, 1.0e-5f)
        assertEquals(1.0f, water.densityScale, 1.0e-5f)

        val brine = SparkFluidSampler.resolveEffectiveFluid(
            baseSurfaceY = 62.875f,
            surfaceBias = 0.125f,
            densityKgM3 = 1250f,
            buoyancyEnabled = true,
        )
        assertNotNull(brine)
        assertEquals(63.0f, brine!!.effectiveSurfaceY, 1.0e-5f)
        assertEquals(1.25f, brine.densityScale, 1.0e-5f)

        val lavaNoBuoyancy = SparkFluidSampler.resolveEffectiveFluid(
            baseSurfaceY = 30.875f,
            surfaceBias = 0f,
            densityKgM3 = 3000f,
            buoyancyEnabled = false,
        )
        assertNull(lavaNoBuoyancy)
    }

    @Test
    fun `native ship plan builds symmetric keel buoyancy points and conserves mass`() {
        val hullBoxes = listOf(
            NativeHullBox(
                center = Vector3d(0.0, 0.35, 0.0),
                halfExtents = Vector3d(0.75, 0.25, 1.25),
                rotation = Quaterniond(),
            ),
            NativeHullBox(
                center = Vector3d(0.0, 0.55, 0.85),
                halfExtents = Vector3d(0.55, 0.15, 0.35),
                rotation = Quaterniond().rotateX(Math.toRadians(-15.0)),
            ),
        )
        val shipInfo = EngineInfo.Ship().apply {
            buoyancy = 0.18
            energyCostRate = 8.0
            maxForwardSpeedRate = 1.4f
            maxBackwardSpeedRate = 0.5f
            steeringSpeed = 0.15f
            bodyPitchRate = 1.0
        }
        val plan = NativeShipPlan.build(
            hullBoxes = hullBoxes.withMassKg(70.0),
            centerOfMassOffset = Vector3d(0.0, -0.05, 0.10),
            totalMassKg = 70f,
            mountedMassKg = 0f,
            engineInfo = shipInfo,
            bodyRollRateOverride = 1.3,
        )
        assertNotNull(plan)
        val p = plan!!
        assertEquals(70f, p.totalMassKg, 1.0e-4f)
        assertEquals(70f, p.hullMassKg, 1.0e-4f)
        assertEquals(NativeShipPlan.BUOYANCY_POINT_COUNT, p.buoyancyPointsComLocal.size)
        assertTrue(p.designDraftM in 0.18..0.75)
        assertTrue(p.maxForwardSpeedMps > p.maxBackwardSpeedMps)
        assertTrue(p.maxYawRateRadPerS > 0.3)

        // 左右对称浮力点 X 对称、前后对称浮力点 Z 分布在中心两侧
        val center = p.buoyancyPointsComLocal[0]
        val frontLeft = p.buoyancyPointsComLocal[1]
        val frontRight = p.buoyancyPointsComLocal[2]
        val rearLeft = p.buoyancyPointsComLocal[3]
        val rearRight = p.buoyancyPointsComLocal[4]
        assertEquals(center.x, 0.5 * (frontLeft.x + frontRight.x), 1.0e-6)
        assertEquals(center.x, 0.5 * (rearLeft.x + rearRight.x), 1.0e-6)
        assertTrue(frontLeft.z > center.z && rearLeft.z < center.z)
        assertEquals(frontLeft.y, center.y, 1.0e-6)
    }

    @Test
    fun `all ground vehicles sample water but only equipped models float and propel themselves`() {
        val hull = NativeHullPlan.fromBindBoxes(
            listOf(
                NativeHullBox(
                    center = Vector3d(0.0, 1.2, 0.0),
                    halfExtents = Vector3d(1.5, 0.7, 3.0),
                    rotation = Quaterniond(),
                ),
            ).withMassKg(14600.0),
        )!!
        val wheels = listOf(
            Vector3d(-1.4, 0.45, 2.2) to 0.45,
            Vector3d(1.4, 0.45, 2.2) to 0.45,
            Vector3d(-1.4, 0.45, -2.2) to 0.45,
            Vector3d(1.4, 0.45, -2.2) to 0.45,
        )

        fun readEngineInfo(id: String): JsonObject {
            val file = File(System.getProperty("sbw.projectDir", "."), "src/main/resources/data/superbwarfare/sbw/vehicles/$id.json")
            return Json.parseToJsonElement(file.readText()).jsonObject["EngineInfo"]!!.jsonObject
        }

        for ((id, tracked) in listOf(
            "bmp_2" to true,
            "bradley" to true,
            "lav_150" to false,
            "lav_25" to false,
            "lav_ad" to false,
        )) {
            val plan = NativeAmphibiousPlan.build(
                vehicleId = "superbwarfare:$id",
                driveConfig = GroundDriveConfig.resolve(readEngineInfo(id), 14600.0, 9.81, tracked),
                hull = hull,
                wheelBottomCentersRoot = wheels,
            )
            assertNotNull(plan, "$id should produce an amphibious plan")
            assertEquals(NativeAmphibiousPlan.BUOYANCY_POINT_COUNT, plan!!.buoyancyPointsComLocal.size)
            assertTrue(plan.heightM / plan.driveConfig.buoyancy in 0.48..1.15)
            assertTrue(plan.driveConfig.maxWaterSpeed > 0.0)
            assertEquals(-1.0, plan.driveConfig.wadingDepth)
        }

        for (nonAmphib in listOf("sodayo_pick_up", "m_1a_2", "truck")) {
            val plan = NativeAmphibiousPlan.build(
                vehicleId = "superbwarfare:$nonAmphib",
                driveConfig = GroundDriveConfig.resolve(readEngineInfo(nonAmphib), 14600.0, 9.81, nonAmphib == "m_1a_2"),
                hull = hull,
                wheelBottomCentersRoot = wheels,
            )
            assertNotNull(plan, "$nonAmphib must still sample wading and flooding")
            assertTrue(plan!!.driveConfig.buoyancy <= 1.0)
            assertEquals(0.0, plan.driveConfig.maxWaterSpeed)
        }
    }
}
