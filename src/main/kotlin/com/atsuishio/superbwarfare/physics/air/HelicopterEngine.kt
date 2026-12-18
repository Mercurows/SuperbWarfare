package com.atsuishio.superbwarfare.physics.air

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.physics.AirRenderState
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

internal fun JsonObject.heliNumber(key: String, fallback: Double) =
    (get(key) as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() && it in 0.0..Int.MAX_VALUE.toDouble() } ?: fallback

/** One update per server tick. The physics solver owns RPM, thrust, autorotation and hover trim. */
internal class HelicopterEngine(info: JsonObject) {
    private val full = info.heliNumber("EnergyCostRate", 256.0)
    private val idle = info.heliNumber("IdleEnergyCostRate", full * 0.12).coerceAtMost(full)
    private val ignition = info.heliNumber("EngineStartEnergy", full * 2)
    private val rate = info.heliNumber("CollectiveRate", 1.0).coerceIn(0.1, 4.0)
    private val meter = HelicopterEnergyMeter()
    private val sound = HelicopterAudio(info)
    private var running = false
    private var collective = 0.0
    private var held = 0
    private var hoverKey = false

    fun tick(v: VehicleEntity, air: AirRenderState?, pilot: Boolean) {
        val rpm = air?.rotorRpm?.coerceIn(0f, 1f) ?: 0f
        val load = ((air?.powerDisplay ?: 0f) / MAX_POWER).coerceIn(0f, 1f)
        val start = !running
        val stored = v.hasEnergyStorage()
        val toggle = v.upInputDown && !hoverKey
        hoverKey = v.upInputDown
        val operable = pilot && !v.isWreck && v.health > v.getMaxHealth() * 0.1f && !v.isRemoved
        val canStart = v.forwardInputDown && (!stored || v.energy > ignition + idle)
        if (operable && (!stored || v.energy > 0) && (running || canStart)) {
            if (v.onGround()) v.hoverMode = false else if (toggle) v.hoverMode = !v.hoverMode
            adjustCollective(v)
            running = collective > 0.0
            if (stored && running) {
                val cost = meter.charge(full, idle, if (start) ignition else 0.0, load.toDouble(), rpm.toDouble())
                if (cost > 0) v.consumeEnergy(cost)
                if (v.energy <= 0) running = false
            }
        } else running = false

        if (!running) {
            collective = 0.0
            held = 0
            v.hoverMode = false
        }
        // Keep the existing synchronized HUD scale, never feed hover corrections back into the stick.
        v.power = collective.toFloat() * MAX_POWER
        sound.tick(v, running, rpm, load)
    }

    private fun adjustCollective(v: VehicleEntity) {
        val travel = v.manualFlightAxes?.throttleTravel?.toDouble() ?: 1.0
        val lower = v.downInputDown || v.backInputDown
        held = if (lower || v.forwardInputDown) (held + 1).coerceAtMost(10) else 0
        collective = when {
            lower -> {
                val floor = when {
                    v.onGround() -> 0.0
                    v.downInputDown || v.manualFlightAxes != null -> 0.29
                    else -> 0.48
                }
                val step = rate * (if (v.downInputDown) 1.0 else travel) * held.coerceAtMost(5) / 120.0
                (collective - step).coerceAtLeast(minOf(collective, floor))
            }
            !running -> 0.01
            v.forwardInputDown -> collective + rate * travel * held * 0.0058
            v.onGround() || v.hoverMode -> collective
            else -> (collective - v.deltaMovement.y / 60.0).coerceAtLeast(0.01)
        }.coerceIn(0.0, 1.0)
    }

    fun stop(v: VehicleEntity) {
        running = false
        collective = 0.0
        held = 0
        hoverKey = false
        v.power = 0f
        v.hoverMode = false
        sound.stop()
    }

    companion object {
        const val MAX_POWER = 0.12f
        fun active(v: VehicleEntity, pilot: Boolean, energy: Boolean) =
            pilot && energy && !v.isWreck && v.health > v.getMaxHealth() * 0.1f &&
                (if (v.level().isClientSide) v.power > 0f else v.helicopterEngine?.running == true)
    }
}

internal class HelicopterEnergyMeter {
    private var remainder = 0.0

    fun charge(full: Double, idle: Double, ignition: Double, load: Double, rpm: Double): Int {
        // Aerodynamic torque rises with blade pitch; shaft power also scales with rotor speed.
        val total = remainder + ignition + idle + (full - idle) * load * rpm * rpm * rpm
        remainder = total % 1.0
        return total.toInt()
    }
}
