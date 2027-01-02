package com.atsuishio.superbwarfare.physics.air

import com.atsuishio.superbwarfare.data.vehicle.subdata.AircraftEngineInfo

/** Immutable snapshot passed from the entity tick to the flight solver. */
internal data class EngineOutput(
    val distributed: Boolean = false,
    val thrust: Double = 1.0,
    val yawArm: Double = 0.0,
    val lift: Double = 1.0,
    val tail: Double = 1.0
) {
    companion object {
        fun efficiency(hp: Float, max: Float, down: Boolean): Double {
            if (max <= 0f) return 1.0
            if (hp <= 0f) return 0.0
            if (down) return (hp.toDouble() / max).coerceAtMost(1.0)
            val x = hp / max
            return when {
                x >= 0.75 -> 1.0
                x >= 0.50 -> 0.85 + (x - 0.50) * 0.6
                x >= 0.25 -> 0.55 + (x - 0.25) * 1.2
                else -> 0.20 + x * 1.4
            }
        }

        inline fun combine(engines: List<AircraftEngineInfo>, efficiency: (AircraftEngineInfo) -> Double): EngineOutput {
            var total = 0.0
            var active = 0.0
            var arm = 0.0
            for (engine in engines) {
                total += engine.thrustWeight
                val power = engine.thrustWeight * efficiency(engine)
                active += power
                // +X left, +Z forward. (r x F).y = -x * Fz
                arm -= power * engine.lateralOffset
            }
            return if (total > 0) EngineOutput(true, active / total, arm / total)
            else EngineOutput(true, 0.0)
        }
    }
}
