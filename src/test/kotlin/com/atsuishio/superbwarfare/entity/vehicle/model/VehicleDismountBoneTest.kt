package com.atsuishio.superbwarfare.entity.vehicle.model

import com.atsuishio.superbwarfare.data.vehicle.subdata.DismountInfo
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.*
import org.joml.Matrix4d
import org.joml.Quaterniond
import org.joml.Vector3d
import java.io.File

/** Standalone bone-dismount schema and model regression; no renderer or game bootstrap. */
fun main() {
    checkDismountSerialization()
    checkDismountParentFrames()
    checkNestedDismountScanning()
    checkPackagedDismountBones()
    println("Vehicle bone-dismount schema, ejection compatibility and model checks passed.")
}

private fun checkDismountSerialization() {
    val json = Json { encodeDefaults = true }
    val defaults = json.decodeFromString<DismountInfo>("{}")
    check(defaults.position == "")
    check(!defaults.canEject && defaults.ejectForce == 2.0)
    val defaultJson = json.encodeToJsonElement(defaults).jsonObject
    check(defaultJson.getValue("Position").jsonPrimitive.isString)
    check(defaultJson.getValue("Position").jsonPrimitive.content == "")
    check(defaultJson.getValue("EjectPosition") == JsonNull)
    check(defaultJson.getValue("EjectDirection").jsonPrimitive.content == "Up")
    check(!defaultJson.getValue("CanEject").jsonPrimitive.boolean)
    check(defaultJson.getValue("EjectForce").jsonPrimitive.double == 2.0)
    check("Transform" !in defaultJson)
    check(DismountInfo::class.java.declaredFields.none { it.name.equals("transform", ignoreCase = true) })
    check(DismountInfo::class.java.methods.none { it.name == "getTransform" || it.name == "setTransform" })

    val named = json.decodeFromString<DismountInfo>("""{"Position":"dismount_2"}""")
    check(named.position == "dismount_2")
    val encoded = json.encodeToJsonElement(named).jsonObject
    check(encoded.getValue("Position").jsonPrimitive.isString)
    check(encoded.getValue("Position").jsonPrimitive.content == "dismount_2")
    check(json.decodeFromJsonElement(DismountInfo.serializer(), encoded).position == "dismount_2")
    check("Transform" !in encoded)
    // A blank name is a deliberate request for automatic safe dismount, not a numeric fallback.
    check(json.decodeFromString<DismountInfo>("""{"Position":""}""").position == "")
    check(json.decodeFromString<DismountInfo>("""{"CanEject":true}""").position == "")

    val tolerant = Json { encodeDefaults = true; ignoreUnknownKeys = true }
    fun rejected(text: String, codec: Json = json) {
        for (tree in listOf(false, true)) {
            var failed = false
            try {
                if (tree) codec.decodeFromJsonElement(DismountInfo.serializer(), Json.parseToJsonElement(text))
                else codec.decodeFromString<DismountInfo>(text)
            } catch (_: SerializationException) { failed = true }
            check(failed) { "Invalid dismount schema accepted via ${if (tree) "tree" else "stream"}: $text" }
        }
    }
    for (invalid in listOf("123", "-1.25", "true", "false", "[1,2,3]", "{}", "null")) {
        rejected("""{"Position":$invalid}""")
        rejected("""{"Position":$invalid}""", tolerant)
    }
    rejected("""{"Position":"dismount_1","Transform":"Vehicle"}""")
    val discarded = tolerant.decodeFromString<DismountInfo>("""{"Position":"dismount_1","Transform":"Turret:main"}""")
    check(discarded.position == "dismount_1")
    check("Transform" !in tolerant.encodeToJsonElement(discarded).jsonObject)

    // Ejection remains an independent configuration: numeric launch positions/directions are not bones.
    for (direction in listOf("\"Up\"", "[0.25,1,-0.5]", "null")) {
        val info = json.decodeFromString<DismountInfo>("""{
            "Position":"dismount_1","CanEject":true,"EjectPosition":[1.25,-2,3.5],
            "EjectDirection":$direction,"EjectForce":4.5
        }""")
        val element = json.encodeToJsonElement(info).jsonObject
        check(info.position == "dismount_1" && info.canEject && info.ejectForce == 4.5)
        check(element.getValue("EjectPosition").jsonArray.map { it.jsonPrimitive.double } == listOf(1.25, -2.0, 3.5))
        when (direction) {
            "\"Up\"" -> check(element.getValue("EjectDirection").jsonPrimitive.content == "Up")
            "null" -> check(element.getValue("EjectDirection") == JsonNull)
            else -> check(element.getValue("EjectDirection").jsonArray.map { it.jsonPrimitive.double } == listOf(0.25, 1.0, -0.5))
        }
        val roundTrip = json.decodeFromJsonElement(DismountInfo.serializer(), element)
        check(json.encodeToJsonElement(roundTrip) == element)
        check("Transform" !in element)
    }
}

