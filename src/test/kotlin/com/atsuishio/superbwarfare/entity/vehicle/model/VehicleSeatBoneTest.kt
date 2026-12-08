package com.atsuishio.superbwarfare.entity.vehicle.model

import com.atsuishio.superbwarfare.data.vehicle.subdata.SeatInfo
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.joml.Matrix4d
import org.joml.Quaterniond
import org.joml.Vector3d
import java.io.File

/** Standalone bone-seat contract regression. No renderer or Minecraft bootstrap is required. */
fun main() {
    checkSeatSerialization()
    checkSeatParentFrames()
    checkSeatAttachmentClassification()
    checkSeatRotationFrames()
    checkNestedSeatScanning()
    checkPackagedSeatBones()
    println("Vehicle bone-seat serialization, parent frames and packaged references passed.")
}

private fun checkSeatSerialization() {
    val json = Json { encodeDefaults = true }
    val defaults = json.decodeFromString<SeatInfo>("{}")
    check(defaults.position == "")
    val seat = json.decodeFromString<SeatInfo>("""{"Position":"seat_2","Pose":"Passenger"}""")
    check(seat.position == "seat_2")
    val encoded = json.encodeToJsonElement(seat).jsonObject
    check(encoded.getValue("Position").jsonPrimitive.isString)
    check(encoded.getValue("Position").jsonPrimitive.content == "seat_2")
    check(json.decodeFromJsonElement(SeatInfo.serializer(), encoded).position == "seat_2")
    for (removed in listOf("Orientation", "Transform")) {
        check(removed !in encoded)
        check(removed !in json.encodeToJsonElement(defaults).jsonObject)
        check(SeatInfo::class.java.declaredFields.none { it.name.equals(removed, ignoreCase = true) })
        check(SeatInfo::class.java.methods.none { it.name == "get$removed" || it.name == "set$removed" })
    }
    fun rejected(text: String, codec: Json = json) {
        for (tree in listOf(false, true)) {
            var failed = false
            try {
                if (tree) codec.decodeFromJsonElement(SeatInfo.serializer(), Json.parseToJsonElement(text))
                else codec.decodeFromString<SeatInfo>(text)
            } catch (_: SerializationException) { failed = true }
            check(failed) { "Invalid seat schema accepted via ${if (tree) "tree" else "stream"} decoder: $text" }
        }
    }
    val tolerant = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    for (invalid in listOf("123", "-1.25", "true", "false", "[1,2,3]", "{}", "null")) {
        val text = """{"Position":$invalid}"""
        rejected(text)
        rejected(text, tolerant)
    }
    rejected("""{"Position":"seat_1","Orientation":90}""")
    rejected("""{"Position":"seat_1","Transform":"Vehicle"}""")
    // Generic tolerant data loaders may discard old keys, but may never serialize either key again.
    val discarded = tolerant.decodeFromString<SeatInfo>("""{"Position":"seat_1","Orientation":90,"Transform":"Turret:main"}""")
    check(discarded.position == "seat_1")
    val discardedJson = tolerant.encodeToJsonElement(discarded).jsonObject
    check("Orientation" !in discardedJson && "Transform" !in discardedJson)
}

private fun seatVector(expected: Vector3d, actual: Vector3d) {
    check(expected.distanceSquared(actual) < 1e-10) { "Expected $expected, got $actual" }
}

