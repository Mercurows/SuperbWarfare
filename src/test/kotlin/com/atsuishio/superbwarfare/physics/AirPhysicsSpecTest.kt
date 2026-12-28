package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.data.StringOrVec3
import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineType
import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelInfo
import com.atsuishio.superbwarfare.physics.air.AirCraftKind
import com.atsuishio.superbwarfare.physics.air.AirStepContext
import com.atsuishio.superbwarfare.physics.air.AirWrenchOutput
import com.atsuishio.superbwarfare.physics.air.FixedWingDynamics
import com.atsuishio.superbwarfare.physics.air.AirshipDynamics
import com.atsuishio.superbwarfare.physics.air.FlightControlScheme
import com.atsuishio.superbwarfare.physics.air.HelicopterCollective
import com.atsuishio.superbwarfare.physics.air.HelicopterDynamics
import com.atsuishio.superbwarfare.physics.air.HelicopterEngine
import com.atsuishio.superbwarfare.physics.air.LandingGearLayout
import com.atsuishio.superbwarfare.physics.air.hasAircraftGear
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
import org.joml.Vector3f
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
        for (c in cases) {
            val skeleton = wheelSkeleton(c.shortId)
            val raw = Json.parseToJsonElement(
                File(System.getProperty("sbw.projectDir", "."), "src/main/resources/data/superbwarfare/sbw/vehicles/${c.shortId}.json").readText(),
            ).jsonObject
            val authoredMassT = raw.getValue("OBB").jsonArray.sumOf { it.jsonObject.getValue("Mass").jsonPrimitive.content.toDouble() }.toFloat()
            val engineInfo: JsonObject = raw["EngineInfo"]!!.jsonObject
            val rawWheels: JsonArray = raw["Wheels"]!!.jsonArray
            val wheels = rawWheels.map { el ->
                val obj = el.jsonObject
                WheelInfo().apply {
                    position = StringOrVec3(obj.getValue("Position").jsonPrimitive.content)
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
                bonePosition = { name -> skeleton.bindPivot(name)?.let { Vec3(-it.x, it.y, -it.z) } },
            )
            assertNotNull(plan, c.shortId)
            val p = plan!!
            assertEquals(AirCraftKind.FIXED_WING, p.airSpec.kind, c.shortId)
            assertEquals(c.expectedScheme, p.airSpec.controlScheme, c.shortId)
            assertEquals(c.expectedWheels, p.gearWheels.size, c.shortId)
            assertEquals(c.expectedRetractable, p.airSpec.hasGear, c.shortId)
            if (c.engineType == EngineType.AIRCRAFT) {
                assertEquals(p.airSpec.hasGear, engineInfo.hasAircraftGear())
                assertNotNull(p.aircraftThrottle)
                val sounds = engineInfo.getValue("AircraftSounds").jsonObject
                for (key in listOf("EngineStart", "EngineIdle", "EngineRun", "EngineStop")) {
                    val layer = sounds.getValue(key).jsonObject
                    assertTrue(layer.getValue("Range").jsonPrimitive.content.toDouble() > 0)
                    assertTrue(layer.getValue("Volume").jsonPrimitive.content.toDouble() >= 0)
                }
                assertTrue(engineInfo.getValue("EngineStartTicks").jsonPrimitive.content.toInt() > 0)
            }
            val expectedLayout = if (c.expectedRetractable) {
                LandingGearLayout.RETRACTABLE_WHEEL
            } else {
                LandingGearLayout.FIXED_WHEEL
            }
            assertEquals(expectedLayout, p.airSpec.gearLayout, c.shortId)
            assertTrue(p.gearWheels.count { it.braked } >= 2, c.shortId)
            if (c.shortId == "ju_87") {
                assertEquals(2, p.gearWheels.count { it.braked && !it.steerable })
                assertEquals(1, p.gearWheels.count { it.steerable && !it.braked })
            }
            checkGroundAirbrake(p)
            checkGroundReverse(p, c.shortId)
            checkBankedPushOver(p, c.shortId)
            checkRestoredThrust(p)
            val gearMassSum = p.gearWheels.sumOf { it.massKg.toDouble() }.toFloat()
            assertEquals(c.expectedMassKg, p.hullMassKg + gearMassSum, 1.0e-1f, c.shortId)
            assertTrue(p.airSpec.aero.maxThrustN > c.expectedMassKg * 9.81 * 0.45, c.shortId)
        }
    }

    private fun checkRestoredThrust(plan: NativeAirPlan) {
        val heli = plan.airSpec.kind == AirCraftKind.HELICOPTER
        val dynamics = if (heli) HelicopterDynamics(plan.airSpec) else FixedWingDynamics(plan.airSpec)
        val ctx = AirStepContext()
        ctx.massKg = plan.totalMassKg.toDouble()
        ctx.input.engineActive = true
        ctx.input.hasPilot = true
        ctx.input.powerNormalized = if (heli) 0.56 else 1.0
        val out = AirWrenchOutput()
        repeat(500) { dynamics.step(ctx, out) }
        val rpm = out.rotorRpm
        val phase = out.rotorPhaseRad
        dynamics.step(ctx, out)
        val expectedForce = Vector3f(out.forceWorld)
        val expectedPhase = out.rotorPhaseRad
        dynamics.reset()
        dynamics.restoreRotor(rpm, phase)
        dynamics.step(ctx, out)
        assertEquals(expectedPhase, out.rotorPhaseRad, 1e-5f)
        assertTrue(expectedForce.length() > 0f)
        assertTrue(out.forceWorld.distance(expectedForce) < expectedForce.length() * 1e-5f)
    }

    private fun checkBankedPushOver(plan: NativeAirPlan, id: String) {
        val ctx = AirStepContext()
        val dynamics = FixedWingDynamics(plan.airSpec)
        val out = AirWrenchOutput()
        ctx.massKg = plan.totalMassKg.toDouble()
        ctx.input.hasPilot = true
        ctx.input.pitchStick = 1.0
        ctx.gearDeploy = 0.0
        fun nextSpeedSquared() = Vector3f(ctx.worldVelocity)
            .fma((ctx.dtSeconds / ctx.massKg).toFloat(), out.forceWorld).lengthSquared()
        // 侧立压机头时，惯性使航迹位于机头的局部 +Y 一侧，形成负迎角。
        for (bank in listOf(-90.0, 90.0)) {
            ctx.worldRotation.rotationZ(Math.toRadians(bank).toFloat())
            ctx.input.engineActive = false
            ctx.input.powerNormalized = 0.0
            for (speed in listOf(65f, 145f, 365f)) {
                ctx.localVelocity.set(0f, 0.38f, 1f).normalize(speed)
                ctx.worldRotation.transform(ctx.localVelocity, ctx.worldVelocity)
                dynamics.step(ctx, out)
                val power = out.forceWorld.dot(ctx.worldVelocity)
                assertTrue(power < 0f, "$id bank=$bank speed=$speed unpowered aerodynamic power=$power")
                assertTrue(nextSpeedSquared() < ctx.worldVelocity.lengthSquared(), "$id bank=$bank speed=$speed")
            }
            // 满油门也应在远高于设计速度时减速。检查积分后的动能，覆盖录屏末段的速度。
            ctx.input.engineActive = true
            ctx.input.powerNormalized = 1.0
            repeat(360) { dynamics.step(ctx, out) }
            assertTrue(nextSpeedSquared() < ctx.worldVelocity.lengthSquared(), "$id bank=$bank full throttle")
        }
    }

    @Test
    fun `wheel braking scales with grounded load and cannot reverse slow taxi motion`() {
        val dt = 1.0 / 60
        val mass = 5000.0
        fun force(v: Double, load: Double) =
            -v * LandingGearModule.groundResistanceScale(0.0, v, 0.0, load, mass, dt)
        assertEquals(0.0, force(20.0, 0.0), 1e-6)
        assertEquals(0.0, force(0.0, 45000.0), 1e-6)
        assertTrue(force(30.0, 45000.0) / mass < -5.0)
        assertEquals(force(30.0, 45000.0) * 0.5, force(30.0, 22500.0), 1e-6)
        assertTrue(-0.02 + force(-0.02, 45000.0) * dt / mass in -0.019..0.0)
    }

    @Test
    fun `unpowered rolling slows to rest in either direction without braking or reversing`() {
        val dt = 1.0 / 60
        val mass = 5000.0
        for (initial in listOf(4.0, -4.0)) {
            var speed = initial
            repeat(60 * 22) {
                val scale = LandingGearModule.groundResistanceScale(speed, 0.0, mass * 9.81, 0.0, mass, dt)
                speed -= speed * scale * dt / mass
                assertTrue(speed * initial >= 0.0)
            }
            assertEquals(0.0, speed, 0.01)
        }
        assertEquals(0.0, LandingGearModule.groundResistanceScale(0.0, 5.0, 0.0, 0.0, mass, dt))
    }

    private fun checkGroundReverse(plan: NativeAirPlan, id: String) {
        val ctx = AirStepContext()
        ctx.grounded = true
        ctx.weightOnWheelsRatio = 1.0
        ctx.massKg = plan.totalMassKg.toDouble()
        ctx.input.hasPilot = true
        ctx.input.engineActive = true
        val throttle = checkNotNull(plan.aircraftThrottle)
        repeat(60) {
            ctx.input.powerNormalized = throttle.update(
                ctx.input.powerNormalized, grounded = true, raise = false, lower = true,
                boost = false, brake = false, travel = 1.0,
            )
        }
        assertTrue(ctx.input.powerNormalized < 0.0, id)
        val dynamics = FixedWingDynamics(plan.airSpec)
        val out = AirWrenchOutput()
        dynamics.step(ctx, out)
        val load = plan.gearWheels.sumOf { it.staticLoadN.toDouble() }
        val rolling = LandingGearModule.groundResistanceScale(0.0, -1.0, load, 0.0, ctx.massKg, ctx.dtSeconds)
        assertTrue(-out.forceWorld.z > rolling + 0.008 * load, "$id reverse thrust must overcome rolling and bearing drag")
        ctx.input.brakeInput = true
        ctx.input.airbrakeInput = true
        dynamics.step(ctx, out)
        assertEquals(0f, out.forceWorld.z, 1e-5f, id)
    }

    private fun checkGroundAirbrake(plan: NativeAirPlan) {
        val dynamics = FixedWingDynamics(plan.airSpec)
        val ctx = AirStepContext()
        val out = AirWrenchOutput()
        ctx.grounded = true
        ctx.weightOnWheelsRatio = 1.0
        ctx.input.airbrakeInput = true
        ctx.input.brakeInput = true
        dynamics.step(ctx, out)
        assertTrue(out.airbrakeDeg > 0f && out.airbrakeDeg < 55f)
        repeat(90) { dynamics.step(ctx, out) }
        assertEquals(55f, out.airbrakeDeg)
        ctx.localVelocity.z = 30f
        ctx.worldVelocity.z = 30f
        ctx.input.engineActive = true
        ctx.input.powerNormalized = 1.0
        repeat(90) { dynamics.step(ctx, out) }
        assertTrue(out.forceWorld.z < 0f)
        val brakingLift = out.forceWorld.y
        ctx.input.airbrakeInput = false
        ctx.input.brakeInput = false
        repeat(90) { dynamics.step(ctx, out) }
        assertEquals(0f, out.airbrakeDeg)
        assertTrue(out.forceWorld.y >= brakingLift)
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
            checkRestoredThrust(p)
            assertEquals(engineInfo.getValue("PitchAutoLevel").jsonPrimitive.doubleOrNull, p.airSpec.aero.pitchAutoLevel)
            assertEquals(engineInfo.getValue("RollAutoLevel").jsonPrimitive.doubleOrNull, p.airSpec.aero.rollAutoLevel)
            assertEquals(expectedMassKg, p.totalMassKg, 1.0e-2f, shortId)
            assertTrue(p.airSpec.aero.maxSpeedMps >= minMaxSpeed, "$shortId maxSpeed=${p.airSpec.aero.maxSpeedMps}")
            assertTrue(p.airSpec.aero.rotorMaxThrustN > expectedMassKg * 9.81 * 1.8, shortId)
        }
    }

    private fun helicopterPlan(json: String): NativeAirPlan {
        val profile = AirPhysicsPolicy.profileFor("superbwarfare:ah_6", 1.2f)!!
        val boxes = listOf(NativeHullBox(Vector3d(0.0, 1.3, 0.0), Vector3d(1.4, 1.3, 3.8), Quaterniond()))
            .withMassKg(profile.massKg.toDouble())
        return NativeAirPlan.build(
            profile = profile, engineType = EngineType.HELICOPTER,
            engineInfo = Json.parseToJsonElement(json).jsonObject, hullBoxes = boxes,
            fallbackHalfWidth = 1.4, fallbackHeight = 2.6,
        )!!
    }

    @Test
    fun `passive motion cannot drive a helicopter rotor and shutdown reaches zero`() {
        val dynamics = HelicopterDynamics(helicopterPlan("{}").airSpec)
        val ctx = AirStepContext()
        val out = AirWrenchOutput()
        ctx.worldVelocity.set(0f, -12f, 40f)
        ctx.localVelocity.set(ctx.worldVelocity)
        repeat(120) { dynamics.step(ctx, out) }
        assertEquals(0f, out.rotorRpm)
        assertEquals(0f, out.rotorPhaseRad)
        ctx.input.engineActive = true
        ctx.input.powerNormalized = 1.0
        repeat(600) { dynamics.step(ctx, out) }
        assertTrue(out.rotorRpm > 0.99f)
        ctx.input.engineActive = false
        ctx.input.powerNormalized = 0.0
        repeat(60) { dynamics.step(ctx, out) }
        assertTrue(out.rotorRpm in 0.82f..0.84f)
        ctx.grounded = true
        repeat(180) { dynamics.step(ctx, out) }
        assertEquals(0f, out.rotorRpm)
        val stopped = out.rotorPhaseRad
        ctx.grounded = false
        repeat(120) { dynamics.step(ctx, out) }
        assertEquals(stopped, out.rotorPhaseRad)
        assertEquals(0f, out.rotorRpm)
    }

    @Test
    fun `helicopter trim uses legacy gains and manual hover throttle has priority`() {
        val throttle = HelicopterCollective(1.0)
        fun tick(hover: Boolean, speed: Double, up: Boolean = false, down: Boolean = false) {
            throttle.update(false, hover, speed, up, down, false, null)
        }
        tick(true, 0.0)
        val initial = throttle.value
        tick(false, 2.4)
        assertEquals(initial - 0.002, throttle.value, 1e-8)
        tick(true, -2.4)
        assertEquals(initial + 0.008, throttle.value, 1e-8)
        tick(true, 10.0, up = true)
        assertEquals(initial + 0.008 + 0.0007 / 0.12, throttle.value, 1e-8)
        tick(true, -10.0, down = true)
        assertTrue(throttle.value < initial)
    }

    @Test
    fun `passenger hover requires an occupied airborne helicopter with the pilot seat empty`() {
        assertTrue(HelicopterEngine.shouldAutoHover(pilot = false, occupied = true, grounded = false))
        assertFalse(HelicopterEngine.shouldAutoHover(pilot = true, occupied = true, grounded = false))
        assertFalse(HelicopterEngine.shouldAutoHover(pilot = false, occupied = false, grounded = false))
        assertFalse(HelicopterEngine.shouldAutoHover(pilot = false, occupied = true, grounded = true))
    }

    @Test
    fun `hover allows climbs and descents then settles and brakes passenger drift`() {
        val spec = helicopterPlan("{}").airSpec
        val dynamics = HelicopterDynamics(spec)
        val throttle = HelicopterCollective(1.0)
        val ctx = AirStepContext()
        val out = AirWrenchOutput()
        ctx.input.engineActive = true
        ctx.input.hasPilot = true
        ctx.input.hoverEngaged = true
        ctx.input.hasAnyPassenger = true
        ctx.input.powerNormalized = 0.55
        repeat(600) { dynamics.step(ctx, out) }
        fun fly(ticks: Int, up: Boolean = false, down: Boolean = false) {
            repeat(ticks) {
                throttle.update(false, true, ctx.worldVelocity.y.toDouble(), up, down, false, null)
                ctx.input.powerNormalized = throttle.value
                repeat(3) {
                    ctx.localVelocity.set(ctx.worldVelocity)
                    dynamics.step(ctx, out)
                    ctx.worldVelocity.y += ((out.forceWorld.y / ctx.massKg - ctx.gravity) * ctx.dtSeconds).toFloat()
                }
            }
        }
        fly(1)
        fly(20, up = true)
        assertTrue(ctx.worldVelocity.y > 1f)
        fly(240)
        assertEquals(0f, ctx.worldVelocity.y, 0.05f)
        fly(40, down = true)
        assertTrue(ctx.worldVelocity.y < -0.5f)
        ctx.input.hasPilot = false
        ctx.input.hoverEngaged = HelicopterEngine.shouldAutoHover(ctx.input.hasPilot, ctx.input.hasAnyPassenger, ctx.grounded)
        fly(240)
        assertEquals(0f, ctx.worldVelocity.y, 0.05f)
        ctx.worldVelocity.z = 3f
        fly(1)
        assertTrue(out.torqueWorld.x < 0f)
    }

    @Test
    fun `helicopter neutral stick levels each axis independently with or without a pilot`() {
        fun torque(json: String, pilot: Boolean): org.joml.Vector3f {
            val plan = helicopterPlan(json)
            val ctx = AirStepContext()
            ctx.input.hasPilot = pilot
            ctx.worldRotation.rotateX(0.2f).rotateZ(0.3f)
            val out = AirWrenchOutput()
            HelicopterDynamics(plan.airSpec).step(ctx, out)
            return ctx.worldRotation.transformInverse(out.torqueWorld)
        }
        for (pilot in listOf(true, false)) {
            val original = torque("""{"PitchAutoLevel":1,"RollAutoLevel":1}""", pilot)
            val defaults = torque("{}", pilot)
            assertTrue(original.x < 0f && original.z < 0f)
            assertEquals(original.x * 0.25f, defaults.x, 1e-4f)
            assertEquals(original.z * 0.25f, defaults.z, 1e-4f)
            val rollOnly = torque("""{"PitchAutoLevel":0}""", pilot)
            assertEquals(0f, rollOnly.x, 1e-4f)
            assertEquals(defaults.z, rollOnly.z, 1e-4f)
            val pitchOnly = torque("""{"RollAutoLevel":0}""", pilot)
            assertEquals(defaults.x, pitchOnly.x, 1e-4f)
            assertEquals(0f, pitchOnly.z, 1e-4f)
            assertEquals(0f, torque("""{"PitchAutoLevel":0,"RollAutoLevel":0}""", pilot).length(), 1e-4f)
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
    fun airSheepBasketContributesMassWithoutFixedCollider() {
        val raw = Json.parseToJsonElement(
            File(System.getProperty("sbw.projectDir", "."), "src/main/resources/data/superbwarfare/sbw/vehicles/air_sheep.json").readText()
        ).jsonObject
        val model = wheelSkeleton("air_sheep")
        val boxes = raw.getValue("OBB").jsonArray.flatMap { entry ->
            val bone = entry.jsonObject.getValue("Bone").jsonPrimitive.content
            val kg = entry.jsonObject.getValue("Mass").jsonPrimitive.content.toDouble() * 1000
            val moving = model.isDescendantOf(bone, setOf("move_basket"))
            model.bindCubes(bone)!!.map { AnimatedHull.posedBox(it)!! }.withMassKg(kg, animated = moving)
        }
        val plan = requireNotNull(NativeAirPlan.build(
            profile = AirPhysicsPolicy.profileFor("superbwarfare:air_sheep", 0.6f)!!,
            engineType = EngineType.AIRSHIP,
            engineInfo = raw.getValue("EngineInfo").jsonObject,
            hullBoxes = boxes, fallbackHalfWidth = 1.5, fallbackHeight = 5.25,
        ))
        assertEquals(600f, plan.hull.massKg, 0.001f)
        assertEquals(100.0, plan.hull.massBoxes.single { it.animated }.massKg, 1e-6)
        assertEquals(500.0, plan.hull.boxes.sumOf { it.massKg }, 1e-6)
        assertFalse(plan.hull.boxes.any { it.animated })
        assertEquals(0.0, plan.hull.massCenter.y + plan.hullBottomOffsetFromComM, 1e-6)
    }

    @Test
    fun `native air plan resolves all three airships from real json specs`() {
        val cases = listOf(
            Triple("air_sheep", 600f, 0.5),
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

    @Test
    fun `empty airships auto hold their authored float height from physics velocity`() {
        val cases = listOf(
            Triple("air_sheep", 600f, 0.5),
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

            val half = if (shortId == "kirov") Vector3d(11.3, 14.9, 31.8) else Vector3d(2.0, 2.0, 2.4)
            val boxes = listOf(
                NativeHullBox(
                    center = Vector3d(0.0, half.y, 0.0),
                    halfExtents = half,
                    rotation = Quaterniond(),
                ),
            )
            val plan = NativeAirPlan.build(
                profile = profile!!,
                engineType = EngineType.AIRSHIP,
                engineInfo = engineInfo,
                hullBoxes = boxes.withMassKg(profile.massKg.toDouble()),
                fallbackHalfWidth = half.x,
                fallbackHeight = half.y * 2.0,
            )
            assertNotNull(plan, shortId)
            val spec = plan!!.airSpec
            assertEquals(expectedFloatH, spec.airshipFloatHeightM, 1.0e-3, shortId)

            val dynamics = AirshipDynamics(spec)
            val ctx = AirStepContext()
            val out = AirWrenchOutput()
            ctx.massKg = plan.totalMassKg.toDouble()
            ctx.gravity = 9.81
            ctx.dtSeconds = 1.0 / 60.0
            ctx.input.hasPilot = false
            ctx.input.hasAnyPassenger = false
            ctx.input.engineActive = false

            var clearance = 0.0
            var verticalVelocity = 0.0
            repeat(1800) {
                ctx.input.airshipGroundClearanceM = clearance
                ctx.worldVelocity.set(0f, verticalVelocity.toFloat(), 0f)
                ctx.localVelocity.set(ctx.worldVelocity)
                dynamics.step(ctx, out)
                val acceleration = out.forceWorld.y.toDouble() / ctx.massKg - ctx.gravity
                verticalVelocity += acceleration * ctx.dtSeconds
                clearance += verticalVelocity * ctx.dtSeconds
            }
            assertEquals(expectedFloatH, clearance, 0.05, shortId)
            assertEquals(0.0, verticalVelocity, 0.05, shortId)
        }
    }
}
