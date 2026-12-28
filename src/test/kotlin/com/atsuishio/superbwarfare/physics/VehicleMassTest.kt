package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.data.vehicle.subdata.OBBInfo
import com.atsuishio.superbwarfare.entity.vehicle.model.VehicleSkeleton
import com.google.gson.JsonParser
import kotlinx.serialization.json.Json
import org.joml.Quaterniond
import org.joml.Vector3d
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.io.File

class VehicleMassTest {
    private fun box(x: Double, mass: Double) =
        NativeHullBox(Vector3d(x, 1.0, 0.0), Vector3d(1.0), Quaterniond(), mass)

    @Test
    fun weightedCenterAndOffsetPreserveCollisionGeometry() {
        val boxes = listOf(box(0.0, 1.0), box(4.0, 3.0), box(30.0, 0.0))
        val plan = NativeHullPlan.fromBindBoxes(boxes, Vector3d(-0.25, -0.2, 0.5))!!
        assertEquals(4f, plan.massKg)
        assertEquals(Vector3d(2.75, 0.8, 0.5), plan.massCenter)
        assertEquals(4.0, plan.boxes[1].center.x)
        assertNull(NativeHullPlan.fromBindBoxes(boxes, Vector3d(Double.NaN)))
        assertNull(NativeHullPlan.fromBindBoxes(listOf(box(0.0, 0.0))))
        assertNull(NativeHullPlan.fromBindBoxes(listOf(box(0.0, 5.0), box(1.0, -1.0))))
    }

    @Test
    fun wheelReferencesAreOrderedAndNeverCreateHitboxes() {
        val left = OBBInfo(mass = 0.4, massBody = "Wheel:0")
        val right = OBBInfo(mass = 0.2, massBody = "Wheel:1")
        assertTrue(left.isBodyReference)
        assertEquals(listOf(400f, 200f), listOf(right, left).wheelMassesKg())
        assertTrue(listOf(left, left).wheelMassesKg().isEmpty())
        val turret = left.copy(massBody = "Turret:main")
        assertNull(listOf(box(1.0, 1.0)).jointPlan(listOf(turret), "Turret:main"))
        assertEquals(400f, listOf(box(1.0, 0.0)).jointPlan(listOf(turret), "Turret:main")!!.massKg)
    }

    @Test
    fun multiCubeMassAndRotatedInertia() {
        val long = box(1.0, 0.0).copy(halfExtents = Vector3d(2.0, 1.0, 1.0),
            rotation = Quaterniond().rotateZ(Math.PI / 2))
        val boxes = listOf(long, box(-2.0, 0.0)).withMassKg(3.0)
        assertEquals(listOf(2.0, 1.0), boxes.map { it.massKg })
        val center = NativeHullPlan.fromBindBoxes(boxes)!!.massCenter
        assertEquals(Vector3d(0.0, 1.0, 0.0), center)
        val tensor = boxes.inertiaAt(center)
        assertEquals(4.0, tensor.m00(), 1e-9)
        assertEquals(8.0, tensor.m11(), 1e-9)
        assertEquals(10.0, tensor.m22(), 1e-9)
    }

    @Test
    fun builtInMassEntriesHaveUsableBindCubesAndConserveMass() {
        val root = File(System.getProperty("sbw.projectDir", "."), "src/main/resources")
        val vehicles = root.resolve("data/superbwarfare/sbw/vehicles").listFiles { f -> f.extension == "json" }!!
        assertTrue(vehicles.size >= 43)
        val json = Json { ignoreUnknownKeys = true }
        for (file in vehicles) {
            val id = file.nameWithoutExtension
            val data = JsonParser.parseString(file.readText()).asJsonObject
            assertFalse(data.has("Mass"), id)
            val entries = data.getAsJsonArray("OBB").map { json.decodeFromString(OBBInfo.serializer(), it.toString()) }
            val geo = root.resolve("assets/superbwarfare/models/bedrock/vehicle/$id.geo.json")
            val skeleton = VehicleSkeleton(JsonParser.parseString(geo.readText()).asJsonObject, null)
            var kg = 0.0
            val hull = mutableListOf<NativeHullBox>()
            for ((i, entry) in entries.withIndex()) {
                val label = "$id OBB[$i] ${entry.bone}"
                assertTrue(entry.mass.isFinite() && entry.mass >= 0.0, label)
                if (entry.mass == 0.0) continue
                if (entry.isBodyReference) {
                    kg += entry.mass * 1000.0
                    continue
                }
                val boxes = skeleton.bindCubes(entry.bone!!)!!.filter {
                    minOf(it.halfExtents.x, it.halfExtents.y, it.halfExtents.z) > 1e-3
                }.map { NativeHullBox(it.center, it.halfExtents, it.rotation) }.withMassKg(entry.mass * 1000.0)
                val plan = checkNotNull(NativeHullPlan.fromBindBoxes(boxes)) { label }
                assertTrue(massMatches((entry.mass * 1000).toFloat(), plan.massKg), label)
                if (entry.massBody == "Hull" || entry.massBody == null && !entry.part.name.startsWith("WHEEL")) hull.addAll(boxes)
                kg += plan.massKg
            }
            assertTrue(massMatches(entries.sumOf { it.mass * 1000.0 }.toFloat(), kg.toFloat()), id)
            val target = when (id) {
                "bmp_2" -> Vector3d(0.0, 1.129954, -0.059390)
                "a_10a" -> Vector3d(0.0, 1.78, -0.094)
                "truck" -> Vector3d(-0.000018, 0.980418, 0.704038)
                "ac_130h" -> Vector3d(-0.005328, 3.704799, 1.213134)
                "sodayo_pick_up" -> Vector3d(0.0, 0.519, 0.563)
                else -> null
            }
            if (target != null) {
                val offset = data.getAsJsonObject("Physics").getAsJsonArray("CenterOfMassOffset")
                val plan = NativeHullPlan.fromBindBoxes(hull, Vector3d(offset[0].asDouble,
                    offset[1].asDouble, offset[2].asDouble))!!
                assertEquals(0.0, plan.massCenter.distance(target), 2e-5, "$id center: " + plan.massCenter)
            }
            val wheels = entries.wheelMassesKg()
            assertEquals(entries.count { it.massBody?.startsWith("Wheel:") == true }, wheels.size, id)
            assertTrue(wheels.all { it > 0f }, id)
        }
    }
}
