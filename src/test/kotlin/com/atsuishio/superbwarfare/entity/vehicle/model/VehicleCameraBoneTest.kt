package com.atsuishio.superbwarfare.entity.vehicle.model

import com.atsuishio.superbwarfare.data.vehicle.subdata.CameraPos
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.*
import org.joml.Matrix4d
import org.joml.Quaterniond
import org.joml.Vector3d
import java.io.File

/** Standalone string-only camera contract; no renderer or game bootstrap. */
fun main() {
    checkCameraSerialization()
    checkCameraPositionCandidates()
    checkCameraMerging()
    checkCameraParentFrames()
    checkNestedCameraScanning()
    checkPackagedCameraBones()
    println("Vehicle camera bone schema, candidate order, merging and packaged references passed.")
}

private fun checkCameraSerialization() {
    val json = Json { encodeDefaults = true }
    val defaults = json.decodeFromString<CameraPos>("{}")
    check(defaults.position == "" && defaults.zoomPosition == "")
    check(defaults.direction == "" && defaults.zoomDirection == "")
    check(defaults.thirdPersonPosition == "" && defaults.thirdPersonDirection == "")
    val stringFields = listOf("Position", "ZoomPosition", "Direction", "ZoomDirection", "ThirdPersonPosition", "ThirdPersonDirection")
    val defaultJson = json.encodeToJsonElement(defaults).jsonObject
    for (key in stringFields) {
        check(defaultJson.getValue(key).jsonPrimitive.isString)
        check(defaultJson.getValue(key).jsonPrimitive.content == "")
    }
    check(Json.encodeToJsonElement(defaults).jsonObject.keys.intersect(stringFields.toSet()).isEmpty())
    val configured = json.decodeFromString<CameraPos>("""{"Position":"driver_camera","ZoomPosition":"driver_zoom_camera"}""")
    check(configured.position == "driver_camera" && configured.zoomPosition == "driver_zoom_camera")
    val encoded = json.encodeToJsonElement(configured).jsonObject
    check(encoded.getValue("Position").jsonPrimitive.isString)
    check(encoded.getValue("ZoomPosition").jsonPrimitive.isString)
    val roundTrip = json.decodeFromJsonElement(CameraPos.serializer(), encoded)
    check(roundTrip.position == configured.position && roundTrip.zoomPosition == configured.zoomPosition)
    for (removed in listOf("Transform", "UseFixedCameraPos")) {
        check(removed !in encoded && removed !in defaultJson)
        check(CameraPos::class.java.declaredFields.none { it.name.equals(removed, ignoreCase = true) })
        check(CameraPos::class.java.methods.none { it.name == "get$removed" || it.name == "set$removed" })
    }
    val tolerant = Json { encodeDefaults = true; ignoreUnknownKeys = true }
    fun rejected(text: String, codec: Json = json) {
        for (tree in listOf(false, true)) {
            var failed = false
            try {
                if (tree) codec.decodeFromJsonElement(CameraPos.serializer(), Json.parseToJsonElement(text))
                else codec.decodeFromString<CameraPos>(text)
            } catch (_: SerializationException) { failed = true }
            check(failed) { "Invalid camera schema accepted via ${if (tree) "tree" else "stream"}: $text" }
        }
    }
    for (key in stringFields) {
        for (invalid in listOf("123", "-1.25", "true", "false", "[1,2,3]", "{}", "null")) {
            rejected("""{"$key":$invalid}""")
            rejected("""{"$key":$invalid}""", tolerant)
        }
    }
    rejected("""{"Transform":"Vehicle"}""")
    rejected("""{"UseFixedCameraPos":true}""")
    val discarded = tolerant.decodeFromString<CameraPos>("""{
        "Position":"driver_camera","Transform":"Turret:main","UseFixedCameraPos":true
    }""")
    check(discarded.position == "driver_camera")
    val discardedJson = tolerant.encodeToJsonElement(discarded).jsonObject
    check("Transform" !in discardedJson && "UseFixedCameraPos" !in discardedJson)

    // All camera sources are strings; independent simulation Vec2 and free-camera data remain.
    val retained = json.decodeFromString<CameraPos>("""{
        "Position":"driver_camera","ZoomPosition":"driver_zoom_camera",
        "Direction":"Bone","ZoomDirection":"Up",
        "ThirdPersonPosition":"third_camera","ThirdPersonDirection":"turret",
        "HasFirstPersonFreeCamera":false,"HasThirdPersonFreeCamera":true,
        "UseSimulate3P":true,"Simulate3PPos":[6,1]
    }""")
    val retainedJson = json.encodeToJsonElement(retained).jsonObject
    val expected = listOf("driver_camera", "driver_zoom_camera", "Bone", "Up", "third_camera", "turret")
    for ((key, value) in stringFields.zip(expected)) {
        check(retainedJson.getValue(key).jsonPrimitive.isString)
        check(retainedJson.getValue(key).jsonPrimitive.content == value)
    }
    check(!retainedJson.getValue("HasFirstPersonFreeCamera").jsonPrimitive.boolean)
    check(retainedJson.getValue("HasThirdPersonFreeCamera").jsonPrimitive.boolean)
    check(retainedJson.getValue("UseSimulate3P").jsonPrimitive.boolean)
    check(retainedJson.getValue("Simulate3PPos").jsonArray.map { it.jsonPrimitive.double } == listOf(6.0, 1.0))
    val retainedRoundTrip = json.decodeFromJsonElement(CameraPos.serializer(), retainedJson)
    check(json.encodeToJsonElement(retainedRoundTrip) == retainedJson)
    check(retainedRoundTrip.direction == "Bone" && retainedRoundTrip.zoomDirection == "Up")
    check(retainedRoundTrip.thirdPersonPosition == "third_camera" && retainedRoundTrip.thirdPersonDirection == "turret")
}

