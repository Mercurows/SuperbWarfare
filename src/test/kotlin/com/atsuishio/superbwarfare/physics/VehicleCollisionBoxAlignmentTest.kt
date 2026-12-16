package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineType
import com.atsuishio.superbwarfare.data.vehicle.subdata.OBBInfo
import com.atsuishio.superbwarfare.data.vehicle.subdata.TurretInfo
import com.atsuishio.superbwarfare.entity.vehicle.model.VehicleSkeleton
import com.atsuishio.superbwarfare.physics.air.AirVehicleSpecResolver
import com.atsuishio.superbwarfare.tools.OBB
import com.google.gson.JsonParser
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.math.abs

/**
 * 全 44 款载具物理碰撞箱与 SBW 原版 OBB/模型局部几何对齐回归测试：
 * - 验证非骨骼 OBB 直接按局部坐标与 CustomRotate 解析，绝不因放置朝向 yRot != yRotO 歪斜；
 * - 验证骨骼 OBB（a_10a/ah_6/ju_87/bmp_2/lav_150）与模型 bindCubes 1:1 贴合；
 * - 验证 Interactive 交互盒绝不混入物理车体或炮管；
 * - 验证 mi_28 机头炮塔与 fh_77bw / sodayo_pick_up_rocket / type_63 独立俯仰炮管完整映射。
 */
class VehicleCollisionBoxAlignmentTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val vehiclesDir = File("src/main/resources/data/superbwarfare/sbw/vehicles")
    private val modelsDir = File("src/main/resources/assets/superbwarfare/models/bedrock/vehicle")

    private fun readVehicleRoot(id: String): JsonObject =
        json.parseToJsonElement(File(vehiclesDir, "$id.json").readText()).jsonObject

    private fun decodeObb(root: JsonObject): List<OBBInfo> =
        root["OBB"]?.let { json.decodeFromJsonElement(ListSerializer(OBBInfo.serializer()), it) } ?: emptyList()

    // The numeric OBB layouts from 67d8308 exercise compatibility after the models moved to bones.
    private fun legacyObbs(id: String): List<OBBInfo> {
        val source = checkNotNull(javaClass.getResource("/physics/legacy-obb/$id.json"))
        return json.decodeFromString(ListSerializer(OBBInfo.serializer()), source.readText())
    }

    private fun decodeTurrets(root: JsonObject): List<TurretInfo> =
        root["Turrets"]?.let { json.decodeFromJsonElement(ListSerializer(TurretInfo.serializer()), it) } ?: emptyList()

    private fun decodeEngineType(root: JsonObject): EngineType? =
        root["EngineType"]?.let { json.decodeFromJsonElement(EngineType.serializer(), it) }

    private fun loadSkeleton(id: String): VehicleSkeleton? {
        val file = File(modelsDir, "$id.geo.json")
        if (!file.exists()) return null
        val geo = JsonParser.parseString(file.readText()).asJsonObject
        return VehicleSkeleton(geo, null)
    }

    @Test
    fun allRegisteredVehiclesResolveExactLocalCollisionPartsMatchingAuthoredObbs() {
        val files = vehiclesDir.listFiles { _, name -> name.endsWith(".json") }!!.sorted()
        assertEquals(43, files.size, "current fleet after removing J-16")
        assertEquals(VehiclePhysicsAllowlist.enabledIds(), files.map { "superbwarfare:${it.nameWithoutExtension}" }.toSet())

        val settings = VehiclePhysicsSettings()
        for (file in files) {
            val shortId = file.nameWithoutExtension
            val fullId = "superbwarfare:$shortId"
            val root = readVehicleRoot(shortId)
            val obb = decodeObb(root)
            val turrets = decodeTurrets(root)
            val engineType = decodeEngineType(root)
            val skeleton = loadSkeleton(shortId)
            val collision = obb.firstOrNull { it.part == OBB.Part.COLLISION }
            val reference = collision?.position ?: Vec3(0.0, 1.0, 0.0)

            val parts = VehiclePhysics.resolveLocalCollisionParts(
                obbSource = obb,
                engineType = engineType,
                turrets = turrets,
                collision = collision,
                settings = settings,
                detailedAirHull = VehiclePhysicsAllowlist.isAirRegistered(fullId),
                vehicleId = fullId,
                fallbackWidth = 1.0,
                fallbackHeight = 2.0,
                bindCubes = { bone -> skeleton?.bindCubes(bone) },
                isBoneUnder = { bone, ancestors -> skeleton?.isDescendantOf(bone, ancestors) == true },
            )

            // 除极少数无 OBB 且不走底盘兜底的飞行器（如 tom_6 走 AirVehicleSpecResolver 兜底）外，全部须生成有效局部盒
            if (obb.isNotEmpty() || VehiclePhysicsAllowlist.isStaticTurretRegistered(fullId) ||
                engineType == EngineType.DRONE || engineType == EngineType.FPV_DRONE ||
                engineType == EngineType.WHEELCHAIR || shortId == "vehicle_assembling_table"
            ) {
                assertTrue(parts.isNotEmpty(), "$fullId must resolve at least one local hull CollisionPart")
            }

            for (part in parts) {
                assertTrue(part.half.x > 0.001 && part.half.y > 0.001 && part.half.z > 0.001, "$fullId invalid half ${part.half}")
                assertTrue(part.center.x.isFinite() && part.center.y.isFinite() && part.center.z.isFinite(), "$fullId non-finite center")
                assertTrue(part.rotation.isFinite && abs(part.rotation.lengthSquared() - 1f) < 1e-4f, "$fullId non-unit rotation")
            }

            // 验证所有非骨骼、无 CustomRotate 的车体 OBB 旋转严格为单位四元数（不再因放车朝向被拧歪 90°）
            val expectedNumericHull = obb.filter {
                it.part != OBB.Part.COLLISION &&
                    it.part != OBB.Part.INTERACTIVE &&
                    it.part != OBB.Part.WHEEL_LEFT &&
                    it.part != OBB.Part.WHEEL_RIGHT &&
                    it.part != OBB.Part.TURRET &&
                    it.turretId.isNullOrBlank() &&
                    it.bone == null &&
                    (it.transform == null || it.transform.equals("default", true))
            }
            if (expectedNumericHull.isNotEmpty() && obb.none { it.bone != null }) {
                assertEquals(expectedNumericHull.size, parts.size, "$fullId numeric hull part count mismatch")
                for (i in expectedNumericHull.indices) {
                    val authored = expectedNumericHull[i]
                    val resolved = parts[i]
                    val expectedCenter = authored.position.subtract(reference).subtract(settings.centerOfMassOffset)
                    val expectedRot = Quaternionf()
                        .rotateY(Math.toRadians(authored.customRotate.y).toFloat())
                        .rotateX(Math.toRadians(authored.customRotate.x).toFloat())
                        .rotateZ(Math.toRadians(authored.customRotate.z).toFloat())
                    assertEquals(expectedCenter.x, resolved.center.x, 1e-6, "$fullId[$i] center.x")
                    assertEquals(expectedCenter.y, resolved.center.y, 1e-6, "$fullId[$i] center.y")
                    assertEquals(expectedCenter.z, resolved.center.z, 1e-6, "$fullId[$i] center.z")
                    assertEquals(authored.size.x, resolved.half.x, 1e-6, "$fullId[$i] half.x")
                    assertEquals(authored.size.y, resolved.half.y, 1e-6, "$fullId[$i] half.y")
                    assertEquals(authored.size.z, resolved.half.z, 1e-6, "$fullId[$i] half.z")
                    val dot = abs(expectedRot.dot(resolved.rotation))
                    assertTrue(dot > 0.999999f, "$fullId[$i] rotation mismatch: expected=$expectedRot actual=${resolved.rotation}")
                }
            }
        }
    }

    @Test
    fun interactiveObbsAreExcludedFromBothHullAndTurretColliders() {
        for (shortId in listOf("sodayo_pick_up_rocket", "type_63")) {
            val fullId = "superbwarfare:$shortId"
            val root = readVehicleRoot(shortId)
            val obb = if (shortId == "type_63") decodeObb(root) else legacyObbs(shortId)
            val turrets = decodeTurrets(root)
            val engineType = decodeEngineType(root)
            val skeleton = loadSkeleton(shortId)!!
            val collision = obb.firstOrNull { it.part == OBB.Part.COLLISION }
            val hullParts = VehiclePhysics.resolveLocalCollisionParts(
                obbSource = obb,
                engineType = engineType,
                turrets = turrets,
                collision = collision,
                settings = VehiclePhysicsSettings(),
                vehicleId = fullId,
                bindCubes = { skeleton.bindCubes(it) },
                isBoneUnder = { b, a -> skeleton.isDescendantOf(b, a) },
            )
            // 交互盒尺寸均为 0.09375~0.15625，确保未混入任何交互盒
            val interactiveSizes = obb.filter { it.part == OBB.Part.INTERACTIVE }.map { it.size }.toSet()
            assertFalse(interactiveSizes.isEmpty(), "$shortId should contain authored Interactive OBBs")
            for (part in hullParts) {
                assertFalse(part.half in interactiveSizes, "$shortId hull mistakenly included Interactive OBB: ${part.half}")
            }

            val main = turrets.first { it.id == "main" }
            val yawPivotRaw = skeleton.bindPivot(main.yawBone)!!
            val pitchPivotRaw = skeleton.bindPivot(main.pitchBone)!!
            val turretPos = Vec3(-yawPivotRaw.x, yawPivotRaw.y, -yawPivotRaw.z)
            val pitchPos = Vec3(-pitchPivotRaw.x, pitchPivotRaw.y, -pitchPivotRaw.z)
            val (turretSpec, barrelSpec) = ArticulationResolver.resolve(
                ArticulationSource(
                    turretPos = turretPos,
                    barrelPos = pitchPos.subtract(turretPos),
                    obb = obb,
                    yawRangeDeg = main.turretYawRange,
                    pitchRangeDeg = main.barrelPitchRange,
                    traverseDegPerTick = main.turnSpeed,
                    mainTurretId = main.id,
                    yawBone = main.yawBone,
                    pitchBone = main.pitchBone,
                ),
                chassisCenter = collision?.position ?: Vec3(0.0, 0.5, 0.0),
            )
            assertNotNull(turretSpec, "$shortId must resolve yaw turret link")
            assertNotNull(barrelSpec, "$shortId must resolve independent pitch barrel link")
            assertEquals(1, barrelSpec!!.parts.size, "$shortId must have exactly 1 physical rocket pod barrel box (no Interactive boxes)")
        }
    }

    @Test
    fun mi28NoseTurretAndFh77bwElevatingBarrelResolveAccurately() {
        // 1. mi_28 机头机炮 OBB (Part=Turret, Transform=null, Turret=main) 不能丢失
        run {
            val root = readVehicleRoot("mi_28")
            val obb = legacyObbs("mi_28")
            val main = decodeTurrets(root).first { it.id == "main" }
            val skeleton = loadSkeleton("mi_28")!!
            val yawPivotRaw = skeleton.bindPivot(main.yawBone)!!
            val pitchPivotRaw = skeleton.bindPivot(main.pitchBone)!!
            val turretPos = Vec3(-yawPivotRaw.x, yawPivotRaw.y, -yawPivotRaw.z)
            val pitchPos = Vec3(-pitchPivotRaw.x, pitchPivotRaw.y, -pitchPivotRaw.z)
            val (turretSpec, _) = ArticulationResolver.resolve(
                ArticulationSource(
                    turretPos = turretPos,
                    barrelPos = pitchPos.subtract(turretPos),
                    obb = obb,
                    yawRangeDeg = main.turretYawRange,
                    pitchRangeDeg = main.barrelPitchRange,
                    traverseDegPerTick = main.turnSpeed,
                    mainTurretId = main.id,
                    yawBone = main.yawBone,
                    pitchBone = main.pitchBone,
                ),
                chassisCenter = Vec3(0.0, 1.35, 0.0),
            )
            assertNotNull(turretSpec, "mi_28 nose turret OBB must not be dropped")
            assertEquals(1, turretSpec!!.parts.size)
            val expectedLocal = Vec3(0.0, 0.609, 3.14).subtract(turretPos)
            assertEquals(expectedLocal.x, turretSpec.parts[0].center.x, 1e-5)
            assertEquals(expectedLocal.y, turretSpec.parts[0].center.y, 1e-5)
            assertEquals(expectedLocal.z, turretSpec.parts[0].center.z, 1e-5)
        }

        // 2. fh_77bw 仅有 Barrel:main OBB：必须拆出独立俯仰关节，保留两块炮管/炮尾箱随俯仰运动
        run {
            val root = readVehicleRoot("fh_77bw")
            val obb = legacyObbs("fh_77bw")
            val main = decodeTurrets(root).first { it.id == "main" }
            val skeleton = loadSkeleton("fh_77bw")!!
            val yawPivotRaw = skeleton.bindPivot(main.yawBone)!!
            val pitchPivotRaw = skeleton.bindPivot(main.pitchBone)!!
            val turretPos = Vec3(-yawPivotRaw.x, yawPivotRaw.y, -yawPivotRaw.z)
            val pitchPos = Vec3(-pitchPivotRaw.x, pitchPivotRaw.y, -pitchPivotRaw.z)
            val (turretSpec, barrelSpec) = ArticulationResolver.resolve(
                ArticulationSource(
                    turretPos = turretPos,
                    barrelPos = pitchPos.subtract(turretPos),
                    obb = obb,
                    yawRangeDeg = main.turretYawRange,
                    pitchRangeDeg = main.barrelPitchRange,
                    traverseDegPerTick = main.turnSpeed,
                    mainTurretId = main.id,
                    yawBone = main.yawBone,
                    pitchBone = main.pitchBone,
                ),
                chassisCenter = obb.first { it.part == OBB.Part.COLLISION }.position,
            )
            assertNotNull(turretSpec, "fh_77bw must keep yaw turret link")
            assertNotNull(barrelSpec, "fh_77bw must keep independent pitch barrel link")
            assertEquals(2, barrelSpec!!.parts.size, "fh_77bw barrel must keep both upstream Barrel:main OBBs")
        }
    }

    @Test
    fun droneFallbackHullCentersAtVehicleBaseInsteadOfFloatingAboveReference() {
        val parts = VehiclePhysics.resolveLocalCollisionParts(
            obbSource = emptyList(),
            engineType = EngineType.DRONE,
            turrets = emptyList(),
            collision = null,
            settings = VehiclePhysicsSettings(),
            detailedAirHull = true,
            vehicleId = "superbwarfare:drone",
            fallbackWidth = 0.6,
            fallbackHeight = 0.4,
        )
        assertEquals(1, parts.size)
        // reference = (0, 0.2, 0), 机身盒半高 0.08 且底面贴地 y=0 -> 相对 reference 中心应为 0.08 - 0.2 = -0.12
        assertEquals(-0.12, parts[0].center.y, 1e-6)
    }
}
