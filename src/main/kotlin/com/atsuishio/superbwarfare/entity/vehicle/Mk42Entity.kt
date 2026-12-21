package com.atsuishio.superbwarfare.entity.vehicle

import com.atsuishio.superbwarfare.entity.vehicle.base.ArtilleryEntity
import net.minecraft.world.entity.EntityType
import net.minecraft.world.level.Level

class Mk42Entity(type: EntityType<Mk42Entity>, world: Level) : ArtilleryEntity(type, world) {
    override fun canBind() = true

    /**
     * 原生根刚体是完整六自由度刚体，因此其呈现必须使用 BODY_Q* 四元数通道与
     * 球面插值，而不能退回原版的偏航/俯仰欧拉角。
     */
    override fun usesQuaternionBody(): Boolean = true

    /**
     * 固定炮台没有客户端物理预测。不得把本地炮手视为可保留自身预测车体位姿的
     * 本地驾驶员。
     */
    override fun isLocalPilot(): Boolean = false
}
