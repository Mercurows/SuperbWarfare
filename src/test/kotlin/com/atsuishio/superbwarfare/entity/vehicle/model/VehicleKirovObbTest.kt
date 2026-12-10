package com.atsuishio.superbwarfare.entity.vehicle.model

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.joml.Matrix3d
import org.joml.Matrix4d
import org.joml.Quaterniond
import org.joml.Vector3d
import java.io.File

/** Standalone entry point so Kirov geometry can also be verified independently of other vehicles. */
fun main() = VehicleKirovObbChecks.run()

/** Original numeric Kirov OBBs, captured before the model migration (duplicates are intentional). */
internal object VehicleKirovObbChecks {
    private val original = JsonParser.parseString("""[
        {"Part":"Collision","Size":[7.125,7.125,31.9375],"Position":[0,18.667,0]},
        {"Size":[7.125,2.9375,18.406],"Position":[0,18.667,3.531]},
        {"Size":[7.125,2.9375,18.406],"Position":[0,18.667,3.531]},
        {"Size":[7.125,2.9375,18.406],"Position":[0,18.667,3.531],"CustomRotate":[0,0,45]},
        {"Size":[7.125,2.9375,18.406],"Position":[0,18.667,3.531],"CustomRotate":[0,0,-45]},
        {"Size":[7.125,2.9375,18.406],"Position":[0,18.667,3.531],"CustomRotate":[0,0,90]},
        {"Size":[5.55,2.289,4.972],"Position":[0,18.667,26.909]},
        {"Size":[5.55,2.289,4.972],"Position":[0,18.667,26.909]},
        {"Size":[5.55,2.289,4.972],"Position":[0,18.667,26.909],"CustomRotate":[0,0,45]},
        {"Size":[5.55,2.289,4.972],"Position":[0,18.667,26.909],"CustomRotate":[0,0,-45]},
        {"Size":[5.55,2.289,4.972],"Position":[0,18.667,26.909],"CustomRotate":[0,0,90]},
        {"Size":[4.829,1.991,5.594],"Position":[0,18.667,-20.468]},
        {"Size":[4.829,1.991,5.594],"Position":[0,18.667,-20.468]},
        {"Size":[4.829,1.991,5.594],"Position":[0,18.667,-20.468],"CustomRotate":[0,0,45]},
        {"Size":[4.829,1.991,5.594],"Position":[0,18.667,-20.468],"CustomRotate":[0,0,-45]},
        {"Size":[4.829,1.991,5.594],"Position":[0,18.667,-20.468],"CustomRotate":[0,0,90]},
        {"Size":[1.813,1.813,2.031],"Position":[0,18.667,-28.0938],"CustomRotate":[0,0,45]},
        {"Size":[3.651,0.928,2.938],"Position":[0,24.417,-28.938]},
        {"Size":[3.651,0.928,2.938],"Position":[0,12.917,-28.938]},
        {"Size":[0.928,3.651,2.938],"Position":[-5.759,18.667,-28.938]},
        {"Size":[0.928,3.651,2.938],"Position":[5.759,18.667,-28.938]},
        {"Size":[2.094,2.313,0.969],"Position":[-9.219,18.042,-0.531]},
        {"Size":[2.094,2.313,0.969],"Position":[9.219,18.042,-0.531]},
        {"Size":[2.094,0.969,2.313],"Position":[-9.219,18.667,-13.406]},
        {"Size":[2.094,0.969,2.313],"Position":[9.219,18.667,-13.406]},
        {"Size":[0.469,1.188,1],"Position":[0,26.979,-13.0625]},
        {"Size":[0.906,0.906,2.313],"Position":[0,29.01,-13.406]},
        {"Size":[1.488,0.875,13.6875],"Position":[0,10.667,3]},
        {"Size":[1.488,4,6],"Position":[0,5.792,-0.875]},
        {"Size":[2.625,2.0625,3.7813],"Position":[0,7.729,12.906]},
        {"Size":[2,2,4],"Position":[0,2.0417,-8.75]}
    ]""").asJsonArray

    private fun vector(value: JsonElement): Vector3d {
        val array = value.asJsonArray
        check(array.size() == 3)
        return Vector3d(array[0].asDouble, array[1].asDouble, array[2].asDouble)
    }

    private fun near(expected: Vector3d, actual: Vector3d, label: String) {
        check(expected.isFinite && actual.isFinite && expected.distance(actual) < 1e-8) {
            "$label: expected $expected, got $actual"
        }
    }

