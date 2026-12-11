package com.atsuishio.superbwarfare.client.renderer.entity

import com.atsuishio.superbwarfare.client.model.entity.VehicleModelInstance
import com.atsuishio.superbwarfare.entity.vehicle.MortarEntity
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.math.Axis
import net.minecraft.client.renderer.entity.EntityRendererProvider
import net.minecraft.util.Mth
import net.minecraft.world.phys.Vec3

class MortarRenderer(manager: EntityRendererProvider.Context) : BasicVehicleRenderer(manager) {

    override fun transformCustomModelPart(
        entity: VehicleEntity,
        instance: VehicleModelInstance,
        poseStack: PoseStack,
        entityYaw: Float,
        partialTicks: Float
    ) {
        super.transformCustomModelPart(entity, instance, poseStack, entityYaw, partialTicks)
        val monitor = instance.getBone("move_monitor")

        monitor?.visible = entity.entityData.get(MortarEntity.INTELLIGENT)

        val turret = entity.turretRuntime("main") ?: return
        val jiaojia = instance.getBone("move_jiaojia")
        val pitch = -Mth.lerp(partialTicks, turret.pitchO, turret.pitch)

        jiaojia?.rotation?.rotationX(-2 * ((pitch - (10 - pitch * 0.1f)) * Mth.DEG_TO_RAD))
    }
}
