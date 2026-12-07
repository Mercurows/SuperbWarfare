package com.atsuishio.superbwarfare.entity.vehicle.model

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.joml.Matrix4d
import org.joml.Vector3d
import java.io.File
import java.net.URLClassLoader
import kotlin.math.abs

/** Standalone main regression suite; no Minecraft bootstrap or Gradle test framework required. */
fun main() {
    // A separate loader makes even accidentally available client classes unavailable to the core.
    // Platform parent prevents the application loader from bypassing these restrictions.
    val urls = System.getProperty("java.class.path").split(File.pathSeparator).map { File(it).toURI().toURL() }.toTypedArray()
    val loader = object : URLClassLoader(urls, ClassLoader.getSystemClassLoader().parent) {
        override fun loadClass(name: String, resolve: Boolean): Class<*> {
            if (name.startsWith("net.minecraft.client.") || name.startsWith("com.mojang.blaze3d.") ||
                name.startsWith("com.atsuishio.superbwarfare.client.") ||
                name.endsWith(".BakedBedrockModel") || name.endsWith(".BoneState")) {
                throw ClassNotFoundException("Client class forbidden by skeleton regression: $name")
            }
            return super.loadClass(name, resolve)
        }
    }
    loader.use {
        Class.forName("com.atsuishio.superbwarfare.entity.vehicle.model.VehicleSkeletonChecks", true, it)
            .getMethod("run").invoke(null)
    }
    println("VehicleSkeleton regression checks passed with client classes forbidden.")
}

object VehicleSkeletonChecks {
    private fun json(text: String): JsonObject = JsonParser.parseString(text).asJsonObject
    private fun skeleton(bones: String, animation: String? = null) = VehicleSkeleton(
        json("""{"minecraft:geometry":[{"bones":$bones}]}"""), animation?.let(::json)
    )
    private fun near(expected: Double, actual: Double) {
        check(abs(expected - actual) < 0.00001) { "Expected $expected, got $actual" }
    }
    private fun vector(expected: Vector3d, actual: Vector3d) {
        near(expected.x, actual.x)
        near(expected.y, actual.y)
        near(expected.z, actual.z)
    }
    private fun matrix(expected: Matrix4d, actual: Matrix4d) {
        check(expected.equals(actual, 0.00001)) { "Expected $expected, got $actual" }
    }
    private fun fails(action: () -> Unit) {
        var failed = false
        try { action() } catch (_: IllegalArgumentException) { failed = true }
        check(failed) { "Expected invalid input rejection" }
    }