private fun checkCameraPositionCandidates() {
    fun camera(text: String) = Json.decodeFromString<CameraPos>(text)
    val empty = camera("{}")
    check(!empty.hasBonePosition())
    check(empty.positionBones(false).isEmpty() && empty.positionBones(true).isEmpty())
    val normal = camera("""{"Position":" driver_camera ","ZoomPosition":" driver_zoom_camera "}""")
    check(normal.hasBonePosition())
    check(normal.positionBones(false) == listOf("driver_camera"))
    check(normal.positionBones(true) == listOf("driver_zoom_camera", "driver_camera"))
    val regularOnly = camera("""{"Position":"driver_camera"}""")
    check(regularOnly.positionBones(false) == listOf("driver_camera"))
    check(regularOnly.positionBones(true) == listOf("driver_camera"))
    val zoomOnly = camera("""{"ZoomPosition":"gun_zoom_camera"}""")
    check(zoomOnly.hasBonePosition())
    check(zoomOnly.positionBones(false).isEmpty())
    check(zoomOnly.positionBones(true) == listOf("gun_zoom_camera"))
    val thirdOnly = camera("""{"ThirdPersonPosition":"third_camera"}""")
    check(thirdOnly.hasBonePosition())
    check(thirdOnly.positionBones(false).isEmpty() && thirdOnly.positionBones(true).isEmpty())
    check(!camera("""{"Direction":"Up","ZoomDirection":"Bone","ThirdPersonDirection":"Passenger"}""").hasBonePosition())
    val blank = camera("""{"Position":"  ","ZoomPosition":"\t","ThirdPersonPosition":" "}""")
    check(!blank.hasBonePosition())
    check(blank.positionBones(false).isEmpty() && blank.positionBones(true).isEmpty())
    val duplicate = camera("""{"Position":" driver_camera ","ZoomPosition":"driver_camera"}""")
    check(duplicate.positionBones(true) == listOf("driver_camera"))
    // The actual candidate API must preserve resolution order even when the first anchor is absent.
    fun resolve(config: CameraPos, zoom: Boolean, anchors: Map<String, String>): String =
        config.positionBones(zoom).firstNotNullOfOrNull { anchors[it] } ?: "passenger eye"
    check(resolve(normal, true, mapOf("driver_zoom_camera" to "zoom", "driver_camera" to "normal")) == "zoom")
    check(resolve(normal, true, mapOf("driver_camera" to "normal")) == "normal")
    check(resolve(normal, false, mapOf("driver_zoom_camera" to "wrong mode", "driver_camera" to "normal")) == "normal")
    check(resolve(normal, true, emptyMap()) == "passenger eye")
    check(resolve(zoomOnly, false, mapOf("gun_zoom_camera" to "zoom")) == "passenger eye")
    check(resolve(zoomOnly, true, mapOf("gun_zoom_camera" to "zoom")) == "zoom")
}

