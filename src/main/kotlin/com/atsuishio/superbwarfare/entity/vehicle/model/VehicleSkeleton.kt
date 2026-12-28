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
import org.joml.Matrix3d
import org.joml.Matrix4d
import org.joml.Quaterniond
import org.joml.Vector3d
import org.joml.Vector3f

/**
 * Headless Bedrock skeleton: no baked cube vertices, render state, Minecraft client or global resource
 * loaders. Mutable per-entity pose; geometry/animation JSON is copied into independent runtime data.
 * Bedrock pivots are absolute model coordinates. [anchor] includes the pivot AND its orientation.
 *
 * Cube geometry is retained only as bind-pose data and exposed through [bindCubes], mirroring SBM's
 * left-handed Bedrock to right-handed model-space conversion without baking a mesh.
 */
class VehicleSkeleton(geometry: JsonObject, animation: JsonObject?) {
    /**
     * One bind-pose cube as an oriented box, in OBB/vehicle-space blocks (model units / 16).
     *
     * [center] is the cube centre after its own rotation (about its pivot) and the bone bind transform;
     * [halfExtents] are half-lengths along the cube's own axes; [rotation] is those axes' orientation.
     */
    class BindCube(val center: Vector3d, val halfExtents: Vector3d, val rotation: Quaterniond)

    private class Cube(
        /** Local AABB in bone space (blocks, relative to the bone pivot), already inflated. */
        val min: Vector3d,
        val max: Vector3d,
        /** Cube rotation pivot in bone space (blocks, relative to the bone pivot), if rotated. */
        val pivot: Vector3d?,
        val rotation: Matrix3d?
    )

    private class Bone(
        val name: String,
        val parentName: String?,
        val pivot: Vector3d,
        val bind: Vector3d,
        val cubes: List<Cube>
    ) {
        var parent = -1
        val rotation = Vector3d()
        val translation = Vector3d()
        val scale = Vector3d(1.0)

        /** 客户端骨骼同步得到的绝对局部旋转；非空时替换 [rotation]（每 tick pose 时清空后重新应用）。 */
        var overrideRotation: Quaterniond? = null
        var dirtyFromBind: Boolean = false
    }

    private data class Clip(val animation: BedrockAnimation, val duration: Float)

    /**
     * 一次开火触发。
     *
     * [animationName] 为武器数据里显式配置的开火动画名；为空时回退到旧的
     * `animation.<key>.fire[.<index>]` 推导方式。
     */
    data class FirePlay(val firedAt: Float, val animationName: String? = null)

    private val bones: List<Bone>
    private val indices: Map<String, Int>
    private val order = ArrayList<Int>()
    private val clips = linkedMapOf<String, Clip>()

    /** Bind-pose model matrices (pivot chain + bind rotation only), built once and never mutated by [pose]. */
    private val bindFrames: Array<Matrix4d> by lazy {
        val matrices = ArrayList<Matrix4d>(bones.size)
        repeat(bones.size) { matrices.add(Matrix4d()) }
        for (index in order) {
            val bone = bones[index]
            val offset = Vector3d(bone.pivot)
            val matrix = matrices[index]
            if (bone.parent >= 0) {
                offset.sub(bones[bone.parent].pivot)
                matrix.set(matrices[bone.parent])
            }
            matrix.translate(offset).rotateZYX(bone.bind.z, bone.bind.y, bone.bind.x)
        }
        matrices.toTypedArray()
    }

