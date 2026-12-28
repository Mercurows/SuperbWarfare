package com.atsuishio.superbwarfare.physics.air

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.physics.AirRenderState
import kotlinx.serialization.json.JsonObject

/** One update per server tick. The physics solver owns RPM, thrust and autorotation. */
internal class HelicopterEngine(info: JsonObject) {
    private val full = info.airNumber("EnergyCostRate", 256.0)
    private val idle = info.airNumber("IdleEnergyCostRate", full * 0.12).coerceAtMost(full)
    private val ignition = info.airNumber("EngineStartEnergy", full * 2)
    private val throttle = HelicopterCollective(info.airNumber("CollectiveRate", 1.0).coerceIn(0.1, 4.0))
    private val meter = HelicopterEnergyMeter()
    private val sound = AirEngineAudio(info, AirCraftKind.HELICOPTER)
    private var running = false
    private var hoverKey = false
    private var manualHover = false

    fun resume(collective: Double, hover: Boolean) {
        throttle.reset(collective)
        manualHover = hover
        running = true
        sound.resume()
    }

    fun tick(
        v: VehicleEntity, air: AirRenderState?, pilot: Boolean, occupied: Boolean, verticalSpeed: Double,
        grounded: Boolean, emptyFlight: Boolean, clearance: Double,
    ): Boolean {
        val rpm = air?.rotorRpm?.coerceIn(0f, 1f) ?: 0f
        val load = ((air?.powerDisplay ?: 0f) / MAX_POWER).coerceIn(0f, 1f)
        val start = !running
        val stored = v.hasEnergyStorage()
        // 第一帧还没有接地结果，不能因为乘客登机就点火。
        val passengerHover = shouldAutoHover(pilot, occupied, grounded) && (running || air != null)
        // 飞行轴数据包已将按键处理为单次事件，键盘输入仍需检测上升沿。
        val manualAxes = v.manualFlightAxes
        val toggle = pilot && v.upInputDown && (manualAxes != null || !hoverKey)
        hoverKey = pilot && v.upInputDown && manualAxes == null
        if (manualAxes != null && v.upInputDown) v.upInputDown = false
        val auto = passengerHover || emptyFlight
        val operable = (pilot || auto) && !v.isWreck && v.health > v.getMaxHealth() * 0.1f && !v.isRemoved
        val canStart = (auto || v.forwardInputDown) && (!stored || v.energy > ignition + idle)
        if (operable && (!stored || v.energy > 0) && (running || canStart)) {
            if (grounded) manualHover = false else if (toggle) manualHover = !manualHover
            if (emptyFlight) manualHover = false
            v.hoverMode = passengerHover || manualHover
            // 空机复用悬停总距闭环，目标下降 1.5 m/s，近地逐渐减至 0.55 m/s。
            val sink = if (emptyFlight) {
                if (clearance.isFinite()) (0.55 + 0.2 * clearance).coerceIn(0.55, 1.5) else 1.5
            } else 0.0
            throttle.update(
                grounded, v.hoverMode || emptyFlight, verticalSpeed + sink,
                raise = pilot && v.forwardInputDown,
                lower = pilot && v.backInputDown,
                descend = pilot && v.downInputDown,
                travel = manualAxes?.throttleTravel?.toDouble(),
            )
            running = throttle.value > 0.0
            if (stored && running) {
                val cost = meter.charge(full, idle, if (start) ignition else 0.0, load.toDouble(), rpm.toDouble())
                if (cost > 0) v.consumeEnergy(cost)
                if (v.energy <= 0) running = false
            }
        } else running = false

        if (!running) {
            throttle.reset()
            manualHover = false
            v.hoverMode = false
        }
        v.power = throttle.value.toFloat() * MAX_POWER
        sound.tick(v, running, rpm, load)
        return running
    }

    fun stop(v: VehicleEntity) {
        running = false
        throttle.reset()
        manualHover = false
        hoverKey = false
        v.power = 0f
        v.hoverMode = false
        sound.stop()
    }

    companion object {
        const val MAX_POWER = 0.12f

        fun shouldAutoHover(pilot: Boolean, occupied: Boolean, grounded: Boolean) =
            !pilot && occupied && !grounded
    }
}

internal class HelicopterCollective(private val rate: Double) {
    var value = 0.0
        private set
    private var held = 0

    fun reset(collective: Double = 0.0) {
        value = collective.coerceIn(0.0, 1.0)
        held = 0
    }

    fun update(
        grounded: Boolean, hover: Boolean, verticalSpeed: Double,
        raise: Boolean, lower: Boolean, descend: Boolean, travel: Double?,
    ) {
        held = if (raise || lower || descend) (held + 1).coerceAtMost(10) else 0
        value = when {
            lower || descend -> {
                val floor = when {
                    grounded -> 0.0
                    descend || travel != null -> 0.29
                    else -> 0.48
                }
                val step = rate * (if (descend) 1.0 else travel ?: 1.0) * held.coerceAtMost(5) / 120.0
                (value - step).coerceAtLeast(minOf(value, floor))
            }
            value == 0.0 -> if (hover && !grounded) 0.55 else 0.01
            raise -> value + rate * (travel ?: 1.0) * held * 0.0007 / 0.12
            grounded -> value
            else -> {
                // 旧版每 tick 按方块/tick 修正 0..0.12 的动力。物理速度为 m/s，总距为 0..1。
                val gain = if (hover) 0.01 else 0.002
                (value - gain * verticalSpeed / 20.0 / 0.12).coerceAtLeast(0.01)
            }
        }.coerceIn(0.0, 1.0)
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
