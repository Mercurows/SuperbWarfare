package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineType
import com.atsuishio.superbwarfare.data.vehicle.subdata.OBBInfo
import com.atsuishio.superbwarfare.data.vehicle.subdata.TurretInfo
import com.atsuishio.superbwarfare.entity.vehicle.model.VehicleSkeleton
import com.atsuishio.superbwarfare.physics.tracked.TrackedSide
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleDefinitions
import com.atsuishio.superbwarfare.tools.OBB
import com.google.gson.JsonParser
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import net.minecraft.world.phys.Vec3
import org.joml.Vector3d
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class TrackedHullBeltAlignmentTest {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val resources = File("src/main/resources")

    @Test
    fun fixedChassisBoxesClearTheCompiledEndWheelsAndTrackBands() {
        val ids = listOf("ztz_99a", "bmp_2", "bradley", "m_1a_2", "plz_05", "prism_tank", "t_90a", "yx_100")
        val violations = ArrayList<String>()
        for (id in ids) {
            val vehicleRoot = json.parseToJsonElement(
                File(resources, "data/superbwarfare/sbw/vehicles/$id.json").readText(),
            ).jsonObject
            val obbs = json.decodeFromJsonElement(
                ListSerializer(OBBInfo.serializer()),
                vehicleRoot.getValue("OBB"),
            )
            val turrets = vehicleRoot["Turrets"]?.let {
                json.decodeFromJsonElement(ListSerializer(TurretInfo.serializer()), it)
            }.orEmpty()
            val geometry = JsonParser.parseString(
                File(resources, "assets/superbwarfare/models/bedrock/vehicle/$id.geo.json").readText(),
            ).asJsonObject
            val skeleton = VehicleSkeleton(geometry, null)
            val collision = checkNotNull(obbs.firstOrNull { it.part == OBB.Part.COLLISION }) {
                "$id must define its vehicle Collision OBB"
            }
            val parts = VehiclePhysics.resolveLocalCollisionParts(
                obbSource = obbs,
                engineType = EngineType.TRACK,
                turrets = turrets,
                collision = collision,
                settings = VehiclePhysicsSettings(),
                vehicleId = "superbwarfare:$id",
                bindCubes = skeleton::bindCubes,
                isBoneUnder = { bone, ancestors -> skeleton.isDescendantOf(bone, ancestors) },
            )
            val loaded = TrackedVehicleDefinitions.load("superbwarfare:$id")
            assertTrue(loaded is TrackedVehicleDefinitions.Result.Loaded, "$id tracked spec failed to load: $loaded")
            val spec = (loaded as TrackedVehicleDefinitions.Result.Loaded).spec
            val chassisOrigin = Vec3(spec.chassisOriginX, spec.chassisOriginY, spec.chassisOriginZ)
            assertEquals(chassisOrigin, collision.position, "$id chassis origin")
            val contactHalfWidth = checkNotNull(spec.animatedBelt).contactHalfWidthM
            var minX = Double.NEGATIVE_INFINITY
            var maxX = Double.POSITIVE_INFINITY
            var minY = Double.NEGATIVE_INFINITY
            var minZ = Double.NEGATIVE_INFINITY
            var maxZ = Double.POSITIVE_INFINITY
            for (side in TrackedSide.entries) {
                val compiled = spec.side(side)
                val guides = compiled.wheels.filter { !it.isSuspended }
                assertEquals(2, guides.size, "$id $side end wheels")
                val centers = guides.map { compiled.envelope?.wheelCenters?.getValue(it.index) ?: it.bindCenter }
                val belt = compiled.belt
                val wheelHalfWidth = maxOf(belt.widthM * 0.5, contactHalfWidth)
                if (belt.centerPlaneX > 0.0) {
                    maxX = minOf(belt.centerPlaneX - belt.widthM * 0.5, centers.minOf { it.x } - wheelHalfWidth)
                } else {
                    minX = maxOf(belt.centerPlaneX + belt.widthM * 0.5, centers.maxOf { it.x } + wheelHalfWidth)
                }
                minY = maxOf(minY, centers.maxOf { it.y })
                val limits = guides.zip(centers)
                minZ = maxOf(minZ, limits.minOf { (wheel, center) -> center.z - wheel.radius - belt.thicknessM })
                maxZ = minOf(maxZ, limits.maxOf { (wheel, center) -> center.z + wheel.radius + belt.thicknessM })
            }
            check(parts.isNotEmpty()) { "$id must retain a physical chassis" }
            println("$id bounds x=[$minX,$maxX] y=$minY z=[$minZ,$maxZ]")
            val tolerance = 1e-6
            for ((index, part) in parts.withIndex()) {
                check(part.half.x > 0.001 && part.half.y > 0.001 && part.half.z > 0.001)
                for (x in listOf(-part.half.x, part.half.x)) {
                    for (y in listOf(-part.half.y, part.half.y)) {
                        for (z in listOf(-part.half.z, part.half.z)) {
                            val corner = part.rotation.transform(Vector3d(x, y, z))
                            corner.add(part.center.x, part.center.y, part.center.z)
                            if (corner.x < minX - tolerance || corner.x > maxX + tolerance ||
                                corner.y < minY - tolerance ||
                                corner.z < minZ - tolerance || corner.z > maxZ + tolerance
                            ) {
                                violations += "$id box $index corner $corner outside the chassis bounds"
                            }
                        }
                    }
                }
            }
        }
        assertTrue(violations.isEmpty(), violations.joinToString("\n"))
    }
}
