package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineType
import com.atsuishio.superbwarfare.data.vehicle.subdata.OBBInfo
import com.atsuishio.superbwarfare.data.vehicle.subdata.TurretInfo
import com.atsuishio.superbwarfare.entity.vehicle.model.VehicleSkeleton
import com.atsuishio.superbwarfare.physics.air.AirCraftKind
import com.atsuishio.superbwarfare.physics.air.AirResolverSource
import com.atsuishio.superbwarfare.physics.air.AirStepContext
import com.atsuishio.superbwarfare.physics.air.AirVehicleSpecResolver
import com.atsuishio.superbwarfare.physics.air.AirWrenchOutput
import com.atsuishio.superbwarfare.physics.air.AirshipDynamics
import com.atsuishio.superbwarfare.physics.air.LandingGearLayout
import com.atsuishio.superbwarfare.physics.turret.StaticTurretSpecResolver
import com.atsuishio.superbwarfare.physics.water.ShipPhysicsSpecResolver
import com.atsuishio.superbwarfare.tools.OBB
import com.google.gson.JsonParser
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.math.abs

/**
 * 全模组 44 款载具物理接入覆盖率、飞艇浮力/悬高动力学、船舰 5 点浮筒规格、
 * 轮椅/便携装配台 4 轮悬挂布局以及 10 款固定/牵引炮台规格的综合单元测试。
 */
class AllRemainingVehiclesPhysicsTest {

    private val testJson = Json { ignoreUnknownKeys = true }

    private fun vehiclesDir(): File {
        val candidates = listOf(
            File("src/main/resources/data/superbwarfare/sbw/vehicles"),
            File("../src/main/resources/data/superbwarfare/sbw/vehicles"),
        )
        return candidates.first { it.isDirectory }
    }

    private fun readVehicleJson(name: String): JsonObject {
        val file = File(vehiclesDir(), "$name.json")
        return testJson.parseToJsonElement(file.readText()) as JsonObject
    }

    private fun loadSkeleton(geoName: String): VehicleSkeleton {
        val candidates = listOf(
            File("src/main/resources/assets/superbwarfare/models/bedrock/vehicle/$geoName.geo.json"),
            File("../src/main/resources/assets/superbwarfare/models/bedrock/vehicle/$geoName.geo.json"),
        )
        val file = candidates.first { it.isFile }
        return VehicleSkeleton(JsonParser.parseString(file.readText()).asJsonObject, null)
    }

    private fun decodeObb(root: JsonObject): List<OBBInfo> {
        val elem = root["OBB"] ?: return emptyList()
        return testJson.decodeFromJsonElement(ListSerializer(OBBInfo.serializer()), elem)
    }

    private fun decodeTerrainCompat(root: JsonObject): List<Vec3> {
        val arr = root["TerrainCompat"] as? JsonArray ?: return emptyList()
        return arr.map { item ->
            val coords = item.jsonArray
            Vec3(coords[0].jsonPrimitive.double, coords[1].jsonPrimitive.double, coords[2].jsonPrimitive.double)
        }
    }

    @Test
    fun `every single vehicle json in mod resources is registered in physics allowlist`() {
        val jsonIds = vehiclesDir().listFiles()
            ?.filter { it.isFile && it.extension == "json" }
            ?.map { "superbwarfare:${it.nameWithoutExtension}" }
            ?.sorted()
            ?: emptyList()

        assertEquals(43, jsonIds.size, "Expected 43 builtin vehicle JSON definitions")
        val missingFromAllowlist = jsonIds.filterNot { VehiclePhysicsAllowlist.contains(it) }
        assertTrue(missingFromAllowlist.isEmpty(), "Unregistered vehicles in allowlist: $missingFromAllowlist")

        val missingFromBuiltin = jsonIds.filterNot { it in BuiltinVehicles.ids }
        assertTrue(missingFromBuiltin.isEmpty(), "Unregistered vehicles in BuiltinVehicles: $missingFromBuiltin")
        assertEquals(43, VehiclePhysicsAllowlist.enabledIds().size)
    }

