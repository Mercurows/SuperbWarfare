package com.atsuishio.superbwarfare.entity.vehicle.model

import com.github.mcmodderanchor.simplebedrockmodel.v1.common.BoneIndexProvider
import com.github.mcmodderanchor.simplebedrockmodel.v1.common.animation.BedrockAnimation
import com.github.mcmodderanchor.simplebedrockmodel.v1.common.resource.pojo.AnimationKeyframes
import com.github.mcmodderanchor.simplebedrockmodel.v1.common.resource.pojo.BedrockAnimationPOJO
import com.github.mcmodderanchor.simplebedrockmodel.v1.common.resource.serialize.AnimationKeyframesSerializer
import com.github.mcmodderanchor.simplebedrockmodel.v1.common.resource.serialize.Vector3fSerializer
import com.google.gson.ExclusionStrategy
import com.google.gson.FieldAttributes
import com.google.gson.GsonBuilder
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import org.joml.Matrix4d
import org.joml.Vector3d
import org.joml.Vector3f

/**
 * Headless Bedrock skeleton: no cubes, render state, Minecraft client or global resource loaders.
 * Mutable per-entity pose; geometry/animation JSON is copied into independent runtime data.
 * Bedrock pivots are absolute model coordinates. [anchor] includes the pivot AND its orientation.
 */
class VehicleSkeleton(geometry: JsonObject, animation: JsonObject?) {
    private class Bone(val name: String, val parentName: String?, val pivot: Vector3d, val bind: Vector3d) {
        var parent = -1
        val rotation = Vector3d()
        val translation = Vector3d()
        val scale = Vector3d(1.0)
    }

    private data class Clip(val animation: BedrockAnimation, val duration: Float)

    private val bones: List<Bone>
    private val indices: Map<String, Int>
    private val order = ArrayList<Int>()
    private val clips = linkedMapOf<String, Clip>()
    private val idles = linkedMapOf<String, Clip>()

    init {
        val definition = when {
            geometry.has("minecraft:geometry") -> geometry.getAsJsonArray("minecraft:geometry").first().asJsonObject
            else -> geometry.entrySet().firstOrNull { it.key.startsWith("geometry.") }?.value?.asJsonObject
                ?: throw IllegalArgumentException("Missing Bedrock minecraft:geometry[0] or legacy geometry.*")
        }
        bones = requireNotNull(definition.getAsJsonArray("bones")) { "Missing geometry bones" }.map { element ->
            val bone = element.asJsonObject
            val name = requireNotNull(bone.get("name")) { "Bone missing name" }.asString
            require(name.isNotBlank()) { "Empty bone name" }
            val pivot = vector(bone.get("pivot"))
            pivot.mul(-1.0, 1.0, 1.0).div(16.0)
            val bind = vector(bone.get("rotation")).mul(-1.0, -1.0, 1.0).mul(Math.PI / 180.0)
            Bone(name, bone.get("parent")?.asString, pivot, bind)
        }
        indices = bones.mapIndexed { index, bone -> bone.name to index }.toMap()
        require(indices.size == bones.size) { "Duplicate bone names" }
        for (bone in bones) {
            bone.parent = bone.parentName?.let { parent ->
                indices[parent] ?: throw IllegalArgumentException("Missing parent '$parent' of '${bone.name}'")
            } ?: -1
        }
        // Validate and topologically sort without depending on JSON parent ordering or recursion depth.
        val state = IntArray(bones.size)
        for (start in bones.indices) {
            val path = ArrayList<Int>()
            var current = start
            while (current >= 0 && state[current] == 0) {
                state[current] = 1
                path.add(current)
                current = bones[current].parent
            }
            require(current < 0 || state[current] != 1) { "Cyclic bone hierarchy at '${bones[current].name}'" }
            for (index in path.asReversed()) {
                state[index] = 2
                order.add(index)
            }
        }
        if (animation != null) {
            // A minimal independent Gson avoids geometry/effect adapters and shared client loader state.
            val gson = GsonBuilder()
                // Exclude effect fields at adapter construction too: Gson otherwise reflects into
                // ResourceLocation/particle/timeline classes even when their JSON fields are absent.
                .setExclusionStrategies(object : ExclusionStrategy {
                    override fun shouldSkipClass(clazz: Class<*>) = false
                    override fun shouldSkipField(field: FieldAttributes) =
                        field.declaringClass == BedrockAnimationPOJO::class.java &&
                            field.name !in setOf("bones", "animationLength", "loop")
                })
                .registerTypeAdapter(AnimationKeyframes::class.java, AnimationKeyframesSerializer())
                .registerTypeAdapter(Vector3f::class.java, Vector3fSerializer())
                .create()
            val provider = BoneIndexProvider { indices[it] ?: -1 }
            for ((name, value) in animation.getAsJsonObject("animations")?.entrySet().orEmpty()) {
                val source = value.asJsonObject
                // Only numerical bone channels are used. Effects/timelines are deliberately not deserialized.
                val numeric = JsonObject()
                source.get("animation_length")?.let { numeric.add("animation_length", it) }
                source.get("bones")?.let { channels ->
                    validateChannels(channels.asJsonObject, name)
                    numeric.add("bones", channels)
                }
                val pojo = gson.fromJson(numeric, BedrockAnimationPOJO::class.java)
                val evaluated = BedrockAnimation.createAnimation(name, pojo, provider)
                val duration = if (source.has("animation_length")) evaluated.specifiedEndTimeS else evaluated.endTimeS
                require(duration.isFinite() && duration >= 0f) { "Invalid animation length for '$name'" }
                val clip = Clip(evaluated, duration)
                clips[name] = clip
                val match = IDLE.matchEntire(name)
                if (match != null) {
                    val key = match.groupValues[1] + match.groupValues[2].let { if (it.isEmpty()) "" else "#$it" }
                    idles[key] = clip
                }
            }
        }
        pose(0f)
    }

