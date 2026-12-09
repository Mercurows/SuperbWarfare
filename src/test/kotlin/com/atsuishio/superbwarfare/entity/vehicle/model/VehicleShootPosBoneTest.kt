package com.atsuishio.superbwarfare.entity.vehicle.model

import com.atsuishio.superbwarfare.data.gun.ShootPos
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.*
import org.joml.Vector3d
import java.io.File

/** Standalone bone-only muzzle/HUD schema, slot selection and packaged references. */
fun main() {
    checkShootPosSerialization()
    checkShootPosSlots()
    checkShootPosDirectionIndependence()
    checkShootDirectionHelpers()
    checkA10BombDirections()
    checkMigratedDirectionAxes()
    checkNestedShootPosScanning()
    checkPackagedShootPosBones()
    checkShootPosTurretBinding()
    println("ShootPos strict bone positions, firing slots, independent directions and resources passed.")
}

private fun checkShootPosSerialization() {
    val json = Json { encodeDefaults = true }
    val defaults = json.decodeFromString<ShootPos>("{}")
    check(defaults.positions.isEmpty() && defaults.positionCount() == 0)
    check(defaults.shootPositionForHud == "")
    check(defaults.directions.isEmpty()) // Empty/omitted Directions means automatic bone-axis direction.
    check(defaults.shootDirectionForHud == "")
    check(!defaults.hasBonePositions())
    check(defaults.positionAt(0, 0) == null && defaults.boneAt(0, 0) == null)
    check(defaults.hudDirectionBones(0, 0).isEmpty())
    val defaultJson = json.encodeToJsonElement(defaults).jsonObject
    check("Transform" !in defaultJson)
    check(defaultJson.getValue("Positions").jsonArray.isEmpty())
    check(defaultJson.getValue("Directions").jsonArray.isEmpty())
    check(defaultJson.getValue("ShootPositionForHud").jsonPrimitive.isString)
    check(defaultJson.getValue("ShootPositionForHud").jsonPrimitive.content == "")
    check(defaultJson.getValue("ShootDirectionForHud").jsonPrimitive.isString)
    check(defaultJson.getValue("ShootDirectionForHud").jsonPrimitive.content == "")
    val omitted = Json.encodeToJsonElement(defaults).jsonObject
    check("Transform" !in omitted)
    check("Positions" !in omitted && "ShootPositionForHud" !in omitted && "Directions" !in omitted && "ShootDirectionForHud" !in omitted)
    val valid = json.decodeFromString<ShootPos>("""{
        "Positions":["muzzle_left","muzzle_right"],"ShootPositionForHud":"hud_anchor"
    }""")
    check(valid.positions == arrayListOf("muzzle_left", "muzzle_right"))
    check(valid.shootPositionForHud == "hud_anchor")
    val encoded = json.encodeToJsonElement(valid).jsonObject
    check(encoded.getValue("Positions").jsonArray.all { it.jsonPrimitive.isString })
    check(encoded.getValue("ShootPositionForHud").jsonPrimitive.isString)
    val roundTrip = json.decodeFromJsonElement(ShootPos.serializer(), encoded)
    check(roundTrip.positions == valid.positions && roundTrip.shootPositionForHud == valid.shootPositionForHud)

    val tolerant = Json { encodeDefaults = true; ignoreUnknownKeys = true }
    fun rejected(text: String, codec: Json) {
        for (tree in listOf(false, true)) {
            var failed = false
            try {
                if (tree) codec.decodeFromJsonElement(ShootPos.serializer(), Json.parseToJsonElement(text))
                else codec.decodeFromString<ShootPos>(text)
            } catch (_: SerializationException) { failed = true }
            check(failed) { "Invalid ShootPos accepted via ${if (tree) "tree" else "stream"}: $text" }
        }
    }
    // Transform is an unknown removed field, not an alias for any current bone-frame setting.
    for (oldFrame in listOf("Default", "Vehicle", "Turret:main", "Barrel:main")) {
        val legacy = """{"Transform":"$oldFrame","Positions":["muzzle_left"],"Directions":["Up"]}"""
        rejected(legacy, json)
        for (tree in listOf(false, true)) {
            val parsed = if (tree) tolerant.decodeFromJsonElement(ShootPos.serializer(), Json.parseToJsonElement(legacy))
                else tolerant.decodeFromString<ShootPos>(legacy)
            check(parsed.positions == arrayListOf("muzzle_left") && parsed.directions == arrayListOf("Up"))
            val cleaned = tolerant.encodeToJsonElement(parsed).jsonObject
            check("Transform" !in cleaned)
            check(json.decodeFromJsonElement(ShootPos.serializer(), cleaned) == parsed)
        }
    }
    for (codec in listOf(json, tolerant)) {
        for (invalid in listOf("[1,2,3]", "123", "-1.25", "true", "false", "{}", "null")) {
            rejected("""{"Positions":[$invalid]}""", codec)
            rejected("""{"Positions":["muzzle_left",$invalid,"muzzle_right"]}""", codec)
            rejected("""{"ShootPositionForHud":$invalid}""", codec)
            rejected("""{"Directions":[$invalid]}""", codec)
            rejected("""{"Directions":["Up",$invalid,"direction_bone"]}""", codec)
            rejected("""{"ShootDirectionForHud":$invalid}""", codec)
        }
        for (invalidList in listOf("null", "123", "-1.25", "true", "false", "{}", "\"muzzle_left\"")) {
            rejected("""{"Positions":$invalidList}""", codec)
            rejected("""{"Directions":$invalidList}""", codec)
        }
    }
}

