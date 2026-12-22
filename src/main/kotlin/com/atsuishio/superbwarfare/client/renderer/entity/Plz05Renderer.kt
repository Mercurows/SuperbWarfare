package com.atsuishio.superbwarfare.client.renderer.entity

import com.atsuishio.superbwarfare.client.model.entity.VehicleModelInstance
import com.atsuishio.superbwarfare.entity.vehicle.base.ArtilleryEntity
import com.atsuishio.superbwarfare.tools.localPlayer
import com.atsuishio.superbwarfare.tools.options
import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.CameraType
import net.minecraft.client.renderer.entity.EntityRendererProvider
import net.minecraft.util.Mth

class Plz05Renderer(manager: EntityRendererProvider.Context) : BasicArtilleryRenderer(manager) {

    override fun transformCustomModelPart(
        entity: ArtilleryEntity,
        instance: VehicleModelInstance,
        poseStack: PoseStack,
        entityYaw: Float,
        partialTicks: Float
    ) {
        super.transformCustomModelPart(entity, instance, poseStack, entityYaw, partialTicks)

        val tiTop1 = instance.getBone("move_titop1")
        tiTop1?.visible = !(entity.controlsAnyTurret(entity.getSeatIndex(localPlayer)) && options.cameraType == CameraType.FIRST_PERSON)

        // barrel pitch 已由统一 turret 循环做 partialTicks 插值；这里只处理 lock 固定角，
        // 避免用当前 tick 角度覆盖插值造成抽帧。
        if (entity.lockTurret) {
            instance.getBone("barrel")?.rotation?.rotationX(1.2f * Mth.DEG_TO_RAD)
        }
    }
}
