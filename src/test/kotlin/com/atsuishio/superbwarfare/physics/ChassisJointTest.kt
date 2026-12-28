package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.entity.vehicle.model.VehicleSkeleton
import com.google.gson.JsonParser
import com.atsuishio.superbwarfare.client.particle.ClientGroundDust
import com.atsuishio.superbwarfare.resource.model.VehicleModelReloadListener
import com.github.mcmodderanchor.simplebedrockmodel.v1.common.resource.GsonUtil
import com.github.mcmodderanchor.simplebedrockmodel.v1.common.resource.pojo.BedrockModelPOJO
import com.github.mcmodderanchor.simplebedrockmodel.v2.common.model.baked.BakedBedrockModel
import com.github.mcmodderanchor.simplebedrockmodel.v2.common.model.baked.BakerOptions
import com.github.mcmodderanchor.simplebedrockmodel.v2.common.model.runtime.BakedModelInstance
import net.minecraft.resources.ResourceLocation
import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineType
import com.atsuishio.superbwarfare.data.vehicle.subdata.OBBInfo
import com.atsuishio.superbwarfare.network.decodeFrom
import com.atsuishio.superbwarfare.network.encodeTo
import com.atsuishio.superbwarfare.network.message.receive.VehiclePhysicsStateMessage
import io.netty.buffer.Unpooled
import net.minecraft.network.FriendlyByteBuf
import kotlinx.serialization.json.Json
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4d
import org.joml.Quaternionf
import org.joml.Vector3d
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.mozillaa.javascript.Context
import java.io.File

class ChassisJointTest {
    @Test
    fun chassisPacketRoundTrip() {
        val cab = ChassisRotation.from(Quaternionf().rotateY(.4f).rotateZ(-.1f))
        val packet = VehiclePhysicsStateMessage(12, 3, 4, List(13) { 0.0 }, true, chassis = mapOf("cab" to cab))
        val buffer = FriendlyByteBuf(Unpooled.buffer())
        try {
            encodeTo(buffer, packet)
            val result = decodeFrom<VehiclePhysicsStateMessage>(buffer)
            assertTrue(result.isWellFormed())
            assertEquals(packet.chassis, result.chassis)
            assertEquals(0, buffer.readableBytes())
            assertFalse(result.copy(chassis = mapOf("cab" to cab.copy(w = Float.NaN))).isWellFormed())
        } finally {
            buffer.release()
        }
    }

    @Test
    fun treeOrderAndInvalidConfigurations() {
        assertTrue(VehiclePhysicsSettings().orderedJoints().isEmpty())
        val a = ChassisJoint("a", "Hull", "cab")
        val b = ChassisJoint("b", "cab", "trailer")
        val settings = VehiclePhysicsSettings(
            bodies = listOf("Hull", "cab", "trailer").map { ChassisBody(it, it) },
            joints = listOf(b, a),
        )
        assertEquals(listOf(a, b), settings.orderedJoints())
        for (invalid in listOf(a.copy(parent = "trailer"), a.copy(child = "trailer"),
            a.copy(id = "b"), a.copy(roll = ChassisAxis("Passive", listOf(15f, -15f))))) {
            assertThrows(IllegalArgumentException::class.java) {
                settings.copy(joints = listOf(b, invalid)).orderedJoints()
            }
        }
    }

    @Test
    fun savedAndInterpolatedRotationsKeepBothAnchorsCoincident() {
        val p = Vector3d(0.0, 1.47, 3.72)
        val root = SectionFrame(Vec3(30000.0, 64.0, -4000.0), Quaternionf().rotateYXZ(.3f, .1f, .2f))
        val q = ChassisRotation.from(Quaternionf().rotateYXZ(.55f, .08f, -.2f))
        val previous = VehiclePhysicsRenderState(chassis = mapOf("cab" to ChassisRotation.from(Quaternionf())))
        val next = previous.copy(chassis = mapOf("cab" to q))
        for (step in 0..10) {
            val relative = previous.interpolate(next, step / 10f).chassis.getValue("cab")
            assertTrue(relative.finite())
            fun world(frame: SectionFrame) = Matrix4d().translation(frame.position.x, frame.position.y, frame.position.z)
                .rotate(frame.rotation).transformPosition(Vector3d(p))
            assertEquals(0.0, world(root).distance(world(root.child(p, relative))), 2e-6)
        }
        assertFalse(ChassisRotation(0f, 0f, 0f, 0f).finite())
    }

