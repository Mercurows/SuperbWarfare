package com.atsuishio.superbwarfare.client.renderer.entity

import com.atsuishio.superbwarfare.client.model.entity.VehicleModelInstance
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.event.ClientEventHandler
import com.atsuishio.superbwarfare.tools.localPlayer
import com.atsuishio.superbwarfare.tools.options
import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.CameraType
import net.minecraft.client.renderer.entity.EntityRendererProvider
import net.minecraft.util.Mth

class BradleyRenderer(manager: EntityRendererProvider.Context) : BasicVehicleRenderer(manager) {

    override fun transformCustomModelPart(
        entity: VehicleEntity,
        instance: VehicleModelInstance,
        poseStack: PoseStack,
        entityYaw: Float,
        partialTicks: Float
    ) {
        super.transformCustomModelPart(entity, instance, poseStack, entityYaw, partialTicks)

        val guangDian = instance.getBone("move_guangdian")
        val rot = Mth.clamp(-entity.getTurretPitch(0, partialTicks), entity.turretMinPitch, entity.turretMaxPitch) * Mth.DEG_TO_RAD
        guangDian?.rotation?.rotationX(rot)

        val player = localPlayer
        val hide = player != null && entity === player.vehicle && entity.getFirstPassenger() !== player && entity.hasWeapon(entity.getSeatIndex(player)) && (options.cameraType == CameraType.FIRST_PERSON || ClientEventHandler.zoomVehicle)

        val base = instance.getBone("base")
        val track = instance.getBone("move_Track")

        base?.visible = !hide
        track?.visible = !hide
    }
}
