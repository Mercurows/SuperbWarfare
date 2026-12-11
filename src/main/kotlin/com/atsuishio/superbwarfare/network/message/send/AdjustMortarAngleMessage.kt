package com.atsuishio.superbwarfare.network.message.send

import com.atsuishio.superbwarfare.entity.vehicle.MortarEntity
import com.atsuishio.superbwarfare.init.ModSounds
import com.atsuishio.superbwarfare.ksp.annotation.RegisterPacket
import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.network.ServerPacketPayload
import com.atsuishio.superbwarfare.tools.SoundTool
import com.atsuishio.superbwarfare.tools.TraceTool
import kotlinx.serialization.Serializable
import net.minecraft.util.Mth

@RegisterPacket
@Serializable
data class AdjustMortarAngleMessage(val scroll: Double) : ServerPacketPayload() {
    override fun PayloadContext.handler() {
        val player = sender()
        val looking = TraceTool.findLookingEntity(player, 6.0) as? MortarEntity ?: return
        val turret = looking.turretRuntime("main") ?: return
        looking.lockTurret = true

        val (pitchLow, pitchHigh) = looking.turretPitchRangeFor(turret)
        turret.pitch = Mth.clamp(turret.pitch + 0.5f * scroll.toFloat(), pitchLow, pitchHigh)
        SoundTool.playLocalSound(player, ModSounds.ADJUST_FOV.get(), 1f, 0.7f)
    }
}
