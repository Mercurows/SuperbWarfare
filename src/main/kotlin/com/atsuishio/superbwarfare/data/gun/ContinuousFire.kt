package com.atsuishio.superbwarfare.data.gun

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.init.ModMobEffects
import com.atsuishio.superbwarfare.network.message.receive.GravityGripMessage
import com.atsuishio.superbwarfare.network.message.send.ContinuousFireMessage
import com.atsuishio.superbwarfare.network.message.send.ContinuousFireMessage.Action
import com.atsuishio.superbwarfare.tools.sendPacket
import net.minecraft.server.level.ServerPlayer
import net.minecraftforge.event.TickEvent
import net.minecraftforge.event.entity.living.LivingFallEvent
import net.minecraftforge.event.entity.player.PlayerEvent
import net.minecraftforge.event.server.ServerStoppingEvent
import net.minecraftforge.eventbus.api.EventPriority
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod.EventBusSubscriber

interface ContinuousFireAction {
    fun update(modifier: Boolean, scroll: Int)
    fun tick(): Boolean
    fun stop(released: Boolean = false)
}

@EventBusSubscriber(modid = Mod.MODID)
object ContinuousFire {
    private class Session(val request: Int, data: GunData, val action: ContinuousFireAction) {
        val gun = data.uuid
        val mode = data.selectedFireMode.get()
        val ammo = data.selectedAmmoType.get()
        val config = data.get(GunProp.FIRE_ACTION)
        var age = 0

        fun valid(data: GunData?) = ++age <= 20 && data != null && data.uuid == gun &&
                data.selectedFireMode.get() == mode && data.selectedAmmoType.get() == ammo &&
                data.get(GunProp.FIRE_ACTION) == config
    }

    private val sessions = mutableMapOf<ServerPlayer, Session>()
    private val factories = mutableMapOf<String, (ServerPlayer, Int, FireActionInfo, Boolean) -> ContinuousFireAction?>(
        "superbwarfare:gravity" to GravityFireAction::start
    )

    fun register(id: String, factory: (ServerPlayer, Int, FireActionInfo, Boolean) -> ContinuousFireAction?) {
        require(factories.putIfAbsent(id, factory) == null)
    }

    fun isRegistered(id: String) = id in factories

    private fun activeGun(player: ServerPlayer): GunData? {
        if (!player.isAlive || player.isRemoved || player.isSpectator || player.hasEffect(ModMobEffects.SHOCK.get())) return null
        if ((player.vehicle as? VehicleEntity)?.banHand(player) == true) return null
        val data = ActiveGun.dataOf(player) ?: return null
        if (!data.usesContinuousFire() || data.uuid == null ||
            player.cooldowns.isOnCooldown(data.item) || data.item.isBroken(data.stack) ||
            data.overHeat.get() || data.reloading() || data.bolt.actionTimer.get() > 0
        ) return null
        return data
    }

    fun handle(player: ServerPlayer, message: ContinuousFireMessage) {
        val current = sessions[player]
        if (message.action != Action.START && current?.request != message.request) return
        when (message.action) {
            Action.START -> {
                if (current?.request == message.request) return
                sessions.remove(player)?.action?.stop()
                val data = activeGun(player)
                val config = data?.get(GunProp.FIRE_ACTION)
                if (data != null && config != null) {
                    val secondary = message.modifier && data.get(GunProp.RIGHT_CLICK_ACTION) == RightClickAction.MODIFIER
                    val action = factories[config.type]?.invoke(player, message.request, config, secondary)
                    if (action != null) {
                        sessions[player] = Session(message.request, data, action)
                        return
                    }
                }
                player.sendPacket(GravityGripMessage(player.id, message.request))
            }
            Action.UPDATE -> {
                val session = current ?: return
                val data = activeGun(player) ?: return
                session.age = 0
                session.action.update(message.modifier && data.get(GunProp.RIGHT_CLICK_ACTION) == RightClickAction.MODIFIER,
                    message.scroll.coerceIn(-1, 1))
            }
            Action.STOP, Action.CANCEL -> sessions.remove(player)?.let {
                it.action.stop(message.action == Action.STOP && it.valid(activeGun(player)))
            }
        }
    }

    @SubscribeEvent
    fun tick(event: TickEvent.ServerTickEvent) {
        if (event.phase != TickEvent.Phase.END) return
        GravityImpact.tick()
        if (sessions.isEmpty()) return
        sessions.entries.removeIf { (player, session) ->
            val stop = !session.valid(activeGun(player)) || !session.action.tick()
            if (stop) session.action.stop()
            stop
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    fun fall(event: LivingFallEvent) {
        if (!event.entity.level().isClientSide) GravityImpact.fall(event)
    }

    @SubscribeEvent
    fun logout(event: PlayerEvent.PlayerLoggedOutEvent) {
        val player = event.entity as? ServerPlayer ?: return
        sessions.remove(player)?.action?.stop()
    }

    @SubscribeEvent
    fun shutdown(event: ServerStoppingEvent) {
        sessions.values.forEach { it.action.stop() }
        sessions.clear()
        GravityImpact.clear()
    }
}
