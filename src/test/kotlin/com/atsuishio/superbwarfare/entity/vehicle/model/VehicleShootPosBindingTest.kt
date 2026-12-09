package com.atsuishio.superbwarfare.entity.vehicle.model

import com.atsuishio.superbwarfare.data.gun.ShootPos
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleShotDirection
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.serialization.json.Json
import org.joml.Matrix4d
import org.joml.Vector3d
import java.io.File

/** Called by the existing standalone ShootPos regression entry point. */
fun checkShootPosTurretBinding() {
    val skeleton = VehicleSkeleton(JsonParser.parseString("""{"minecraft:geometry":[{"bones":[
        {"name":"root"}, {"name":"main_yaw","parent":"root"},
        {"name":"main_pitch","parent":"main_yaw"}, {"name":"main_muzzle","parent":"main_pitch"},
        {"name":"sub_yaw","parent":"main_yaw"}, {"name":"sub_pitch","parent":"sub_yaw"},
        {"name":"sub_muzzle","parent":"sub_pitch"}, {"name":"hull_muzzle","parent":"root"}
    ]}]}""").asJsonObject, null)
    val mounts = listOf(
        VehicleShootPosBinding.TurretBones("main", "main_yaw", "main_pitch"),
        VehicleShootPosBinding.TurretBones("sub", "sub_yaw", "sub_pitch")
    )
    fun bind(config: ShootPos, fire: Int = 0, ammo: Int = 1,
             targets: List<VehicleShootPosBinding.TurretBones> = mounts): String? =
        VehicleShootPosBinding.turretIndex(config, fire, ammo, targets, skeleton::closestAncestor)?.let { targets[it].id }
    fun at(bone: String, direction: String? = null) = ShootPos(
        positions = arrayListOf(bone), directions = direction?.let { arrayListOf(it) } ?: arrayListOf()
    )
    check(bind(at("main_muzzle")) == "main")
    check(bind(at("sub_muzzle")) == "sub") // Never bind a nested mount to its outer ancestor.
    check(bind(at("sub_muzzle"), targets = mounts.reversed()) == "sub")
    check(bind(at("main_yaw")) == "main" && bind(at("sub_pitch")) == "sub")
    check(bind(at("hull_muzzle")) == null)
    check(bind(at("missing")) == null && bind(ShootPos()) == null)
    check(bind(at("sub_muzzle"), targets = emptyList()) == null)
    check(bind(at("sub_muzzle", "Barrel:main")) == "sub") // Physical attachment wins over direction.
    check(bind(at("missing", "Turret:main")) == null)
    for (source in listOf("Default", "Up", "DeltaMovement", "Bomb", "Passenger", "ClientCamera",
        " Barrel:sub ", "Turret:main", "sub_muzzle", "Barrel:missing", "Turret:", "barrel:sub", "", "missing_direction")) {
        check(bind(at("hull_muzzle", source)) == null) { "Unexpected turret binding for $source" }
    }
    check(bind(ShootPos(shootPositionForHud = "sub_muzzle", shootDirectionForHud = "Barrel:sub")) == null)
    val cycling = ShootPos(positions = arrayListOf("main_muzzle", "sub_muzzle"))
    check(bind(cycling, -1) == "sub" && bind(cycling, 2) == "main")
    val bound = cycling.copy(boundUpWithAmmoAmount = true)
    check(bind(bound, -1, 1) == "main" && bind(bound, 0, 2) == "sub")
    check(bind(bound, 0, -10) == "main" && bind(bound, 1, 99) == "sub")
    val directions = ShootPos(positions = arrayListOf("hull_muzzle"),
        directions = arrayListOf("Turret:main", "Barrel:sub"), boundUpWithAmmoAmount = true)
    check(bind(directions, -1, 1) == null && bind(directions, 2, 99) == null)
    checkSeekerBoneAxes()
    checkPackagedTurretBindings()
    println("ShootPos nearest-turret ownership, nested attachments, slot selection and seeker axes passed.")
}

