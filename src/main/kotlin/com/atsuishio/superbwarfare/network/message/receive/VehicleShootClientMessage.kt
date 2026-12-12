package com.atsuishio.superbwarfare.network.message.receive

import com.atsuishio.superbwarfare.api.event.ClientVehicleFireEvent
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.ksp.annotation.RegisterPacket
import com.atsuishio.superbwarfare.network.ClientPacketPayload
import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.serialization.kserializer.SerializedUUID
import com.atsuishio.superbwarfare.tools.EntityFindUtil
import com.atsuishio.superbwarfare.tools.camelToSnake
import com.atsuishio.superbwarfare.tools.localPlayer
import com.atsuishio.superbwarfare.tools.postEvent
import kotlinx.serialization.Serializable

@RegisterPacket
@Serializable
data class VehicleShootClientMessage(
    val shooter: SerializedUUID,
    val vehicle: SerializedUUID,
    val index: Int,
    val weaponName: String = "",
    /**
     * 只播放装填/上膛动画，并不代表载具真的开火了（例如迫击炮的装填）。
     *
     * 此时不派发 [ClientVehicleFireEvent]，避免枪口闪光等开火效果在装填阶段被误触发；
     * 真正的开火效果应当由实际发射（如弹丸加入世界时的发射闪光）负责。
     */
    val animationOnly: Boolean = false,
    /** 武器数据 `Animations.Fire` 里配置的开火动画名；为空时回退到按武器名推导 */
    val animationName: String? = null
) : ClientPacketPayload() {

    override fun PayloadContext.handler() {
        val player = localPlayer ?: return

        val s = EntityFindUtil.findPlayer(player.level(), shooter.toString())
        val v = EntityFindUtil.findEntity(player.level(), vehicle.toString())

        if (v is VehicleEntity) {
            val name = weaponName.ifEmpty { null }
            if (name != null) v.boneRuntime.fire(name, index, animationName)
            if (animationOnly) {
                // 仅动画：直接驱动动画实例，不派发开火事件
                if (name != null) v.getAnimationInstance()?.fire(name.camelToSnake(), index, animationName)
            } else {
                val resolvedShooter = s ?: player
                postEvent(ClientVehicleFireEvent(v, resolvedShooter, index, name, animationName))
            }
        }
    }
}
