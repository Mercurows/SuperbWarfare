package com.atsuishio.superbwarfare.client.renderer.entity

import com.atsuishio.superbwarfare.physics.ArticulationRenderState
import com.atsuishio.superbwarfare.physics.recoilBoneOffset
import com.github.mcmodderanchor.simplebedrockmodel.v2.common.model.runtime.BakedModelInstance
import net.minecraft.util.Mth

/** Everything one frame needs to pose the hull shake and the gun mount. Angles end in their unit. */
internal data class GunMountPoseInput(
    /** Solved joints, or null when the vehicle has no simulated gun mount. */
    val mount: ArticulationRenderState?,
    /** True when firing recoil is simulated, so no cosmetic hull shake may be added to it. */
    val physicalRecoil: Boolean,
    val commandedTurretYawDeg: Float,
    /** Minecraft pitch: positive lowers the muzzle. */
    val commandedTurretPitchDeg: Float,
    /** Limits of the model's barrel angle, where positive raises the muzzle. */
    val minBarrelDeg: Float,
    val maxBarrelDeg: Float,
    val shipYawDeg: Float,
    val yawWhileShootDeg: Float,
    val recoilShake: Float,
    /** Render scale of the whole model, used to convert metres into model pixels. */
    val modelScale: Float = 1f,
)

/**
 * Drives the `base`, `turret`, `barrel` and recoil bones. It reads no entity, so the code the
 * renderer runs can be checked against a baked model without a client.
 */
internal object GunMountPose {
    private const val PIXELS_PER_METRE = 16f

    /** @return the turret yaw the model shows, radians, for bones that must counter-rotate it. */
    fun apply(instance: BakedModelInstance, input: GunMountPoseInput): Float {
        val mount = input.mount
        if (!input.physicalRecoil) {
            shakeHull(instance, input.yawWhileShootDeg, input.recoilShake)
        }

        val yawRad = mount?.turretYawRad ?: (input.commandedTurretYawDeg * Mth.DEG_TO_RAD)
        instance.getBone("turret")?.rotation?.rotationY(yawRad + input.shipYawDeg * Mth.DEG_TO_RAD)

        // Joint pitch and Minecraft pitch share a sign; the bone's +X rotation raises the muzzle.
        val barrelRad = mount?.let { -it.barrelPitchRad }
            ?: (Mth.clamp(-input.commandedTurretPitchDeg, input.minBarrelDeg, input.maxBarrelDeg) * Mth.DEG_TO_RAD)
        instance.getBone("barrel")?.rotation?.rotationX(barrelRad)

        if (mount != null) {
            slideRecoilBone(instance, mount, input.modelScale)
        }
        return yawRad
    }

    /** Cosmetic hull kick for vehicles whose recoil is not simulated. */
    private fun shakeHull(instance: BakedModelInstance, yawWhileShootDeg: Float, recoilShake: Float) {
        val base = instance.getBone("base") ?: return
        val a = yawWhileShootDeg
        val longitudinal = (Mth.abs(a) - 90f) / 90f
        val lateral = when {
            Mth.abs(a) <= 90f -> a / 90f
            a < 0 -> -(180f + a) / 90f
            else -> (180f - a) / 90f
        }
        base.x = -lateral * recoilShake * 0.5f
        base.z = longitudinal * recoilShake
        base.rotation.rotationX(longitudinal * recoilShake * Mth.DEG_TO_RAD)
        base.rotation.rotateZ(lateral * recoilShake * Mth.DEG_TO_RAD)
    }

    /**
     * 沿耳轴/炮管轴线向后显示实测行程。现有资产里承担俯仰的 `barrel` 骨骼自身平移在
     * 父骨骼系生效，所以行程必须先用实际俯仰旋转转到父系，不能只加到骨骼 Z 上。
     */
    internal fun slideRecoilBone(instance: BakedModelInstance, mount: ArticulationRenderState, modelScale: Float = 1f) {
        if (mount.recoilBone.isBlank()) return
        val bone = instance.getBone(mount.recoilBone) ?: return
        val scale = if (modelScale > 0f) modelScale else 1f
        val pitchRotationRad = -mount.barrelPitchRad
        val offset = recoilBoneOffset(
            pitchRotationRad,
            (mount.barrelRecoilM * PIXELS_PER_METRE / scale).toDouble(),
        )
        bone.x = bone.definition().bindX() + offset.x.toFloat()
        bone.y = bone.definition().bindY() + offset.y.toFloat()
        bone.z = bone.definition().bindZ() + offset.z.toFloat()
        // A canned recoil clip may still hold a key on these helper pitch bones.
        for (helper in RECOIL_PITCH_HELPER_BONES) {
            instance.getBone(helper)?.rotation?.identity()
        }
    }

    private val RECOIL_PITCH_HELPER_BONES = arrayOf("barrelRot", "barrelBase", "barrelroot")
}
