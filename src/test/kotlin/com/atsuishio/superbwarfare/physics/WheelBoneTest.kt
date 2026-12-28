package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.entity.vehicle.model.VehicleSkeleton
import com.google.gson.JsonParser
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

internal fun wheelSkeleton(id: String): VehicleSkeleton {
    val geo = File(System.getProperty("sbw.projectDir", "."), "src/main/resources/assets/superbwarfare/models/bedrock/vehicle/$id.geo.json")
    return VehicleSkeleton(JsonParser.parseString(geo.readText()).asJsonObject, null)
}

class WheelBoneTest {
    @Test
    fun `built-in wheel positions resolve to distinct model pivots`() {
        val vehicles = File(System.getProperty("sbw.projectDir", "."), "src/main/resources/data/superbwarfare/sbw/vehicles")
        for (file in vehicles.listFiles { f -> f.extension == "json" }!!) {
            val data = JsonParser.parseString(file.readText()).asJsonObject
            val wheels = data.getAsJsonArray("Wheels") ?: continue
            val skeleton = wheelSkeleton(file.nameWithoutExtension)
            val pivots = mutableSetOf<org.joml.Vector3d>()
            for ((index, wheel) in wheels.withIndex()) {
                val position = wheel.asJsonObject.get("Position")
                val label = "${file.name} Wheels[$index] $position"
                assertTrue(position.isJsonPrimitive && position.asJsonPrimitive.isString, label)
                val pivot = checkNotNull(skeleton.bindPivot(position.asString)) { label }
                assertTrue(pivot.isFinite && pivots.add(pivot), label)
            }
        }
    }
}
