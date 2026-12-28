package com.atsuishio.superbwarfare.resource.model

import com.atsuishio.superbwarfare.api.physics.VehiclePhysicsRegistry
import com.atsuishio.superbwarfare.entity.vehicle.model.VEHICLE_OBB_BONE_PATTERN_REGEX
import com.atsuishio.superbwarfare.physics.tracked.TrackedModelMarkers
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleDefinition
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleDefinitions
import com.atsuishio.superbwarfare.resource.model.VehicleModelReloadListener.PATTERNS
import com.github.mcmodderanchor.simplebedrockmodel.v1.common.animation.BedrockAnimation
import com.github.mcmodderanchor.simplebedrockmodel.v1.common.resource.pojo.BedrockModelPOJO
import com.github.mcmodderanchor.simplebedrockmodel.v2.common.model.baked.BakedBedrockModel
import com.github.mcmodderanchor.simplebedrockmodel.v2.common.model.baked.BakerOptions
import com.google.gson.JsonObject
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.packs.resources.ResourceManager
import net.minecraft.util.profiling.ProfilerFiller
import java.util.concurrent.CopyOnWriteArraySet
import java.util.regex.Pattern

object VehicleModelReloadListener : BasicModelReloadListener("vehicle") {
    private fun trackedDefinition(id: ResourceLocation): TrackedVehicleDefinition? =
        TrackedVehicleDefinitions.loadDefinition(id.toString())

    override fun prepareModelJson(id: ResourceLocation, location: ResourceLocation, source: JsonObject): JsonObject {
        val definition = trackedDefinition(id) ?: return source
        if (ResourceLocation.parse(definition.model) != location) return source
        return TrackedModelMarkers.prepareRenderModel(source, definition)
    }

    @JvmStatic
    val PATTERNS: MutableSet<String> = CopyOnWriteArraySet(listOf(
        "^w_.*",        // wheel bones: w_lb, w_rb, w_lr, w_rr
        "^root$",       // root bone
        "^move_.*",     // bones moved by scripts
        "^flare.*",     // flare bones
        "^laser.*",     // laser bones
        "^wheel[LR].*", // alternative wheel naming
        "^lead[LR]$",   // tracked drive sprockets
        "^follow[LR]$", // tracked idlers
        "^Point[LR]$",  // tracked belt envelope anchor markers (hidden)
        "^track.*",     // track bones
        "^shell.*",     // shell bones
        "^.*_dogTag_(?<w>\\d+)x(?<h>\\d+)$",
        "^dummy_.*",
        "^waterMask$",
        "^passengerWeaponStation$",
        "^base$",
        "^turret$",
        "^turret_.*",   // 标准炮塔 yaw/pitch 骨骼（AC-130H 等）
        "^barrel$",
        "^passengerWeaponStationYaw$",
        "^passengerWeaponStationPitch$",
        "^.*camera.*",
        "^mount_pos\\d*$",
        // obb_ 前缀仅用于数据（如命中判定 OBB 几何）：保留为独立运行时骨骼，再由 VehicleModelInstance
        // 强制隐藏；否则其 cube 会被静态合并进祖先骨骼的几何块而照常渲染。
        VEHICLE_OBB_BONE_PATTERN_REGEX,
    ))

    /** 供附属模组注册需要保留为独立可动骨骼的正则（避免烘焙时被静态合并）。 */
    @JvmStatic
    fun registerPreservedBonePattern(regex: String) {
        if (regex.isBlank()) return
        Pattern.compile(regex)
        PATTERNS.add(regex)
    }

    /**
     * [PATTERNS] plus the bone the simulation slides on firing, which must stay posable whether
     * or not any animation clip happens to reference it.
     */
    fun preservedBones(definition: TrackedVehicleDefinition?): Set<String> {
        val recoilBone = definition?.barrelRecoil?.recoilBone?.takeIf { it.isNotBlank() } ?: return PATTERNS
        return PATTERNS + "^${Regex.escape(recoilBone)}$"
    }

    // Keep physical pivots even when no animation clip names them. Otherwise the baker
    // folds the entire rigid section into its parent while gameplay retains the full tree.
    internal fun physicalBonePatterns(id: ResourceLocation?): Set<String> {
        val settings = id?.let { VehiclePhysicsRegistry.settingsFor(it.toString()) } ?: return emptySet()
        return buildSet {
            for (body in settings.bodies) add(Pattern.quote(body.bone))
            settings.staticTurret.recoil?.let { add(Pattern.quote(it.recoilBone)) }
        }
    }

    override fun apply(
        map: Map<ResourceLocation, BedrockModelPOJO>,
        resourceManager: ResourceManager,
        profiler: ProfilerFiller
    ) {
        this.models.clear()
        this.animations.clear()

        map.forEach { (location, pojo) ->
            // 从 model path 反查 id，再反查 animation path
            val id = this.idToModelPaths.entries.firstOrNull { it.value == location }?.key
            val animPath = id?.let { i -> this.animPathToIds.entries.firstOrNull { it.value == i }?.key }
            val anim = animPath?.let { this.animFiles[it] }
            val preserved = preservedBones(id?.let(::trackedDefinition)) + getAttachmentMarkerPatterns(pojo)
            val options = if (anim != null) {
                BakerOptions.ofAnimationFile(anim)
            } else {
                BakerOptions.defaults()
            }.withPreservedBoneRegexes(preserved + physicalBonePatterns(id))

            this.models[location] = BakedBedrockModel.bake(pojo, options)
        }
        this.animFiles.forEach { (location, file) ->
            val id = this.animPathToIds[location] ?: return@forEach
            val path = this.idToModelPaths[id] ?: return@forEach
            val model = this.models[path] ?: return@forEach
            this.animations[location] = BedrockAnimation.createAnimation(file, model)
        }
        this.animFiles.clear()
    }

    private fun getAttachmentMarkerPatterns(pojo: BedrockModelPOJO): Set<String> {
        val bones = pojo.geometryModelNew?.bones ?: pojo.geometryModelLegacy?.bones.orEmpty()
        val parents = bones.mapNotNull { it.parent }.toHashSet()
        return bones.asSequence()
            .filter { it.name !in parents && it.cubes.isNullOrEmpty() && it.polyMesh == null }
            .map { Pattern.quote(it.name) }
            .toSet()
    }
}