    @Test
    fun fh77WheelsAttachToCorrectBodiesAndSupportFullSprungMass() {
        val root = File(System.getProperty("sbw.projectDir", "."), "src/main/resources")
        fun read(path: String) = JsonParser.parseString(root.resolve(path).readText()).asJsonObject
        val data = read("data/superbwarfare/sbw/vehicles/fh_77bw.json")
        val model = VehicleSkeleton(read("assets/superbwarfare/models/bedrock/vehicle/fh_77bw.geo.json"), null)
        val settings = Json.decodeFromString(VehiclePhysicsSettings.serializer(), data["Physics"].toString())
        val entries = data.getAsJsonArray("OBB").map { Json.decodeFromString(OBBInfo.serializer(), it.toString()) }
        val layout = GroundVehicleLayouts.resolve(EngineType.WHEEL, Vec3.ZERO, entries,
            com = settings.centerOfMassOffset, boneCubes = model::bindCubes).layout!!
        fun boxes(id: String) = entries.filter { it.massBody == id }.flatMap { entry ->
            model.bindCubes(entry.bone!!)!!.filter { minOf(it.halfExtents.x, it.halfExtents.y, it.halfExtents.z) > .001 }
                .map { NativeHullBox(it.center, it.halfExtents, it.rotation) }.withMassKg(entry.mass * 1000)
        }
        val cab = NativeHullPlan.fromBindBoxes(boxes("Body:cab"), settings.hullOffset())!!
        val anchor = model.bindPivot("head_yaw")!!.mul(-1.0, 1.0, -1.0)
        val section = ChassisSection(settings.orderedJoints().single(), anchor, cab)
        val plan = NativeWheeledPlan.build(
            profile = WheeledPhysicsProfile("superbwarfare:fh_77bw", 28000f),
            hullBoxes = boxes("Hull"), wheelStations = layout.stations, referenceRoot = settings.hullOffset(),
            wheelMasses = layout.stations.map { (entries[it.sourceIndex].mass * 1000).toFloat() },
            settings = settings, sections = listOf(section),
            wheelOwner = { index ->
                if (model.isDescendantOf(entries[index].bone!!, listOf("head_yaw"))) "cab" else "Hull"
            },
            additionalMassPoints = listOf(Vector3d(0.0, 2.0, -6.38) to 1560f, Vector3d(0.0, 4.0, 6.0) to 390f),
        )!!
        assertEquals(28000f, plan.totalMassKg + 1950f, .01f)
        assertEquals(6, plan.wheels.size)
        assertEquals(2, plan.wheels.count { it.chassisId == "cab" })
        assertTrue(plan.wheels.all { (it.index == 0) == (it.chassisId == "cab") && it.steerable == (it.index == 0) })
        assertTrue(plan.wheels.filter { it.steerable }.all { it.wheelSteeringRatio == .35 })
        assertEquals(25920.0 * settings.gravity, plan.wheels.sumOf { it.staticLoadN }, 1.0)
        for (yaw in listOf(-.6f, 0f, .6f)) {
            val q = ChassisRotation.from(Quaternionf().rotateY(yaw).rotateZ(.18f))
            val rotations = mapOf("cab" to q)
            val world = Matrix4d().translation(100.0, 65.0, -10.0).rotateY(.8)
            for (wheel in plan.wheels) {
                val p = wheel.hubLocal
                val front = wheel.index == 0
                if (front) assertEquals(yaw * .35, wheel.localSteering(0.0, rotations), 1e-6)
                val frame = settings.chassisTransform(Matrix4d(world), wheel.chassisId, rotations) {
                    val pivot = model.bindPivot(it)!!
                    Vec3(-pivot.x, pivot.y, -pivot.z)
                }
                val emitter = ClientGroundDust.WheelAnchor(p.x, p.y, p.z, wheel.radiusM.toDouble(), wheel.chassisId)
                for (travel in listOf(-.15f, .12f)) {
                    val actual = emitter.contact(frame, travel)
                    val expected = Vector3d(p).add(0.0, travel.toDouble() - wheel.radiusM - .06, 0.0)
                    if (front) org.joml.Quaterniond(q.quaternion()).transform(expected.sub(anchor)).add(anchor)
                    world.transformPosition(expected)
                    assertEquals(0.0, expected.distance(actual.x, actual.y, actual.z), 1e-5, wheel.name)
                }
            }
        }
    }

