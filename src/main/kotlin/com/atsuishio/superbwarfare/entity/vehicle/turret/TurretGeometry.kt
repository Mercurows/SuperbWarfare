package com.atsuishio.superbwarfare.entity.vehicle.turret

import net.minecraft.world.phys.Vec3

/**
 * 从炮塔/炮管模型骨骼推导出的炮塔几何（载具数据坐标，方块）。
 *
 * `pivot` 取自 `YawBone` 的绑定 pivot，`barrelPos` 取自 `PitchBone` 与 `YawBone`
 * 的 pivot 差值，`mountPitch`/`mountRoll` 取自 `YawBone` 的绑定旋转。
 */
data class TurretGeometry(
    val pivot: Vec3,
    val barrelPos: Vec3?,
    val mountPitch: Float,
    val mountRoll: Float
)