private fun checkCameraMerging() {
    val json = Json { encodeDefaults = true }
    fun camera(text: String) = json.decodeFromString<CameraPos>(text)
    val seat = camera("""{
        "Position":"seat_camera","ZoomPosition":"seat_zoom_camera",
        "Direction":"seat_heading","ZoomDirection":"seat_zoom_heading",
        "ThirdPersonPosition":"seat_third_camera","ThirdPersonDirection":"seat_third_heading",
        "HasFirstPersonFreeCamera":true,"HasThirdPersonFreeCamera":true,
        "UseSimulate3P":true,"Simulate3PPos":[9,2]
    }""")
    val weapon = camera("""{
        "ZoomPosition":"weapon_zoom_camera","Direction":"Bone",
        "HasFirstPersonFreeCamera":false,"HasThirdPersonFreeCamera":false,
        "UseSimulate3P":false,"Simulate3PPos":[2,1]
    }""")
    val seatBefore = json.encodeToJsonElement(seat)
    val weaponBefore = json.encodeToJsonElement(weapon)
    check(CameraPos.merge(null, null) == null)
    check(CameraPos.merge(seat, null) === seat)
    check(CameraPos.merge(null, weapon) === weapon)
    val merged = checkNotNull(CameraPos.merge(seat, weapon))
    check(merged.positionBones(false) == listOf("seat_camera"))
    check(merged.positionBones(true) == listOf("weapon_zoom_camera", "seat_camera"))
    check(merged.hasBonePosition())
    check(merged.direction == "seat_heading") // Override Bone is the inheritance sentinel.
    check(checkNotNull(CameraPos.merge(seat, camera("""{"Direction":" Bone "}"""))).direction == "seat_heading")
    check(merged.zoomDirection == "seat_zoom_heading")
    check(merged.thirdPersonPosition == "seat_third_camera")
    check(merged.thirdPersonDirection == "seat_third_heading")
    check(merged.hasFirstPersonFreeCamera == false && merged.hasThirdPersonFreeCamera == false)
    val mergedJson = json.encodeToJsonElement(merged).jsonObject
    check(mergedJson.getValue("UseSimulate3P").jsonPrimitive.boolean)
    check(mergedJson.getValue("Simulate3PPos").jsonArray.map { it.jsonPrimitive.double } == listOf(9.0, 2.0))
    check(json.encodeToJsonElement(seat) == seatBefore && json.encodeToJsonElement(weapon) == weaponBefore)
    val anchors = mapOf("seat_camera" to "seat origin")
    check(merged.positionBones(true).firstNotNullOfOrNull { anchors[it] } == "seat origin")

    val blank = camera("""{
        "Position":"   ","ZoomPosition":"","Direction":" ","ZoomDirection":"",
        "ThirdPersonPosition":" ","ThirdPersonDirection":""
    }""")
    check(json.encodeToJsonElement(checkNotNull(CameraPos.merge(seat, blank))) == seatBefore)
    check(checkNotNull(CameraPos.merge(seat, camera("""{"HasFirstPersonFreeCamera":false}""")))
        .hasThirdPersonFreeCamera == true)
    check(checkNotNull(CameraPos.merge(seat, camera("""{"HasThirdPersonFreeCamera":false}""")))
        .hasFirstPersonFreeCamera == true)
    val firstOnly = checkNotNull(CameraPos.merge(seat, camera("""{"Position":"weapon_camera","ZoomPosition":" "}""")))
    check(firstOnly.positionBones(false) == listOf("weapon_camera"))
    check(firstOnly.positionBones(true) == listOf("seat_zoom_camera", "weapon_camera"))

    val explicit = camera("""{
        "Direction":"Passenger","ZoomDirection":"Bone",
        "ThirdPersonPosition":"weapon_third_camera","ThirdPersonDirection":"Up"
    }""")
    val explicitMerged = checkNotNull(CameraPos.merge(seat, explicit))
    check(explicitMerged.direction == "Passenger")
    check(explicitMerged.zoomDirection == "Bone") // Unlike Direction, this is not an inheritance sentinel.
    check(explicitMerged.thirdPersonPosition == "weapon_third_camera")
    check(explicitMerged.thirdPersonDirection == "Up")
    val explicitJson = json.encodeToJsonElement(explicitMerged).jsonObject
    for (key in listOf("Direction", "ZoomDirection", "ThirdPersonPosition", "ThirdPersonDirection")) {
        check(explicitJson.getValue(key).jsonPrimitive.isString)
    }
    val namedDirection = checkNotNull(CameraPos.merge(seat, camera("""{"Direction":"weapon_heading"}""")))
    check(namedDirection.direction == "weapon_heading")
    check(CameraPos.merge(null, weapon)?.direction == "Bone")
}