private fun checkShootPosSlots() {
    val rotating = Json.decodeFromString<ShootPos>("""{"Positions":["muzzle_left","muzzle_right","muzzle_top"]}""")
    check(rotating.hasBonePositions() && rotating.positionCount() == 3)
    val names = listOf("muzzle_left", "muzzle_right", "muzzle_top")
    for (index in listOf(Int.MIN_VALUE, -7, -1, 0, 1, 2, 3, 7, Int.MAX_VALUE)) {
        val expectedIndex = Math.floorMod(index, names.size)
        check(rotating.positionIndex(index, 99) == expectedIndex)
        check(rotating.positionAt(index, 99) == names[expectedIndex])
        check(rotating.boneAt(index, 99) == names[expectedIndex])
    }
    val bound = Json.decodeFromString<ShootPos>("""{
        "Positions":["muzzle_left","muzzle_right","muzzle_top"],"BoundUpWithAmmoAmount":true
    }""")
    for ((ammo, expected) in listOf(-4 to 0, 0 to 0, 1 to 0, 2 to 1, 3 to 2, 99 to 2)) {
        check(bound.positionIndex(42, ammo) == expected)
        check(bound.boneAt(-1, ammo) == names[expected])
    }
    val empty = Json.decodeFromString<ShootPos>("""{"Positions":[],"BoundUpWithAmmoAmount":true}""")
    check(empty.positionIndex(-1, -1) == 0 && empty.positionAt(-1, -1) == null && empty.boneAt(-1, -1) == null)
    val padded = Json.decodeFromString<ShootPos>("""{"Positions":[" muzzle_left "," "]}""")
    check(padded.positionAt(0, 1) == " muzzle_left ")
    check(padded.boneAt(0, 1) == "muzzle_left" && padded.boneAt(1, 1) == null)
    check(!Json.decodeFromString<ShootPos>("""{"Positions":[" ",""]}""").hasBonePositions())
}

