package com.atsuishio.superbwarfare.physics.air

import com.atsuishio.superbwarfare.data.vehicle.DefaultVehicleData
import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineType
import com.atsuishio.superbwarfare.data.vehicle.subdata.OBBInfo
import com.atsuishio.superbwarfare.data.vehicle.subdata.TurretInfo
import com.atsuishio.superbwarfare.entity.vehicle.model.VehicleSkeleton
import com.atsuishio.superbwarfare.physics.ArticulationResolver
import com.atsuishio.superbwarfare.physics.ArticulationSource
import com.atsuishio.superbwarfare.physics.BuiltinVehicles
import com.atsuishio.superbwarfare.physics.GroundVehicleLayouts
import com.atsuishio.superbwarfare.physics.VehiclePhysicsAllowlist
import com.atsuishio.superbwarfare.physics.VehiclePhysicsSettings
import com.atsuishio.superbwarfare.tools.OBB
import com.google.gson.JsonParser
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.math.abs

class DronePhysicsAndBoneObbTest {

    private val testJson = Json { ignoreUnknownKeys = true }

    private fun readVehicleJsonObject(name: String): JsonObject {
        val candidates = listOf(
            File("src/main/resources/data/superbwarfare/sbw/vehicles/$name.json"),
            File("../src/main/resources/data/superbwarfare/sbw/vehicles/$name.json"),
        )
        val text = candidates.firstOrNull { it.isFile }?.readText()
            ?: javaClass.getResourceAsStream("/data/superbwarfare/sbw/vehicles/$name.json")?.bufferedReader()?.use { it.readText() }
            ?: error("Missing vehicle data $name.json")
        return testJson.parseToJsonElement(text) as JsonObject
    }

    private fun loadSkeleton(geoName: String): VehicleSkeleton {
        val candidates = listOf(
            File("src/main/resources/assets/superbwarfare/models/bedrock/vehicle/$geoName.geo.json"),
            File("../src/main/resources/assets/superbwarfare/models/bedrock/vehicle/$geoName.geo.json"),
        )
        val text = candidates.firstOrNull { it.isFile }?.readText()
            ?: javaClass.getResourceAsStream("/assets/superbwarfare/models/bedrock/vehicle/$geoName.geo.json")?.bufferedReader()?.use { it.readText() }
            ?: error("Missing geo model $geoName.geo.json")
        return VehicleSkeleton(JsonParser.parseString(text).asJsonObject, null)
    }

    private fun buildAirSource(name: String): AirResolverSource {
        val root = readVehicleJsonObject(name)
        val engineName = (root["EngineType"] as JsonPrimitive).content
        val engineType = when (engineName) {
            "Drone" -> EngineType.DRONE
            "FpvDrone" -> EngineType.FPV_DRONE
            else -> error("Unexpected engine $engineName")
        }
        val ei = (root["EngineInfo"] as? JsonObject) ?: JsonObject(emptyMap())
        fun num(k: String, d: Double) = (ei[k] as? JsonPrimitive)?.doubleOrNull ?: d
        return AirResolverSource(
            vehicleId = "superbwarfare:$name",
            engineType = engineType,
            terrainCompat = emptyList(),
            collisionInfo = null,
            settings = VehiclePhysicsSettings(),
            authoredMassKg = 2.0f,
            rawHullParts = emptyList(),
            fallbackOriginY = 0.15,
            pitchSpeed = num("PitchSpeed", 1.0),
            yawSpeed = num("YawSpeed", 1.0),
            rollSpeed = num("RollSpeed", 1.0),
            liftSpeed = num("LiftSpeed", 1.0),
            speedRate = num("Speed", 1.0),
            clampPitchDeg = num("ClampPitch", if (engineType == EngineType.DRONE) 30.0 else 514.0),
            clampRollDeg = num("ClampRoll", if (engineType == EngineType.DRONE) 30.0 else 514.0),
        )
    }

    @Test
    fun `drone and fpv_drone are registered and resolve valid air physics specs`() {
        assertTrue("superbwarfare:drone" in BuiltinVehicles.ids)
        assertTrue("superbwarfare:fpv_drone" in BuiltinVehicles.ids)
        assertTrue(VehiclePhysicsAllowlist.isAirRegistered("superbwarfare:drone"))
        assertTrue(VehiclePhysicsAllowlist.isAirRegistered("superbwarfare:fpv_drone"))
        assertEquals(VehiclePhysicsAllowlist.Model.DRONE_MULTIBODY, VehiclePhysicsAllowlist.modelOf("superbwarfare:drone"))
        assertEquals(VehiclePhysicsAllowlist.Model.DRONE_MULTIBODY, VehiclePhysicsAllowlist.modelOf("superbwarfare:fpv_drone"))

        val droneSpec = AirVehicleSpecResolver.resolve(buildAirSource("drone"))
        val fpvSpec = AirVehicleSpecResolver.resolve(buildAirSource("fpv_drone"))

        assertNotNull(droneSpec)
        assertNotNull(fpvSpec)
        assertEquals(AirCraftKind.DRONE, droneSpec!!.kind)
        assertEquals(AirCraftKind.FPV_DRONE, fpvSpec!!.kind)
        assertEquals(LandingGearLayout.SKID, droneSpec.gearLayout)
        assertEquals(LandingGearLayout.SKID, fpvSpec.gearLayout)
        assertEquals(2, droneSpec.skidFeet.size, "drone should receive compact symmetrical skid feet")
        assertEquals(2, fpvSpec.skidFeet.size, "fpv_drone should receive compact symmetrical skid feet")
        assertTrue(fpvSpec.aero.rotorMaxThrustN > droneSpec.aero.rotorMaxThrustN, "FPV drone must have higher max TWR")
        assertTrue(fpvSpec.aero.maxSpeedMps > droneSpec.aero.maxSpeedMps, "FPV drone must have higher top speed")
    }

