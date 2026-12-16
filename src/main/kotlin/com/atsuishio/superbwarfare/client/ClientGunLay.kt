package com.atsuishio.superbwarfare.client

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleWeaponUtils
import net.minecraft.client.Minecraft
import net.minecraft.world.phys.Vec3
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.event.TickEvent
import net.minecraftforge.eventbus.api.SubscribeEvent

/**
 * Shows the local gunner's turret from a per-frame prediction.
 *
 * The solved mount reaches a client only after an input tick, a server tick, publication and the
 * snapshot buffer. The gunner's camera rides on the barrel, so that whole delay was felt on the
 * mouse. The server stays authoritative and aims from the same look direction; see
 * [VehicleWeaponUtils.predictGunLay] for how the prediction is held to its result.
 */
@net.minecraftforge.fml.common.Mod.EventBusSubscriber(modid = Mod.MODID, value = [Dist.CLIENT])
object ClientGunLay {
    /** Longest frame time integrated at once, so a stall does not jump the turret. */
    private const val MAX_FRAME_SECONDS = 0.1f

    private var laid: VehicleEntity? = null
    private var lastNanos = 0L

    /** Runs after the frame's mouse input is applied and before anything is drawn. */
    @SubscribeEvent
    fun frame(event: TickEvent.RenderTickEvent) {
        if (event.phase != TickEvent.Phase.START) return
        val minecraft = Minecraft.getInstance()
        val player = minecraft.player
        val vehicle = (player?.vehicle as? VehicleEntity)
            ?.takeIf { VehicleWeaponUtils.predictsGunLay(it, player) }
        if (vehicle !== laid) {
            laid?.predictedGunLay = null
            laid = vehicle
            lastNanos = 0L
        }
        if (vehicle == null || player == null) return

        val now = System.nanoTime()
        val seconds = if (lastNanos == 0L || minecraft.isPaused) 0f
        else ((now - lastNanos) / 1.0e9f).coerceIn(0f, MAX_FRAME_SECONDS)
        lastNanos = now
        // The live rotation: view vectors of a passenger are interpolated and a tick late.
        VehicleWeaponUtils.predictGunLay(
            vehicle, Vec3.directionFromRotation(player.xRot, player.yRot), seconds, event.renderTickTime,
        )
    }
}