private fun checkShootPosDirectionIndependence() {
    val json = Json { encodeDefaults = true }
    val muzzle = json.decodeFromString<ShootPos>("""{"Positions":["muzzle_left","muzzle_right"]}""")
    check(muzzle.hudDirectionBones(0, 10) == listOf("muzzle_left"))
    check(muzzle.hudDirectionBones(1, 10) == listOf("muzzle_right"))
    val hud = json.decodeFromString<ShootPos>("""{
        "Positions":["muzzle_left","muzzle_right"],"ShootPositionForHud":" hud_anchor "
    }""")
    check(hud.hudDirectionBones(1, 10) == listOf("hud_anchor", "muzzle_right"))
    check(hud.boneAt(1, 10) == muzzle.boneAt(1, 10))
    val duplicate = json.decodeFromString<ShootPos>("""{
        "Positions":["muzzle_left"],"ShootPositionForHud":" muzzle_left "
    }""")
    check(duplicate.hudDirectionBones(0, 1) == listOf("muzzle_left"))
    val onlyHud = json.decodeFromString<ShootPos>("""{"ShootPositionForHud":"hud_anchor"}""")
    check(onlyHud.hudDirectionBones(0, 0) == listOf("hud_anchor"))
    val automatic = json.decodeFromString<ShootPos>("""{
        "Positions":["muzzle_left","muzzle_right"],"ShootPositionForHud":"hud_anchor",
        "Directions":[],"ShootDirectionForHud":"  "
    }""")
    check(automatic.hudDirectionBones(1, 10) == listOf("hud_anchor", "muzzle_right"))
    // A nonempty Directions list wins even without an explicit HUD direction; positions stay independent.
    val explicitLists = listOf("[\"Default\"]", "[\"DeltaMovement\"]", "[\"\"]", "[\"direction_bone\"]",
        "[\"Default\",\"direction_bone\",\"Up\",\"Bomb\",\"Passenger\",\"ClientCamera\",\"Barrel:main\",\"Turret:main\"]")
    for (directions in explicitLists) {
        val explicit = json.decodeFromString<ShootPos>("""{
            "Positions":["muzzle_left","muzzle_right"],"ShootPositionForHud":"hud_anchor",
            "Directions":$directions
        }""")
        check(explicit.shootDirectionForHud == "" && explicit.directions.isNotEmpty())
        check(explicit.hudDirectionBones(0, 1).isEmpty() && explicit.hudDirectionBones(1, 1).isEmpty())
        check(explicit.boneAt(1, 1) == "muzzle_right" && explicit.shootPositionForHud == "hud_anchor")
        val encoded = json.encodeToJsonElement(explicit).jsonObject
        check(encoded.getValue("Directions") == Json.parseToJsonElement(directions))
        check(encoded.getValue("Directions").jsonArray.all { it.jsonPrimitive.isString })
        check(json.encodeToJsonElement(json.decodeFromJsonElement(ShootPos.serializer(), encoded)) == encoded)
    }
    // Explicit HUD direction wins both over auto bone axes and over explicit weapon directions.
    for (directions in listOf("[]", "[\"Default\",\"direction_bone\"]")) {
        for (direction in listOf("\"Up\"", "\" hud_direction_bone \"", "\"\"", "\"  \"")) {
            val explicit = json.decodeFromString<ShootPos>("""{
                "Positions":["muzzle_left"],"ShootPositionForHud":"hud_anchor",
                "Directions":$directions,"ShootDirectionForHud":$direction
            }""")
            val suppressesDefaults = explicit.shootDirectionForHud.isNotBlank() || explicit.directions.isNotEmpty()
            check(explicit.hudDirectionBones(0, 1) ==
                if (suppressesDefaults) emptyList<String>() else listOf("hud_anchor", "muzzle_left"))
            check(explicit.boneAt(0, 1) == "muzzle_left" && explicit.shootPositionForHud == "hud_anchor")
            val encoded = json.encodeToJsonElement(explicit).jsonObject
            check(encoded.getValue("Directions") == Json.parseToJsonElement(directions))
            check(encoded.getValue("Directions").jsonArray.all { it.jsonPrimitive.isString })
            check(encoded.getValue("ShootDirectionForHud") == Json.parseToJsonElement(direction))
            check(encoded.getValue("ShootDirectionForHud").jsonPrimitive.isString)
            check(json.encodeToJsonElement(json.decodeFromJsonElement(ShootPos.serializer(), encoded)) == encoded)
        }
    }
}

private fun checkShootDirectionHelpers() {
    val empty = Json.decodeFromString<ShootPos>("{}")
    check(empty.directionAt(0) == null && empty.directionAt(-1) == null)
    val bound = Json.decodeFromString<ShootPos>("""{
        "Positions":["muzzle_left","muzzle_right"],"BoundUpWithAmmoAmount":true,
        "Directions":[" Up "," direction_bone "," "]
    }""")
    val expected = listOf("Up", "direction_bone", null)
    for (index in listOf(Int.MIN_VALUE, -7, -1, 0, 1, 2, 3, 7, Int.MAX_VALUE)) {
        check(bound.directionAt(index) == expected[Math.floorMod(index, 3)])
        for (ammo in listOf(1, 2, 99)) {
            check(bound.boneAt(index, ammo) == if (ammo == 1) "muzzle_left" else "muzzle_right")
            check(bound.directionAt(index) == expected[Math.floorMod(index, 3)])
        }
    }
    for (source in listOf("", " ", "Default", "Up", "DeltaMovement", "Bomb", "Passenger", "ClientCamera",
        "Turret:main", "Barrel:main", "Turret:", "Barrel:")) {
        check(ShootPos.directionBone(source) == null) { "Named/blank direction must not resolve as a bone: $source" }
        check(ShootPos.directionBone(" $source ") == null)
    }
    for (source in listOf("direction_bone", "up", "default", "bomb", "passenger", "clientcamera", "turret:main", "barrel:main")) {
        check(ShootPos.directionBone(" $source ") == source) { "Bone names must preserve exact case: $source" }
    }
}