    @Test
    fun `stabilized drone hovers against gravity, climbs on vertical input, and tilts forward on W`() {
        val spec = AirVehicleSpecResolver.resolve(buildAirSource("drone"))!!
        val dynamics = DroneDynamics(spec)
        val ctx = AirStepContext().apply {
            dtSeconds = 1.0 / 60.0
            massKg = 2.0
            gravity = 9.81
            inertiaLocal.set(0.18f, 0.25f, 0.18f)
            worldRotation.identity()
            grounded = false
        }
        val out = AirWrenchOutput()

        // 1. 悬停配平：旋翼预热 30 步（0.5 s）后垂向推力应近似抵消重力 m*g
        ctx.input.clear()
        ctx.input.engineActive = true
        ctx.input.hasPilot = true
        ctx.input.powerNormalized = 0.5
        repeat(30) { dynamics.step(ctx, out) }
        val weight = ctx.massKg * ctx.gravity
        assertTrue(
            abs(out.forceWorld.y - weight) < weight * 0.12,
            "Hover thrust ${out.forceWorld.y} N should balance weight $weight N",
        )
        assertTrue(out.rotorRpm > 0.7f, "Rotor RPM should spin up for hover")

        // 2. 上升指令：verticalInput = +1 时产生明显大于重力的净升力
        ctx.input.verticalInput = 1.0
        repeat(15) { dynamics.step(ctx, out) }
        assertTrue(out.forceWorld.y > weight * 1.4, "Climb input must produce strong upward excess thrust: ${out.forceWorld.y}")

        // 3. 前飞指令：moveForwardInput = +1 时产生正前向力和正俯仰前倾力矩
        ctx.input.verticalInput = 0.0
        ctx.input.moveForwardInput = 1.0
        dynamics.step(ctx, out)
        assertTrue(out.forceWorld.z > 0.5f, "Forward input must push forward (+Z): ${out.forceWorld.z}")
        assertTrue(out.torqueWorld.x > 0.05f, "Forward input must command nose-down pitch torque (+X): ${out.torqueWorld.x}")

        // 4. 断电坠落：engineActive = false 后推力立刻归零
        ctx.input.engineActive = false
        dynamics.step(ctx, out)
        assertEquals(0f, out.forceWorld.y, 0.01f, "Unpowered drone must drop thrust to zero")
    }

    @Test
    fun `fpv drone delivers high-TWR acro flight and auto-levels when hoverMode is engaged`() {
        val spec = AirVehicleSpecResolver.resolve(buildAirSource("fpv_drone"))!!
        val dynamics = DroneDynamics(spec)
        val ctx = AirStepContext().apply {
            dtSeconds = 1.0 / 60.0
            massKg = 2.0
            gravity = 9.81
            inertiaLocal.set(0.14f, 0.22f, 0.14f)
            grounded = false
        }
        val out = AirWrenchOutput()
        val weight = ctx.massKg * ctx.gravity

        // 1. Acro 满油门高速爆发：预热 20 步后推重比超过 2.5G
        ctx.input.clear()
        ctx.input.engineActive = true
        ctx.input.hasPilot = true
        ctx.input.powerNormalized = 1.0
        ctx.input.hoverEngaged = false
        ctx.worldRotation.identity()
        repeat(20) { dynamics.step(ctx, out) }
        assertTrue(out.forceWorld.y > weight * 2.5, "Full-throttle FPV thrust must exceed 2.5G, got ${out.forceWorld.y / weight}G")

        // 2. Acro 自由滚转：倾斜 35° 后松杆不会强行回平（torqueZ 仅阻尼趋近 0）
        ctx.worldRotation.set(Quaternionf().rotationZ(Math.toRadians(35.0).toFloat()))
        ctx.localAngularVelocity.set(0f, 0f, 0f)
        ctx.input.rollStick = 0.0
        dynamics.step(ctx, out)
        assertTrue(abs(out.torqueWorld.z) < 0.05f, "Acro FPV must hold bank angle without auto-leveling, got ${out.torqueWorld.z}")

        // 3. 切换微操悬停模式（hoverEngaged = true）：倾斜 35° 时立即产生反向回平力矩
        ctx.input.hoverEngaged = true
        dynamics.step(ctx, out)
        assertTrue(out.torqueWorld.z < -0.1f, "Hover mode FPV must generate restoring roll torque, got ${out.torqueWorld.z}")
    }

