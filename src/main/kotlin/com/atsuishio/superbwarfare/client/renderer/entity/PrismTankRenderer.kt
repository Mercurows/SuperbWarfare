package com.atsuishio.superbwarfare.client.renderer.entity

import com.atsuishio.superbwarfare.client.model.entity.VehicleModelInstance
import com.atsuishio.superbwarfare.entity.vehicle.PrismTankEntity
import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.renderer.entity.EntityRendererProvider

class PrismTankRenderer(manager: EntityRendererProvider.Context) : GeoVehicleRenderer<PrismTankEntity>(manager) {

    override fun transformCustomModelPart(
        entity: PrismTankEntity,
        instance: VehicleModelInstance,
        poseStack: PoseStack,
        entityYaw: Float,
        partialTicks: Float
    ) {
        super.transformCustomModelPart(entity, instance, poseStack, entityYaw, partialTicks)

        val fanL = instance.getBone("move_fanL")
        val fanR = instance.getBone("move_fanR")

        val rot = (System.currentTimeMillis() % 36000000) / 75f

        fanL?.rotation?.rotationY(rot)
        fanR?.rotation?.rotationY(rot)
    }
}