    @JvmStatic
    fun run() {
        // Out-of-order parents, nonzero absolute pivots, empty/cubeless bones all survive.
        val chain = skeleton("""[
            {"name":"child","parent":"root","pivot":[-32,16,0]},
            {"name":"root","pivot":[-16,0,0],"rotation":[0,0,90]},
            {"name":"empty","parent":"child","pivot":[-48,16,0]}
        ]""")
        vector(Vector3d(0.0, 1.0, 0.0), chain.anchor("child")!!.getTranslation(Vector3d()))
        vector(Vector3d(0.0, 2.0, 0.0), chain.anchor("empty")!!.getTranslation(Vector3d()))
        vector(Vector3d(0.0, 1.0, 0.0), chain.anchor("child")!!.transformDirection(Vector3d(1.0, 0.0, 0.0)))
        check(chain.anchor("unknown") == null)
        val returned = chain.anchor("child")!!
        returned.identity()
        vector(Vector3d(0.0, 1.0, 0.0), chain.anchor("child")!!.getTranslation(Vector3d()))

        // Exact reflected Bedrock bind Euler convention, Z then Y then X.
        val bind = skeleton("""[{"name":"root","pivot":[16,32,48],"rotation":[30,40,50]}]""")
        val degree = Math.PI / 180.0
        val expected = Matrix4d().translate(-1.0, 2.0, 3.0).rotateZYX(50 * degree, -40 * degree, -30 * degree)
        matrix(expected, bind.anchor("root")!!)
        bind.rotateYaw("root", 0.2f)
        matrix(Matrix4d().translate(-1.0, 2.0, 3.0).rotateY(0.2f.toDouble()), bind.anchor("root")!!)
        bind.rotatePitch("root", 0.3f)
        matrix(Matrix4d().translate(-1.0, 2.0, 3.0).rotateX(0.3f.toDouble()), bind.anchor("root")!!)
        bind.pose(0f)
        matrix(expected, bind.anchor("root")!!)
        bind.rotateYaw(null, 1f)
        bind.rotatePitch("missing", 1f)

        val legacy = VehicleSkeleton(json("""{"geometry.legacy":{"bones":[{"name":"a","pivot":[16,32,48],"rotation":[30,40,50]}]}}"""), null)
        matrix(expected, legacy.anchor("a")!!)

        // Idle interpolation + bind rotation addition (not quaternion multiplication).
        val animated = skeleton("""[
            {"name":"root","pivot":[-16,0,0],"rotation":[20,30,40]},
            {"name":"muzzle","parent":"root","pivot":[-32,0,0]}
        ]""", """{"animations":{
            "animation.gun.idle":{"animation_length":2,"bones":{"root":{
                "rotation":{"0":[0,0,0],"2":[40,60,80]},
                "position":{"0":[0,0,0],"2":[32,16,0]},"scale":[2,1,1]}}},
            "animation.gun.fire":{"animation_length":1,"bones":{"root":{"position":[0,0,16]}}},
            "animation.gun.fire.2":{"animation_length":1,"bones":{"muzzle":{"position":[0,0,32]}}}
        }}""")
        animated.pose(1f)
        val idle = Matrix4d().translate(0.0, 0.5, 0.0).rotateZYX(80 * degree, -60 * degree, -40 * degree).scale(2.0, 1.0, 1.0)
        matrix(idle, animated.anchor("root")!!)
        matrix(Matrix4d(idle).translate(1.0, 0.0, 0.0), animated.anchor("muzzle")!!)
        animated.pose(3f) // looping phase matches age 1
        matrix(idle, animated.anchor("root")!!)
        animated.pose(1.5f, mapOf("gun" to 1f)) // fire replaces this weapon's idle
        matrix(Matrix4d().translate(1.0, 0.0, 1.0).rotateZYX(40 * degree, -30 * degree, -20 * degree), animated.anchor("root")!!)
        animated.pose(3f, mapOf("gun" to 1f)) // expired fire returns to idle
        matrix(idle, animated.anchor("root")!!)
        animated.pose(1f, mapOf("gun#2" to 0.5f)) // indexed fire does not replace generic idle
        matrix(Matrix4d(idle).translate(1.0, 0.0, 2.0), animated.anchor("muzzle")!!)
        animated.pose(1f, mapOf("gun#3" to 0.5f)) // no fallback to generic fire
        matrix(Matrix4d(idle).translate(1.0, 0.0, 0.0), animated.anchor("muzzle")!!)
        animated.pose(1f, mapOf("gun" to 2f)) // future fire is not active
        matrix(idle, animated.anchor("root")!!)

        fails { skeleton("""[{"name":"a"},{"name":"a"}]""") }
        fails { skeleton("""[{"name":"a","parent":"missing"}]""") }
        fails { skeleton("""[{"name":"a","parent":"b"},{"name":"b","parent":"a"}]""") }
        fails { skeleton("""[{"name":"a","parent":"a"}]""") }
        fails { skeleton("""[{"name":"a","rotation":[0,"query.life_time",0]}]""") }
        fails { skeleton("""[{"name":"a"}]""", """{"animations":{"animation.x.idle":{"bones":{"a":{"rotation":[0,"query.life_time",0]}}}}}""") }
        fails { skeleton("""[{"name":"a"}]""", """{"animations":{"animation.x.idle":{"bones":{"a":{"position":{"0":{"pre":[0,0,0],"post":["math.sin(1)",0,0]}}}}}}}""") }
        checkPackagedModels()
    }