    /** Cached bind-pose cubes per bone; a missing key has not been computed yet, null means no geometry. */
    private val bindCubesCache = HashMap<Int, List<BindCube>?>()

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
            Bone(name, bone.get("parent")?.asString, pivot, bind, parseCubes(bone.get("cubes"), pivot))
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
            }
        }
        pose(0f)
    }

    /** Reset bind pose and procedural rotations, then evaluate the active one-shot fire animations. */
    fun pose(ageSeconds: Float, fireTimes: Map<String, FirePlay> = emptyMap()) {
        require(ageSeconds.isFinite()) { "Non-finite pose age" }
        for (bone in bones) {
            bone.rotation.set(bone.bind)
            bone.translation.zero()
            bone.scale.set(1.0)
            bone.overrideRotation = null
            bone.dirtyFromBind = false
        }
        for ((key, firePlay) in fireTimes) {
            val firedAt = firePlay.firedAt
            require(firedAt.isFinite()) { "Non-finite fire time for '$key'" }
            val fireName = firePlay.animationName ?: defaultFireName(key)
            val fire = clips[fireName] ?: continue
            val elapsed = ageSeconds - firedAt
            if (elapsed < 0f || elapsed >= fire.duration) continue
            applyClip(fire, elapsed)
        }
    }

    /** Evaluate authored motion on the server even with no client tracking the vehicle. */
    internal fun poseSyncedBones(loop: String, age: Float, gear: String?, progress: Float, allowed: Set<String>) {
        clips[loop]?.takeIf { it.duration > 0f }?.let { applyClip(it, age % it.duration, allowed) }
        gear?.let { clips[it] }?.let { applyClip(it, progress.coerceIn(0f, 1f) * it.duration, allowed) }
    }

    internal fun blendPose(name: String, weight: Float, allowed: Set<String>) {
        clips[name]?.let { applyClip(it, 0f, allowed, weight) }
    }

    private fun applyClip(clip: Clip, time: Float, allowed: Set<String>? = null, weight: Float = 1f) {
        for (transform in clip.animation.evaluate(time).boneTransforms) {
            val bone = bones[transform.boneIndex()]
            if (allowed != null && bone.name !in allowed) continue
            val translation = transform.translation()
            val rotation = transform.rotation().asEulerAngle()
            val scale = transform.scale()
            // Same semantics as MAE EulerAdditiveBlender: add translations/Euler angles, multiply scale.
            val w = weight.toDouble()
            bone.translation.add(translation.x() * w / 16, translation.y() * w / 16, translation.z() * w / 16)
            bone.rotation.add(rotation.x() * w, rotation.y() * w, rotation.z() * w)
            bone.scale.mul(1 + (scale.x() - 1.0) * w, 1 + (scale.y() - 1.0) * w, 1 + (scale.z() - 1.0) * w)
            bone.dirtyFromBind = true
        }
    }

    /** 旧的动画名推导：`animation.<key>.fire`；`key` 带 `#index` 时拼 `.<index>`。 */
    private fun defaultFireName(key: String): String =
        "animation.${key.substringBeforeLast('#')}.fire" +
                if ('#' in key) ".${key.substringAfterLast('#')}" else ""

    /** Replace local rotation. A missing bone is harmless. */
    fun rotateYaw(name: String?, radians: Float) {
        setLocalRotation(name, yaw = radians)
    }

    fun rotatePitch(name: String?, radians: Float) {
        setLocalRotation(name, pitch = radians)
    }

    /** Model-relative animation uses the authored pivot axes. Absolute overrides omit the bind rotation. */
    internal fun setChassisRotation(name: String, rotation: org.joml.Quaternionf) {
        val bone = bones[indices[name] ?: return]
        bone.overrideRotation = Quaterniond().rotationZYX(bone.bind.z, bone.bind.y, bone.bind.x)
            .mul(Quaterniond(rotation))
        bone.dirtyFromBind = true
    }

    /** A rolling tyre's collision proxy follows the axle, without spinning the box corners. */
    internal fun poseWheel(name: String, steering: Float, travel: Float) {
        val bone = bones[indices[name] ?: return]
        setLocalRotation(name, yaw = steering, relativeToBind = true)
        bone.translation.y += travel.toDouble()
        bone.dirtyFromBind = true
    }

    internal fun setLocalRotation(name: String?, yaw: Float = 0f, pitch: Float = 0f, relativeToBind: Boolean = false) {
        require(yaw.isFinite() && pitch.isFinite()) { "Non-finite bone rotation" }
        val bone = bones[indices[name] ?: return]
        if (relativeToBind && yaw == 0f && pitch == 0f && bone.overrideRotation == null && bone.rotation == bone.bind) {
            return
        }
        if (relativeToBind && bone.bind.lengthSquared() > 0.0) {
            bone.overrideRotation = (bone.overrideRotation ?: Quaterniond())
                .rotationZYX(bone.bind.z, bone.bind.y, bone.bind.x)
                .rotateY(yaw.toDouble())
                .rotateX(pitch.toDouble())
        } else {
            bone.overrideRotation = null
            bone.rotation.set(pitch.toDouble(), yaw.toDouble(), 0.0)
        }
        bone.dirtyFromBind = true
    }

    /**
     * 把沿耳轴/炮管当前轴向向后的后坐行程加到骨骼平移上（方块/米）。
     * 骨骼平移在父坐标系中先于自身旋转生效，所以必须用实际俯仰旋转 [pitchRotationRad]
     * 把局部 +Z 行程转回父系；直接只改 Z 会让炮管沿横向水平前后移动。
     */
    fun translateBoneByRecoil(name: String?, pitchRotationRad: Float, travelM: Double) {
        if (name.isNullOrBlank() || !pitchRotationRad.isFinite() || !travelM.isFinite() || travelM == 0.0) return
        val offset = com.atsuishio.superbwarfare.physics.recoilBoneOffset(pitchRotationRad, travelM)
        indices[name]?.let {
            val bone = bones[it]
            bone.translation.add(offset.x, offset.y, offset.z)
            bone.dirtyFromBind = true
        }
    }

    /** 模型空间绑定姿态下 [name] 骨骼的绝对 pivot（RH，方块）；未知骨骼返回 null。 */
    fun bindPivot(name: String): Vector3d? {
        return indices[name]?.let { Vector3d(bones[it].pivot) }
    }

    /** 模型空间绑定姿态下 [name] 骨骼的 bind 欧拉角（弧度，ZYX 顺序）；未知骨骼返回 null。 */
    fun bindRotation(name: String): Vector3d? {
        return indices[name]?.let { Vector3d(bones[it].bind) }
    }

    /** Fresh model-space pivot frame, including every ancestor's translation, ZYX rotation and scale. */
    fun anchor(name: String): Matrix4d? {
        val target = indices[name] ?: return null
        return currentFrame(target)
    }

    private fun isBindChainClean(index: Int): Boolean {
        var cursor = index
        while (cursor >= 0) {
            if (bones[cursor].dirtyFromBind) return false
            cursor = bones[cursor].parent
        }
        return true
    }

    private fun cachedBindCubesInternal(index: Int): List<BindCube>? {
        if (!bindCubesCache.containsKey(index)) {
            bindCubesCache[index] = computeCubes(index, bindFrames[index])
        }
        return bindCubesCache[index]
    }

    /**
     * Bind-pose oriented boxes of [name]'s cubes, in OBB/vehicle space (model units / 16).
     *
     * One entry per cube, so a single bone may produce several OBBs. Each entry uses the cube's own
     * centre (after its rotation about its pivot), its own half-extents (not an AABB) and its own
     * orientation (cube rotation times the bone bind rotation), converted into OBB space with
     * `(x, y, z) -> (-x, y, -z)`. Computed once from the bind pose and cached, so it is independent of
     * the current pose, animation and procedural turret yaw. Only the named bone's own cubes are
     * considered, not its children's. Returns null for unknown bones and bones without cubes.
     */
    fun bindCubes(name: String): List<BindCube>? {
        val index = indices[name] ?: return null
        val cubes = cachedBindCubesInternal(index) ?: return null
        return cubes.map {
            BindCube(Vector3d(it.center), Vector3d(it.halfExtents), Quaterniond(it.rotation))
        }
    }

    /**
     * [name] 的 cube 在有向盒形式下的**当前姿态**结果，坐标系与 [bindCubes] 相同
     * （OBB/车体空间，模型单位 / 16）。
     *
     * 与 [bindCubes] 不同，这里使用 `pose`/`rotateYaw`/`rotatePitch` 之后当前骨骼姿态（含父级动画、
     * 炮塔 yaw/pitch 与缩放），因此可让命中判定盒跟随可动部件运动。调用前需保证已执行过 `pose`。
     */
    fun posedCubes(name: String): List<BindCube>? {
        val index = indices[name] ?: return null
        if (isBindChainClean(index)) {
            val cubes = cachedBindCubesInternal(index) ?: return null
            return cubes.map {
                BindCube(Vector3d(it.center), Vector3d(it.halfExtents), Quaterniond(it.rotation))
            }
        }
        return computeCubes(index, currentFrame(index))
    }

    /** 内部只读快径：当骨骼及其父链仍处于 bind pose 时直接返回不可变缓存列表，零矩阵重算与零拷贝。 */
    internal fun posedCubesReadOnly(name: String): List<BindCube>? {
        val index = indices[name] ?: return null
        if (isBindChainClean(index)) {
            return cachedBindCubesInternal(index)
        }
        return computeCubes(index, currentFrame(index))
    }

    /** Closest matching ancestor (including self), independent of candidate order and current pose. */
    fun closestAncestor(name: String, ancestors: Collection<String>): String? {
        var index = indices[name] ?: return null
        val targets = ancestors.mapNotNullTo(HashSet()) { indices[it] }
        while (index >= 0) {
            if (index in targets) return bones[index].name
            index = bones[index].parent
        }
        return null
    }

    /** [name] 是否位于 [ancestors] 中任一骨骼（含自身）的子树中；骨骼名未知时返回 false。 */
    fun isDescendantOf(name: String, ancestors: Collection<String>): Boolean =
        closestAncestor(name, ancestors) != null

    /**
     * 用客户端同步的局部姿态覆盖 [name] 的当前姿态：平移增量为方块、旋转为绝对局部旋转、缩放为绝对值。
     *
     * 每次 [pose] 都会先清空覆盖，因此调用方需在 pose 之后每 tick 重新应用。
     */
    fun setBoneLocalPose(name: String, pose: SyncedBonePose) {
        val index = indices[name] ?: return
        val bone = bones[index]
        bone.translation.set(pose.tx, pose.ty, pose.tz)
        val quaternion = Quaterniond(pose.qx, pose.qy, pose.qz, pose.qw)
        if (quaternion.lengthSquared() > 1.0e-6) {
            bone.overrideRotation = quaternion.normalize()
        }
        bone.scale.set(pose.sx, pose.sy, pose.sz)
        bone.dirtyFromBind = true
    }

    /** 当前姿态下 [index] 的模型空间矩阵（父级平移/旋转/缩放 + 自身的平移/旋转/缩放）。 */
    private fun currentFrame(index: Int): Matrix4d {
        if (isBindChainClean(index)) {
            return Matrix4d(bindFrames[index])
        }
        val chain = ArrayList<Int>()
        var current = index
        while (current >= 0) {
            chain.add(current)
            current = bones[current].parent
        }
        val matrices = HashMap<Int, Matrix4d>(chain.size)
        for (i in chain.indices.reversed()) {
            val boneIndex = chain[i]
            val bone = bones[boneIndex]
            val offset = Vector3d(bone.pivot)
            val matrix = if (bone.parent >= 0) {
                offset.sub(bones[bone.parent].pivot)
                Matrix4d(matrices[bone.parent]!!)
            } else {
                Matrix4d()
            }
            matrix.translate(offset.add(bone.translation))
            val override = bone.overrideRotation
            if (override != null) {
                matrix.rotate(override)
            } else {
                matrix.rotateZYX(bone.rotation.z, bone.rotation.y, bone.rotation.x)
            }
            matrix.scale(bone.scale)
            matrices[boneIndex] = matrix
        }
        return matrices[index]!!
    }

    private fun computeCubes(index: Int, matrix: Matrix4d): List<BindCube>? {
        val cubes = bones[index].cubes
        if (cubes.isEmpty()) return null
        val boneRotation = Quaterniond().setFromUnnormalized(Matrix3d(matrix)).normalize()
        return cubes.map { cube ->
            val center = Vector3d(cube.min).add(cube.max).mul(0.5)
            val half = Vector3d(cube.max).sub(cube.min).mul(0.5)
            var rotation = Quaterniond()
            val pivot = cube.pivot
            val cubeRotation = cube.rotation
            if (pivot != null && cubeRotation != null) {
                // SBM rotates these cubes about their own pivot before the bone transform applies.
                center.sub(pivot)
                cubeRotation.transform(center)
                center.add(pivot)
                rotation.setFromNormalized(cubeRotation).normalize()
            }
            val modelCenter = matrix.transformPosition(center)
            val modelRotation = Quaterniond(boneRotation).mul(rotation).normalize()
            BindCube(
                // Right-handed rendered model space -> OBB/vehicle space.
                Vector3d(-modelCenter.x, modelCenter.y, -modelCenter.z),
                Vector3d(Math.abs(half.x), Math.abs(half.y), Math.abs(half.z)),
                Quaterniond(-modelRotation.x, modelRotation.y, -modelRotation.z, modelRotation.w).normalize()
            )
        }
    }

    private companion object {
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

        /**
         * Retain a cube as bind-pose geometry only, matching SBM's `BedrockModel` conversion:
         * the RH absolute cuboid is shifted to be relative to the bone's RH absolute pivot (blocks),
         * `inflate` grows every face in that local space, and a cube `rotation`+`pivot` becomes a
         * local frame at the conversion of the cube pivot (rotation applied after shifting).
         */
        fun parseCubes(element: JsonElement?, bonePivot: Vector3d): List<Cube> {
            if (element == null || !element.isJsonArray) return emptyList()
            return element.asJsonArray.map { item ->
                val cube = item.asJsonObject
                val originElement = cube.get("origin")
                val sizeElement = cube.get("size")
                require(originElement != null && !originElement.isJsonNull && sizeElement != null && !sizeElement.isJsonNull) {
                    "Cube missing origin/size: $cube"
                }
                val origin = vector(originElement)
                val size = vector(sizeElement)
                val inflate = cube.get("inflate")?.takeIf { !it.isJsonNull }?.let {
                    require(it.isJsonPrimitive && it.asJsonPrimitive.isNumber && it.asDouble.isFinite()) {
                        "Unsupported expression/non-numeric inflate: $it"
                    }
                    it.asDouble
                } ?: 0.0
                // Bedrock cubes are absolute left-handed pixels; SBM's RH conversion is x -> -x.
                // Normalize the possibly negative size first, then inflate grows every face outward.
                val x0 = minOf(-(origin.x + size.x), -origin.x) - inflate
                val x1 = maxOf(-(origin.x + size.x), -origin.x) + inflate
                val y0 = minOf(origin.y, origin.y + size.y) - inflate
                val y1 = maxOf(origin.y, origin.y + size.y) + inflate
                val z0 = minOf(origin.z, origin.z + size.z) - inflate
                val z1 = maxOf(origin.z, origin.z + size.z) + inflate
                val min = Vector3d(x0, y0, z0).div(16.0).sub(bonePivot)
                val max = Vector3d(x1, y1, z1).div(16.0).sub(bonePivot)
                val pivotElement = cube.get("pivot")
                val rotationElement = cube.get("rotation")
                var pivot: Vector3d? = null
                var rotation: Matrix3d? = null
                if (rotationElement != null && !rotationElement.isJsonNull) {
                    val cubeRotation = vector(rotationElement)
                    val radians = Math.PI / 180.0
                    rotation = Matrix3d().rotateZYX(cubeRotation.z * radians, -cubeRotation.y * radians, -cubeRotation.x * radians)
                    // 与 SBM 烘焙一致：没有 pivot 时绕模型原点旋转
                    val cubePivot = if (pivotElement != null && !pivotElement.isJsonNull) vector(pivotElement) else Vector3d()
                    pivot = Vector3d(-cubePivot.x / 16.0, cubePivot.y / 16.0, cubePivot.z / 16.0).sub(bonePivot)
                }
                Cube(min, max, pivot, rotation)
            }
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
