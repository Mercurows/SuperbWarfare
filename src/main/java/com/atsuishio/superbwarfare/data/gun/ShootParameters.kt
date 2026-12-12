package com.atsuishio.superbwarfare.data.gun

import net.minecraft.server.level.ServerLevel
import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.Vec3
import java.util.*

/**
 * 开火参数
 * 
 * @param ammoSupplier   弹药提供者
 * @param shooter        射击者
 * @param level          ServerLevel
 * @param shootPosition  子弹位置
 * @param shootDirection 射击方向
 * @param data           GunData
 * @param spread         子弹散布
 * @param zoom           是否开镜
 * @param targetEntityUUID           已锁定实体UUID
 * @param targetPos           已锁定位置
 * @param power          射击力度，用于蓄力类型
 * @param mounted        是否属于挂载武器
 * @param vehicleSlot    齐射展开后的实际发射点下标；普通射击为 null
 */
@JvmRecord
data class ShootParameters @JvmOverloads constructor(
    @JvmField val ammoSupplier: Entity?,
    @JvmField val shooter: Entity?,
    @JvmField val level: ServerLevel,
    @JvmField val shootPosition: Vec3,
    @JvmField val shootDirection: Vec3,
    @JvmField val data: GunData,
    @JvmField val spread: Double,
    @JvmField val zoom: Boolean,
    @JvmField val targetEntityUUID: UUID?,
    @JvmField val targetPos: Vec3?,
    @JvmField val power: Double = 1.0,
    @JvmField val mounted: Boolean = false,
    @JvmField val vehicleSlot: Int? = null,
)