private fun cameraVector(expected: Vector3d, actual: Vector3d) {
    check(expected.distanceSquared(actual) < 1e-10) { "Expected $expected, got $actual" }
}

private fun checkCameraParentFrames() {
    val geometry = JsonParser.parseString("""{"minecraft:geometry":[{"bones":[
        {"name":"driver_camera","parent":"mount","pivot":[-32,16,16]},
        {"name":"driver_zoom_camera","parent":"mount","pivot":[-32,16,0]},
        {"name":"mount","parent":"root","pivot":[-16,16,0],"rotation":[0,0,90]},
        {"name":"root","pivot":[-16,0,0],"rotation":[0,-90,0]}
    ]}]}""").asJsonObject
    val skeleton = VehicleSkeleton(geometry, null)
    val bind = checkNotNull(skeleton.anchor("driver_camera"))
    cameraVector(Vector3d(2.0, 2.0, 0.0), bind.getTranslation(Vector3d()))
    val fallback = Json.decodeFromString<CameraPos>("""{"Position":"driver_camera","ZoomPosition":"missing_camera"}""")
    val resolved = checkNotNull(fallback.positionBones(true).firstNotNullOfOrNull { skeleton.anchor(it) })
    cameraVector(bind.getTranslation(Vector3d()), resolved.getTranslation(Vector3d()))
    val noAnchor = Json.decodeFromString<CameraPos>("""{"Position":"missing_camera"}""")
    check(noAnchor.positionBones(true).firstNotNullOfOrNull { skeleton.anchor(it) } == null)
    val q = Quaterniond().rotationZ(Math.PI / 2)
    skeleton.setBoneLocalPose("mount", SyncedBonePose("mount", 0.25, -0.125, 0.5,
        q.x, q.y, q.z, q.w, 2.0, 3.0, 4.0))
    val posed = checkNotNull(skeleton.anchor("driver_camera"))
    cameraVector(Vector3d(5.5, 2.875, -0.25), posed.getTranslation(Vector3d()))
    val world = Matrix4d().translation(10.0, 20.0, 30.0).rotateY(Math.PI / 2).mul(posed)
    cameraVector(Vector3d(9.75, 22.875, 24.5), world.getTranslation(Vector3d()))
    cameraVector(Vector3d(-1.0, 0.0, 0.0), posed.transformDirection(Vector3d(0.0, 0.0, -1.0)).normalize())
    check(skeleton.anchor("missing_camera") == null && skeleton.anchor("") == null)
    skeleton.pose(0f)
    cameraVector(Vector3d(2.0, 2.0, 0.0), checkNotNull(skeleton.anchor("driver_camera")).getTranslation(Vector3d()))
}

private fun cameraEntries(value: JsonElement): List<Pair<String, JsonObject>> {
    val entries = mutableListOf<Pair<String, JsonObject>>()
    fun visit(node: JsonElement, path: String) {
        when {
            node.isJsonArray -> node.asJsonArray.forEachIndexed { index, child -> visit(child, "$path[$index]") }
            node.isJsonObject -> for ((key, child) in node.asJsonObject.entrySet()) {
                val childPath = "$path.$key"
                if (key == "CameraPos") {
                    check(child.isJsonObject) { "$childPath must be a camera configuration object" }
                    entries += childPath to child.asJsonObject
                }
                visit(child, childPath)
            }
        }
    }
    visit(value, "$")
    return entries
}

