package com.atsuishio.superbwarfare.physics.air

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.sound.SpatialSound
import net.minecraft.sounds.SoundEvents
import kotlin.math.abs

/** 每艘飞艇独立计费。静浮力不耗能，推进负载取自物理步，已包含冲刺倍率。 */
internal class AirshipEngine(private val energyCostRate: Double) {
    private var remainder = 0.0

    fun tick(vehicle: VehicleEntity, requested: Boolean, power: Float, debug: Boolean): Boolean {
        if (vehicle.isRemoved || vehicle.isWreck || vehicle.health <= 0f) {
            stop(vehicle)
            return false
        }
        val metered = !debug && vehicle.hasEnergyStorage()
        if (requested && metered && energyCostRate > 0.0) {
            val total = remainder + energyCostRate * abs(power)
            val cost = total.toInt()
            remainder = total - cost
            if (cost > 0) vehicle.consumeEnergy(cost)
        }
        val active = requested && (!metered || vehicle.energy > 0)
        vehicle.engineStart = active
        vehicle.engineStartOver = active

        // 保留原 LoopSound 的常驻怠速音，以及正向冲刺与倒车时的音调变化。
        val data = vehicle.computed()
        if (data.loopSound.location == SoundEvents.EMPTY.location ||
            data.loopSoundRange <= 0f || data.loopSoundVolume <= 0f) {
            SpatialSound.stopLoop(vehicle, "vehicle_loop")
        } else {
            val volume = (data.loopSoundVolume * (1f + abs(power))).coerceAtMost(4.5f)
            val pitch = if (power > 1f) power.coerceAtMost(1.5f) else abs(0.8f + power * 0.2f).coerceAtLeast(0.01f)
            SpatialSound.loopWhile(vehicle, "vehicle_loop", data.loopSound, true,
                range = data.loopSoundRange, volume = volume, pitch = pitch)
        }
        return active
    }

    fun stop(vehicle: VehicleEntity) {
        vehicle.engineStart = false
        vehicle.engineStartOver = false
        SpatialSound.stopLoop(vehicle, "vehicle_loop")
    }
}
