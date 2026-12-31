package com.atsuishio.superbwarfare.event

import com.atsuishio.superbwarfare.compat.controllable.ControllableCompatHolder
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.entity.vehicle.fastrope.FastRopeEntity
import com.atsuishio.superbwarfare.init.ModKeyMappings
import com.atsuishio.superbwarfare.network.message.send.FastRopeMessage
import com.atsuishio.superbwarfare.network.message.send.RopeAction
import com.atsuishio.superbwarfare.tools.mc
import com.atsuishio.superbwarfare.tools.sendPacketToServer
import net.minecraft.network.chat.Component
import net.minecraft.world.entity.player.Player

object FastRopeInput {
    private var confirming = -1
    private var previousRide = -1
    private var held = false
    private var pending = 0

    fun toggle(player: Player, vehicle: VehicleEntity) {
        if (pending > 0) return
        val rope = FastRopeEntity.owned(player, vehicle)
        val action = if (rope == null) RopeAction.DEPLOY else RopeAction.RETRACT
        sendPacketToServer(FastRopeMessage(action, vehicle.id, vehicle.getSeatIndex(player), rope?.id ?: -1))
        pending = 8
        confirming = -1
        ClientEventHandler.dismountCountdown = 0
    }

    fun dismount(player: Player, vehicle: VehicleEntity): Boolean {
        val rope = FastRopeEntity.owned(player, vehicle)
        if (rope == null) {
            if (confirming != -1) {
                confirming = -1
                ClientEventHandler.dismountCountdown = 0
            }
            return pending > 0
        }
        if (rope.getPhase() != FastRopeEntity.Phase.READY) return true
        if (confirming != rope.id || ClientEventHandler.dismountCountdown <= 0) {
            confirming = rope.id
            ClientEventHandler.dismountCountdown = 20
            player.displayClientMessage(Component.translatable("tips.superbwarfare.fast_rope.confirm",
                ModKeyMappings.DISMOUNT.translatedKeyMessage), true)
        } else {
            sendPacketToServer(FastRopeMessage(RopeAction.START, vehicle.id, vehicle.getSeatIndex(player), rope.id))
            ClientEventHandler.stopVehicleReloadSound(player)
            ClientEventHandler.dismountCountdown = 0
            confirming = -1
            pending = 10
        }
        return true
    }

    fun tick(player: Player?, active: Boolean) {
        if (pending > 0) pending--
        val vehicle = player?.vehicle
        if (vehicle !is FastRopeEntity) {
            previousRide = -1
            if (vehicle !is VehicleEntity) {
                pending = 0
                confirming = -1
            }
            return
        }
        val release = if (ModKeyMappings.DISMOUNT.key == mc.options.keyShift.key) {
            ModKeyMappings.FAST_ROPE
        } else ModKeyMappings.DISMOUNT
        val down = release.isDown || (ControllableCompatHolder.isControllerInUse() &&
            ControllableCompatHolder.vehicleDismountDown())
        if (active && down && !held && previousRide == vehicle.id) {
            sendPacketToServer(FastRopeMessage(RopeAction.RELEASE, vehicle.id, -1, vehicle.id))
        }
        if (active && (previousRide != vehicle.id || player.tickCount % 20 == 0)) {
            player.displayClientMessage(Component.translatable("tips.superbwarfare.fast_rope.release",
                release.translatedKeyMessage), true)
        }
        previousRide = vehicle.id
        held = down || !active
    }
}
