package com.atsuishio.superbwarfare.network.message.send

import com.atsuishio.superbwarfare.entity.vehicle.base.AutoAimableEntity
import com.atsuishio.superbwarfare.inventory.menu.FuMO25Menu
import com.atsuishio.superbwarfare.ksp.annotation.RegisterPacket
import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.network.ServerPacketPayload
import com.atsuishio.superbwarfare.serialization.kserializer.SerializedUUID
import com.atsuishio.superbwarfare.tools.EntityFindUtil
import kotlinx.serialization.Serializable
import net.minecraft.server.level.ServerLevel

@RegisterPacket
@Serializable
data class RadarSetTargetMessage(val target: SerializedUUID) : ServerPacketPayload() {
    override fun PayloadContext.handler() {
        val player = sender()
        val serverLevel = player.level() as? ServerLevel ?: return

        val menu = player.containerMenu as? FuMO25Menu ?: return
        if (!menu.stillValid(player)) return

        val targetEntity = EntityFindUtil.findEntity(serverLevel, target.toString()) ?: return

        val entities = EntityFindUtil.getEntities(serverLevel) ?: return

        menu.selfPos.ifPresent {
            entities.getAll()
                .asSequence()
                .filterIsInstance<AutoAimableEntity>()
                .filter { it.getOwner() === player && it.distanceTo(player) <= RADAR_INTERACT_DISTANCE }
                .forEach { it.tryAcceptRadarTarget(targetEntity) }
        }
    }

    companion object {
        private const val RADAR_INTERACT_DISTANCE = 24.0
    }
}