private fun checkSeatParentFrames() {
    val geometry = JsonParser.parseString("""{"minecraft:geometry":[{"bones":[
        {"name":"seat_1","parent":"mount","pivot":[-32,16,16]},
        {"name":"mount","parent":"root","pivot":[-16,16,0],"rotation":[0,0,90]},
        {"name":"root","pivot":[-16,0,0],"rotation":[0,-90,0]}
    ]}]}""").asJsonObject
    val skeleton = VehicleSkeleton(geometry, null)
    val bind = checkNotNull(skeleton.anchor("seat_1"))
    seatVector(Vector3d(2.0, 2.0, 0.0), bind.getTranslation(Vector3d()))
    seatVector(Vector3d(-1.0, 0.0, 0.0), bind.transformDirection(Vector3d(0.0, 0.0, -1.0)).normalize())
    val q = Quaterniond().rotationZ(Math.PI / 2)
    skeleton.setBoneLocalPose("mount", SyncedBonePose("mount", 0.0, 0.0, 0.0,
        q.x, q.y, q.z, q.w, 2.0, 3.0, 4.0))
    val scaled = checkNotNull(skeleton.anchor("seat_1"))
    seatVector(Vector3d(5.0, 3.0, 0.0), scaled.getTranslation(Vector3d()))
    seatVector(Vector3d(-1.0, 0.0, 0.0), scaled.transformDirection(Vector3d(0.0, 0.0, -1.0)).normalize())
    // Current gameplay modelToWorld has no renderScale multiplier: only the inherited bone scale applies.
    val world = Matrix4d().translation(10.0, 20.0, 30.0).rotateY(Math.PI / 2).mul(scaled)
    seatVector(Vector3d(10.0, 23.0, 25.0), world.getTranslation(Vector3d()))
    val passenger = Matrix4d(world).rotateY(Math.PI)
    seatVector(world.getTranslation(Vector3d()), passenger.getTranslation(Vector3d()))
    seatVector(world.transformDirection(Vector3d(0.0, 0.0, -1.0)).normalize(),
        passenger.transformDirection(Vector3d(0.0, 0.0, 1.0)).normalize())
    check(skeleton.anchor("missing_seat") == null && skeleton.anchor("") == null)
    skeleton.pose(0f)
    seatVector(Vector3d(2.0, 2.0, 0.0), checkNotNull(skeleton.anchor("seat_1")).getTranslation(Vector3d()))
}

private fun checkSeatAttachmentClassification() {
    val geometry = JsonParser.parseString("""{"minecraft:geometry":[{"bones":[
        {"name":"root"},
        {"name":"root_seat","parent":"root"},
        {"name":"outer_yaw","parent":"root"},
        {"name":"outer_seat","parent":"outer_yaw"},
        {"name":"outer_pitch","parent":"outer_yaw"},
        {"name":"barrel_seat","parent":"outer_pitch"},
        {"name":"inner_yaw","parent":"outer_pitch"},
        {"name":"inner_seat","parent":"inner_yaw"},
        {"name":"inner_pitch","parent":"inner_yaw"},
        {"name":"inner_barrel_seat","parent":"inner_pitch"}
    ]}]}""").asJsonObject
    val skeleton = VehicleSkeleton(geometry, null)
    val candidates = listOf("outer_yaw", "outer_pitch", "inner_yaw", "inner_pitch")
    val expected = mapOf("root_seat" to null, "outer_seat" to "outer_yaw",
        "barrel_seat" to "outer_pitch", "inner_seat" to "inner_yaw", "inner_barrel_seat" to "inner_pitch")
    // Nested turrets must attach to the nearest bone, not the first configured turret/controller.
    for (order in listOf(candidates, candidates.reversed(), listOf("missing") + candidates)) {
        for ((seat, ancestor) in expected) {
            check(skeleton.closestAncestor(seat, order) == ancestor) { "$seat matched wrong mount for $order" }
        }
        check(skeleton.closestAncestor("missing_seat", order) == null)
    }
    for (bone in candidates + "root") {
        check(skeleton.closestAncestor(bone, listOf("root") + candidates) == bone) { "Matching self must win: $bone" }
    }
    check(skeleton.closestAncestor("inner_barrel_seat", emptyList()) == null)
    check(skeleton.closestAncestor("inner_barrel_seat", listOf("outer_yaw", "root")) == "outer_yaw")
    check(skeleton.closestAncestor("inner_barrel_seat", listOf("root", "outer_yaw")) == "outer_yaw")
    check(skeleton.closestAncestor("root_seat", listOf("root")) == "root")
    check(skeleton.closestAncestor("", listOf("root")) == null)
    check(skeleton.closestAncestor("root_seat", listOf("missing", "inner_yaw")) == null)
}

