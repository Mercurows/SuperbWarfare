package com.atsuishio.superbwarfare.client.renderer.entity

import com.atsuishio.superbwarfare.client.model.entity.VehicleModelInstance
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.entity.EntityRendererProvider

class WaveforceTowerRenderer(manager: EntityRendererProvider.Context) : BasicAutoAimableRenderer(manager) {

    @Suppress("unused")
    var energy0: Float = 0f

    override fun renderEmissive(
        entity: VehicleEntity,
        instance: VehicleModelInstance,
        yaw: Float,
        partialTick: Float,
        poseStack: PoseStack,
        buffer: MultiBufferSource,
        packedLight: Int
    ) {
        if (entity.energy <= 0 || entity.automation?.active != true) return
        super.renderEmissive(entity, instance, yaw, partialTick, poseStack, buffer, packedLight)
    }
}
