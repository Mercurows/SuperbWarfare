package com.atsuishio.superbwarfare.physics.air

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import kotlinx.serialization.json.JsonObject

/** 每个无人机物理会话一份。普通机控制升降速度，FPV 控制总油门。 */
internal class DroneEngine(info: JsonObject, kind: AirCraftKind) {
    private val audio = AirEngineAudio(info, kind)
    private val increment = info.airNumber("Increment", 1.0)
    private val decrement = info.airNumber("Decrement", 1.0)
    private val full = info.airNumber("EnergyCostRate", 0.0)
    private var remainder = 0.0

    fun verticalResponse(input: Double): Double = when {
        input > 0.0 -> increment
        input < 0.0 -> decrement
        else -> 1.0
    }

    fun fpvThrottle(power: Double, grounded: Boolean, up: Boolean, down: Boolean, travel: Double): Double = when {
        up -> (power + 0.95 * increment * travel / 20.0).coerceAtMost(1.0)
        down -> (power - 1.15 * decrement * travel / 20.0).coerceAtLeast(if (grounded) 0.0 else 0.04)
        grounded && power < 0.08 -> 0.0
        else -> power
    }

    fun tick(vehicle: VehicleEntity, requested: Boolean, rpm: Float, load: Float): Boolean {
        val stored = vehicle.hasEnergyStorage()
        val enabled = requested && !vehicle.isRemoved && !vehicle.isWreck
        val speed = rpm.coerceIn(0f, 1f)
        // 保留小数余量，低转速下每 tick 不足一个单位的消耗也会累计。
        if (enabled && stored && full > 0.0) {
            val total = remainder + full * speed
            val cost = total.toInt()
            remainder = total - cost
            if (cost > 0) vehicle.consumeEnergy(cost)
        }
        val running = enabled && (!stored || vehicle.energy > 0)
        vehicle.engineStart = running
        vehicle.engineStartOver = running
        audio.tick(vehicle, running, speed, load.coerceIn(0f, 1f))
        return running
    }

    fun stop(vehicle: VehicleEntity?) {
        vehicle?.engineStart = false
        vehicle?.engineStartOver = false
        audio.stop()
    }
}