    @Test
    fun `all three airships resolve valid specs and maintain neutral buoyancy and FloatHeight`() {
        for (name in listOf("kirov", "happiest_ghast", "air_sheep")) {
            val id = "superbwarfare:$name"
            assertTrue(VehiclePhysicsAllowlist.isAirRegistered(id), "$id must be air registered")
            assertEquals(VehiclePhysicsAllowlist.Model.AIRSHIP_MULTIBODY, VehiclePhysicsAllowlist.modelOf(id))

            val root = readVehicleJson(name)
            val ei = (root["EngineInfo"] as? JsonObject) ?: JsonObject(emptyMap())
            fun num(k: String, d: Double) = (ei[k] as? JsonPrimitive)?.doubleOrNull ?: d
            val obb = decodeObb(root)
            val collision = obb.firstOrNull { it.part == OBB.Part.COLLISION }
            val ref = collision?.position ?: Vec3(0.0, 2.0, 0.0)
            val rawParts = obb.filter {
                it.part != OBB.Part.COLLISION &&
                    it.part != OBB.Part.TURRET &&
                    it.turretId.isNullOrBlank() &&
                    (it.transform == null || it.transform.equals("default", ignoreCase = true))
            }.map { CollisionPart(it.size, it.position.subtract(ref)) }
            val massKg = ((root["Mass"] as? JsonPrimitive)?.doubleOrNull ?: 1.0).toFloat() * 1000f

            val spec = AirVehicleSpecResolver.resolve(
                AirResolverSource(
                    vehicleId = id,
                    engineType = EngineType.AIRSHIP,
                    terrainCompat = emptyList(),
                    collisionInfo = collision,
                    settings = VehiclePhysicsSettings(),
                    authoredMassKg = massKg,
                    rawHullParts = rawParts,
                    fallbackOriginY = 2.0,
                    speedRate = num("MaxForwardSpeedRate", 0.5),
                    maxBackwardSpeedRate = num("MaxBackwardSpeedRate", 0.25),
                    maxUpSpeedRate = num("MaxUpSpeedRate", 0.4),
                    maxDownSpeedRate = num("MaxDownSpeedRate", 0.4),
                    yawSpeed = num("SteeringSpeed", 1.0),
                    floatHeightM = num("FloatHeight", 2.0),
                )
            )
            assertNotNull(spec, "$name airship spec must resolve")
            assertEquals(AirCraftKind.AIRSHIP, spec!!.kind)
            assertEquals(LandingGearLayout.SKID, spec.gearLayout)
            assertTrue(spec.skidFeet.isEmpty(), "$name airship should keep raw upstream OBB without extra skids")
            // 上游 OBB 原样保留不被裁剪
            val finalParts = AirVehicleSpecResolver.finalizeAirHullParts(rawParts, spec)
            assertEquals(rawParts.size, finalParts.size, "$name upstream OBB count must be preserved")

            // 检验浮力平衡与无人自动悬高保持
            val airshipMassKg = massKg.toDouble().coerceAtLeast(35.0)
            val dynamics = AirshipDynamics(spec)
            val ctx = AirStepContext().apply {
                dtSeconds = 1.0 / 60.0
                this.massKg = airshipMassKg
                gravity = 9.81
                inertiaLocal.set(
                    (airshipMassKg * 4.0).toFloat(),
                    (airshipMassKg * 4.0).toFloat(),
                    (airshipMassKg * 4.0).toFloat(),
                )
                worldRotation.identity()
            }
            val out = AirWrenchOutput()
            val weight = airshipMassKg * 9.81

            // 1) 空艇低于 FloatHeight 时产生净向上浮力抬升至 FloatHeight
            ctx.input.clear()
            ctx.input.hasAnyPassenger = false
            ctx.input.airshipGroundClearanceM = spec.airshipFloatHeightM * 0.25
            dynamics.step(ctx, out)
            assertTrue(out.forceWorld.y.toDouble() > weight * 1.02, "$name below FloatHeight must climb: fy=${out.forceWorld.y} vs w=$weight")

            // 2) 空艇精确处于 FloatHeight 且速度为 0 时浮力精确平衡重力
            ctx.input.airshipGroundClearanceM = spec.airshipFloatHeightM
            dynamics.step(ctx, out)
            assertTrue(abs(out.forceWorld.y.toDouble() - weight) < weight * 0.02, "$name at FloatHeight must balance gravity")

            // 3) 驾驶 W 前进 + Space 上升产生正前推力与净升力
            ctx.input.hasAnyPassenger = true
            ctx.input.hasPilot = true
            ctx.input.engineActive = true
            ctx.input.moveForwardInput = 1.0
            ctx.input.verticalInput = 1.0
            repeat(30) { dynamics.step(ctx, out) }
            assertTrue(out.forceWorld.z > 0.0f, "$name forward throttle must generate +Z thrust")
            assertTrue(out.forceWorld.y.toDouble() > weight * 1.05, "$name Space climb must exceed gravity")
            assertTrue(out.rotorRpm > 0.5f, "$name propeller RPM must spin up")

            // 4) 飞艇右倾 35° 与大角度倒扣 150° 时必须产生负反馈左滚扶正力矩（torqueZ < 0）
            ctx.input.clear()
            ctx.input.hasAnyPassenger = true
            ctx.input.hasPilot = true
            ctx.input.engineActive = true
            ctx.localAngularVelocity.zero()
            for (bankDeg in listOf(35.0, 150.0)) {
                ctx.worldRotation.identity().rotateZ(Math.toRadians(bankDeg).toFloat())
                dynamics.step(ctx, out)
                assertTrue(
                    out.torqueWorld.z < -1.0f,
                    "$name right-banked ${bankDeg}deg must generate negative roll restoring torque, got ${out.torqueWorld.z}",
                )
            }
            ctx.worldRotation.identity()
        }
    }