private fun checkSeekerBoneAxes() {
    val hull = Matrix4d().translation(40.0, 15.0, -80.0).rotateYXZ(0.7, 0.2, -0.3)
    val muzzle = Matrix4d(hull).rotateY(Math.PI).rotateYXZ(0.4, -0.6, 0.1).translate(8.0, -2.0, 3.0)
    val oldHull = Matrix4d(hull)
    val oldMuzzle = Matrix4d(muzzle)
    val forward = VehicleShotDirection.fromMuzzleLocal(Vector3d(0.0, 0.0, 1.0), muzzle, hull)
    val expected = muzzle.transformDirection(Vector3d(0.0, 0.0, -1.0))
    check(forward.distance(expected) < 1e-12)
    val input = Vector3d(0.2, 0.4, 0.9)
    val snapshot = Vector3d(input)
    val actual = VehicleShotDirection.fromMuzzleLocal(input, muzzle, hull)
    check(actual.distance(muzzle.transformDirection(Vector3d(-0.2, 0.4, -0.9))) < 1e-12)
    check(actual.distance(VehicleShotDirection.fromMuzzleLocal(input,
        Matrix4d(muzzle).setTranslation(-999.0, 777.0, 123.0), hull)) < 1e-12)
    check(VehicleShotDirection.fromMuzzleLocal(input, null, hull)
        .distance(hull.transformDirection(Vector3d(input))) < 1e-12)
    check(VehicleShotDirection.fromMuzzleLocal(Vector3d(), muzzle, hull).lengthSquared() == 0.0)
    check(input == snapshot && hull == oldHull && muzzle == oldMuzzle)
}

private fun checkPackagedTurretBindings() {
    fun read(file: File): JsonObject = JsonParser.parseString(file.readText()).asJsonObject
    val fixtures = JsonParser.parseString(File("src/test/resources/vehicle/shoot_pos_turret_bindings.json").readText()).asJsonArray
    check(fixtures.size() == 54)
    var checked = 0
    for (entry in fixtures) {
        val fixture = entry.asJsonObject
        val vehicle = fixture.get("vehicle").asString
        val data = read(File("src/main/resources/data/superbwarfare/sbw/vehicles/$vehicle.json"))
        var config: JsonElement = data
        for (segment in fixture.getAsJsonArray("path")) {
            config = if (config.isJsonArray) config.asJsonArray[segment.asInt] else config.asJsonObject.get(segment.asString)
        }
        val point = Json.decodeFromString<ShootPos>(config.toString())
        val turrets = data.getAsJsonArray("Turrets")?.map { item ->
            val def = item.asJsonObject
            VehicleShootPosBinding.TurretBones(def.get("Id").asString,
                def.get("YawBone")?.asString ?: "turret", def.get("PitchBone")?.asString ?: "barrel")
        }.orEmpty()
        val assets = File("src/main/resources/assets")
        val manifest = read(File(assets, "superbwarfare/sbw/vehicles/$vehicle.json"))
        val definitions = manifest.get("Models")
        val models = if (definitions.isJsonArray) definitions.asJsonArray.toList() else listOf(definitions)
        val main = models.first { (it.asJsonObject.get("LODDistance")?.asDouble ?: 0.0) <= 0.0 }.asJsonObject
        val location = main.get("Model").asString.split(':', limit = 2)
        val skeleton = VehicleSkeleton(read(File(assets, "${location[0]}/${location[1]}")), null)
        val expected = fixture.get("expectedTurret").takeUnless { it.isJsonNull }?.asString
        for (fire in -1..point.positions.size) {
            for (ammo in listOf(0, 1, point.positions.size, point.positions.size + 1)) {
                val index = VehicleShootPosBinding.turretIndex(point, fire, ammo, turrets, skeleton::closestAncestor)
                val actual = index?.let { turrets[it].id }
                check(actual == expected) { "$vehicle ${fixture.get("path")} fire=$fire ammo=$ammo: $actual != $expected" }
                checked++
            }
        }
    }
    println("Former explicit-frame weapon bindings checked: ${fixtures.size()} configs, $checked active-slot samples.")
}