    @Test
    fun fh77SteeringWheelUsesInterpolatedCabYawEvenWithZeroRudder() {
        val assets = File(System.getProperty("sbw.projectDir", "."), "src/main/resources/assets/superbwarfare")
        val source = assets.resolve("models/bedrock/vehicle/fh_77bw.geo.json").readText()
        val pojo = GsonUtil.CLIENT_GSON.fromJson(source, BedrockModelPOJO::class.java)
        val options = BakerOptions.defaults().withPreservedBoneRegexes(VehicleModelReloadListener.PATTERNS)
        val instance = BakedModelInstance(BakedBedrockModel.bake(pojo, options))
        val wheel = requireNotNull(instance.getBone("move_control"))
        val script = assets.resolve("scripts/vehicles/fh_77bw.js").readText()
        Context.enter().use { cx ->
            val scope = cx.initStandardObjects()
            cx.evaluateString(scope, """
                var JsMath = {clamp: function(x) { return x; }};
                var vehicle = {
                    rudderRotO: 0, rudderRot: 0, lockTurret: false,
                    getTurretPitch: function() { return 0; },
                    getCabYaw: function(t) { return t * 0.4 - 0.2; }
                };
            """, "fixture", 1, null)
            cx.evaluateString(scope, script, "fh_77bw.js", 1, null)
            val transform = scope.get("transformCustomModelPart", scope) as org.mozillaa.javascript.Function
            for (partial in listOf(0f, .5f, 1f, 1f, .5f)) {
                transform.call(cx, scope, scope, arrayOf(scope.get("vehicle", scope), instance, null, 0f, partial, null))
                val expected = Quaternionf().rotationY(12f * (partial * .4f - .2f))
                assertTrue(expected.equals(wheel.rotation, 1e-5f), wheel.rotation.toString())
            }
        }
    }

