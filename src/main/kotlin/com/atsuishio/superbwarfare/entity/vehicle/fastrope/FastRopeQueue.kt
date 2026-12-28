package com.atsuishio.superbwarfare.entity.vehicle.fastrope

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.entity.vehicle.remote.RCOperatorBodyEntity
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Player

/** 仅保存驾驶员本次卸载时被相邻绳索占用的座位，不对新乘客执行旧指令 */
internal class FastRopeQueue(private val driver: ServerPlayer) {
    private val waiting = linkedMapOf<Int, LivingEntity>()

    companion object {
        @JvmStatic
        fun unload(driver: ServerPlayer, vehicle: VehicleEntity, passenger: Entity) {
            if (passenger.vehicle !== vehicle || passenger === driver || passenger is RCOperatorBodyEntity) return
            val seat = vehicle.getSeatIndex(passenger)
            if (passenger is LivingEntity && passenger !is Player && FastRopeEntity.owned(passenger, vehicle) != null) return
            if (passenger !is LivingEntity || passenger is Player || !vehicle.isStableForFastRope() ||
                vehicle.getFastRopeBone(seat) == null) {
                passenger.stopRiding()
                return
            }
            if (FastRopeEntity.deploy(passenger, vehicle, seat) == FastRopeEntity.Deployment.BUSY) {
                val queue = vehicle.fastRopeQueue?.takeIf { it.driver === driver }
                    ?: FastRopeQueue(driver).also { vehicle.fastRopeQueue = it }
                queue.waiting[seat] = passenger
            }
        }
    }

    fun tick(vehicle: VehicleEntity): Boolean {
        if (vehicle.firstPassenger !== driver || !driver.isAlive || !vehicle.isStableForFastRope()) return false
        if (vehicle.tickCount % 5 != 0) return true
        waiting.entries.removeIf { (seat, passenger) ->
            passenger.vehicle !== vehicle || !passenger.isAlive || vehicle.getSeatIndex(passenger) != seat ||
                FastRopeEntity.owned(passenger, vehicle) != null ||
                FastRopeEntity.deploy(passenger, vehicle, seat) != FastRopeEntity.Deployment.BUSY
        }
        return waiting.isNotEmpty()
    }
}