    @Test
    fun `speedboat and tiny_speedboat resolve 5-point buoyancy layouts and closed mass plans`() {
        for (name in listOf("speedboat", "tiny_speedboat")) {
            val id = "superbwarfare:$name"
            assertTrue(VehiclePhysicsAllowlist.isShipRegistered(id), "$id must be ship registered")
            val root = readVehicleJson(name)
            val ei = (root["EngineInfo"] as? JsonObject) ?: JsonObject(emptyMap())
            fun num(k: String, d: Double) = (ei[k] as? JsonPrimitive)?.doubleOrNull ?: d
            val obb = decodeObb(root)
            val collision = obb.firstOrNull { it.part == OBB.Part.COLLISION }
            val ref = collision?.position ?: Vec3(0.0, 0.5, 0.0)
            val hullParts = obb.filter {
                it.part != OBB.Part.TURRET &&
                    it.turretId.isNullOrBlank() &&
                    (it.transform == null || it.transform.equals("default", ignoreCase = true))
            }.map { CollisionPart(it.size, it.position.subtract(ref)) }
            val massKg = ((root["Mass"] as? JsonPrimitive)?.doubleOrNull ?: 0.5).toFloat() * 1000f

            val shipSpec = ShipPhysicsSpecResolver.resolve(
                vehicleId = id,
                collisionInfo = collision,
                settings = VehiclePhysicsSettings(),
                authoredMassKg = massKg,
                hullParts = hullParts,
                maxForwardSpeedRate = num("MaxForwardSpeedRate", 1.4),
                maxBackwardSpeedRate = num("MaxBackwardSpeedRate", 0.8),
                steeringSpeed = num("SteeringSpeed", 0.15),
                bodyPitchRate = num("BodyPitchRate", 0.8),
                bodyRollRate = num("BodyRollRate", 0.8),
            )
            assertNotNull(shipSpec, "$name must resolve ShipPhysicsSpec")
            assertEquals(5, shipSpec!!.buoyancyPointsLocal.size, "$name must generate 5 buoyancy points")
            assertTrue(shipSpec.designDraftM in 0.18..0.75)
            assertTrue(shipSpec.maxForwardSpeedMps > 5.0)
            val plan = VehicleMassPlan.wheeled(
                totalMassKg = shipSpec.massKg.toFloat(),
                settings = VehiclePhysicsSettings(),
                anchored = false,
                hasWheelStations = false,
                turret = null,
                barrel = null,
            )
            assertTrue(plan.valid, "$name ship mass plan must close: ${plan.problems}")
        }
    }

    @Test
    fun `wheel_chair and vehicle_assembling_table resolve 4-wheel TerrainCompat independent suspension`() {
        val cases = listOf(
            Triple("wheel_chair", EngineType.WHEELCHAIR, 0.5),
            Triple("vehicle_assembling_table", EngineType.EMPTY, 0.9375),
        )
        for ((name, engine, fallbackY) in cases) {
            val id = "superbwarfare:$name"
            assertEquals(VehiclePhysicsAllowlist.Model.WHEEL_JOINT, VehiclePhysicsAllowlist.modelOf(id))
            val root = readVehicleJson(name)
            val compat = decodeTerrainCompat(root)
            assertEquals(4, compat.size, "$name must author 4 TerrainCompat points")
            val result = GroundVehicleLayouts.resolve(
                engine = engine,
                collision = null,
                obb = emptyList(),
                terrainCompat = compat,
                fallbackOrigin = Vec3(0.0, fallbackY, 0.0),
                allowTerrainCompatWheels = true,
            )
            assertTrue(result.valid, "$name 4-wheel layout failed: ${result.reason}")
            val layout = result.layout!!
            assertEquals(4, layout.stations.size)
            assertEquals(2, layout.suspensionSides.size)
            assertTrue(layout.stations.any { it.steerable }, "$name front wheels must steer")
            assertTrue(layout.stations.any { !it.steerable }, "$name rear wheels must be non-steerable")
            // 车轮底面必须精准贴在 y = 0
            for (st in layout.stations) {
                val bottomWorldY = st.center.y + fallbackY - st.contactRadius
                assertTrue(abs(bottomWorldY) < 1.0e-6, "$name wheel bottom should sit at y=0, got $bottomWorldY")
            }
        }
    }