    /** Signed axes and corresponding eight corners, not just AABB/volume equivalence. */
    private fun box(expectedCenter: Vector3d, expectedHalf: Vector3d, expectedRotation: Quaterniond,
                    actual: VehicleSkeleton.BindCube, label: String) {
        near(expectedCenter, actual.center, "$label center")
        near(expectedHalf, actual.halfExtents, "$label half-extents")
        for (axis in listOf(Vector3d(1.0, 0.0, 0.0), Vector3d(0.0, 1.0, 0.0), Vector3d(0.0, 0.0, 1.0))) {
            near(expectedRotation.transform(Vector3d(axis)), actual.rotation.transform(Vector3d(axis)), "$label axis $axis")
        }
        for (x in listOf(-1.0, 1.0)) for (y in listOf(-1.0, 1.0)) for (z in listOf(-1.0, 1.0)) {
            val corner = Vector3d(expectedHalf).mul(x, y, z)
            val expected = expectedRotation.transform(Vector3d(corner)).add(expectedCenter)
            val actualCorner = actual.rotation.transform(Vector3d(actual.halfExtents).mul(x, y, z)).add(actual.center)
            near(expected, actualCorner, "$label corner $corner")
        }
    }

    private data class Hull(val yaw: Double, val pitch: Double, val roll: Double,
                            val fakePitch: Double = 0.0, val fakeRoll: Double = 0.0)