private fun dismountVector(expected: Vector3d, actual: Vector3d) {
    check(expected.distanceSquared(actual) < 1e-10) { "Expected $expected, got $actual" }
}

private fun checkDismountParentFrames() {
    val geometry = JsonParser.parseString("""{"minecraft:geometry":[{"bones":[
        {"name":"dismount_1","parent":"mount","pivot":[-32,16,16]},
        {"name":"mount","parent":"root","pivot":[-16,16,0],"rotation":[0,0,90]},
        {"name":"root","pivot":[-16,0,0],"rotation":[0,-90,0]}
    ]}]}""").asJsonObject
    val skeleton = VehicleSkeleton(geometry, null)
    val bind = checkNotNull(skeleton.anchor("dismount_1"))
    dismountVector(Vector3d(2.0, 2.0, 0.0), bind.getTranslation(Vector3d()))
    val q = Quaterniond().rotationZ(Math.PI / 2)
    skeleton.setBoneLocalPose("mount", SyncedBonePose("mount", 0.25, -0.125, 0.5,
        q.x, q.y, q.z, q.w, 2.0, 3.0, 4.0))
    val posed = checkNotNull(skeleton.anchor("dismount_1"))
    dismountVector(Vector3d(5.5, 2.875, -0.25), posed.getTranslation(Vector3d()))
    val world = Matrix4d().translation(10.0, 20.0, 30.0).rotateY(Math.PI / 2).mul(posed)
    dismountVector(Vector3d(9.75, 22.875, 24.5), world.getTranslation(Vector3d()))
    check(skeleton.anchor("missing_dismount") == null && skeleton.anchor("") == null)
    skeleton.pose(0f)
    dismountVector(Vector3d(2.0, 2.0, 0.0), checkNotNull(skeleton.anchor("dismount_1")).getTranslation(Vector3d()))

    // Ejection's numeric direction is translation-invariant and still uses the vehicle frame.
    val vehicle = Matrix4d().translation(12.0, -7.0, 31.0).rotateY(0.7).rotateX(-0.2).rotateZ(0.3)
    val launch = Vector3d(0.25, 1.0, -0.5)
    val legacyDifference = vehicle.transformPosition(Vector3d(launch).mul(2.0))
        .sub(vehicle.transformPosition(Vector3d(launch)))
    dismountVector(legacyDifference, vehicle.transformDirection(Vector3d(launch)))
}

private fun dismountEntries(value: JsonElement): List<Pair<String, JsonObject>> {
    val entries = mutableListOf<Pair<String, JsonObject>>()
    fun visit(node: JsonElement, path: String) {
        when {
            node.isJsonArray -> node.asJsonArray.forEachIndexed { index, child -> visit(child, "$path[$index]") }
            node.isJsonObject -> for ((key, child) in node.asJsonObject.entrySet()) {
                val childPath = "$path.$key"
                if (key == "DismountInfo") {
                    check(child.isJsonObject) { "$childPath must be a dismount object" }
                    entries += childPath to child.asJsonObject
                }
                visit(child, childPath)
            }
        }
    }
    visit(value, "$")
    return entries
}

/** Missing Position is valid: CanEject-only and other configs still use automatic safe dismount. */
private fun dismountBoneName(info: JsonObject, label: String): String? {
    check(!info.has("Transform")) { "$label retains removed Transform" }
    val position = info.get("Position") ?: return null
    check(position.isJsonPrimitive && position.asJsonPrimitive.isString) { "$label Position must be a bone-name string" }
    return position.asString.also { check(it.isNotBlank()) { "$label has an empty explicit bone Position" } }
}

