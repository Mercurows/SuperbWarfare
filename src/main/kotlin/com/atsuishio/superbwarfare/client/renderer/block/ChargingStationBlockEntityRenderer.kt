package com.atsuishio.superbwarfare.client.renderer.block

import com.atsuishio.superbwarfare.block.ChargingStationBlock
import com.atsuishio.superbwarfare.block.entity.ChargingStationBlockEntity
import com.atsuishio.superbwarfare.client.renderer.ModRenderTypes
import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.renderer.LevelRenderer
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.api.distmarker.OnlyIn

@OnlyIn(Dist.CLIENT)
class ChargingStationBlockEntityRenderer : BlockEntityRenderer<ChargingStationBlockEntity> {
    override fun render(
        pBlockEntity: ChargingStationBlockEntity,
        pPartialTick: Float,
        pPoseStack: PoseStack,
        pBuffer: MultiBufferSource,
        pPackedLight: Int,
        pPackedOverlay: Int
    ) {
        if (!pBlockEntity.blockState.getValue(ChargingStationBlock.SHOW_RANGE)) return

        val bounds = AABB(BlockPos.ZERO).inflate(ChargingStationBlockEntity.CHARGE_RADIUS.toDouble())
        LevelRenderer.renderLineBox(
            pPoseStack, pBuffer.getBuffer(ModRenderTypes.CONTAINER_OUTLINE), bounds.inflate(0.002),
            0f, 1f, 0f, 1f
        )
    }

    override fun shouldRenderOffScreen(pBlockEntity: ChargingStationBlockEntity): Boolean {
        return true
    }

    override fun shouldRender(pBlockEntity: ChargingStationBlockEntity, pCameraPos: Vec3): Boolean {
        return true
    }
}