    @Test
    fun `all 10 static turrets and type_63 towed artillery resolve valid specs and upstream OBBs`() {
        val fixedIds = listOf(
            "annihilator", "bl_132", "mle_1934", "mk_42",
            "hpj_11", "waveforce_tower", "laser_tower", "tow", "mortar", "type_63",
        )
        for (name in fixedIds) {
            val id = "superbwarfare:$name"
            assertTrue(VehiclePhysicsAllowlist.isStaticTurretRegistered(id), "$id must be static turret registered")
            val root = readVehicleJson(name)
            val obb = decodeObb(root)
            val massKg = (((root["Mass"] as? JsonPrimitive)?.doubleOrNull ?: 0.05) * 1000.0).toFloat().coerceAtLeast(35f)
            val spec = StaticTurretSpecResolver.resolve(
                vehicleId = id,
                obb = obb,
                collision = obb.firstOrNull { it.part == OBB.Part.COLLISION },
                settings = VehiclePhysicsSettings(),
                authoredMassKg = massKg,
                hullParts = emptyList(),
                fallbackHalf = Vec3(0.8, 0.8, 0.8),
                fallbackOriginY = 0.8,
                preserveEntityAngles = name == "mortar",
            )
            if (name == "type_63") {
                assertTrue(spec.towedTwoWheel, "type_63 must resolve two towed physics wheels")
                assertEquals(2, spec.towedWheels.size, "type_63 must have left and right wheels")
            } else {
                assertFalse(spec.towedTwoWheel, "$name should not be treated as towed two-wheel artillery")
            }
            assertEquals(name == "mortar", spec.preserveEntityAngles, "$name preserveEntityAngles mismatch")
        }

        // 额外验证 annihilator 的上游骨骼 OBB（obb_body 20 块 + obb_barrel 15 块）能精确解析进 ArticulationResolver
        val annRoot = readVehicleJson("annihilator")
        val annObb = decodeObb(annRoot)
        val annTurrets = testJson.decodeFromJsonElement(ListSerializer(TurretInfo.serializer()), annRoot.getValue("Turrets"))
        val annSkeleton = loadSkeleton("annihilator")
        val mainTurret = annTurrets.first { it.id == "main" }
        val yawPivotRaw = annSkeleton.bindPivot(mainTurret.yawBone)!!
        val pitchPivotRaw = annSkeleton.bindPivot(mainTurret.pitchBone)!!
        val turretPos = Vec3(-yawPivotRaw.x, yawPivotRaw.y, -yawPivotRaw.z)
        val pitchPos = Vec3(-pitchPivotRaw.x, pitchPivotRaw.y, -pitchPivotRaw.z)
        val (turretSpec, barrelSpec) = ArticulationResolver.resolve(
            ArticulationSource(
                turretPos = turretPos,
                barrelPos = pitchPos.subtract(turretPos),
                obb = annObb,
                yawRangeDeg = mainTurret.turretYawRange,
                pitchRangeDeg = mainTurret.barrelPitchRange,
                traverseDegPerTick = mainTurret.turnSpeed,
                mainTurretId = mainTurret.id,
                yawBone = mainTurret.yawBone,
                pitchBone = mainTurret.pitchBone,
                boneCubes = { bone -> annSkeleton.bindCubes(bone) },
                isUnderBone = { bone, ancestor -> annSkeleton.isDescendantOf(bone, listOf(ancestor)) },
            ),
            chassisCenter = Vec3(0.0, 2.1, 0.0),
        )
        assertNotNull(turretSpec, "annihilator must resolve turret articulation")
        assertNotNull(barrelSpec, "annihilator must resolve triple-barrel articulation")
        assertEquals(18, turretSpec!!.parts.size, "annihilator turret must keep all 18 non-degenerate obb_body cubes (20 total minus 2 zero-thickness planes)")
        assertEquals(15, barrelSpec!!.parts.size, "annihilator barrel must keep all 15 upstream obb_barrel cubes")
    }
}
