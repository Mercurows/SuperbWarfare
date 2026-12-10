package com.atsuishio.superbwarfare.entity.vehicle.model

import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleObbSpace
import com.atsuishio.superbwarfare.tools.OBB
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.joml.Matrix3d
import org.joml.Matrix4d
import org.joml.Quaterniond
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
    private fun matrix3(expected: Matrix3d, actual: Matrix3d) {
        check(expected.equals(actual, 0.00001)) { "Expected $expected, got $actual" }
    }
    private fun fails(action: () -> Unit) {
        var failed = false
        try { action() } catch (_: IllegalArgumentException) { failed = true }
        check(failed) { "Expected invalid input rejection" }
    }
    private fun cubeBox(
        expectedCenter: Vector3d,
        expectedHalfExtents: Vector3d,
        expectedRotation: Matrix3d,
        actual: VehicleSkeleton.BindCube?,
    ) {
        check(actual != null) { "Expected a bind cube" }
        vector(expectedCenter, actual!!.center)
        vector(expectedHalfExtents, actual!!.halfExtents)
        matrix3(expectedRotation, Matrix3d().rotation(actual.rotation))
    }

    @JvmStatic
    fun run() {
        VehicleKirovObbChecks.run()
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

        // Bind-pose cubes -> per-cube oriented OBB: Bedrock px -> RH model -> OBB (x,y,z)->(-x,y,-z), /16.
        val plain = skeleton("""[
            {"name":"root","cubes":[{"origin":[0,0,0],"size":[16,16,16]}]},
            {"name":"empty","parent":"root"},
            {"name":"emptyCubes","parent":"root","cubes":[]}
        ]""")
        val plainCubes = plain.bindCubes("root")
        check(plainCubes != null && plainCubes.size == 1)
        cubeBox(Vector3d(0.5, 0.5, -0.5), Vector3d(0.5, 0.5, 0.5), Matrix3d(), plainCubes!!.single())
        check(plain.bindCubes("empty") == null)
        check(plain.bindCubes("emptyCubes") == null)
        check(plain.bindCubes("missing") == null)

        // Every cube becomes its own oriented box; only the named bone's cubes count (child must not leak in).
        val multi = skeleton("""[
            {"name":"root","cubes":[
                {"origin":[0,0,0],"size":[16,16,16]},
                {"origin":[16,0,0],"size":[16,16,16]}
            ]},
            {"name":"child","parent":"root","pivot":[0,16,0],"cubes":[{"origin":[-32,-32,-32],"size":[128,128,128]}]}
        ]""")
        val multiCubes = multi.bindCubes("root")!!
        check(multiCubes.size == 2) { "Expected one oriented box per cube" }
        cubeBox(Vector3d(0.5, 0.5, -0.5), Vector3d(0.5, 0.5, 0.5), Matrix3d(), multiCubes[0])
        cubeBox(Vector3d(1.5, 0.5, -0.5), Vector3d(0.5, 0.5, 0.5), Matrix3d(), multiCubes[1])

        // Parent bind rotation rotates both the cube centre and the cube orientation.
        val parentRotation = skeleton("""[
            {"name":"root","rotation":[0,0,90]},
            {"name":"child","parent":"root","cubes":[{"origin":[0,0,0],"size":[16,16,16]}]}
        ]""")
        cubeBox(
            Vector3d(0.5, -0.5, -0.5),
            Vector3d(0.5, 0.5, 0.5),
            Matrix3d().rotateZ(-Math.PI / 2.0),
            parentRotation.bindCubes("child")!!.single()
        )

        // Rotated cube: the centre is rotated about its pivot, half extents stay the cube's own sizes
        // (no conservative AABB), and orientation is the exact cube rotation converted into OBB space.
        val rotatedCube = skeleton("""[{"name":"root","cubes":[
            {"origin":[0,0,0],"size":[16,16,16],"pivot":[8,8,8],"rotation":[0,0,45]}
        ]}]""")
        cubeBox(
            Vector3d(0.5, 0.5, -0.5),
            Vector3d(0.5, 0.5, 0.5),
            Matrix3d().rotateZ(-Math.PI / 4.0),
            rotatedCube.bindCubes("root")!!.single()
        )
        // A Y-rotated cube about the model origin also moves the centre; OBB-space Y rotation keeps its sign.
        val yRotatedCube = skeleton("""[{"name":"root","cubes":[
            {"origin":[0,0,0],"size":[16,16,16],"pivot":[0,0,0],"rotation":[0,90,0]}
        ]}]""")
        cubeBox(
            Vector3d(0.5, 0.5, 0.5),
            Vector3d(0.5, 0.5, 0.5),
            Matrix3d().rotateY(-Math.PI / 2.0),
            yRotatedCube.bindCubes("root")!!.single()
        )
        // Same rotation without an explicit pivot rotates about the model origin (SBM bake behaviour).
        val originRotatedCube = skeleton("""[{"name":"root","cubes":[
            {"origin":[0,0,0],"size":[16,16,16],"rotation":[0,90,0]}
        ]}]""")
        cubeBox(
            Vector3d(0.5, 0.5, 0.5),
            Vector3d(0.5, 0.5, 0.5),
            Matrix3d().rotateY(-Math.PI / 2.0),
            originRotatedCube.bindCubes("root")!!.single()
        )
        val inflated = skeleton("""[{"name":"root","cubes":[{"origin":[0,0,0],"size":[16,16,16],"inflate":2}]}]""")
        cubeBox(
            Vector3d(0.5, 0.5, -0.5),
            Vector3d(0.625, 0.625, 0.625),
            Matrix3d(),
            inflated.bindCubes("root")!!.single()
        )

        // obb_ prefix is a data-only naming convention; the client hides those bones instead of
        // baking their cubes (see VehicleModelInstance / VehicleModelReloadListener.PATTERNS).
        check(isVehicleObbBoneName("obb_body"))
        check(!isVehicleObbBoneName("obb"))
        check(!isVehicleObbBoneName("body_obb"))
        check(!isVehicleObbBoneName("OBB_body"))
        val obbNamePattern = Regex(VEHICLE_OBB_BONE_PATTERN_REGEX)
        check(obbNamePattern.matches("obb_body"))
        check(obbNamePattern.matches("obb_turret"))
        check(!obbNamePattern.matches("obb"))
        check(!obbNamePattern.matches("body_obb"))

        // bindCubes comes from the bind pose even when the skeleton is currently animated/posed.
        val posed = skeleton("""[{"name":"root","cubes":[{"origin":[0,0,0],"size":[16,16,16]}]}]""",
            """{"animations":{"animation.test.idle":{"animation_length":2,"bones":{"root":{
                "position":{"0":[0,0,0],"2":[32,16,0]}
            }}}}}""")
        posed.pose(1f)
        check(!posed.anchor("root")!!.equals(Matrix4d(), 0.00001)) { "Animation did not move the posed root" }
        cubeBox(Vector3d(0.5, 0.5, -0.5), Vector3d(0.5, 0.5, 0.5), Matrix3d(), posed.bindCubes("root")!!.single())
        posed.rotateYaw("root", 1.2f)
        cubeBox(Vector3d(0.5, 0.5, -0.5), Vector3d(0.5, 0.5, 0.5), Matrix3d(), posed.bindCubes("root")!!.single())

        // posedCubes follows the current pose: idle translation (halfway through the 2s clip => -1, 0.5, 0;
        // animation position X is mirrored) plus rotateYaw(1.2) rotate both the cube centre and orientation.
        val posedCubes = posed.posedCubes("root")
        check(posedCubes != null && posedCubes.size == 1)
        val expectedRhCenter = Vector3d(-0.5, 0.5, 0.5).rotateY(1.2).add(-1.0, 0.5, 0.0)
        cubeBox(
            Vector3d(-expectedRhCenter.x, expectedRhCenter.y, -expectedRhCenter.z),
            Vector3d(0.5, 0.5, 0.5),
            Matrix3d().rotateY(1.2),
            posedCubes!!.single()
        )

        // A cube on a child bone follows its parent's current rotation (Ry(-PI/2) here matches the
        // bind-pose parent rotation case but now comes from procedural yaw).
        val parentYaw = skeleton("""[
            {"name":"root"},
            {"name":"child","parent":"root","cubes":[{"origin":[0,0,0],"size":[16,16,16]}]}
        ]""")
        parentYaw.pose(0f)
        parentYaw.rotateYaw("root", (Math.PI / 2.0).toFloat())
        cubeBox(
            Vector3d(-0.5, 0.5, -0.5),
            Vector3d(0.5, 0.5, 0.5),
            Matrix3d().rotateY(Math.PI / 2.0),
            parentYaw.posedCubes("child")!!.single()
        )

        // Bone lineage used to invalidate OBBs when a detonated turret leaves the vehicle.
        check(chain.isDescendantOf("child", listOf("root")))
        check(chain.isDescendantOf("empty", listOf("root")))
        check(chain.isDescendantOf("child", listOf("child")))
        check(!chain.isDescendantOf("root", listOf("child")))
        check(!chain.isDescendantOf("missing", listOf("root")))

        // Client bone sync applies a local pose: bind-relative translation + absolute local rotation + scale.
        val synced = skeleton("""[
            {"name":"root"},
            {"name":"wheel","parent":"root","cubes":[{"origin":[0,0,0],"size":[16,16,16]}]},
            {"name":"tip","parent":"wheel","pivot":[-16,0,0]}
        ]""")
        synced.pose(0f)
        val angle = 0.5
        val localPose = SyncedBonePose(
            name = "wheel",
            tx = 1.0, ty = 0.0, tz = 0.0,
            qx = Math.sin(angle / 2.0), qy = 0.0, qz = 0.0, qw = Math.cos(angle / 2.0),
            sx = 1.0, sy = 1.0, sz = 1.0
        )
        synced.setBoneLocalPose("wheel", localPose)
        // wheel pivot is the origin, so the frame is T(1,0,0) * Rx(angle)
        matrix(Matrix4d().translate(1.0, 0.0, 0.0).rotateX(angle), synced.anchor("wheel")!!)
        matrix(Matrix4d().translate(1.0, 0.0, 0.0).rotateX(angle).translate(1.0, 0.0, 0.0), synced.anchor("tip")!!)
        // Cube centre is rotated about the wheel pivot, then converted into OBB space (X mirrored => -angle).
        val expectedModelCenter = Vector3d(-0.5, 0.5, 0.5).rotateX(angle).add(1.0, 0.0, 0.0)
        cubeBox(
            Vector3d(-expectedModelCenter.x, expectedModelCenter.y, -expectedModelCenter.z),
            Vector3d(0.5, 0.5, 0.5),
            Matrix3d().rotateX(-angle),
            synced.posedCubes("wheel")!!.single()
        )
        synced.setBoneLocalPose("missing", localPose)
        // pose() clears sync overrides, as VehicleBoneRuntime re-applies them after every pose.
        synced.pose(0f)
        matrix(Matrix4d(), synced.anchor("wheel")!!)

        // Validate the synced pose payload before it is trusted.
        check(SyncedBonePose("w", 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0, 1.0, 1.0, 1.0).isValid())
        check(!SyncedBonePose("w", Double.NaN, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0, 1.0, 1.0, 1.0).isValid())
        check(!SyncedBonePose("w", 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0, 1.0, 1.0).isValid())
        check(!SyncedBonePose("w", 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 1.0, 1.0).isValid())

        fails { skeleton("""[{"name":"a"},{"name":"a"}]""") }
        fails { skeleton("""[{"name":"a","parent":"missing"}]""") }
        fails { skeleton("""[{"name":"a","parent":"b"},{"name":"b","parent":"a"}]""") }
        fails { skeleton("""[{"name":"a","parent":"a"}]""") }
        fails { skeleton("""[{"name":"a","rotation":[0,"query.life_time",0]}]""") }
        fails { skeleton("""[{"name":"a"}]""", """{"animations":{"animation.x.idle":{"bones":{"a":{"rotation":[0,"query.life_time",0]}}}}}""") }
        fails { skeleton("""[{"name":"a"}]""", """{"animations":{"animation.x.idle":{"bones":{"a":{"position":{"0":{"pre":[0,0,0],"post":["math.sin(1)",0,0]}}}}}}}""") }
        // 载具 OBB 占位过滤：COLLISION（物理外壳）/INTERACTIVE（交互区）不参与姿势占位。
        val bodyObb = OBB(Vector3d(0.0, 2.1, 0.0), Vector3d(1.0, 0.6, 1.0), Quaterniond(), OBB.Part.BODY)
        check(VehicleObbSpace.isPoseBlocking(bodyObb))
        val collisionObb = OBB(Vector3d(0.0, 0.9, 0.0), Vector3d(1.0, 0.9, 1.0), Quaterniond(), OBB.Part.COLLISION)
        check(!VehicleObbSpace.isPoseBlocking(collisionObb))
        val interactiveObb = OBB(Vector3d(0.0, 0.9, 0.0), Vector3d(1.0, 0.9, 1.0), Quaterniond(), OBB.Part.INTERACTIVE)
        check(!VehicleObbSpace.isPoseBlocking(interactiveObb))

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
        var syncedBoneEntries = 0
        var modelDerivedTurrets = 0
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
                fun checkBone(value: JsonElement, path: String, allowBlank: Boolean = false): Boolean {
                    check(value.isJsonPrimitive && value.asJsonPrimitive.isString) {
                        "Configured firing/HUD position ${file.name}:$path must be a bone-name string"
                    }
                    val name = value.asString.trim()
                    if (allowBlank && name.isEmpty()) return false
                    check(name.isNotBlank() && runtime.anchor(name) != null) {
                        "Missing configured firing/view bone ${file.name}:$path=$name in $modelPath"
                    }
                    return true
                }
                fun checkDirection(value: JsonElement, path: String) {
                    check(value.isJsonPrimitive && value.asJsonPrimitive.isString) { "$path must be a direction string" }
                    val name = value.asString.trim()
                    if (name in setOf("Default", "Up", "DeltaMovement", "Bomb", "Passenger", "ClientCamera") ||
                        name.startsWith("Turret:") || name.startsWith("Barrel:")) return
                    checkBone(value, path, allowBlank = true)
                }
                fun walk(value: JsonElement, path: String) {
                    if (value.isJsonArray) {
                        value.asJsonArray.forEachIndexed { index, child -> walk(child, "$path[$index]") }
                    } else if (value.isJsonObject) {
                        for ((key, child) in value.asJsonObject.entrySet()) {
                            val childPath = "$path.$key"
                            if (key == "ShootPos" && child.isJsonObject) {
                                val config = child.asJsonObject
                                check(!config.has("Transform")) { "$childPath must not define removed ShootPos.Transform" }
                                config.get("Positions")?.let { positions ->
                                    check(positions.isJsonArray) { "$childPath.Positions must be a bone-name string array" }
                                    positions.asJsonArray.forEachIndexed { index, point ->
                                        if (checkBone(point, "$childPath.Positions[$index]")) positionBones++
                                    }
                                }
                                config.get("ShootPositionForHud")?.let {
                                    if (checkBone(it, "$childPath.ShootPositionForHud", allowBlank = true)) hudBones++
                                }
                                config.get("Directions")?.let { directions ->
                                    check(directions.isJsonArray) { "$childPath.Directions must be a string array" }
                                    directions.asJsonArray.forEachIndexed { index, direction ->
                                        checkDirection(direction, "$childPath.Directions[$index]")
                                    }
                                }
                                config.get("ShootDirectionForHud")?.let { checkDirection(it, "$childPath.ShootDirectionForHud") }
                                check(!config.has("ViewPosition") && !config.has("ViewDirection")) {
                                    "ShootPos in ${file.name} must not define ViewPosition/ViewDirection"
                                }
                            }
                            walk(child, childPath)
                        }
                    }
                }
                walk(json(vehicleData.readText()), vehicleData.name)
                // SyncedBones entries must exist in the main model and must not be gameplay turret bones.
                val dataJson = json(vehicleData.readText())
                dataJson.getAsJsonObject("PartHealth")?.let { partHealth ->
                    check(!partHealth.has("Turret")) {
                        "PartHealth in ${file.name} must not define Turret; use per-turret MaxHealth"
                    }
                }
                // 第三人称相机位置必须在座位层级，不能留在载具顶层被所有乘客共享。
                check(!dataJson.has("ThirdPersonCameraPos")) {
                    "Vehicle ${file.name} must not define top-level ThirdPersonCameraPos; move it into each seat"
                }
                dataJson.get("Seats")?.let { seats ->
                    val seatObjects = when {
                        seats.isJsonObject -> listOf(seats.asJsonObject)
                        seats.isJsonArray -> seats.asJsonArray.map { it.asJsonObject }
                        else -> emptyList()
                    }
                    for ((index, seat) in seatObjects.withIndex()) {
                        val cameraPos = seat.getAsJsonArray("ThirdPersonCameraPos")
                        check(cameraPos != null && cameraPos.size() == 3) {
                            "Seat ${file.name}[$index] must define ThirdPersonCameraPos as [x, y, z]"
                        }
                        for (value in cameraPos) {
                            check(value.asFloat.isFinite()) {
                                "Seat ${file.name}[$index] has non-finite ThirdPersonCameraPos"
                            }
                        }
                        check(!seat.has("CameraBone")) {
                            "Seat ${file.name}[$index] must not define CameraBone; use CameraPos"
                        }
                        seat.get("CameraPos")?.takeIf { it.isJsonObject }?.asJsonObject?.let { camera ->
                            check(!camera.has("UseAircraftCamera") && !camera.has("AircraftCameraPos")) {
                                "Seat ${file.name}[$index] CameraPos must not define aircraft camera fields"
                            }
                            check(!camera.has("Transform") && !camera.has("UseFixedCameraPos")) {
                                "Seat ${file.name}[$index] CameraPos must not define legacy camera fields"
                            }
                            for (key in listOf(
                                "Position", "ZoomPosition", "ThirdPersonPosition", "Direction", "ZoomDirection", "ThirdPersonDirection"
                            )) {
                                val value = camera.get(key) ?: continue
                                check(value.isJsonPrimitive && value.asJsonPrimitive.isString) {
                                    "Seat ${file.name}[$index] CameraPos.$key must be a string"
                                }
                            }
                        }
                    }
                }
                // 炮塔几何全部从模型派生：不允许再出现手写坐标/安装角字段。
                dataJson.getAsJsonArray("Turrets")?.let { turrets ->
                    for (element in turrets) {
                        val turret = element.asJsonObject
                        val id = turret.get("Id")?.asString ?: "?"
                        for (legacyKey in listOf("Pivot", "BarrelPos", "MountPitch", "MountRoll")) {
                            check(!turret.has(legacyKey)) {
                                "Turret ${file.name}:$id must not define $legacyKey; geometry comes from the model"
                            }
                        }
                        // 省略 MaxHealth 时使用 TurretInfo 默认值 50；显式配置则必须为正。
                        val maxHealth = turret.get("MaxHealth")?.takeIf { it.isJsonPrimitive }?.asFloat
                        check(maxHealth == null || maxHealth > 0f) {
                            "Turret ${file.name}:$id MaxHealth must be positive when defined"
                        }
                        modelDerivedTurrets++
                        val yawBone = turret.get("YawBone")?.asString?.trim().orEmpty()
                        val pitchBone = turret.get("PitchBone")?.asString?.trim().orEmpty()
                        check(yawBone.isNotEmpty()) {
                            "Model-derived turret ${file.name}:$id needs YawBone"
                        }
                        val yawPivot = runtime.bindPivot(yawBone)
                        check(yawPivot != null && yawPivot.isFinite) {
                            "Model-derived turret ${file.name}:$id missing YawBone $yawBone in $modelPath"
                        }
                        check(runtime.bindRotation(yawBone)?.isFinite == true) {
                            "Model-derived turret ${file.name}:$id has non-finite bind rotation for $yawBone"
                        }
                        if (pitchBone.isNotEmpty()) {
                            val pitchPivot = runtime.bindPivot(pitchBone)
                            check(pitchPivot != null && pitchPivot.isFinite) {
                                "Model-derived turret ${file.name}:$id missing PitchBone $pitchBone in $modelPath"
                            }
                        }
                    }
                }
                if (file.name == "ztz_99a.json") {
                    // 验证数据坐标转换：数据坐标 = (-x, y, -z)，安装角 = -绑定欧拉角。
                    val yaw = runtime.bindPivot("turret")!!
                    check(abs(-yaw.x - 0.0) < 1e-4 && abs(yaw.y - 1.875) < 1e-4 && abs(-yaw.z - 0.25) < 1e-4) {
                        "ZTZ-99A turret bind pivot did not convert to data coordinates: $yaw"
                    }
                    val pitch = runtime.bindPivot("barrel")!!
                    check(
                        abs(-pitch.x) < 1e-4 &&
                            abs(pitch.y - yaw.y - 0.46875) < 1e-4 &&
                            abs(-pitch.z + yaw.z - 1.34875) < 1e-4
                    ) { "ZTZ-99A barrel bind pivot did not convert to data coordinates: $pitch" }
                    val rotation = runtime.bindRotation("turret")!!
                    check(abs(-Math.toDegrees(rotation.x) - 3.0) < 1e-4) {
                        "ZTZ-99A turret mount pitch did not derive to 3 degrees: $rotation"
                    }
                }
                val synced = dataJson.getAsJsonArray("SyncedBones")
                if (synced != null) {
                    val turretBones = HashSet<String>()
                    dataJson.getAsJsonArray("Turrets")?.forEach { element ->
                        val turret = element.asJsonObject
                        for (key in listOf("YawBone", "PitchBone")) {
                            turret.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
                                ?.asString?.trim()?.takeIf { it.isNotEmpty() }?.let { turretBones.add(it) }
                        }
                    }
                    synced.forEachIndexed { index, element ->
                        val name = element.asString.trim()
                        check(name.isNotEmpty()) { "Empty SyncedBones entry in ${file.name} at [$index]" }
                        check(runtime.anchor(name) != null) {
                            "Missing SyncedBones entry ${file.name}:$name in $modelPath"
                        }
                        check(name !in turretBones) {
                            "SyncedBones must not contain gameplay turret bone ${file.name}:$name"
                        }
                    }
                    syncedBoneEntries += synced.size()
                }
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
                // obb_body 的 cube 数量由 Blockbench 作者决定（可能多个、可带旋转），这里只检查每个
                // cube 都能解析成有限的有向盒，并验证 bind/posed 两套接口的 cube 数量一致。
                val bodyCubes = runtime.bindCubes("obb_body")
                check(!bodyCubes.isNullOrEmpty()) { "LAV-150 obb_body bind cubes missing" }
                for (cube in bodyCubes!!) {
                    check(cube.center.isFinite && cube.halfExtents.isFinite && cube.rotation.isFinite) {
                        "LAV-150 obb_body produced non-finite bind cube"
                    }
                    check(cube.halfExtents.x > 0.0 && cube.halfExtents.y > 0.0 && cube.halfExtents.z > 0.0) {
                        "LAV-150 obb_body produced a degenerate bind cube"
                    }
                }
                runtime.pose(0f)
                val posedBodyCubes = runtime.posedCubes("obb_body")
                check(posedBodyCubes != null && posedBodyCubes.size == bodyCubes.size) {
                    "LAV-150 obb_body posed cubes do not match bind cubes"
                }
                println("LAV-150 obb_body bindCubes: ${bodyCubes.size} oriented boxes")
                bodyCubes.forEachIndexed { index, cube ->
                    println("  [$index] center=${cube.center} halfExtents=${cube.halfExtents} rotation=${cube.rotation}")
                }
                // obb_body is a NEW hit-detection OBB appended to the end; the physical Collision
                // entry must stay hand-authored (that OBB type is being deprecated).
                val obb = json(File("src/main/resources/data/superbwarfare/sbw/vehicles/lav_150.json").readText())
                    .getAsJsonArray("OBB")
                val last = obb.last().asJsonObject
                check(last.get("Bone")?.asString == "obb_body") { "LAV-150 bone-driven OBB is not the last entry" }
                check(last.get("Part")?.asString == "Body") { "LAV-150 bone-driven OBB should be Part=Body" }
                val collision = obb.first().asJsonObject
                check(collision.get("Part")?.asString == "Collision")
                check(collision.get("Bone") == null) { "LAV-150 Collision OBB must stay hand-authored" }

                // Client bone sync (server-side application): a synced local rotation on a wheel bone
                // must rotate that wheel's child OBBs about the wheel pivot. SyncedBones is optional
                // data, so use the model's wheel bones directly rather than requiring lav_150 to
                // keep a data entry solely for this test.
                val lavData = json(File("src/main/resources/data/superbwarfare/sbw/vehicles/lav_150.json").readText())
                val syncedWheels = lavData.getAsJsonArray("SyncedBones")?.map { it.asString }
                    ?: listOf("wheelL0Turn", "wheelL1", "wheelR0Turn", "wheelR1")
                val wheelObbs = listOf("obb_wheel_lf", "obb_wheel_lb", "obb_wheel_rf", "obb_wheel_rb")
                runtime.pose(0f)
                val baseWheelCubes = wheelObbs.associateWith { runtime.posedCubes(it)?.singleOrNull() }
                val spinAngle = 0.5
                val c3 = Matrix3d().rotateY(Math.PI)
                val c3Inverse = Matrix3d(c3).invert()
                var followed = 0
                for (wheelBone in syncedWheels) {
                    runtime.pose(0f)
                    val baseAnchor = runtime.anchor(wheelBone) ?: continue
                    // Same payload the client sends for a wheel spinning about its local X axis.
                    runtime.setBoneLocalPose(
                        wheelBone,
                        SyncedBonePose(
                            name = wheelBone,
                            tx = 0.0, ty = 0.0, tz = 0.0,
                            qx = Math.sin(spinAngle / 2.0), qy = 0.0, qz = 0.0, qw = Math.cos(spinAngle / 2.0),
                            sx = 1.0, sy = 1.0, sz = 1.0
                        )
                    )
                    val newAnchor = runtime.anchor(wheelBone) ?: continue
                    // Model space delta of this bone (pivot frame) caused by the synced local pose.
                    val delta = Matrix4d(newAnchor).mul(baseAnchor.invert(Matrix4d()))
                    val deltaRotation = Matrix3d(delta)
                    for ((name, baseCube) in baseWheelCubes) {
                        if (baseCube == null) continue
                        val spunCube = runtime.posedCubes(name)?.singleOrNull() ?: continue
                        val moved = spunCube.center.distance(baseCube.center) > 1e-6 ||
                                !spunCube.rotation.equals(baseCube.rotation, 1e-6)
                        if (!moved) continue
                        val baseModelCenter = c3.transform(Vector3d(baseCube.center))
                        val expectedModelCenter = delta.transformPosition(baseModelCenter)
                        val expectedCenter = c3.transform(expectedModelCenter)
                        // OBB rotation = C * modelRotation * C^-1
                        val expectedRotation = Matrix3d(c3)
                            .mul(deltaRotation)
                            .mul(c3Inverse)
                            .mul(Matrix3d().rotation(baseCube.rotation))
                        cubeBox(expectedCenter, baseCube.halfExtents, expectedRotation, spunCube)
                        followed++
                    }
                }
                runtime.pose(0f)
                check(followed > 0) { "LAV-150 wheel OBB did not follow a synced wheel bone" }
                println("LAV-150 wheel OBB follows synced local rotation ($followed checks).")
            }
            models++
        }
        check(models > 0) { "No packaged vehicle models checked" }
        check(positionBones > 0) { "No migrated firing-position bones checked" }
        println("Configured bone references checked: $positionBones Positions, $hudBones ShootPositionForHud.")
        println("Packaged vehicle skeletons checked: $models ($animated animated, $bindOnly numeric-animation fallbacks).")
        println("Configured SyncedBones entries checked: $syncedBoneEntries.")
        println("Model-derived turret definitions checked: $modelDerivedTurrets.")

        // Bone-driven OBB entries must resolve their geometry on the vehicle's first non-LOD model.
        val vehicleData = File("src/main/resources/data/superbwarfare/sbw/vehicles")
        var boneObbEntries = 0
        var boneObbVehicles = 0
        for (dataFile in vehicleData.listFiles().orEmpty().filter { it.extension == "json" }.sortedBy { it.name }) {
            val obb = json(dataFile.readText()).get("OBB") ?: continue
            val entries = if (obb.isJsonArray) obb.asJsonArray.toList() else listOf(obb)
            val boneEntries = entries.mapNotNull { entry ->
                if (!entry.isJsonObject) return@mapNotNull null
                val bone = entry.asJsonObject.get("Bone") ?: return@mapNotNull null
                if (!bone.isJsonPrimitive || !bone.asJsonPrimitive.isString) return@mapNotNull null
                bone.asString.takeIf { it.isNotBlank() }
            }
            if (boneEntries.isEmpty()) continue
            boneObbVehicles++
            val manifestFile = File(assets, "superbwarfare/sbw/vehicles/${dataFile.name}")
            check(manifestFile.isFile) { "Bone-driven OBB ${dataFile.name} has no asset manifest" }
            val definitions = requireNotNull(json(manifestFile.readText()).get("Models")) {
                "Manifest ${dataFile.name} has no Models"
            }
            val modelEntries = if (definitions.isJsonArray) definitions.asJsonArray.toList() else listOf(definitions)
            val main = modelEntries.firstOrNull { (it.asJsonObject.get("LODDistance")?.asDouble ?: 0.0) <= 0.0 }
                ?.asJsonObject ?: error("Manifest ${dataFile.name} has no non-LOD model")
            val modelPath = main.get("Model")?.asString ?: error("Manifest ${dataFile.name} main model has no Model")
            val skeleton = VehicleSkeleton(resource(modelPath), null)
            for (bone in boneEntries) {
                check(skeleton.anchor(bone) != null) { "OBB bone '$bone' of ${dataFile.name} missing from $modelPath" }
                check(!skeleton.bindCubes(bone).isNullOrEmpty()) { "OBB bone '$bone' of ${dataFile.name} has no cubes in $modelPath" }
                boneObbEntries++
            }
        }
        if (boneObbEntries == 0) {
            println("WARNING: no bone-driven OBB entries found yet (vehicle data task not landed).")
        } else {
            println("Bone-driven OBB entries checked: $boneObbEntries across $boneObbVehicles vehicles.")
        }
    }
}
