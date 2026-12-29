package com.atsuishio.superbwarfare.script

import com.atsuishio.superbwarfare.Mod
import com.github.mcmodderanchor.simplebedrockmodel.v2.common.model.runtime.BakedModelInstance
import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.renderer.MultiBufferSource
import org.mozillaa.javascript.Context
import org.mozillaa.javascript.Script
import org.mozillaa.javascript.Scriptable
import org.mozillaa.javascript.ScriptableObject

typealias JSFunction = org.mozillaa.javascript.Function

object VehicleScriptManager {
    val SHARED_SCOPE: ScriptableObject = Context.enter().use { it.initStandardObjects() }

    class ScriptFunction(val script: Script, val scope: Scriptable) {
        val lightCallback = scope.get("updateVehicleLights", scope) as? JSFunction
        private var lightFailures = 0
        private var warned = false

        fun hasLightCallback(): Boolean = lightCallback != null && lightFailures < 3

        fun recordLightResult(resource: String, failure: Exception?) {
            if (failure == null) {
                lightFailures = 0
                return
            }
            lightFailures++
            if (!warned) {
                warned = true
                Mod.LOGGER.warn("Vehicle light script failed for $resource", failure)
            }
        }
    }

    @JvmStatic
    fun invokeLights(
        script: ScriptFunction, resource: String, state: Map<String, Any>, defaults: Map<String, Boolean>
    ): Map<String, Boolean> {
        if (!script.hasLightCallback()) return emptyMap()
        val scope = script.scope
        return try {
            Context.enter().use { cx ->
                fun snapshot(values: Map<String, Any>): Scriptable {
                    val obj = cx.newObject(scope)
                    for ((key, value) in values) obj.put(key, obj, value)
                    return obj
                }
                val result = script.lightCallback!!.call(cx, scope, scope, arrayOf(snapshot(state), snapshot(defaults)))
                val overrides = mutableMapOf<String, Boolean>()
                if (result is Scriptable && result.className == "Object") {
                    for (id in defaults.keys) {
                        val value = result.get(id, result)
                        if (value is Boolean) overrides[id] = value
                    }
                }
                script.recordLightResult(resource, null)
                overrides
            }
        } catch (e: Exception) {
            script.recordLightResult(resource, e)
            emptyMap()
        }
    }

    fun invokeTransform(
        scriptFunc: ScriptFunction,
        vehicle: Any,
        model: BakedModelInstance,
        poseStack: PoseStack,
        entityYaw: Float,
        partialTicks: Float,
        renderer: Any
    ) {
        invoke(scriptFunc, "transformCustomModelPart") {
            arrayOf(vehicle, model, poseStack, entityYaw, partialTicks, renderer)
        }
    }

    fun invokeRender(
        scriptFunc: ScriptFunction,
        vehicle: Any,
        model: BakedModelInstance,
        poseStack: PoseStack,
        entityYaw: Float,
        partialTicks: Float,
        buffer: MultiBufferSource,
        packedLight: Int,
        renderer: Any
    ) {
        invoke(scriptFunc, "renderCustomPart") {
            arrayOf(vehicle, model, poseStack, entityYaw, partialTicks, buffer, packedLight, renderer)
        }
    }

    private inline fun invoke(scriptFunc: ScriptFunction, name: String, args: () -> Array<Any>) {
        val scope = scriptFunc.scope

        val func = scope.get(name, scope)
        if (func is JSFunction) {
            Context.enter().use { cx ->
                func.call(cx, scope, scope, args())
            }
        }
    }
}
