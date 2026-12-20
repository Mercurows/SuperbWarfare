package com.atsuishio.superbwarfare.physics.ground

import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineType
import com.atsuishio.superbwarfare.data.vehicle.subdata.OBBInfo
import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelInfo
import com.atsuishio.superbwarfare.physics.GroundVehicleLayouts
import com.atsuishio.superbwarfare.physics.VehiclePhysicsSettings
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class WheelDriveTest {
    private fun vehicle(name: String) = checkNotNull(javaClass.getResourceAsStream(
        "/data/superbwarfare/sbw/vehicles/$name.json"
    )).bufferedReader().use { Json.parseToJsonElement(it.readText()).jsonObject }

    @Test fun truckFrontObbsOverrideAllWheelDrive() {
        val boxes = Json.decodeFromJsonElement<List<OBBInfo>>(vehicle("truck").getValue("OBB"))
        val wheels = boxes.filter { it.bone!!.startsWith("obb_wheel") }.reversed().map {
            val bone = it.bone!!
            it.copy(position = Vec3(if ('L' in bone) 1.0 else -1.0, 0.4, 1.0 - bone.first(Char::isDigit).digitToInt()),
                size = Vec3(0.2, 0.4, 0.4))
        }
        val layout = checkNotNull(GroundVehicleLayouts.resolve(EngineType.WHEEL, Vec3.ZERO, wheels).layout)
        assertEquals(listOf(false, true, true, false, true, true), layout.stations.map {
            WheelDrive.All.drives(it.steerable, it.driven)
        })
    }

    @Test fun explicitChairWheelsOverrideEvenAnOppositeAxleDefault() {
        val wheels = Json.decodeFromJsonElement<List<WheelInfo>>(vehicle("wheel_chair").getValue("Wheels"))
        val layout = checkNotNull(GroundVehicleLayouts.resolve(EngineType.WHEELCHAIR, Vec3.ZERO, emptyList(), wheels,
            bonePosition = { Vec3(if ('l' in it) 0.5 else -0.5, 0.5, if (it.endsWith('b')) -0.4 else 0.4) }).layout)
        assertEquals(listOf(false, true, false, true), layout.stations.map { WheelDrive.Front.drives(it.steerable, it.driven) })
        assertEquals(0.565576, layout.driveRadius(WheelDrive.Front), 1e-6)
    }

    @Test fun axleDefaultsCanBeOverriddenOnJustOneSide() {
        assertEquals(true, WheelDrive.Rear.drives(front = true, driven = true))
        assertEquals(false, WheelDrive.Rear.drives(front = true))
        for (name in listOf("lav_ad", "lav_25", "lav_150", "fh_77bw", "vehicle_assembling_table")) {
            val physics = vehicle(name).getValue("Physics").jsonObject
            assertEquals(WheelDrive.All, Json { ignoreUnknownKeys = true }
                .decodeFromJsonElement<VehiclePhysicsSettings>(physics).wheelDrive, name)
        }
    }
}
