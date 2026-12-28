package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelSide
import com.atsuishio.superbwarfare.resource.model.VehicleModelReloadListener
import com.github.mcmodderanchor.simplebedrockmodel.v1.common.resource.GsonUtil
import com.github.mcmodderanchor.simplebedrockmodel.v1.common.resource.pojo.BedrockModelPOJO
import com.github.mcmodderanchor.simplebedrockmodel.v2.common.model.baked.BakedBedrockModel
import com.github.mcmodderanchor.simplebedrockmodel.v2.common.model.baked.BakerOptions
import com.github.mcmodderanchor.simplebedrockmodel.v2.common.model.runtime.BakedModelInstance
import com.google.gson.JsonParser
import org.joml.Quaternionf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mozillaa.javascript.Context
import org.mozillaa.javascript.Function
import java.io.File

class SteeringWheelTest {
    private val assets = File(System.getProperty("sbw.projectDir", "."), "src/main/resources/assets/superbwarfare")

    private fun state(sign: Float) = VehiclePhysicsRenderState(wheels = listOf(
        WheelRenderState(1, WheelSide.LEFT, steeringAngle = .4f, steerable = true),
        WheelRenderState(0, WheelSide.RIGHT, steeringAngle = .15f * sign, steerable = true),
        WheelRenderState(0, WheelSide.LEFT, steeringAngle = .25f * sign, steerable = true),
    ))

    @Test
    fun readsOnlySolvedFrontSteering() {
        val frame = state(1f)
        assertEquals(.2f, frame.frontSteeringAngle(), 1e-6f)
        assertEquals(.15f, frame.copy(wheels = frame.wheels.take(2)).frontSteeringAngle())
        assertEquals(0f, frame.copy(wheels = frame.wheels.map { it.copy(steerable = false) }).frontSteeringAngle())
        assertEquals(0f, VehiclePhysicsRenderState().frontSteeringAngle())
    }

    @Test
    fun truck() = checkScript("truck", true)

    @Test
    fun pickup() = checkScript("sodayo_pick_up", false)

    @Test
    fun hmg() = checkScript("sodayo_pick_up_hmg", false)

    @Test
    fun rocket() = checkScript("sodayo_pick_up_rocket", false)

    @Test
    fun tow() = checkScript("sodayo_pick_up_tow", false)

    private fun checkScript(id: String, truck: Boolean) {
        val data = JsonParser.parseString(assets.resolve("sbw/vehicles/$id.json").readText()).asJsonObject
        val path = data["Models"].asJsonArray.first().asJsonObject["Model"].asString.substringAfter(':')
        val pojo = GsonUtil.CLIENT_GSON.fromJson(assets.resolve(path).readText(), BedrockModelPOJO::class.java)
        val options = BakerOptions.defaults().withPreservedBoneRegexes(VehicleModelReloadListener.PATTERNS)
        val instance = BakedModelInstance(BakedBedrockModel.bake(pojo, options))
        val control = requireNotNull(instance.getBone("move_control"))
        val script = assets.resolve(data["Script"].asString.substringAfter(':')).readText()
        Context.enter().use { cx ->
            val scope = cx.initStandardObjects()
            scope.put("start", scope, Context.javaToJS(state(-1f), scope))
            scope.put("end", scope, Context.javaToJS(state(1f), scope))
            cx.evaluateString(scope, """
                var VehicleRender = {
                    getHorizontalSpeed: function() { return 1; },
                    getLoadedAmmo: function() { return null; },
                    isTurretControllerInFirstPerson: function() { return false; }
                };
                var vehicle = {
                    rudderRot: 0, rudderRotO: 0,
                    getAcceleration: function() { return 0; },
                    getFrontSteeringAngle: function(t) { return start.interpolate(end, t).frontSteeringAngle(); }
                };
            """, "fixture", 1, null)
            cx.evaluateString(scope, script, id, 1, null)
            val transform = scope.get("transformCustomModelPart", scope) as Function
            for (partial in listOf(0f, .25f, .5f, 1f, 1f, .5f)) {
                transform.call(cx, scope, scope, arrayOf(scope.get("vehicle", scope), instance, null, 0f, partial, null))
                val angle = .4f * partial - .2f
                val expected = if (truck) Quaternionf().rotationY(12 * angle) else Quaternionf().rotationZ(8 * angle)
                assertTrue(expected.equals(control.rotation, 1e-5f), "$id at $partial: ${control.rotation}")
            }
        }
    }
}
