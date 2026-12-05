package com.atsuishio.superbwarfare.client.renderer.projectile

import com.atsuishio.superbwarfare.Mod.Companion.loc
import com.atsuishio.superbwarfare.client.renderer.entity.MountDisplayAnchors
import com.atsuishio.superbwarfare.client.renderer.entity.MountDisplayRenderer
import com.atsuishio.superbwarfare.entity.projectile.Tm62Entity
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

class Tm62Renderer(renderManager: EntityRendererProvider.Context) :
    EntityRenderer<Tm62Entity>(renderManager), MountDisplayRenderer {
    override fun render(
        entityIn: Tm62Entity,
        entityYaw: Float,
        partialTicks: Float,
        poseStack: PoseStack,
        bufferIn: MultiBufferSource,
        packedLightIn: Int
    ) {
        renderTm62(entityIn, partialTicks, poseStack, bufferIn, packedLightIn, null)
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
        val tm62 = entity as? Tm62Entity ?: return
        renderTm62(tm62, partialTick, poseStack, buffer, packedLight, anchorBone)
    }

    private fun renderTm62(
        entityIn: Tm62Entity,
        partialTicks: Float,
        poseStack: PoseStack,
        bufferIn: MultiBufferSource,
        packedLightIn: Int,
        anchorBone: String?
    ) {
        val instance = entityIn.modelInstance ?: return

        poseStack.pushPose()

        poseStack.mulPose(Axis.YP.rotationDegrees(-Mth.lerp(partialTicks, entityIn.yRotO, entityIn.yRot) + 180f))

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

    override fun getTextureLocation(pEntity: Tm62Entity): ResourceLocation {
        return TEXTURE
    }

    override fun shouldShowName(pEntity: Tm62Entity): Boolean {
        return false
    }

    companion object {
        val TEXTURE = loc("textures/bedrock/projectile/tm_62.png")
    }
}