    fun run() {
        fun read(file: File): JsonObject = JsonParser.parseString(file.readText()).asJsonObject
        val assets = File("src/main/resources/assets")
        val data = read(File("src/main/resources/data/superbwarfare/sbw/vehicles/kirov.json"))
        val entries = data.getAsJsonArray("OBB")
        check(original.size() == 31 && entries.size() == original.size()) { "Kirov OBB count/order changed" }
        check(entries[0] == original[0]) { "Kirov physical Collision must remain exactly unchanged" }
        val height = data.get("RotateOffsetHeight").asDouble
        check(height == 24.0)
        val manifest = read(File(assets, "superbwarfare/sbw/vehicles/kirov.json"))
        val definitions = manifest.get("Models")
        val models = if (definitions.isJsonArray) definitions.asJsonArray.toList() else listOf(definitions)
        val main = models.first { (it.asJsonObject.get("LODDistance")?.asDouble ?: 0.0) <= 0.0 }.asJsonObject
        val location = main.get("Model").asString.split(':', limit = 2)
        check(location.size == 2)
        val geometry = read(File(assets, "${location[0]}/${location[1]}"))
        val bones = geometry.getAsJsonArray("minecraft:geometry")[0].asJsonObject.getAsJsonArray("bones")
            .map { it.asJsonObject }
        val expectedNames = (1..30).map { "obb_kirov_${it.toString().padStart(2, '0')}" }
        val obbBones = bones.filter { it.get("name").asString.startsWith("obb_kirov_") }
        check(obbBones.map { it.get("name").asString } == expectedNames)
        check(bones.map { it.get("name").asString }.distinct().size == bones.size)
        val runtime = VehicleSkeleton(geometry, null)
        val worldOrigin = Vector3d(123.25, -35.75, 64.125)
        val hulls = listOf(Hull(0.0, 0.0, 0.0), Hull(90.0, 0.0, 0.0), Hull(-137.0, 23.0, -31.0),
            Hull(179.0, -48.0, 67.0), Hull(41.0, 89.0, -91.0), Hull(-321.0, -73.0, 143.0),
            Hull(17.0, 28.0, -32.0, 4.0, -7.0), Hull(-73.0, -42.0, 83.0, -11.0, 6.0))
        var worldChecks = 0
        var rotated = 0
        for (index in 1 until original.size()) {
            val old = original[index].asJsonObject
            val name = expectedNames[index - 1] // Original zero-based array index; Collision remains at 0.
            val migrated = entries[index].asJsonObject
            check(migrated.keySet() == setOf("Bone") && migrated.get("Bone").asString == name) {
                "Kirov OBB[$index] must be only Bone=$name, without numeric geometry or reorder"
            }
            check(isVehicleObbBoneName(name) && Regex(VEHICLE_OBB_BONE_PATTERN_REGEX).matches(name))
            val bone = obbBones[index - 1]
            check(bone.get("parent").asString == "root") { "$name must not follow propeller/rudder/control" }
            val cube = bone.getAsJsonArray("cubes").single().asJsonObject
            check(cube.getAsJsonObject("uv").size() == 0) { "$name must be data-only, not visible textured geometry" }
            val center = vector(old.get("Position"))
            val half = vector(old.get("Size"))
            val bedrockCenter = Vector3d(center.x, center.y, -center.z).mul(16.0)
            near(bedrockCenter, vector(bone.get("pivot")), "$name bone pivot")
            near(Vector3d(center.x - half.x, center.y - half.y, -center.z - half.z).mul(16.0),
                vector(cube.get("origin")), "$name cube origin")
            near(Vector3d(half).mul(32.0), vector(cube.get("size")), "$name cube size")
            val angles = old.get("CustomRotate")?.let(::vector) ?: Vector3d()
            check(angles.x == 0.0 && angles.y == 0.0) // This migration contains only legacy Z rotations.
            // VehicleEntity.updateOBB uses Y * X * Z (not a generic XYZ convention).
            val legacyRotation = Quaterniond().rotateY(Math.toRadians(angles.y))
                .rotateX(Math.toRadians(angles.x)).rotateZ(Math.toRadians(angles.z))
            if (old.has("CustomRotate")) {
                near(bedrockCenter, vector(cube.get("pivot")), "$name cube rotation pivot")
                near(Vector3d(0.0, 0.0, -angles.z), vector(cube.get("rotation")), "$name legacy +Z becomes cube -Z")
                rotated++
            }
            box(center, half, legacyRotation, checkNotNull(runtime.bindCubes(name)).single(), "$name bind")
            for (time in listOf(0f, 0.5f, 7.25f)) {
                runtime.pose(time)
                box(center, half, legacyRotation, checkNotNull(runtime.posedCubes(name)).single(), "$name posed@$time")
            }
            // Independent assembly of old numeric and new model-world conventions, including Kirov's
            // 24-block rotation pivot. These are math-only ports: no entity/client class can be loaded.
            val posed = checkNotNull(runtime.posedCubes(name)).single()
            for (hull in hulls) {
                val newWorld = Matrix4d().translate(worldOrigin).translate(0.0, height, 0.0)
                    .rotateY(Math.toRadians(-hull.yaw + 180.0))
                    .rotateX(Math.toRadians(-hull.pitch - hull.fakePitch))
                    .rotateZ(Math.toRadians(-hull.roll - hull.fakeRoll))
                    .translate(0.0, -height, 0.0).rotateY(Math.PI)
                val actual = VehicleSkeleton.BindCube(newWorld.transformPosition(Vector3d(posed.center)),
                    Vector3d(posed.halfExtents),
                    Quaterniond().setFromUnnormalized(Matrix3d(newWorld)).normalize().mul(posed.rotation).normalize())
                // VectorTool.combineRotations and getVehicleTransform omit fake angles: their exact
                // old numeric equivalence is asserted only for fake=0. With nonzero fake angles, the
                // contract is instead uniform rendered-hull following, NOT old numeric equivalence.
                val effectiveRotation = Quaterniond().rotateY(Math.toRadians(-hull.yaw))
                    .rotateX(Math.toRadians(hull.pitch + hull.fakePitch))
                    .rotateZ(Math.toRadians(hull.roll + hull.fakeRoll))
                val expectedCenter = effectiveRotation.transform(Vector3d(center).sub(0.0, height, 0.0))
                    .add(0.0, height, 0.0).add(worldOrigin)
                val mode = if (hull.fakePitch == 0.0 && hull.fakeRoll == 0.0) "old-numeric-equivalent" else "rendered-hull-following"
                box(expectedCenter, half, Quaterniond(effectiveRotation).mul(legacyRotation), actual, "$name $mode $hull")
                worldChecks++
            }
        }
        check(rotated == 10 && worldChecks == 240)
        // Three duplicate pairs must remain separate entries, separate bones and identical geometry.
        for ((first, second) in listOf(1 to 2, 6 to 7, 11 to 12)) {
            check(original[first] == original[second])
            check(entries[first] != entries[second])
            val a = checkNotNull(runtime.bindCubes(expectedNames[first - 1])).single()
            val b = checkNotNull(runtime.bindCubes(expectedNames[second - 1])).single()
            box(a.center, a.halfExtents, a.rotation, b, "preserved duplicate $first/$second")
        }
        println("Kirov OBB migration: Collision unchanged; 30 independent hidden cube bones, 10 Z rotations, " +
            "3 duplicate pairs, $worldChecks world-box samples with axes and 8 corners.")
    }
}
