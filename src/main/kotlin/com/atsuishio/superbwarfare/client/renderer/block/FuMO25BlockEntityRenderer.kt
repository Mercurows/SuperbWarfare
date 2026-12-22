package com.atsuishio.superbwarfare.client.renderer.block

import com.atsuishio.superbwarfare.Mod.Companion.loc
import com.atsuishio.superbwarfare.block.entity.FuMO25BlockEntity
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.math.Axis
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.RenderType
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer

class FuMO25BlockEntityRenderer : BlockEntityRenderer<FuMO25BlockEntity> {
    override fun render(
        blockEntity: FuMO25BlockEntity,
        partialTick: Float,
        poseStack: PoseStack,
        buffer: MultiBufferSource,
        packedLight: Int,
        packedOverlay: Int
    ) {
        val instance = blockEntity.modelInstance ?: return
        val bone = instance.getBone("rolling") ?: return

        poseStack.pushPose()

        instance.resetPose()

        poseStack.translate(0.5, 0.0, 0.5)

        poseStack.mulPose(Axis.YN.rotationDegrees(blockEntity.facingYaw))
        bone.rotation.mul(Axis.YN.rotationDegrees(blockEntity.interpolatedAngle(partialTick)))

        instance.renderToBuffer(
            poseStack,
            buffer.getBuffer(RenderType.entityTranslucent(TEXTURE)),
            packedLight,
            packedOverlay
        )

        poseStack.popPose()
    }

    override fun getViewDistance(): Int {
        return 256
    }

    companion object {
        val TEXTURE = loc("textures/bedrock/block/fumo_25.png")
        val MODEL = loc("models/bedrock/block/fumo_25.geo.json")
    }
}