    /** Exercise the shipped exact manifest paths, not only tiny artificial skeletons. */
    private fun checkPackagedModels() {
        val assets = File("src/main/resources/assets")
        val manifests = File(assets, "superbwarfare/sbw/vehicles")
        check(manifests.isDirectory) { "Run skeleton checks from the repository root" }
        fun resource(path: String): JsonObject {
            val parts = path.split(':', limit = 2)
            check(parts.size == 2) { "Expected namespaced resource: $path" }
            return json(File(assets, "${parts[0]}/${parts[1]}").readText())
        }
        var models = 0
        var animated = 0
        var bindOnly = 0
        var positionBones = 0
        var hudBones = 0
        var viewBones = 0
        for (file in manifests.listFiles().orEmpty().filter { it.extension == "json" }) {
            val manifest = json(file.readText())
            val definitions = manifest.get("Models") ?: continue
            val entries = if (definitions.isJsonArray) definitions.asJsonArray.toList() else listOf(definitions)
            val main = entries.firstOrNull { (it.asJsonObject.get("LODDistance")?.asDouble ?: 0.0) <= 0.0 }?.asJsonObject ?: continue
            val modelPath = main.get("Model")?.asString ?: continue
            val geometry = resource(modelPath)
            val animation = manifest.get("Animation")?.asString?.let(::resource)
            val runtime = try {
                VehicleSkeleton(geometry, animation).also { if (animation != null) animated++ }
            } catch (e: IllegalArgumentException) {
                check(animation != null && e.message?.contains("Unsupported expression") == true) { "Invalid shipped skeleton $modelPath: $e" }
                bindOnly++
                VehicleSkeleton(geometry, null)
            }
            val definition = if (geometry.has("minecraft:geometry")) geometry.getAsJsonArray("minecraft:geometry").first().asJsonObject
                else geometry.entrySet().first { it.key.startsWith("geometry.") }.value.asJsonObject
            for (age in listOf(0f, 0.25f, 1f, 10f)) {
                runtime.pose(age)
                for (bone in definition.getAsJsonArray("bones")) {
                    val name = bone.asJsonObject.get("name").asString
                    check(runtime.anchor(name)!!.isFinite) { "Non-finite shipped bone $modelPath/$name at $age" }
                }
            }
            // Walk weapon definitions and nested AmmoType/Override objects, without loading ShootPos
            // or Minecraft classes into this deliberately client-free regression suite.
            val vehicleData = File("src/main/resources/data/superbwarfare/sbw/vehicles", file.name)
            if (vehicleData.isFile) {
                runtime.pose(0f)
                fun checkBone(value: JsonElement, path: String): Boolean {
                    if (!value.isJsonPrimitive || !value.asJsonPrimitive.isString) return false
                    val name = value.asString
                    check(name.isNotBlank() && runtime.anchor(name) != null) {
                        "Missing configured firing/view bone ${file.name}:$path=$name in $modelPath"
                    }
                    return true
                }
                fun walk(value: JsonElement, path: String) {
                    if (value.isJsonArray) {
                        value.asJsonArray.forEachIndexed { index, child -> walk(child, "$path[$index]") }
                    } else if (value.isJsonObject) {
                        for ((key, child) in value.asJsonObject.entrySet()) {
                            val childPath = "$path.$key"
                            if (key == "ShootPos" && child.isJsonObject) {
                                val config = child.asJsonObject
                                config.get("Positions")?.takeIf { it.isJsonArray }?.asJsonArray
                                    ?.forEachIndexed { index, point ->
                                        if (checkBone(point, "$childPath.Positions[$index]")) positionBones++
                                    }
                                config.get("ShootPositionForHud")?.let {
                                    if (checkBone(it, "$childPath.ShootPositionForHud")) hudBones++
                                }
                                config.get("ViewPosition")?.let {
                                    if (checkBone(it, "$childPath.ViewPosition")) viewBones++
                                }
                            }
                            walk(child, childPath)
                        }
                    }
                }
                walk(json(vehicleData.readText()), vehicleData.name)
            }
            if (file.name == "lav_150.json") {
                val weapons = json(File("src/main/resources/data/superbwarfare/sbw/vehicles/lav_150.json").readText()).getAsJsonObject("Weapons")
                for ((weapon, marker) in mapOf("Cannon" to "main_gun_shoot_pos", "MachineGun" to "machine_gun_shoot_pos")) {
                    val shootPos = weapons.getAsJsonObject(weapon).getAsJsonObject("ShootPos")
                    check(shootPos.getAsJsonArray("Positions").single().asString == marker)
                    runtime.pose(0f)
                    val before = runtime.anchor(marker)!!
                    runtime.rotatePitch("barrel", 0.4f)
                    val after = runtime.anchor(marker)!!
                    check(!before.equals(after, 0.00001)) { "LAV-150 $weapon muzzle did not follow barrel pitch" }
                    val forward = after.transformDirection(Vector3d(0.0, 0.0, -1.0)).normalize()
                    check(forward.isFinite && abs(forward.y) > 0.1) { "LAV-150 $weapon muzzle direction did not follow barrel pitch" }
                }
                println("LAV-150 cannon and machine-gun bone configuration and barrel inheritance passed.")
            }
            models++
        }
        check(models > 0) { "No packaged vehicle models checked" }
        check(positionBones > 0) { "No migrated firing-position bones checked" }
        println("Configured bone references checked: $positionBones Positions, $hudBones ShootPositionForHud, $viewBones ViewPosition.")
        println("Packaged vehicle skeletons checked: $models ($animated animated, $bindOnly numeric-animation fallbacks).")
    }
}