private fun checkSeatRotationFrames() {
    // The renderer must preserve the seat's compound pitch/roll without applying its yaw twice.
    for (sideYaw in listOf(0.0, 45.0, 90.0, -90.0, 180.0)) {
        val bone = Matrix4d().rotateY(0.7).rotateX(-0.2).rotateZ(0.15)
            .rotateY(Math.toRadians(sideYaw)).rotateX(0.1)
        val seat = Matrix4d(bone).rotateY(Math.PI)
        val direction = seat.transformDirection(Vector3d(0.0, 0.0, 1.0)).normalize()
        val yaw = kotlin.math.atan2(direction.x, direction.z)
        val seatRotation = Quaterniond().setFromUnnormalized(seat).normalize()
        val rendered = Quaterniond(seatRotation).rotateY(-yaw).rotateY(Math.PI + yaw)
        val expected = Quaterniond(seatRotation).rotateY(Math.PI)
        for (axis in listOf(Vector3d(1.0, 0.0, 0.0), Vector3d(0.0, 1.0, 0.0), Vector3d(0.0, 0.0, 1.0))) {
            seatVector(expected.transform(Vector3d(axis)), rendered.transform(Vector3d(axis)))
        }
    }
    // A barrel-mounted controller keeps its own side-facing installation, but not aiming pitch.
    val turret = Matrix4d().translation(1.0, 2.0, 3.0).rotateY(0.8).rotateX(0.1).rotateZ(-0.2)
    val installation = Matrix4d().translation(0.3, -0.1, 0.7).rotateY(Math.PI / 2).rotateZ(0.15)
    for (pitch in listOf(-0.7, 0.0, 0.5)) {
        val barrel = Matrix4d(turret).translate(0.0, 0.2, 0.8).rotateX(pitch)
        val seat = Matrix4d(barrel).mul(installation)
        val control = Matrix4d(turret).mul(Matrix4d(barrel).invert()).mul(seat)
        check(control.equals(Matrix4d(turret).mul(installation), 1e-10))
    }
}

private fun seatEntries(value: JsonElement, path: String = "$"): List<Pair<String, JsonObject>> {
    val result = mutableListOf<Pair<String, JsonObject>>()
    fun visit(node: JsonElement, location: String) {
        when {
            node.isJsonArray -> node.asJsonArray.forEachIndexed { index, child -> visit(child, "$location[$index]") }
            node.isJsonObject -> for ((key, child) in node.asJsonObject.entrySet()) {
                val childPath = "$location.$key"
                if (key == "Seats") {
                    val entries = if (child.isJsonArray) child.asJsonArray.toList() else listOf(child)
                    for ((index, seat) in entries.withIndex()) {
                        check(seat.isJsonObject) { "$childPath[$index] must be a seat object" }
                        result += "$childPath[$index]" to seat.asJsonObject
                    }
                }
                visit(child, childPath)
            }
        }
    }
    visit(value, path)
    return result
}

private fun seatBoneName(seat: JsonObject, label: String): String {
    for (removed in listOf("Orientation", "Transform")) {
        check(!seat.has(removed)) { "$label retains removed $removed" }
    }
    val position = checkNotNull(seat.get("Position")) { "$label has no bone Position" }
    check(position.isJsonPrimitive && position.asJsonPrimitive.isString) {
        "$label Position must be a bone-name string, not coordinates or a scalar"
    }
    return position.asString.also { check(it.isNotBlank()) { "$label has an empty bone Position" } }
}

private fun checkNestedSeatScanning() {
    val fixture = JsonParser.parseString("""{
        "Seats":[{"Position":"root_seat"}],
        "Variants":[{"Override":{"Seats":{"Position":"nested_seat"}}}],
        "Deep":{"List":[{"Another":{"Seats":[{"Position":"last_seat"}]}}]}
    }""")
    val entries = seatEntries(fixture)
    check(entries.map { seatBoneName(it.second, it.first) } == listOf("root_seat", "nested_seat", "last_seat"))
    check(entries[1].first == "$.Variants[0].Override.Seats[0]")
    for (legacy in listOf("Orientation", "Transform")) {
        val nested = JsonParser.parseString("""{"Variant":{"Seats":[{"Position":"seat_1","$legacy":"old"}]}}""")
        val entry = seatEntries(nested).single()
        check(runCatching { seatBoneName(entry.second, entry.first) }.isFailure) {
            "Nested Seats must not hide removed $legacy"
        }
    }
}

