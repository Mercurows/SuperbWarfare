package com.atsuishio.superbwarfare.client.renderer.entity

import com.atsuishio.superbwarfare.client.model.entity.VehicleModelInstance
import com.atsuishio.superbwarfare.entity.vehicle.MortarEntity
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.renderer.entity.EntityRendererProvider
import net.minecraft.util.Mth
import kotlin.math.acos
import kotlin.math.atan2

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
        val jiaojia = instance.getBone("move_jiaojia") ?: return

        val elevation = Mth.clamp(
            -Mth.lerp(partialTicks, turret.pitchO, turret.pitch),
            turret.renderMinPitch,
            turret.renderMaxPitch
        )

        jiaojia.rotation.rotationX(bipodRotationDegrees(elevation) * Mth.DEG_TO_RAD)
    }

    private fun bipodRotationDegrees(elevation: Float): Float {
        val rad = elevation * Mth.DEG_TO_RAD
        val pivotHeight = BARREL_PIVOT_Y + JIA_PIVOT_OFFSET_Y * Mth.cos(rad) - JIA_PIVOT_OFFSET_Z * Mth.sin(rad)
        val reach = pivotHeight - GROUND_Y

        for (index in FOOT_CONTACT_CORNERS.indices) {
            val cornerY = FOOT_CONTACT_CORNERS[index].first
            val cornerZ = FOOT_CONTACT_CORNERS[index].second
            val length = Mth.sqrt(cornerY * cornerY + cornerZ * cornerZ)
            if (reach > length) continue

            val delta = atan2(cornerZ, cornerY)
            val offset = acos(Mth.clamp(-reach / length, -1f, 1f))
            val phi = Mth.wrapDegrees((delta - offset) * Mth.RAD_TO_DEG)
            if (phi >= 0f) continue
            val sinSign = Mth.sin((phi + PAD_BIND_TILT) * Mth.DEG_TO_RAD)
            if ((sinSign > 0f) == (index == 1)) return phi - elevation
        }

        val delta = atan2(FOOT_CONTACT_CORNERS[0].second, FOOT_CONTACT_CORNERS[0].first)
        return Mth.wrapDegrees((delta + Mth.PI) * Mth.RAD_TO_DEG) - elevation
    }
}

private const val BARREL_PIVOT_Y = 0.2f
private const val JIA_PIVOT_OFFSET_Y = -0.1883675f
private const val JIA_PIVOT_OFFSET_Z = -0.98409375f
private const val GROUND_Y = -0.003308f
private const val PAD_BIND_TILT = 77.5f
private val FOOT_CONTACT_CORNERS = arrayOf(
    0.04371695f to 1.1448976f,
    -0.0478108f to 1.1246064f
)
