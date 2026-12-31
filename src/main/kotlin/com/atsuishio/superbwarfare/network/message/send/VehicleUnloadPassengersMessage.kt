package com.atsuishio.superbwarfare.network.message.send

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.entity.vehicle.fastrope.FastRopeQueue
import com.atsuishio.superbwarfare.ksp.annotation.RegisterPacket
import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.network.ServerPacketPayload
import kotlinx.serialization.Serializable

/**
 * 驾驶员卸载乘客，飞行时由可索降座位自动放绳运送生物
 * - unloadAll = true：双击卸载全部乘客
 * - unloadAll = false：按住时每秒卸载最后一位乘客
 */
@RegisterPacket
@Serializable
data class VehicleUnloadPassengersMessage(val unloadAll: Boolean = false) : ServerPacketPayload() {

    override fun PayloadContext.handler() {
        val player = sender()
        val vehicle = player.vehicle as? VehicleEntity ?: return

        // 仅主驾驶可以卸载乘客
        if (vehicle.firstPassenger != player) return

        if (unloadAll) {
            // 收集除主驾驶以外的所有乘客并让其下车
            val passengers = vehicle.passengers.toList()
            for (passenger in passengers) {
                if (passenger != player) {
                    FastRopeQueue.unload(player, vehicle, passenger)
                }
            }
        } else {
            // 找到序号最靠后的乘客（非主驾驶）并让其下车
            val passengers = vehicle.passengers.toList()
            val lastPassenger = passengers.lastOrNull { it != player }
            if (lastPassenger != null) FastRopeQueue.unload(player, vehicle, lastPassenger)
        }
    }
}
