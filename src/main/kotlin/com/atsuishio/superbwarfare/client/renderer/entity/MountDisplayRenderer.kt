package com.atsuishio.superbwarfare.client.renderer.entity

import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.world.entity.Entity

/**
 * 载具挂载系统：挂载显示实体渲染器实现此接口后，可以把显示模型内部的“挂载定位骨骼”
 * （默认 `mounted_pos`，见 [com.atsuishio.superbwarfare.data.vehicle.VehicleMountDefinition.Display.mountBone]）
 * 对齐到载具挂载骨骼原点。
 *
 * 没有实现此接口的渲染器（例如原版物品模型）会退化为旧行为：只按 [VehicleMountDefinition.Display.offset] 定位。
 */
interface MountDisplayRenderer {
    fun renderWithMountAnchor(
        entity: Entity,
        yaw: Float,
        partialTick: Float,
        poseStack: PoseStack,
        buffer: MultiBufferSource,
        packedLight: Int,
        anchorBone: String,
    )
}
