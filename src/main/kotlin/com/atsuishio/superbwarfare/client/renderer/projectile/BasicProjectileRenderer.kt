package com.atsuishio.superbwarfare.client.renderer.projectile

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.Mod.Companion.loc
import com.atsuishio.superbwarfare.client.renderer.entity.MountDisplayRenderer
import com.atsuishio.superbwarfare.entity.projectile.BasicGeoProjectileEntity
import com.atsuishio.superbwarfare.entity.projectile.FastThrowableProjectile
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleVecUtils
import com.github.mcmodderanchor.simplebedrockmodel.v1.client.renderer.BedrockModelRenderTypes
import com.github.mcmodderanchor.simplebedrockmodel.v2.common.model.runtime.BakedModelInstance
import com.maydaymemory.mae.basic.ArrayPoseBuilder
import com.maydaymemory.mae.basic.ZYXBoneTransformFactory
import com.maydaymemory.mae.blend.EulerAdditiveBlender
import com.maydaymemory.mae.blend.SimpleEulerAdditiveBlender
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.math.Axis
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.RenderType
import net.minecraft.client.renderer.culling.Frustum
import net.minecraft.client.renderer.entity.EntityRenderer
import net.minecraft.client.renderer.entity.EntityRendererProvider
import net.minecraft.client.renderer.texture.OverlayTexture
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityType
import org.joml.Matrix3f
import org.joml.Matrix4f

open class BasicProjectileRenderer<T>(manager: EntityRendererProvider.Context, private val modelScale: Float = 1f) :
    EntityRenderer<T>(manager), MountDisplayRenderer where T : Entity, T : BasicGeoProjectileEntity {
    override fun getTextureLocation(entity: T): ResourceLocation {
        val id = EntityType.getKey(entity.type)
        return Mod.rl(id.namespace, "textures/bedrock/projectile/${id.path}.png")
    }

    override fun shouldShowName(pEntity: T): Boolean {
        return false
    }

    override fun shouldRender(
        pLivingEntity: T,
        pCamera: Frustum,
        pCamX: Double,
        pCamY: Double,
        pCamZ: Double
    ): Boolean {
        return true
    }

    override fun render(
        entity: T,
        yaw: Float,
        partialTick: Float,
        poseStack: PoseStack,
        buffer: MultiBufferSource,
        packedLight: Int
    ) {
        renderProjectile(entity, yaw, partialTick, poseStack, buffer, packedLight, null, false)
    }

    override fun renderWithMountAnchor(
        entity: Entity,
        yaw: Float,
        partialTick: Float,
        poseStack: PoseStack,
        buffer: MultiBufferSource,
        packedLight: Int,
        anchorBone: String
    ) {
        val projectile = entity as? T ?: return
        renderProjectile(projectile, yaw, partialTick, poseStack, buffer, packedLight, anchorBone, true)
    }

    private fun renderProjectile(
        entity: T,
        yaw: Float,
        partialTick: Float,
        poseStack: PoseStack,
        buffer: MultiBufferSource,
        packedLight: Int,
        anchorBone: String?,
        mountDisplay: Boolean
    ) {
        if (entity is FastThrowableProjectile) {
            if (entity.syncedTick <= entity.getHiddenTicks()) return
        } else {
            if (entity.tickCount <= entity.getHiddenTicks()) return
        }

        val instance = entity.getModelInstance() ?: return

        // 先应用动画，这样 mounted_pos 之类的定位骨骼也能拿到动画后的姿态
        val animation = entity.getAnimationInstance()
        if (animation != null) {
            animation.context.partialTick = partialTick
            animation.tick()
            instance.applyPose(BLENDER.blend(instance.bindPose, animation.getPose()))
        }

        poseStack.pushPose()

        val lookYawDeg = VehicleVecUtils.getYRotFromVector(entity.lookAngle).toFloat()
        val lookPitchDeg = -VehicleVecUtils.getXRotFromVector(entity.lookAngle).toFloat() + 180f

        val mountYawDeg = if (mountDisplay) 180f else 0f
        val anchorTransform = if (mountDisplay && anchorBone != null) {
            mountAnchorTransform(instance, anchorBone)
        } else {
            null
        }

        if (anchorTransform == null) {
            poseStack.translate(0f, entity.bbHeight / 2, 0f)
        }
        poseStack.scale(modelScale, modelScale, modelScale)

        // 十分鬼畜而神秘的写法，直接用yaw的话会导致弹体在+-180°偏航时抽搐，遂采用这种脱裤子放屁的写法
        poseStack.mulPose(Axis.YP.rotationDegrees(lookYawDeg + mountYawDeg))
        poseStack.mulPose(Axis.XP.rotationDegrees(lookPitchDeg))
        poseStack.mulPose(Axis.ZP.rotationDegrees(180f))

        anchorTransform?.let {
            poseStack.mulPoseMatrix(it)
            poseStack.last().normal().mul(Matrix3f(it))
        }

        val flare = instance.getBone("flare")
        val flag = flare != null
        if (flag) {
            flare.visible = false
        }

        instance.renderToBuffer(
            poseStack,
            buffer,
            RenderType.entityCutout(getTextureLocation(entity)),
            BedrockModelRenderTypes.polyMeshCutout(getTextureLocation(entity)),
            packedLight,
            OverlayTexture.NO_OVERLAY,
            1f, 1f, 1f, 1f,
            mountDisplay
        )

        val texture = entity.getEmissiveTexture()
        if (texture != null) {
            instance.renderToBuffer(
                poseStack,
                buffer,
                RenderType.entityCutout(getTextureLocation(entity)),
                BedrockModelRenderTypes.polyMeshCutout(getTextureLocation(entity)),
                packedLight,
                OverlayTexture.NO_OVERLAY,
                1f, 1f, 1f, 1f,
                mountDisplay
            )
        }

        val flag2 = if (entity is FastThrowableProjectile) {
            entity.syncedTick > entity.getFlareHiddenTicks()
        } else {
            entity.tickCount > entity.getFlareHiddenTicks()
        }

        if (flag && flag2) {
            flare.visible = true
            flare.rotation.mul(Axis.ZP.rotationDegrees(2.5f * (Math.random().toFloat() - 0.5f)))
            flare.xScale = ((2 * Math.random() - 1) * 0.4f + 1.6).toFloat()
            flare.yScale = ((2 * Math.random() - 1) * 0.4f + 1.6).toFloat()
            flare.zScale = ((2 * Math.random() - 1) * 0.4f + 1.6).toFloat()
            instance.renderSingleBonePass(
                poseStack,
                instance.getIndex("flare"),
                buffer.getBuffer(RenderType.eyes(FLARE_TEXTURE)),
                packedLight,
                OverlayTexture.NO_OVERLAY,
                1f, 1f, 1f, 1f,
                true,
                false
            )
        }

        poseStack.popPose()
    }

    private fun mountAnchorTransform(instance: BakedModelInstance, anchorBone: String): Matrix4f? {
        val bone = instance.getBone(anchorBone) ?: return null
        val pivot = bone.definition()
        val inverse = Matrix4f(bone.getGlobalTransform(instance)).invert()
        return Matrix4f()
            .translate(-pivot.pivotX(), -pivot.pivotY(), -pivot.pivotZ())
            .mul(inverse)
    }

    companion object {
        val BLENDER: EulerAdditiveBlender = SimpleEulerAdditiveBlender(ZYXBoneTransformFactory()) { ArrayPoseBuilder() }
        val FLARE_TEXTURE = loc("textures/bedrock/projectile/flare.png")
    }
}