private fun checkA10BombDirections() {
    val data = JsonParser.parseString(File("src/main/resources/data/superbwarfare/sbw/vehicles/a_10a.json").readText()).asJsonObject
    val bomb = data.getAsJsonObject("Weapons").getAsJsonObject("Bomb")
    val configs = listOf(bomb.getAsJsonObject("ShootPos"),
        bomb.getAsJsonArray("AmmoType")[1].asJsonObject.getAsJsonObject("Override").getAsJsonObject("ShootPos"))
    for (config in configs) {
        val parsed = Json.decodeFromString<ShootPos>(config.toString())
        check(parsed.directions == arrayListOf("DeltaMovement")) { "A-10 bomb base and ammo override must retain DeltaMovement" }
        check(parsed.shootDirectionForHud == "Bomb")
        check(parsed.directionAt(-1) == "DeltaMovement" && parsed.hudDirectionBones(0, 1).isEmpty())
    }
}

private fun checkMigratedDirectionAxes() {
    data class Sample(val vehicle: String, val weapon: String, val index: Int?, val bone: String,
                      val x: Double, val y: Double, val z: Double, val legacyFrame: String = "Vehicle")
    // Fixed pre-migration numeric vectors and historical frames, not current ShootPos fields
    // or angles derived from the replacement geometry. Following now comes only from bone ancestry.
    // No build/tmp baseline is needed on a clean checkout. A null index identifies the HUD direction.
    val samples = listOf(
        Sample("ah_6", "Cannon", 0, "shoot_dir_cannon_1", 0.003, 0.025, 1.0),
        Sample("ah_6", "Cannon", 1, "shoot_dir_cannon_2", -0.003, 0.025, 1.0),
        Sample("ah_6", "Cannon", null, "shoot_hud_dir_cannon", 0.0, 0.018, 1.0),
        Sample("ah_6", "Rocket", 0, "shoot_dir_rocket_1", 0.003, 0.025, 1.0),
        Sample("ah_6", "Rocket", 1, "shoot_dir_rocket_2", -0.003, 0.025, 1.0),
        Sample("ah_6", "Rocket", null, "shoot_hud_dir_rocket", 0.0, 0.018, 1.0),
        Sample("j_16", "Cannon", 0, "shoot_dir_cannon_1", 0.0, -0.02, 1.0),
        Sample("j_16", "Cannon", null, "shoot_hud_dir_cannon", 0.0, -0.03, 1.0),
        Sample("ju_87", "MachineGun", 0, "shoot_dir_machinegun_1", 0.007, 0.005, 1.0),
        Sample("ju_87", "MachineGun", 1, "shoot_dir_machinegun_2", -0.007, 0.005, 1.0),
        Sample("ju_87", "MachineGun", null, "shoot_hud_dir_machinegun", 0.0, 0.0, 1.0),
        Sample("kv_16", "MachineGun", 0, "shoot_dir_machinegun_1", 0.004, 0.005, 1.0),
        Sample("kv_16", "MachineGun", 1, "shoot_dir_machinegun_2", -0.004, 0.005, 1.0),
        Sample("kv_16", "MachineGun", null, "shoot_hud_dir_machinegun", 0.0, 0.0, 1.0),
        Sample("mi_28", "Rocket", 0, "shoot_dir_rocket_1", 0.003, 0.025, 1.0),
        Sample("mi_28", "Rocket", 1, "shoot_dir_rocket_2", -0.003, 0.025, 1.0),
        Sample("mi_28", "Rocket", null, "shoot_hud_dir_rocket", 0.0, 0.018, 1.0),
        Sample("yx_100", "SwarmDrone", 0, "shoot_dir_swarmdrone_1", 0.0, 1.0, 0.0, "Turret:main")
    )
    check(samples.size == 18 && samples.count { it.index != null } == 12 && samples.count { it.index == null } == 6)
    fun read(file: File) = JsonParser.parseString(file.readText()).asJsonObject
    var checked = 0
    for ((vehicle, rows) in samples.groupBy { it.vehicle }) {
        val data = read(File("src/main/resources/data/superbwarfare/sbw/vehicles/$vehicle.json"))
        val assets = File("src/main/resources/assets")
        val manifest = read(File(assets, "superbwarfare/sbw/vehicles/$vehicle.json"))
        val definitions = manifest.get("Models")
        val models = if (definitions.isJsonArray) definitions.asJsonArray.toList() else listOf(definitions)
        val main = models.first { (it.asJsonObject.get("LODDistance")?.asDouble ?: 0.0) <= 0.0 }.asJsonObject
        val location = main.get("Model").asString.split(':', limit = 2)
        check(location.size == 2)
        val geometry = read(File(assets, "${location[0]}/${location[1]}"))
        val bones = geometry.getAsJsonArray("minecraft:geometry")[0].asJsonObject.getAsJsonArray("bones")
            .associate { it.asJsonObject.get("name").asString to it.asJsonObject }
        val skeleton = VehicleSkeleton(geometry, null) // Actual parser/bind-frame assembly, no Minecraft runtime.
        for (row in rows) {
            val config = data.getAsJsonObject("Weapons").getAsJsonObject(row.weapon).getAsJsonObject("ShootPos")
            val parsed = Json.decodeFromString<ShootPos>(config.toString())
            check(!config.has("Transform"))
            val source = if (row.index == null) parsed.shootDirectionForHud else parsed.directionAt(row.index)
            check(source == row.bone) { "$vehicle/${row.weapon} changed migrated direction binding: $source" }
            check(ShootPos.directionBone(row.bone) == row.bone)
            val bone = bones.getValue(row.bone)
            val expectedParent = if (row.legacyFrame == "Turret:main") "turret" else "root"
            check(bone.get("parent").asString == expectedParent)
            // Legacy Vehicle and Turret:main frames are identity at bind: assert that assumption on
            // the real complete parent chain, including YX100 turret -> base -> root and KV16's offset root.
            var parent: String? = expectedParent
            while (parent != null) {
                val ancestor = bones.getValue(parent)
                check(ancestor.getAsJsonArray("rotation")?.all { kotlin.math.abs(it.asDouble) < 1e-12 } != false)
                parent = ancestor.get("parent")?.asString
            }
            val anchor = checkNotNull(skeleton.anchor(row.bone))
            val actual = anchor.transformDirection(Vector3d(0.0, 0.0, -1.0)).rotateY(Math.PI).normalize()
            val expected = Vector3d(row.x, row.y, row.z).normalize()
            check(actual.isFinite && actual.distance(expected) < 1e-10) {
                "$vehicle/${row.bone} bind -Z changed old ${row.legacyFrame} direction: actual=$actual expected=$expected"
            }
            checked++
        }
    }
    check(checked == 18)
    println("Migrated direction axes checked with VehicleSkeleton/JOML: $checked (12 firing + 6 HUD).")
}

