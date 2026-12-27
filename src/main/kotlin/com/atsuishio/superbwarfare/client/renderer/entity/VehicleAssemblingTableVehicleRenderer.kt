package com.atsuishio.superbwarfare.client.renderer.entity

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.renderer.entity.EntityRendererProvider

class VehicleAssemblingTableVehicleRenderer(manager: EntityRendererProvider.Context) : BasicVehicleRenderer(manager) {
    override fun rotateVehicleAxis(entity: VehicleEntity, poseStack: PoseStack, entityYaw: Float, partialTicks: Float) {
        super.rotateVehicleAxis(entity, poseStack, entityYaw, partialTicks)
        // The block mesh is authored about (-0.5, 0, 0.5) in renderer coordinates.
        poseStack.translate(0.5, 0.0, -0.5)
    }
}
