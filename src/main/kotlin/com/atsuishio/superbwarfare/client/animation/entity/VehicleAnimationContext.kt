package com.atsuishio.superbwarfare.client.animation.entity

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.client.animation.AnimationPlayType
import com.atsuishio.superbwarfare.entity.vehicle.BasicGeoVehicleEntity
import com.atsuishio.superbwarfare.resource.model.VehicleModelReloadListener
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
        val fadeTicks: Int,
        var elapsed: Int = 0
    ) {
        fun alpha(): Float {
            val progress = elapsed.toFloat() / fadeTicks.toFloat()
            return if (isFadingIn) {
                progress.coerceIn(0f, 1f)
            } else {
                (1f - progress).coerceIn(0f, 1f)
            }
        }

        fun isDone(): Boolean = elapsed >= fadeTicks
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
     * 触发开火动画。
     *
     * @param weaponName 武器名（snake_case），用于键位与旧命名回退
     * @param index      发射序号（炮管索引）
     * @param animationName 武器数据 `Animations.Fire` 解析出的动画名；为空时回退到
     *        `animation.<weaponName>.fire[.<index>]` 的旧约定
     */
    fun fire(weaponName: String, index: Int, animationName: String? = null) {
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

    fun stopAnimation(animationName: String, fadeOutTicks: Int = 0) {
        val animKey = animationName.removePrefix("animation.")
        if (fadeOutTicks > 0 && weaponRunners.containsKey(animKey)) {
            fadeMap[animKey] = FadeInfo(animKey, false, fadeOutTicks)
        } else {
            weaponRunners.remove(animKey)
            fadeMap.remove(animKey)
        }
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
        if (weaponRunners.isEmpty()) return DummyPose.INSTANCE
        var result: Pose = DummyPose.INSTANCE
        for ((weaponName, runner) in weaponRunners) {
            var pose = runner.evaluate()
            if (pose != DummyPose.INSTANCE) {
                val alpha = fadeMap[weaponName]?.alpha() ?: 1f
                if (alpha < 1f) {
                    pose = scalePose(pose, alpha)
                }
                result = if (result == DummyPose.INSTANCE) pose else BLENDER.blend(result, pose)
            }
        }
        return result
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