private fun shootPosEntries(value: JsonElement): List<Pair<String, JsonObject>> {
    val entries = mutableListOf<Pair<String, JsonObject>>()
    fun visit(node: JsonElement, path: String) {
        when {
            node.isJsonArray -> node.asJsonArray.forEachIndexed { index, child -> visit(child, "$path[$index]") }
            node.isJsonObject -> for ((key, child) in node.asJsonObject.entrySet()) {
                val childPath = "$path.$key"
                if (key == "ShootPos") {
                    check(child.isJsonObject) { "$childPath must be a ShootPos object" }
                    entries += childPath to child.asJsonObject
                }
                visit(child, childPath)
            }
        }
    }
    visit(value, "$")
    return entries
}

private fun shootPosBoneNames(config: JsonObject, label: String): List<Pair<String, String>> {
    check(!config.has("Transform")) { "$label must not define removed ShootPos.Transform" }
    val names = mutableListOf<Pair<String, String>>()
    config.get("Positions")?.let { positions ->
        check(positions.isJsonArray) { "$label.Positions must be a bone-name array" }
        positions.asJsonArray.forEachIndexed { index, value ->
            check(value.isJsonPrimitive && value.asJsonPrimitive.isString) { "$label.Positions[$index] must be a string" }
            val name = value.asString.trim()
            check(name.isNotEmpty()) { "$label.Positions[$index] must name a configured bone" }
            names += "$label.Positions[$index]" to name
        }
    }
    config.get("ShootPositionForHud")?.let { value ->
        check(value.isJsonPrimitive && value.asJsonPrimitive.isString) { "$label.ShootPositionForHud must be a string" }
        value.asString.trim().takeIf { it.isNotEmpty() }?.let { names += "$label.ShootPositionForHud" to it }
    }
    fun direction(value: JsonElement, path: String) {
        check(value.isJsonPrimitive && value.asJsonPrimitive.isString) { "$path must be a strict string" }
        val name = value.asString.trim()
        val known = name in setOf("Default", "Up", "DeltaMovement", "Bomb", "Passenger", "ClientCamera") ||
            name.startsWith("Turret:") || name.startsWith("Barrel:")
        if (name.isNotEmpty() && !known) names += path to name
    }
    config.get("Directions")?.let { values ->
        check(values.isJsonArray) { "$label.Directions must be a string array" }
        values.asJsonArray.forEachIndexed { index, value -> direction(value, "$label.Directions[$index]") }
    }
    config.get("ShootDirectionForHud")?.let { direction(it, "$label.ShootDirectionForHud") }
    return names
}

