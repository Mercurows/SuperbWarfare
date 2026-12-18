package com.atsuishio.superbwarfare.client.renderer.entity

import com.atsuishio.superbwarfare.client.model.entity.VehicleModelInstance
import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelSide
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.renderer.entity.EntityRendererProvider

class WheelChairRenderer(manager: EntityRendererProvider.Context) : BasicVehicleRenderer(manager) {
    init {
        this.shadowRadius = 0.5f
    }

    override fun transformCustomModelPart(
        entity: VehicleEntity,
        instance: VehicleModelInstance,
        poseStack: PoseStack,
        entityYaw: Float,
        partialTicks: Float
    ) {
        fun wheel(name: String, side: WheelSide, index: Int) {
            val state = wheelState(side, index) ?: return
            val bone = instance.getBone(name) ?: return
            bone.y = bone.definition().pivotY() * 16f + state.suspensionTravel * 16f
            WheelBonePose.applyPhysical(bone.rotation, state.spin, state.steeringAngle)
        }
        wheel("w_lr", WheelSide.LEFT, 0)
        wheel("w_rr", WheelSide.RIGHT, 0)
        wheel("w_lb", WheelSide.LEFT, 1)
        wheel("w_rb", WheelSide.RIGHT, 1)
    }
}