private fun checkNestedDismountScanning() {
    val fixture = JsonParser.parseString("""{
        "Seats":[{"DismountInfo":{"Position":"dismount_1"}}],
        "Variants":[{"Override":{"Seats":[{"DismountInfo":{"CanEject":true}}]}}],
        "Deep":{"DismountInfo":{"Position":"dismount_2"}}
    }""")
    val entries = dismountEntries(fixture)
    check(entries.map { dismountBoneName(it.second, it.first) } == listOf("dismount_1", null, "dismount_2"))
    check(entries[1].first == "$.Variants[0].Override.Seats[0].DismountInfo")
    val legacy = JsonParser.parseString("""{"Variant":{"DismountInfo":{"CanEject":true,"Transform":"Vehicle"}}}""")
    val entry = dismountEntries(legacy).single()
    check(runCatching { dismountBoneName(entry.second, entry.first) }.isFailure)
}

private fun checkPackagedDismountBones() {
    val resources = File("src/main/resources")
    val assets = File(resources, "assets")
    fun read(file: File): JsonObject = JsonParser.parseString(file.readText()).asJsonObject
    var vehicles = 0
    var points = 0
    var automatic = 0
    var parentFrames = 0
    for (namespace in File(resources, "data").listFiles().orEmpty().filter { it.isDirectory }) {
        val directory = File(namespace, "sbw/vehicles")
        for (file in directory.walkTopDown().filter { it.isFile && it.extension == "json" }) {
            val entries = dismountEntries(read(file))
            if (entries.isEmpty()) continue
            val explicit = entries.mapNotNull { (path, info) ->
                val label = "${namespace.name}/${file.name}:$path"
                val bone = dismountBoneName(info, label)
                // Validate retained ejection fields as well as bone-only Position without accessing Vec3.
                Json.decodeFromString<DismountInfo>(info.toString())
                if (bone == null) { automatic++; null } else label to bone
            }
            vehicles++
            if (explicit.isEmpty()) continue
            val manifestFile = File(assets, "${namespace.name}/sbw/vehicles/${file.relativeTo(directory).invariantSeparatorsPath}")
            check(manifestFile.isFile) { "Missing model manifest for ${file.name}" }
            val definitions = checkNotNull(read(manifestFile).get("Models"))
            val models = if (definitions.isJsonArray) definitions.asJsonArray.toList() else listOf(definitions)
            val main = models.firstOrNull { (it.asJsonObject.get("LODDistance")?.asDouble ?: 0.0) <= 0.0 }
                ?.asJsonObject ?: error("No main model for ${file.name}")
            val modelPath = main.get("Model").asString
            val parts = modelPath.split(':', limit = 2)
            check(parts.size == 2) { "Expected namespaced model resource: $modelPath" }
            val geometry = read(File(assets, "${parts[0]}/${parts[1]}"))
            val skeleton = VehicleSkeleton(geometry, null)
            val definition = if (geometry.has("minecraft:geometry")) geometry.getAsJsonArray("minecraft:geometry").first().asJsonObject
                else geometry.entrySet().first { it.key.startsWith("geometry.") }.value.asJsonObject
            val bones = definition.getAsJsonArray("bones").associate { it.asJsonObject.get("name").asString to it.asJsonObject }
            for ((label, name) in explicit) {
                skeleton.pose(0f)
                val anchor = checkNotNull(skeleton.anchor(name)) { "$label references missing $name in $modelPath" }
                check(anchor.isFinite && anchor.getTranslation(Vector3d()).isFinite) { "$label has invalid bone position" }
                bones[name]?.get("parent")?.asString?.let { parent ->
                    val local = Matrix4d(checkNotNull(skeleton.anchor(parent))).invert().mul(anchor)
                    val q = Quaterniond().rotationXYZ(0.2, -0.4, 0.1)
                    skeleton.setBoneLocalPose(parent, SyncedBonePose(parent, 0.25, -0.125, 0.5,
                        q.x, q.y, q.z, q.w, 1.5, 0.75, 2.0))
                    val expected = checkNotNull(skeleton.anchor(parent)).mul(local)
                    check(expected.equals(checkNotNull(skeleton.anchor(name)), 1e-8)) {
                        "$label did not inherit parent $parent rotation/translation/scale"
                    }
                    parentFrames++
                }
                points++
            }
        }
    }
    check(vehicles > 0 && points > 0) { "No packaged dismount bone references checked" }
    check(parentFrames > 0) { "No real dismount parent frames checked" }
    println("Packaged dismounts checked: $points bone points, $automatic automatic safe exits across $vehicles vehicles; $parentFrames parent frames.")
}
