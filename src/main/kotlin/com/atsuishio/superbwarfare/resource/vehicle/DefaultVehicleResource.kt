package com.atsuishio.superbwarfare.resource.vehicle

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.data.IDBasedData
import com.atsuishio.superbwarfare.data.SingleOrList
import com.atsuishio.superbwarfare.resource.ModelResource
import com.atsuishio.superbwarfare.resource.SponsorInfo
import com.atsuishio.superbwarfare.script.ScriptMath
import com.atsuishio.superbwarfare.script.VehicleRenderProxy
import com.atsuishio.superbwarfare.script.VehicleScriptManager
import com.atsuishio.superbwarfare.serialization.kserializer.SerializedResourceLocation
import com.atsuishio.superbwarfare.tools.mc
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import org.apache.logging.log4j.Marker
import org.apache.logging.log4j.MarkerManager
import org.mozillaa.javascript.Context
import org.mozillaa.javascript.NativeJavaClass
import org.mozillaa.javascript.ScriptableObject

@Serializable
class DefaultVehicleResource : IDBasedData<DefaultVehicleResource> {
    init {
        require(lights.size <= 32) { "At most 32 vehicle lights are supported" }
        require(lights.distinctBy { it.id }.size == lights.size) { "Duplicate vehicle light Id" }
    }

    @Transient
    @kotlin.jvm.Transient
    private var id = ""

    override fun getId(): String {
        return this.id
    }

    override fun setId(id: String) {
        this.id = id
    }

    @Deprecated("Use models instead", ReplaceWith("getModels()"))
    @SerialName("Model")
    private val model: ModelResource? = null

    @Deprecated("Use models instead", ReplaceWith("getModels()"))
    fun getModel() = this.model ?: ModelResource()

    @Deprecated("Use models instead", ReplaceWith("getModels()"))
    @SerialName("LODDistance")
    var lodDistance: SingleOrList<Double> = SingleOrList(48.0, 96.0)

    @JvmField
    @SerialName("Animation")
    val animation: SerializedResourceLocation? = null

    @SerialName("Models")
    private val models: SingleOrList<VehicleModelPojo> = SingleOrList()

    @JvmField
    @SerialName("RenderMounts")
    val renderMounts: Boolean = true

    @JvmField
    @SerialName("RenderMountsInFirstPerson")
    val renderMountsInFirstPerson: Boolean = false

    @SerialName("Lights")
    private val lightDefinitions: SingleOrList<VehicleLight> = SingleOrList()

    val lights: List<VehicleLight> get() = lightDefinitions.list

    @Transient
    private var scriptAttempted = false

    @SerialName("Script")
    private val script: SerializedResourceLocation? = null

    @JvmField
    @SerialName("Sponsor")
    val sponsor: SponsorInfo? = null

    @Transient
    @kotlin.jvm.Transient
    private var scriptCache: VehicleScriptManager.ScriptFunction? = null

    fun getModels(): List<VehicleModelPojo> {
        val list = models.list
        list.sortBy { it.distance }
        return list
    }

    fun getScript(): VehicleScriptManager.ScriptFunction? {
        if (this.scriptCache != null) return this.scriptCache!!
        if (this.script == null || scriptAttempted) return null
        scriptAttempted = true
        return try {
            val resource = mc.resourceManager.getResource(script)
            if (resource.isEmpty) return null

            val source = resource.get().openAsReader().use { it.readText().trim() }
            Context.enter().use { cx ->
                if (!cx.stringIsCompilableUnit(source)) {
                    Mod.LOGGER.error(MARKER, "Failed to compile script: $source")
                    return null
                }

                val script = cx.compileString(source, script.toString(), 1, null)

                val scope = cx.newObject(VehicleScriptManager.SHARED_SCOPE)
                scope.parentScope = VehicleScriptManager.SHARED_SCOPE

                ScriptableObject.putProperty(scope, "JsMath", ScriptMath)
                ScriptableObject.putProperty(scope, "VehicleRender", VehicleRenderProxy)
                ScriptableObject.putProperty(
                    scope,
                    "Quaterniond",
                    NativeJavaClass(scope, org.joml.Quaterniond::class.java)
                )
                ScriptableObject.putProperty(
                    scope,
                    "Quaternionf",
                    NativeJavaClass(scope, org.joml.Quaternionf::class.java)
                )

                script.exec(cx, scope, scope)

                val func = VehicleScriptManager.ScriptFunction(script, scope)
                scriptCache = func
                func
            }
        } catch (e: Exception) {
            Mod.LOGGER.error(MARKER, "Failed to load script: $script", e)
            null
        }
    }

    companion object {
        private val MARKER: Marker = MarkerManager.getMarker("VehicleResource")
    }
}