private fun checkNestedShootPosScanning() {
    val fixture = JsonParser.parseString("""{
        "Weapons":{"Gun":{"ShootPos":{"Positions":["muzzle_left"]},
            "AmmoTypes":[{"Override":{"ShootPos":{"Positions":["ammo_muzzle"],"ShootPositionForHud":"ammo_hud",
                "Directions":["Default","ammo_direction","Up","Bomb","Passenger","ClientCamera","Turret:main","Barrel:main","DeltaMovement"],
                "ShootDirectionForHud":"ammo_hud_direction"}}}]}}
    }""")
    val entries = shootPosEntries(fixture)
    check(entries.size == 2)
    check(entries[1].first == "$.Weapons.Gun.AmmoTypes[0].Override.ShootPos")
    check(entries.flatMap { shootPosBoneNames(it.second, it.first) }.map { it.second } ==
        listOf("muzzle_left", "ammo_muzzle", "ammo_hud", "ammo_direction", "ammo_hud_direction"))
    val invalidConfigs = mutableListOf<String>()
    for (invalid in listOf("[1,2,3]", "123", "true", "{}", "null")) {
        invalidConfigs += "\"Positions\":[$invalid]"
        invalidConfigs += "\"ShootPositionForHud\":$invalid"
        invalidConfigs += "\"Directions\":[\"Up\",$invalid]"
        invalidConfigs += "\"ShootDirectionForHud\":$invalid"
    }
    invalidConfigs += "\"Directions\":null"
    invalidConfigs += "\"Transform\":\"Vehicle\""
    invalidConfigs += "\"Transform\":null"
    for (invalid in invalidConfigs) {
        val malformed = JsonParser.parseString("""{"AmmoTypes":[{"Override":{"ShootPos":{$invalid}}}]}""")
        val entry = shootPosEntries(malformed).single()
        check(runCatching { shootPosBoneNames(entry.second, entry.first) }.isFailure)
    }
}

private fun checkPackagedShootPosBones() {
    val resources = File("src/main/resources")
    val assets = File(resources, "assets")
    fun read(file: File): JsonObject = JsonParser.parseString(file.readText()).asJsonObject
    var vehicles = 0
    var references = 0
    for (namespace in File(resources, "data").listFiles().orEmpty().filter { it.isDirectory }) {
        val directory = File(namespace, "sbw/vehicles")
        for (file in directory.walkTopDown().filter { it.isFile && it.extension == "json" }) {
            val entries = shootPosEntries(read(file))
            if (entries.isEmpty()) continue
            val names = entries.flatMap { (path, config) ->
                val names = shootPosBoneNames(config, "${namespace.name}/${file.name}:$path")
                Json.decodeFromString<ShootPos>(config.toString())
                names
            }
            vehicles++
            if (names.isEmpty()) continue
            val manifest = read(File(assets, "${namespace.name}/sbw/vehicles/${file.relativeTo(directory).invariantSeparatorsPath}"))
            val definitions = checkNotNull(manifest.get("Models"))
            val models = if (definitions.isJsonArray) definitions.asJsonArray.toList() else listOf(definitions)
            val main = models.first { (it.asJsonObject.get("LODDistance")?.asDouble ?: 0.0) <= 0.0 }.asJsonObject
            val modelPath = main.get("Model").asString.split(':', limit = 2)
            check(modelPath.size == 2)
            val skeleton = VehicleSkeleton(read(File(assets, "${modelPath[0]}/${modelPath[1]}")), null)
            for ((label, name) in names) {
                val anchor = checkNotNull(skeleton.anchor(name)) { "$label references missing main-model bone $name" }
                check(anchor.isFinite) { "$label has a non-finite anchor" }
                references++
            }
        }
    }
    check(vehicles > 0 && references > 0) { "No packaged ShootPos bone references checked" }
    println("Packaged ShootPos references checked: $references across $vehicles vehicles, including nested overrides.")
}
