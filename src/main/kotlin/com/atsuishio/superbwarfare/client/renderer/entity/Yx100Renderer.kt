package com.atsuishio.superbwarfare.client.renderer.entity

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.client.model.entity.VehicleModelInstance
import com.atsuishio.superbwarfare.client.renderer.ModRenderTypes
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.entity.EntityRendererProvider
import net.minecraft.client.renderer.texture.OverlayTexture

class Yx100Renderer(manager: EntityRendererProvider.Context) : BasicVehicleRenderer(manager) {

    override fun renderCustomPart(
        entity: VehicleEntity,
        instance: VehicleModelInstance,
        poseStack: PoseStack,
        entityYaw: Float,
        partialTicks: Float,
        buffer: MultiBufferSource,
        packedLight: Int
    ) {
        super.renderCustomPart(entity, instance, poseStack, entityYaw, partialTicks, buffer, packedLight)

        instance.renderToBuffer(
            poseStack,
            buffer.getBuffer(ModRenderTypes.LASER.apply(MUZZLE_GLOW)),
            packedLight,
            OverlayTexture.NO_OVERLAY
        )
    }

    companion object {
        val MUZZLE_GLOW = Mod.loc("textures/bedrock/vehicle/yx_100_glow.png")
    }
}
