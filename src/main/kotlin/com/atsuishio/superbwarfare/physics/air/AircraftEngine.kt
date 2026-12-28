package com.atsuishio.superbwarfare.physics.air

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import kotlinx.serialization.json.JsonObject
import kotlin.math.abs

/** 每个固定翼物理会话持有一份，仅在服务端 tick 更新，转速和推力由 FixedWingDynamics 求解。 */
internal class AircraftEngine(info: JsonObject) {
    private val audio = AirEngineAudio(info, AirCraftKind.FIXED_WING)
    private val meter = AircraftEnergyMeter(info)

    fun resume() {
        meter.resume()
        audio.resume()
    }

    fun tick(v: VehicleEntity, requested: Boolean, power: Double, rpm: Float): Boolean {
        val stored = v.hasEnergyStorage()
        val cost = meter.tick(requested && !v.isRemoved && !v.isWreck, power, if (stored) v.energy else null)
        if (stored && cost > 0) v.consumeEnergy(cost)
        if (stored && v.energy <= 0) meter.stop()
        v.engineStart = meter.running
        v.engineStartOver = meter.running
        audio.tick(v, meter.running, rpm.coerceIn(0f, 1f), abs(power).toFloat())
        return meter.running
    }

    fun stop(v: VehicleEntity?) {
        meter.stop()
        audio.stop()
        v?.engineStart = false
        v?.engineStartOver = false
    }
}

/** 额定油门按 EnergyCostRate 计费，超过额定部分单独计算加力消耗。 */
internal class AircraftEnergyMeter(info: JsonObject) {
    private val full = info.airNumber("EnergyCostRate", 0.0)
    private val idle = info.airNumber("IdleEnergyCostRate", full * 0.12).coerceAtMost(full)
    private val ignition = info.airNumber("EngineStartEnergy", full * 2)
    private val boost = info.airNumber("BoostEnergyCostRate", full)
    private var remainder = 0.0
    var running = false
        private set

    fun tick(requested: Boolean, power: Double, energy: Int?): Int {
        if (!requested || (energy != null && (energy <= 0 || (!running && energy <= ignition + idle)))) {
            stop()
            return 0
        }
        val load = abs(power)
        val cost = idle + (full - idle) * load.coerceAtMost(1.0) + boost * (load - 1.0).coerceAtLeast(0.0)
        val total = remainder + cost + if (running) 0.0 else ignition
        running = true
        remainder = total % 1.0
        return total.toInt()
    }

    fun resume() { running = true }
    fun stop() { running = false }
}

/** 固定翼油门以 1 为额定功率。TOM-6 保留独立的基础步长和加力上限。 */
internal class AircraftThrottle(info: JsonObject, tom6: Boolean) {
    private val increase = (if (tom6) 0.020 else 0.010) * info.airNumber("Increment", 1.0).coerceIn(0.1, 4.0)
    private val decrease = (if (tom6) 0.014 else 0.008) * info.airNumber("Decrement", 1.0).coerceIn(0.1, 4.0)
    private val maxBoost = info.airNumber("MaxBoostPower", if (tom6) 2.2 else 3.0).coerceIn(1.0, 3.0)
    private val boostRate = info.airNumber("BoostIncrementMultiplier", 1.5)
    private val decay = info.airNumber("BoostDecay", 0.012)
    private val reverse = info.airNumber("MaxReversePower", 0.2).coerceAtMost(0.25)
    private val idle = info.airNumber("MinFlightPower", 0.025).coerceAtMost(1.0)

    fun update(
        power: Double, grounded: Boolean, raise: Boolean, lower: Boolean,
        boost: Boolean, brake: Boolean, travel: Double,
    ): Double {
        val boosting = boost || grounded
        var next = if (!boosting && power > 1.0) (power - decay).coerceAtLeast(1.0) else power
        val limit = if (boosting) maxBoost else next.coerceAtLeast(1.0)
        if (raise) next = (next + increase * travel * (if (boosting) boostRate else 1.0)).coerceAtMost(limit)
        if (lower) next = (next - decrease * travel).coerceAtLeast(if (grounded) -reverse else idle)
        if (brake) next = if (grounded) next * 0.90 else (next * 0.97).coerceAtLeast(idle)
        if (grounded && ((!raise && !lower && abs(next) < 0.03) || (brake && abs(next) < 0.02))) return 0.0
        return next.coerceIn(-reverse, maxBoost)
    }

    /** 巡航共用手动油门的速率、怠速和加力上限，接管时从当前功率继续。 */
    fun trackPower(power: Double, target: Double): Double {
        val rate = if (power >= 1.0) increase * boostRate else increase
        val down = if (power > 1.0) decrease + decay else decrease
        return (power + (target - power).coerceIn(-down, rate)).coerceIn(idle, maxBoost)
    }
}