private fun checkPackagedSeatBones() {
    val resources = File("src/main/resources")
    val assets = File(resources, "assets")
    fun read(file: File): JsonObject = JsonParser.parseString(file.readText()).asJsonObject
    fun resource(path: String): JsonObject {
        val parts = path.split(':', limit = 2)
        check(parts.size == 2) { "Expected namespaced model resource: $path" }
        return read(File(assets, "${parts[0]}/${parts[1]}"))
    }
    var vehicles = 0
    var seats = 0
    var parentFrames = 0
    for (namespace in File(resources, "data").listFiles().orEmpty().filter { it.isDirectory }) {
        val directory = File(namespace, "sbw/vehicles")
        for (dataFile in directory.walkTopDown().filter { it.isFile && it.extension == "json" }) {
            val data = read(dataFile)
            val entries = seatEntries(data)
            if (entries.isEmpty()) continue
            val manifestFile = File(assets, "${namespace.name}/sbw/vehicles/${dataFile.relativeTo(directory).invariantSeparatorsPath}")
            check(manifestFile.isFile) { "Missing vehicle manifest for ${dataFile.name}" }
            val manifest = read(manifestFile)
            val definitions = checkNotNull(manifest.get("Models")) { "No Models in $manifestFile" }
            val models = if (definitions.isJsonArray) definitions.asJsonArray.toList() else listOf(definitions)
            val main = models.firstOrNull { (it.asJsonObject.get("LODDistance")?.asDouble ?: 0.0) <= 0.0 }
                ?.asJsonObject ?: error("No main model for ${dataFile.name}")
            val modelPath = main.get("Model").asString
            val geometry = resource(modelPath)
            val skeleton = VehicleSkeleton(geometry, null)
            val definition = if (geometry.has("minecraft:geometry")) geometry.getAsJsonArray("minecraft:geometry").first().asJsonObject
                else geometry.entrySet().first { it.key.startsWith("geometry.") }.value.asJsonObject
            val bones = definition.getAsJsonArray("bones").associate { it.asJsonObject.get("name").asString to it.asJsonObject }
            for ((path, seat) in entries) {
                val label = "${namespace.name}/${dataFile.name}:$path"
                val name = seatBoneName(seat, label)
                skeleton.pose(0f)
                val anchor = checkNotNull(skeleton.anchor(name)) { "$label references missing $name in $modelPath" }
                check(anchor.isFinite)
                val direction = anchor.transformDirection(Vector3d(0.0, 0.0, -1.0))
                check(direction.isFinite && direction.lengthSquared() > 1e-12) { "$label has invalid facing" }
                val passenger = Matrix4d(anchor).rotateY(Math.PI)
                seatVector(anchor.getTranslation(Vector3d()), passenger.getTranslation(Vector3d()))
                seatVector(direction.normalize(), passenger.transformDirection(Vector3d(0.0, 0.0, 1.0)).normalize())
                // Exercise the real seat's parent chain, not merely isolated synthetic markers.
                bones[name]?.get("parent")?.asString?.let { parent ->
                    val beforeParent = checkNotNull(skeleton.anchor(parent))
                    val localSeat = Matrix4d(beforeParent).invert().mul(anchor)
                    val q = Quaterniond().rotationXYZ(0.2, -0.4, 0.1)
                    skeleton.setBoneLocalPose(parent, SyncedBonePose(parent, 0.25, -0.125, 0.5,
                        q.x, q.y, q.z, q.w, 1.5, 0.75, 2.0))
                    val expected = checkNotNull(skeleton.anchor(parent)).mul(localSeat)
                    val actual = checkNotNull(skeleton.anchor(name))
                    check(expected.equals(actual, 1e-8)) { "$label did not inherit parent $parent rotation/translation/scale" }
                    parentFrames++
                }
                seats++
            }
            vehicles++
        }
    }
    check(vehicles > 0 && seats > 0) { "No packaged bone seats checked" }
    check(parentFrames > 0) { "No real seat parent frames checked" }
    println("Packaged bone seats checked: $seats seats across $vehicles vehicles; $parentFrames inherited parent frames.")
}
