package com.atsuishio.superbwarfare.client.renderer.entity

import com.atsuishio.superbwarfare.Mod.Companion.loc
import com.atsuishio.superbwarfare.entity.projectile.Blu43Entity
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.math.Axis
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.RenderType
import net.minecraft.client.renderer.entity.EntityRenderer
import net.minecraft.client.renderer.entity.EntityRendererProvider
import net.minecraft.client.renderer.texture.OverlayTexture
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.Entity

class Blu43Renderer(renderManager: EntityRendererProvider.Context) :
    EntityRenderer<Blu43Entity>(renderManager), MountDisplayRenderer {
    override fun getTextureLocation(pEntity: Blu43Entity): ResourceLocation {
        return TEXTURE
    }

    override fun render(
        entityIn: Blu43Entity,
        entityYaw: Float,
        pPartialTick: Float,
        poseStack: PoseStack,
        bufferIn: MultiBufferSource,
        packedLightIn: Int
    ) {
        renderBlu43(entityIn, entityYaw, poseStack, bufferIn, packedLightIn, null)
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
        val blu43 = entity as? Blu43Entity ?: return
        renderBlu43(blu43, yaw, poseStack, buffer, packedLight, anchorBone)
    }

    private fun renderBlu43(
        entityIn: Blu43Entity,
        entityYaw: Float,
        poseStack: PoseStack,
        bufferIn: MultiBufferSource,
        packedLightIn: Int,
        anchorBone: String?
    ) {
        val instance = entityIn.modelInstance ?: return

        poseStack.pushPose()

        poseStack.mulPose(Axis.YP.rotationDegrees(-entityYaw + 180f))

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

    companion object {
        val TEXTURE = loc("textures/bedrock/projectile/blu_43.png")
    }
}
