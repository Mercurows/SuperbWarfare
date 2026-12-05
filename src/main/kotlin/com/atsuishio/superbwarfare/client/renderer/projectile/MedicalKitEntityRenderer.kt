package com.atsuishio.superbwarfare.client.renderer.projectile

import com.atsuishio.superbwarfare.Mod.Companion.loc
import com.atsuishio.superbwarfare.client.renderer.entity.MountDisplayAnchors
import com.atsuishio.superbwarfare.client.renderer.entity.MountDisplayRenderer
import com.atsuishio.superbwarfare.entity.projectile.MedicalKitEntity
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.math.Axis
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.RenderType
import net.minecraft.client.renderer.entity.EntityRenderer
import net.minecraft.client.renderer.entity.EntityRendererProvider
import net.minecraft.client.renderer.texture.OverlayTexture
import net.minecraft.resources.ResourceLocation
import net.minecraft.util.Mth
import net.minecraft.world.entity.Entity

class MedicalKitEntityRenderer(renderManager: EntityRendererProvider.Context) :
    EntityRenderer<MedicalKitEntity>(renderManager), MountDisplayRenderer {
    init {
        this.shadowRadius = 0f
    }

    override fun shouldShowName(pEntity: MedicalKitEntity): Boolean {
        return false
    }

    override fun render(
        entityIn: MedicalKitEntity,
        entityYaw: Float,
        partialTicks: Float,
        poseStack: PoseStack,
        bufferIn: MultiBufferSource,
        packedLightIn: Int
    ) {
        renderMedicalKit(entityIn, entityYaw, partialTicks, poseStack, bufferIn, packedLightIn, null)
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
        val kit = entity as? MedicalKitEntity ?: return
        renderMedicalKit(kit, yaw, partialTick, poseStack, buffer, packedLight, anchorBone)
    }

    private fun renderMedicalKit(
        entityIn: MedicalKitEntity,
        entityYaw: Float,
        partialTicks: Float,
        poseStack: PoseStack,
        bufferIn: MultiBufferSource,
        packedLightIn: Int,
        anchorBone: String?
    ) {
        val instance = entityIn.modelInstance ?: return

        poseStack.pushPose()
        if (entityIn.deltaMovement.lengthSqr() > 0) {
            poseStack.mulPose(Axis.YP.rotationDegrees(-entityYaw + 180f))
            poseStack.mulPose(Axis.XP.rotationDegrees(Mth.lerp(partialTicks, entityIn.xRotO, entityIn.xRot) + 90))
        }

        // 载具挂载显示：应用 mounted_pos 的位置与角度
        if (anchorBone != null) {
            MountDisplayAnchors.apply(poseStack, instance, anchorBone)
        }

        val renderType = RenderType.entityTranslucent(getTextureLocation(entityIn))
        val vertexConsumer = bufferIn.getBuffer(renderType)

        instance.renderToBuffer(
            poseStack,
            vertexConsumer,
            packedLightIn,
            OverlayTexture.NO_OVERLAY,
            1f, 1f, 1f, 1f,
            anchorBone != null
        )

        poseStack.popPose()
    }

    override fun getTextureLocation(pEntity: MedicalKitEntity): ResourceLocation {
        return TEXTURE
    }

    companion object {
        val TEXTURE = loc("textures/bedrock/projectile/medical_kit.png")
    }
}