    @Test
    fun bakedCabAndCollisionShareTheSamePivot() {
        val source = File(System.getProperty("sbw.projectDir", "."), "src/main/resources/assets/superbwarfare/models/bedrock/vehicle/fh_77bw.geo.json").readText()
        val skeleton = VehicleSkeleton(JsonParser.parseString(source).asJsonObject, null)
        val pojo = GsonUtil.CLIENT_GSON.fromJson(source, BedrockModelPOJO::class.java)
        val id = ResourceLocation.fromNamespaceAndPath("superbwarfare", "fh_77bw")
        val patterns = VehicleModelReloadListener.PATTERNS + VehicleModelReloadListener.physicalBonePatterns(id)
        val instance = BakedModelInstance(BakedBedrockModel.bake(pojo, BakerOptions.defaults().withPreservedBoneRegexes(patterns)))
        val head = requireNotNull(instance.getBone("head_yaw"))
        for (angle in listOf(-.6f, .3f, .6f)) {
            val q = ChassisRotation.from(Quaternionf().rotateY(angle).rotateZ(.16f))
            head.rotation.set(head.definition().bindRotation()).mul(q.modelRotation())
            skeleton.pose(0f)
            skeleton.setChassisRotation("head_yaw", q.modelRotation())
            for (side in listOf("L", "R")) {
                val name = "wheel" + side + "0Turn"
                val wheel = requireNotNull(instance.getBone(name))
                val axle = requireNotNull(instance.getBone("obb_" + name))
                val def = axle.definition()
                fun center() = axle.getGlobalTransform(instance).transformPosition(
                    org.joml.Vector3f(def.pivotX(), def.pivotY(), def.pivotZ()))
                wheel.y = wheel.definition().bindY() + 1.6f
                wheel.rotation.identity()
                val before = center()
                val steer = angle * .35f
                wheel.rotation.rotationY(steer).rotateX(-1.2f)
                skeleton.poseWheel(name, steer, .1f)
                val after = center()
                assertEquals(0f, before.distance(after), 1e-5f, name)
                val box = skeleton.posedCubesReadOnly("obb_" + name)!!.single()
                assertEquals(0.0, box.center.distance(-after.x.toDouble(), after.y.toDouble(), -after.z.toDouble()), 1e-5)
            }
            for (name in listOf("obb_head", "obb_engine", "obb_wheelL0Turn", "obb_hmg", "obb_body")) {
                val bone = requireNotNull(instance.getBone(name))
                val def = bone.definition()
                val visual = bone.getGlobalTransform(instance).transformPosition(
                    org.joml.Vector3f(def.pivotX(), def.pivotY(), def.pivotZ()))
                val hitbox = skeleton.anchor(name)!!.getTranslation(Vector3d())
                assertEquals(0.0, hitbox.distance(Vector3d(visual)), 1e-5, name)
            }
        }
    }

    @Test
    fun fh77CabCollisionMatchesSolvedRotationWhileRearStaysFixed() {
        val root = File(System.getProperty("sbw.projectDir", "."), "src/main/resources")
        fun read(path: String) = JsonParser.parseString(root.resolve(path).readText()).asJsonObject
        val data = read("data/superbwarfare/sbw/vehicles/fh_77bw.json")
        val settings = Json.decodeFromString(VehiclePhysicsSettings.serializer(), data["Physics"].toString())
        val joint = settings.orderedJoints().single()
        assertEquals("Steering", joint.yaw.mode)
        val model = VehicleSkeleton(read("assets/superbwarfare/models/bedrock/vehicle/fh_77bw.geo.json"), null)
        val bone = settings.bodies.single { it.id == joint.child }.bone
        val pivot = model.bindPivot(bone)!!.mul(-1.0, 1.0, -1.0)
        val entries = data.getAsJsonArray("OBB").map { it.asJsonObject }
        assertEquals(28.0, entries.sumOf { it["Mass"].asDouble }, 1e-6)
        assertEquals(2, entries.count { it["Part"]?.asString?.startsWith("Wheel") == true &&
            model.isDescendantOf(it["Bone"].asString, listOf(bone)) })
        for (turret in data.getAsJsonArray("Turrets").map { it.asJsonObject }) {
            assertEquals(turret["Body"].asString == "cab", model.isDescendantOf(turret["YawBone"].asString, listOf(bone)))
        }
        val q = ChassisRotation.from(Quaternionf().rotateY(.45f).rotateZ(.18f))
        model.pose(0f)
        model.setChassisRotation(bone, q.modelRotation())
        for (name in listOf("obb_head", "obb_engine", "obb_hmg", "obb_wheelL0Turn", "obb_body", "obb_turret")) {
            val expected = Vector3d(model.bindCubes(name)!!.first().center)
            if (name != "obb_body" && name != "obb_turret") Matrix4d().around(pivot, q).transformPosition(expected)
            val actual = model.posedCubesReadOnly(name)!!.first().center
            assertEquals(0.0, expected.distance(actual), 1e-5, name)
        }
    }
}
