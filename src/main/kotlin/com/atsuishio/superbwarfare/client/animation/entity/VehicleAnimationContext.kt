package com.atsuishio.superbwarfare.client.animation.entity

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.client.animation.AnimationPlayType
import com.atsuishio.superbwarfare.entity.vehicle.BasicGeoVehicleEntity
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import com.atsuishio.superbwarfare.resource.model.VehicleModelReloadListener
import com.atsuishio.superbwarfare.tools.camelToSnake
import com.github.mcmodderanchor.simplebedrockmodel.v1.common.animation.BedrockAnimation
import com.maydaymemory.mae.basic.*
import com.maydaymemory.mae.blend.EulerAdditiveBlender
import com.maydaymemory.mae.blend.SimpleEulerAdditiveBlender
import com.maydaymemory.mae.control.runner.AnimationContext
import com.maydaymemory.mae.control.runner.AnimationRunner
import com.maydaymemory.mae.control.runner.StopState
import net.minecraft.resources.ResourceLocation
import net.minecraft.sounds.SoundEvent
import net.minecraft.world.entity.Entity
import org.joml.Vector3f

class VehicleAnimationContext<T>(
    val entity: T,
    location: ResourceLocation
) where T : Entity, T : BasicGeoVehicleEntity {
    val animations = hashMapOf<String, BedrockAnimation>()
    var partialTick: Float = 0f

    private val weaponRunners = linkedMapOf<String, AnimationRunner>()

    /** 常驻循环动画在 [weaponRunners] 中的 key；它作为底层，其它动画会覆盖它定义过的骨骼。 */
    private var loopRunnerKey: String? = null

    private val fadeMap = hashMapOf<String, FadeInfo>()

    /** 已警告过的缺失动画名，避免每发开火都刷日志。 */
    private val warnedMissingAnimations = hashSetOf<String>()

    companion object {
        val BLENDER: EulerAdditiveBlender =
            SimpleEulerAdditiveBlender(ZYXBoneTransformFactory()) { ArrayPoseBuilder() }

        const val DEFAULT_FADE_TICKS = 10
    }

    private data class FadeInfo(
        val weaponName: String,
        val isFadingIn: Boolean,
        /** 按渲染帧推进的淡入淡出时长（旧接口，帧率相关）。 */
        val fadeTicks: Int,
        var elapsed: Int = 0,
        /** >0 时改用真实毫秒淡入淡出（帧率无关）。 */
        val fadeMillis: Long = 0L,
    ) {
        private val startNanos: Long = if (fadeMillis > 0L) System.nanoTime() else 0L

        private fun progress(): Float =
            if (fadeMillis > 0L) {
                ((System.nanoTime() - startNanos) / 1_000_000.0 / fadeMillis.toDouble()).toFloat()
            } else {
                elapsed.toFloat() / fadeTicks.toFloat()
            }

        fun alpha(): Float {
            val progress = progress()
            return if (isFadingIn) {
                progress.coerceIn(0f, 1f)
            } else {
                (1f - progress).coerceIn(0f, 1f)
            }
        }

        fun isDone(): Boolean =
            if (fadeMillis > 0L) {
                (System.nanoTime() - startNanos) / 1_000_000L >= fadeMillis
            } else {
                elapsed >= fadeTicks
            }
    }

    init {
        val ani = VehicleModelReloadListener.getAnimation(location)
        if (ani != null) {
            for (entry in ani) {
                animations[entry.name] = entry
            }
        }
    }

    /**
     * True when the simulation strokes this weapon's barrel, so the canned fire clip would
     * recoil it a second time. Other weapons keep their clips (muzzle flashes live there).
     */
    private fun isStrokedBySimulation(weaponName: String): Boolean {
        val vehicle = entity as? VehicleEntity ?: return false
        if (!VehiclePhysics.hasPhysicalBarrelRecoil(vehicle)) return false
        // Weapon names arrive in snake case while the vehicle's gun map keeps the data names.
        val gunData = vehicle.gunDataMap.entries.firstOrNull { it.key.camelToSnake() == weaponName }?.value
        return gunData?.let { VehiclePhysics.drivesRecoilSlide(it, vehicle) } ?: (weaponName == "cannon")
    }

    /**
     * 触发开火动画。
     *
     * @param weaponName 武器名（snake_case），用于键位与旧命名回退
     * @param index      发射序号（炮管索引）
     * @param animationName 武器数据 `Animations.Fire` 解析出的动画名；为空时回退到
     *        `animation.<weaponName>.fire[.<index>]` 的旧约定
     */
    fun fire(weaponName: String, index: Int, animationName: String? = null) {
        if (isStrokedBySimulation(weaponName)) return
        val key: String
        val fireAnimName: String
        if (!animationName.isNullOrBlank()) {
            key = if (index == 0) weaponName else "$weaponName#$index"
            fireAnimName = animationName
        } else if (index == 0) {
            fireAnimName = "animation.$weaponName.fire"
            key = weaponName
        } else {
            key = "$weaponName#$index"
            val specificName = "animation.$weaponName.fire.$index"
            if (!animations.containsKey(specificName)) {
                // No specific fire animation for this index — skip silently.
                // Falling back to the generic "animation.X.fire" would animate the
                // wrong bones (those belong to index 0), causing all weapons to
                // show fire when only one fired.
                return
            }
            fireAnimName = specificName
        }

        val fireAnimation = animations[fireAnimName] ?: run {
            // 只对 0 号炮管的显式配置告警；index > 0 的音画后缀可能是数据里只写了单条动画名推导出来的
            if (animationName != null && index == 0 && warnedMissingAnimations.add(fireAnimName)) {
                Mod.LOGGER.warn(
                    "Vehicle {} weapon '{}' configured fire animation '{}' not found in its animation file",
                    entity.type.descriptionId, weaponName, fireAnimName
                )
            }
            return
        }

        val runner = AnimationRunner(fireAnimation, AnimationContext(fireAnimation.specifiedEndTimeS))
        runner.state = AnimationPlayType.PLAY_ONCE_STOP.state()
        weaponRunners[key] = runner
    }

    fun playAnimation(animationName: String?, type: AnimationPlayType, fadeInTicks: Int = 0) {
        val animation = animations[animationName] ?: return
        val runner = AnimationRunner(animation, AnimationContext(animation.specifiedEndTimeS))
        runner.state = type.state()

        val animKey = animationName!!.removePrefix("animation.")
        fadeMap.remove(animKey)
        weaponRunners[animKey] = runner
        if (fadeInTicks > 0) {
            fadeMap[animKey] = FadeInfo(animKey, true, fadeInTicks)
        }
    }

    /**
     * 与 [playAnimation] 相同，但淡入时长使用**真实毫秒数**（帧率无关）。
     *
     * 用于武器切换这类在数据里明确写了“多少秒”的过渡，避免高帧率下淡入快得几乎看不见。
     */
    fun playAnimationTimed(animationName: String?, type: AnimationPlayType, fadeMillis: Long) {
        val animation = animations[animationName] ?: return
        val runner = AnimationRunner(animation, AnimationContext(animation.specifiedEndTimeS))
        runner.state = type.state()

        val animKey = animationName!!.removePrefix("animation.")
        fadeMap.remove(animKey)
        weaponRunners[animKey] = runner
        if (fadeMillis > 0L) {
            fadeMap[animKey] = FadeInfo(animKey, true, 0, fadeMillis = fadeMillis)
        }
    }

    fun stopAnimation(animationName: String, fadeOutTicks: Int = 0) {
        val animKey = animationName.removePrefix("animation.")
        if (fadeOutTicks > 0 && weaponRunners.containsKey(animKey)) {
            fadeMap[animKey] = FadeInfo(animKey, false, fadeOutTicks)
        } else {
            weaponRunners.remove(animKey)
            fadeMap.remove(animKey)
        }
    }

    /** 与 [stopAnimation] 相同，但淡出时长使用**真实毫秒数**（帧率无关）。 */
    fun stopAnimationTimed(animationName: String, fadeMillis: Long) {
        val animKey = animationName.removePrefix("animation.")
        if (fadeMillis > 0L && weaponRunners.containsKey(animKey)) {
            fadeMap[animKey] = FadeInfo(animKey, false, 0, fadeMillis = fadeMillis)
        } else {
            weaponRunners.remove(animKey)
            fadeMap.remove(animKey)
        }
    }

    /**
     * 播放常驻循环动画（载具数据 `LoopAnimation`）。
     *
     * 与直接 `playAnimation(..., LOOP)` 不同：循环动画作为**底层**，其它动画（开火、切换、起落架等）
     * 定义过的骨骼会**覆盖**循环动画的对应骨骼，避免叠加把一次性动画搅乱。
     */
    fun playLoopAnimation(animationName: String?) {
        stopLoopAnimation()
        val animation = animations[animationName] ?: return
        val animKey = animationName!!.removePrefix("animation.")
        val runner = AnimationRunner(animation, AnimationContext(animation.specifiedEndTimeS))
        runner.state = AnimationPlayType.LOOP.state()
        weaponRunners[animKey] = runner
        loopRunnerKey = animKey
    }

    /** 停止常驻循环动画。 */
    fun stopLoopAnimation() {
        loopRunnerKey?.let {
            weaponRunners.remove(it)
            fadeMap.remove(it)
        }
        loopRunnerKey = null
    }

    fun tick() {
        // Process fade transitions
        val completedFades = mutableListOf<String>()
        for ((weaponName, fade) in fadeMap) {
            fade.elapsed++
            if (fade.isDone()) {
                completedFades.add(weaponName)
            }
        }
        for (weaponName in completedFades) {
            val fade = fadeMap.remove(weaponName) ?: continue
            if (!fade.isFadingIn) {
                // Fade-out complete: drop the runner; there is no idle layer to fall back to.
                weaponRunners.remove(weaponName)
            }
        }

        val toRemove = mutableListOf<String>()

        for ((weaponName, runner) in weaponRunners) {
            // Skip ticking for fading-out runners that aren't being processed
            if (fadeMap[weaponName]?.isFadingIn == false) continue
            runner.tick()
            if (runner.state is StopState) {
                toRemove.add(weaponName)
            }
        }

        for (weaponName in toRemove) {
            weaponRunners.remove(weaponName)
        }

        for (runner in weaponRunners.values) {
            val namedSounds = runner.clip<ResourceLocation>(BedrockAnimation.SOUND_CHANNEL_NAME)
            if (namedSounds != null) {
                processSounds(namedSounds)
            }
        }
    }

    private fun processSounds(sounds: Iterable<Keyframe<ResourceLocation>>) {
        for (keyframe in sounds) {
            val soundLocation = keyframe.getValue()
            val soundEvent = SoundEvent.createVariableRangeEvent(soundLocation)
            entity.level().playSound(
                null, entity.x, entity.y, entity.z,
                soundEvent, entity.soundSource, 1.0f, 1.0f
            )
        }
    }

    fun getPose(): Pose {
        val hull = (entity as? VehicleEntity)?.takeIf { VehiclePhysics.hasAnimatedHull(it) }
        if (weaponRunners.isEmpty() && hull == null) return DummyPose.INSTANCE
        val loopKey = loopRunnerKey
        var loopPose: Pose = DummyPose.INSTANCE
        var otherPose: Pose = DummyPose.INSTANCE
        // Render the same animation phase as the gameplay OBBs, including mid-travel reversals.
        val gear = hull?.boneRuntime?.hullGear()
        val gearClip = gear?.let { animations[it.first] }
        val gearNames = hull?.computed()?.gearAnimations
        val loop = hull?.let { animations[it.computed().loopAnimation.trim()] }
        for ((weaponName, runner) in weaponRunners) {
            if (gearClip != null && (weaponName == gearNames?.up?.removePrefix("animation.") ||
                    weaponName == gearNames?.down?.removePrefix("animation."))) continue
            var pose = if (weaponName == loopKey && loop != null && loop.specifiedEndTimeS > 0f) {
                loop.evaluate((hull.boneRuntime.hullTime(partialTick) % loop.specifiedEndTimeS).toFloat())
            } else runner.evaluate()
            if (pose == DummyPose.INSTANCE) continue
            val alpha = fadeMap[weaponName]?.alpha() ?: 1f
            if (alpha < 1f) {
                pose = scalePose(pose, alpha)
            }
            if (weaponName == loopKey) {
                loopPose = pose
            } else {
                otherPose = if (otherPose == DummyPose.INSTANCE) pose else BLENDER.blend(otherPose, pose)
            }
        }
        if (gearClip != null) {
            val gearPose = gearClip.evaluate(gear.second * gearClip.specifiedEndTimeS)
            otherPose = if (otherPose == DummyPose.INSTANCE) gearPose else overlayPose(otherPose, gearPose)
        }
        // 循环动画是底层：其它动画定义过的骨骼直接覆盖，未定义过的骨骼保留循环动画。
        return if (loopPose == DummyPose.INSTANCE) otherPose else overlayPose(loopPose, otherPose)
    }

    private fun scalePose(pose: Pose, alpha: Float): Pose {
        if (alpha >= 1f) return pose
        if (alpha <= 0f) return DummyPose.INSTANCE

        val builder = ArrayPoseBuilder()
        for (transform in pose.boneTransforms) {
            // Translation: scale toward [0,0,0] (additive)
            val translation = Vector3f(transform.translation()).mul(alpha)

            // Rotation (Euler angles): scale toward [0,0,0] (additive)
            val euler = Vector3f(transform.rotation().asEulerAngle())
            euler.mul(alpha)

            // Scale: lerp from [1,1,1] toward target (multiplicative)
            val origScale = transform.scale()
            val newScale = Vector3f(
                1f + (origScale.x() - 1f) * alpha,
                1f + (origScale.y() - 1f) * alpha,
                1f + (origScale.z() - 1f) * alpha
            )

            builder.addBoneTransform(
                BoneTransform(transform.boneIndex(), translation, ZYXRotationView(Vector3f(euler)), newScale)
            )
        }
        return builder.toPose()
    }
}

/**
 * 用 [overlay] 定义过的骨骼覆盖 [base]，未覆盖的骨骼保留 [base] 的变换。
 *
 * `ArrayPoseBuilder` 要求骨骼索引严格递增且唯一；循环、起落架和武器动画可以覆盖互不相邻且
 * 顺序任意的骨骼区间（例如极乐恶魂的触手位于模型末尾，而机炮炮管编号更靠前），
 * 因此必须按索引归并而不是直接拼接两段姿态。
 */
internal fun overlayPose(base: Pose, overlay: Pose): Pose {
    if (overlay == DummyPose.INSTANCE) return base
    if (base == DummyPose.INSTANCE) return overlay

    val merged = java.util.TreeMap<Int, BoneTransform>()
    for (transform in base.boneTransforms) {
        merged[transform.boneIndex()] = transform
    }
    for (transform in overlay.boneTransforms) {
        merged[transform.boneIndex()] = transform
    }
    val builder = ArrayPoseBuilder()
    for (transform in merged.values) {
        builder.addBoneTransform(transform)
    }
    return builder.toPose()
}