    /** Reset bind pose and procedural rotations, then evaluate looping idles / active one-shot fires. */
    fun pose(ageSeconds: Float, fireTimes: Map<String, Float> = emptyMap()) {
        require(ageSeconds.isFinite()) { "Non-finite pose age" }
        for (bone in bones) {
            bone.rotation.set(bone.bind)
            bone.translation.zero()
            bone.scale.set(1.0)
        }
        for (key in idles.keys + fireTimes.keys) {
            val firedAt = fireTimes[key]
            require(firedAt == null || firedAt.isFinite()) { "Non-finite fire time for '$key'" }
            val fireName = "animation.${key.substringBeforeLast('#')}.fire" +
                if ('#' in key) ".${key.substringAfterLast('#')}" else ""
            val fire = clips[fireName]
            val elapsed = firedAt?.let { ageSeconds - it }
            val active = fire != null && elapsed != null && elapsed >= 0f && elapsed < fire.duration
            val clip = (if (active) fire else idles[key]) ?: continue
            val time = if (active) elapsed!! else if (clip.duration > 0f) {
                ageSeconds.coerceAtLeast(0f) % clip.duration
            } else 0f
            for (transform in clip.animation.evaluate(time).boneTransforms) {
                val bone = bones[transform.boneIndex()]
                val translation = transform.translation()
                val rotation = transform.rotation().asEulerAngle()
                val scale = transform.scale()
                // Same semantics as MAE EulerAdditiveBlender: add translations/Euler angles, multiply scale.
                bone.translation.add(translation.x() / 16.0, translation.y() / 16.0, translation.z() / 16.0)
                bone.rotation.add(rotation.x().toDouble(), rotation.y().toDouble(), rotation.z().toDouble())
                bone.scale.mul(scale.x().toDouble(), scale.y().toDouble(), scale.z().toDouble())
            }
        }
    }

    /** Replace local rotation with model-space yaw, matching the vehicle renderer; null/unknown names are harmless. */
    fun rotateYaw(name: String?, radians: Float) {
        require(radians.isFinite()) { "Non-finite yaw" }
        indices[name]?.let { bones[it].rotation.set(0.0, radians.toDouble(), 0.0) }
    }

    /** Replace local rotation with model-space pitch, matching the vehicle renderer; null/unknown names are harmless. */
    fun rotatePitch(name: String?, radians: Float) {
        require(radians.isFinite()) { "Non-finite pitch" }
        indices[name]?.let { bones[it].rotation.set(radians.toDouble(), 0.0, 0.0) }
    }

    /** Fresh model-space pivot frame, including every ancestor's translation, ZYX rotation and scale. */
    fun anchor(name: String): Matrix4d? {
        val target = indices[name] ?: return null
        val matrices = arrayOfNulls<Matrix4d>(bones.size)
        for (index in order) {
            val bone = bones[index]
            val offset = Vector3d(bone.pivot)
            val matrix = if (bone.parent >= 0) {
                offset.sub(bones[bone.parent].pivot)
                Matrix4d(matrices[bone.parent]!!)
            } else Matrix4d()
            matrix.translate(offset.add(bone.translation))
                .rotateZYX(bone.rotation.z, bone.rotation.y, bone.rotation.x)
                .scale(bone.scale)
            matrices[index] = matrix
            if (index == target) return matrix
        }
        return null
    }

    private companion object {
        val IDLE = Regex("^animation\\.(.+)\\.idle(?:\\.(\\d+))?$")

        fun vector(element: JsonElement?): Vector3d {
            if (element == null) return Vector3d()
            require(element.isJsonArray && element.asJsonArray.size() == 3) { "Expected numeric vector of length three: $element" }
            val values = element.asJsonArray.map {
                require(it.isJsonPrimitive && it.asJsonPrimitive.isNumber && it.asDouble.isFinite()) {
                    "Unsupported expression/non-numeric vector: $element"
                }
                it.asDouble
            }
            return Vector3d(values[0], values[1], values[2])
        }

        fun validateChannels(bones: JsonObject, animation: String) {
            fun validate(value: JsonElement, path: String) {
                when {
                    value.isJsonArray -> {
                        vector(value) // Reject Molang before SBM can silently substitute zero.
                    }
                    value.isJsonObject -> for ((key, nested) in value.asJsonObject.entrySet()) {
                        if (key == "lerp_mode") {
                            require(nested.asString in listOf("linear", "catmullrom")) { "Unsupported interpolation at $path: $nested" }
                        } else validate(nested, "$path.$key")
                    }
                    else -> require(value.isJsonPrimitive && value.asJsonPrimitive.isNumber && value.asDouble.isFinite()) {
                        "Unsupported expression at $path: $value (headless skeleton supports numeric animation channels only)"
                    }
                }
            }
            for ((bone, channels) in bones.entrySet()) {
                for ((channel, value) in channels.asJsonObject.entrySet()) {
                    if (channel in listOf("position", "rotation", "scale")) validate(value, "$animation.$bone.$channel")
                }
            }
        }
    }
}
