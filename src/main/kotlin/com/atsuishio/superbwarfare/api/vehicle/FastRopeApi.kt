package com.atsuishio.superbwarfare.api.vehicle

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.entity.vehicle.fastrope.FastRopeEntity
import com.atsuishio.superbwarfare.network.message.send.FastRopeMessage
import com.atsuishio.superbwarfare.network.message.send.RopeAction
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Player
import org.jetbrains.annotations.ApiStatus

/** 索降接口，修改操作仅允许在服务端主线程调用 */
@ApiStatus.AvailableSince("0.8.10")
object FastRopeApi {
    @JvmStatic
    fun getRope(player: Player): FastRopeEntity? = getRope(player as LivingEntity)

    @JvmStatic
    fun getRope(player: LivingEntity): FastRopeEntity? = when (val vehicle = player.vehicle) {
        is FastRopeEntity -> vehicle
        is VehicleEntity -> FastRopeEntity.owned(player, vehicle)
        else -> null
    }

    /** 为非玩家乘客放绳，就绪后自动下降，出口占用或路径无效时返回 false */
    @JvmStatic
    fun deploy(rider: LivingEntity): Boolean {
        if (rider is ServerPlayer) return deploy(rider)
        val vehicle = rider.vehicle as? VehicleEntity ?: return false
        if (rider is Player || rider.level().isClientSide) return false
        check(rider.server?.isSameThread == true)
        return FastRopeEntity.deploy(rider, vehicle, vehicle.getSeatIndex(rider)) == FastRopeEntity.Deployment.STARTED
    }

    @JvmStatic
    fun deploy(player: ServerPlayer): Boolean = request(player, RopeAction.DEPLOY)

    @JvmStatic
    fun retract(player: ServerPlayer): Boolean = request(player, RopeAction.RETRACT)

    @JvmStatic
    fun start(player: ServerPlayer): Boolean = request(player, RopeAction.START)

    @JvmStatic
    fun release(player: ServerPlayer): Boolean = request(player, RopeAction.RELEASE)

    private fun request(player: ServerPlayer, action: RopeAction): Boolean {
        check(player.serverLevel().server.isSameThread)
        val vehicle = player.vehicle ?: return false
        val rope = getRope(player)
        val before = rope?.getPhase()
        val seat = (vehicle as? VehicleEntity)?.getSeatIndex(player) ?: -1
        FastRopeEntity.handle(player, FastRopeMessage(action, vehicle.id, seat, rope?.id ?: -1))
        return when (action) {
            RopeAction.DEPLOY -> rope == null && getRope(player) != null
            RopeAction.RETRACT -> before != FastRopeEntity.Phase.RETRACTING &&
                rope?.getPhase() == FastRopeEntity.Phase.RETRACTING
            RopeAction.START -> vehicle is VehicleEntity && player.vehicle is FastRopeEntity
            RopeAction.RELEASE -> vehicle is FastRopeEntity && player.vehicle !== vehicle
        }
    }
}
