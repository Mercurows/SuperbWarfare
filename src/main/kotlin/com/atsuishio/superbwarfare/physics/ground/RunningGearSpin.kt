package com.atsuishio.superbwarfare.physics.ground

import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sign

@Serializable
enum class WheelDrive {
    All, Front, Rear;

    fun drives(front: Boolean, driven: Boolean? = null) = driven ?: when (this) {
        All -> true
        Front -> front
        Rear -> !front
    }
}

/** No-load tread speed in m/s. A torque converter permits this to exceed road speed. */
internal fun GroundTransmissionOutput.shaftSpeed(radius: Double): Double {
    if (gear == 0 || totalGearRatio <= 0.0 || reversingBrake || effectiveThrottle * gear <= 0.0) return 0.0
    val speed = engineRpm * (2.0 * PI / 60.0) * radius / totalGearRatio
    return speed.coerceAtMost(directionalMaxSpeedMps) * effectiveThrottle.sign
}

/** One rotational state per tyre or continuous belt. Never feed visual slip back into chassis velocity. */
internal class RunningGearSpin {
    var speed = 0.0
        private set
    var slipGain = 0f
        private set
    private var loadTime = 0.0
    private var previousRoad = 0.0
    private var acceleration = 0.0

    fun step(
        road: Double, grounded: Boolean, shaft: Double, throttle: Double, brake: Boolean, dt: Double,
        differentialSpeed: Double = road,
    ): Double {
        if (dt <= 0.0) return speed
        val driving = !brake && abs(shaft) > 0.01 && throttle > 0.02
        slipGain = 0f
        if (!grounded) {
            loadTime = 0.0
            acceleration = 0.0
            speed = when {
                brake -> 0.0
                driving -> speed + (shaft - speed) * (1.0 - exp(-dt * 9.0 * throttle))
                else -> speed * exp(-dt * 1.6)
            }
            if (abs(speed) < 1e-5) speed = 0.0
            previousRoad = road
            return speed
        }

        // Let a normal launch couple through the converter. Only sustained excess shaft
        // speed without matching acceleration breaks traction (wall, bogged down, etc.).
        acceleration += ((road - previousRoad) / dt - acceleration) * (1.0 - exp(-dt * 10.0))
        previousRoad = road
        // The inside tyre rolls slower in turns; compare the shaft to the axle, not that tyre.
        val excess = (abs(shaft) - abs(differentialSpeed)).coerceAtLeast(0.0)
        val stalled = driving && excess > 0.15 && road * shaft.sign > -0.5 && acceleration * shaft.sign < 0.8
        loadTime = if (stalled) (loadTime + dt).coerceAtMost(0.35) else (loadTime - dt * 3).coerceAtLeast(0.0)
        val blend = ((loadTime - 0.12) / 0.23).coerceIn(0.0, 1.0)
        val slip = if (driving) excess * blend * throttle else 0.0
        speed = road + shaft.sign * slip
        slipGain = ((slip - 0.15) / 2.5).coerceIn(0.0, 1.0).toFloat()
        return speed
    }
}