private fun cameraBoneNames(camera: JsonObject, label: String): List<Pair<String, String>> {
    for (removed in listOf("Transform", "UseFixedCameraPos")) {
        check(!camera.has(removed)) { "$label retains removed $removed" }
    }
    val positions = setOf("Position", "ZoomPosition", "ThirdPersonPosition")
    return listOf("Position", "ZoomPosition", "ThirdPersonPosition", "Direction", "ZoomDirection", "ThirdPersonDirection")
        .mapNotNull { key ->
            val value = camera.get(key) ?: return@mapNotNull null
            check(value.isJsonPrimitive && value.asJsonPrimitive.isString) { "$label.$key must be a string" }
            // Directions may be named directions (Up, Passenger, Bone, etc.), not model bones.
            if (key in positions) value.asString.trim().takeIf { it.isNotEmpty() }?.let { "$label.$key" to it }
            else null
        }
}

private fun checkNestedCameraScanning() {
    val fixture = JsonParser.parseString("""{
        "Seats":[{"CameraPos":{"Position":"seat_camera"}}],
        "Weapons":{"Cannon":{"CameraPos":{"ZoomPosition":"gun_zoom_camera","ThirdPersonPosition":"weapon_third_camera",
            "Direction":"Passenger","ZoomDirection":"Bone","ThirdPersonDirection":"Up"}}},
        "Variants":[{"Override":{"CameraPos":{}}}],
        "Deep":{"List":[{"CameraPos":{"Position":"","ZoomPosition":""}}]}
    }""")
    val entries = cameraEntries(fixture)
    check(entries.size == 4)
    check(entries.flatMap { cameraBoneNames(it.second, it.first) }.map { it.second } ==
        listOf("seat_camera", "gun_zoom_camera", "weapon_third_camera"))
    check(entries[1].first == "$.Weapons.Cannon.CameraPos")
    check(entries[2].first == "$.Variants[0].Override.CameraPos")
    for (key in listOf("Position", "ZoomPosition", "ThirdPersonPosition", "Direction", "ZoomDirection", "ThirdPersonDirection")) {
        for (invalid in listOf("[1,2,3]", "123", "true", "{}", "null")) {
            val malformed = JsonParser.parseString("""{"Weapons":{"Cannon":{"Override":{"CameraPos":{"$key":$invalid}}}}}""")
            val entry = cameraEntries(malformed).single()
            check(runCatching { cameraBoneNames(entry.second, entry.first) }.isFailure) {
                "Nested weapon CameraPos.$key accepted invalid $invalid"
            }
        }
    }
    for (removed in listOf("Transform", "UseFixedCameraPos")) {
        val legacy = JsonParser.parseString("""{"Weapons":{"Cannon":{"Override":{"CameraPos":{"$removed":true}}}}}""")
        val entry = cameraEntries(legacy).single()
        check(runCatching { cameraBoneNames(entry.second, entry.first) }.isFailure)
    }
}

private fun checkPackagedCameraBones() {
    val resources = File("src/main/resources")
    val assets = File(resources, "assets")
    fun read(file: File): JsonObject = JsonParser.parseString(file.readText()).asJsonObject
    var vehicles = 0
    var cameras = 0
    var references = 0
    var parentFrames = 0
    for (namespace in File(resources, "data").listFiles().orEmpty().filter { it.isDirectory }) {
        val directory = File(namespace, "sbw/vehicles")
        for (file in directory.walkTopDown().filter { it.isFile && it.extension == "json" }) {
            val entries = cameraEntries(read(file))
            if (entries.isEmpty()) continue
            val names = entries.flatMap { (path, camera) ->
                val label = "${namespace.name}/${file.name}:$path"
                val names = cameraBoneNames(camera, label)
                Json.decodeFromString<CameraPos>(camera.toString())
                names
            }
            vehicles++
            cameras += entries.size
            if (names.isEmpty()) continue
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
            for ((label, name) in names) {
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
                references++
            }
        }
    }
    check(vehicles > 0 && cameras > 0 && references > 0) { "No packaged camera bone references checked" }
    check(parentFrames > 0) { "No real camera parent frames checked" }
    println("Packaged cameras checked: $references bone references in $cameras configs across $vehicles vehicles; $parentFrames parent frames.")
}