    @Test
    fun `drone and fpv_drone drop and settle cleanly on skid feet in native Bullet 60Hz`() {
        for (name in listOf("drone", "fpv_drone")) {
            val bundle = AirLandingGearNativePhysicsTest.loadFromResources(name)
            AirLandingGearNativePhysicsTest.NativeAirTestRig(bundle, spawnOriginY = 0.6).use { rig ->
                repeat(180) { rig.step() }
                val pos = rig.position()
                val vel = rig.velocity()
                val att = AttitudeIndicators.fromQuaternion(rig.rotation())
                assertTrue(rig.landingGear.supported, "$name must settle supported on floor")
                assertTrue(pos.y > -0.25 && pos.y < 0.35, "$name rest y=${pos.y} out of range")
                assertTrue(abs(vel.y) < 0.10, "$name residual vertical velocity ${vel.y} too large")
                assertTrue(att.uprightness > 0.95f, "$name tipped over on landing: uprightness=${att.uprightness}")
            }
        }
    }

    @Test
    fun `lav_150 skeleton bone OBBs resolve four valid wheel stations`() {
        val root = readVehicleJsonObject("lav_150")
        val obb = testJson.decodeFromJsonElement(ListSerializer(OBBInfo.serializer()), root.getValue("OBB"))
        val skeleton = loadSkeleton("lav_150")
        val collision = obb.firstOrNull { it.part == OBB.Part.COLLISION }
        assertNotNull(collision, "lav_150 must keep a Collision OBB")

        val layout = GroundVehicleLayouts.resolve(EngineType.WHEEL, collision, obb) { bone -> skeleton.bindCubes(bone) }
        assertTrue(layout.valid, "lav_150 bone-driven wheel layout failed: ${layout.reason}")
        val stations = layout.layout!!.stations
        assertEquals(4, stations.size, "lav_150 should resolve 4 wheel stations from obb_wheel_* bones")
        assertEquals(2, layout.layout!!.suspensionSides.size)
        assertTrue(stations.any { it.steerable }, "Front wheels must be marked steerable")
    }

    @Test
    fun `bmp_2 multi-turret and bone OBBs resolve main turret and barrel articulation`() {
        val root = readVehicleJsonObject("bmp_2")
        val obb = testJson.decodeFromJsonElement(ListSerializer(OBBInfo.serializer()), root.getValue("OBB"))
        val turrets = testJson.decodeFromJsonElement(ListSerializer(TurretInfo.serializer()), root.getValue("Turrets"))
        val skeleton = loadSkeleton("bmp_2")
        val mainTurret = turrets.firstOrNull { it.id == "main" }
        assertNotNull(mainTurret, "bmp_2 must declare main turret in Turrets list")

        val yawPivotRaw = skeleton.bindPivot(mainTurret!!.yawBone)
        val pitchPivotRaw = skeleton.bindPivot(mainTurret.pitchBone)
        assertNotNull(yawPivotRaw)
        assertNotNull(pitchPivotRaw)
        val turretPos = Vec3(-yawPivotRaw!!.x, yawPivotRaw.y, -yawPivotRaw.z)
        val pitchPos = Vec3(-pitchPivotRaw!!.x, pitchPivotRaw.y, -pitchPivotRaw.z)
        val barrelPos = pitchPos.subtract(turretPos)
        val collision = obb.first { it.part == OBB.Part.COLLISION }

        val (turretSpec, barrelSpec) = ArticulationResolver.resolve(
            ArticulationSource(
                turretPos = turretPos,
                barrelPos = barrelPos,
                obb = obb,
                yawRangeDeg = mainTurret.turretYawRange,
                pitchRangeDeg = mainTurret.barrelPitchRange,
                traverseDegPerTick = mainTurret.turnSpeed,
                mainTurretId = mainTurret.id,
                yawBone = mainTurret.yawBone,
                pitchBone = mainTurret.pitchBone,
                boneCubes = { bone -> skeleton.bindCubes(bone) },
                isUnderBone = { bone, ancestor -> skeleton.isDescendantOf(bone, listOf(ancestor)) },
            ),
            chassisCenter = collision.position,
        )

        assertNotNull(turretSpec, "bmp_2 obb_turret bone must resolve physical turret articulation")
        assertNotNull(barrelSpec, "bmp_2 obb_barrel bone must resolve physical barrel articulation")
        assertEquals(6, turretSpec!!.parts.size, "bmp_2 obb_turret must keep all 6 turret cubes (not fall back to virtual hub)")
        assertEquals(2, barrelSpec!!.parts.size, "bmp_2 obb_barrel must keep both barrel cubes")
        assertTrue(turretSpec!!.parts.isNotEmpty(), "Turret must contain cubes from obb_turret")
        assertTrue(barrelSpec!!.parts.isNotEmpty(), "Barrel must contain cubes from obb_barrel")
    }
}
