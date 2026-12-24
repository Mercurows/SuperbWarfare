package com.atsuishio.superbwarfare.physics.wheeled

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.tan

/*
 * Pure geometry and statics of a front-steered wheeled running gear.
 *
 * Nothing here touches Minecraft or Bullet, so every contract is unit-testable.
 * Frame: chassis local, origin at the centre of mass, +X left, +Y up, +Z forward.
 * Units: metres, radians, newtons, seconds. A positive steering angle is a rotation
 * about +Y, which turns the nose to the left.
 */

/** Ground-plane position of one wheel in the chassis frame. */
internal data class WheelPlanPoint(val x: Double, val z: Double)

/** Stations closer than this along Z belong to the same axle, metres. */
private const val SAME_AXLE_TOLERANCE_M = 0.05

/** Vehicles with at least this many axles steer their two front axles (8x8 layout). */
private const val TWO_STEERED_AXLES_FROM = 4

/**
 * Which wheels steer, and the line the vehicle turns about.
 *
 * @property steered indices into the input list.
 * @property frontZ Z of the leading axle, which the steering command is expressed on.
 * @property pivotZ Z of the line through the turn centre: the mean of the unsteered axles.
 */
internal data class SteeringGeometry(val steered: Set<Int>, val frontZ: Double, val pivotZ: Double) {
    /** Distance from the leading axle to the turn-centre line, metres. */
    val baseM: Double get() = frontZ - pivotZ

    /**
     * Ackermann angle of [wheel] when a wheel on the centreline of the front axle
     * would stand at [leadAngle]. Every steered wheel then points square to the
     * same turn centre, so none of them has to scrub sideways.
     */
    fun wheelAngle(wheel: WheelPlanPoint, leadAngle: Double): Double {
        val slope = tan(leadAngle)
        return atan2((wheel.z - pivotZ) * slope, baseM - wheel.x * slope)
    }

    /**
     * Ground speed of [wheel] relative to the speed of the chassis origin line while
     * turning with [leadAngle]: the ratio of their distances from the turn centre.
     * This is what an open differential lets the wheels do.
     */
    fun speedFactor(wheel: WheelPlanPoint, leadAngle: Double): Double {
        val slope = tan(leadAngle)
        return hypot(baseM - wheel.x * slope, (wheel.z - pivotZ) * slope) / baseM
    }

    companion object {
        /** Null when the wheels form a single axle, which cannot be steered this way. */
        fun of(wheels: List<WheelPlanPoint>): SteeringGeometry? {
            val axles = ArrayList<MutableList<Int>>()
            for (index in wheels.indices.sortedByDescending { wheels[it].z }) {
                val axle = axles.lastOrNull()
                if (axle != null && abs(wheels[axle.first()].z - wheels[index].z) <= SAME_AXLE_TOLERANCE_M) {
                    axle.add(index)
                } else {
                    axles.add(mutableListOf(index))
                }
            }
            if (axles.size < 2) return null
            val steeredAxles = if (axles.size >= TWO_STEERED_AXLES_FROM) 2 else 1
            val steered = axles.take(steeredAxles).flatten().toSet()
            val fixedZ = axles.drop(steeredAxles).map { axle -> axle.map { wheels[it].z }.average() }
            return SteeringGeometry(steered, wheels[axles.first().first()].z, fixedZ.average())
        }
    }
}

/**
 * Largest lead angle whose turn, driven at [speedMps], asks no more than
 * [lateralAccelMps2] of the tyres.
 *
 * Limiting lateral acceleration requires `R >= v^2 / a`. On this geometry the
 * hull's turn radius is `baseM / tan(lead)`, so `tan(lead) <= baseM * a / v^2`. Without
 * it, full lock at road speed asks several g and the vehicle can only slide.
 */
internal fun corneringSteerLimit(speedMps: Double, baseM: Double, lateralAccelMps2: Double): Double =
    atan2(baseM * lateralAccelMps2, speedMps * speedMps)

/**
 * Speed-dependent steering authority, as a fraction of full lock.
 * Speed-dependent steering authority breakpoints: (m/s, fraction), linear in between.
 */
internal fun steeringAuthority(speedMps: Double): Double {
    val speed = abs(speedMps)
    var previous = STEERING_AUTHORITY.first()
    for (point in STEERING_AUTHORITY) {
        if (speed <= point.first) {
            if (point.first == previous.first) return point.second
            val share = (speed - previous.first) / (point.first - previous.first)
            return previous.second + (point.second - previous.second) * share
        }
        previous = point
    }
    return previous.second
}

private val STEERING_AUTHORITY = listOf(0.0 to 1.0, 8.0 to 0.7, 16.0 to 0.4, 28.0 to 0.2)

/**
 * Static load on each wheel for a rigid hull of weight [weightN] with its centre of
 * mass at ([comX], [comZ]), resting level on equal-sag springs.
 *
 * The loads form a plane `F = a + b x + c z` that satisfies vertical force and both
 * moments. When the centre of mass lies so far toward one end that a wheel would need
 * less than [MIN_LOAD_SHARE] of the mean, that wheel is held at the minimum and the
 * total is preserved; the hull then rests slightly tilted.
 */
internal fun staticWheelLoads(
    wheels: List<WheelPlanPoint>,
    weightN: Double,
    comX: Double,
    comZ: Double,
): DoubleArray {
    require(wheels.isNotEmpty()) { "Static loads need at least one wheel" }
    require(weightN > 0.0 && weightN.isFinite()) { "Weight must be positive, was $weightN" }
    val mean = weightN / wheels.size

    // Centre the coordinates on the wheel centroid so the 3x3 system separates.
    val centreX = wheels.sumOf { it.x } / wheels.size
    val centreZ = wheels.sumOf { it.z } / wheels.size
    var xx = 0.0
    var zz = 0.0
    var xz = 0.0
    for (wheel in wheels) {
        val x = wheel.x - centreX
        val z = wheel.z - centreZ
        xx += x * x
        zz += z * z
        xz += x * z
    }
    val momentX = weightN * (comX - centreX)
    val momentZ = weightN * (comZ - centreZ)
    val determinant = xx * zz - xz * xz
    val slopeX: Double
    val slopeZ: Double
    if (determinant > 1.0e-9) {
        slopeX = (momentX * zz - momentZ * xz) / determinant
        slopeZ = (momentZ * xx - momentX * xz) / determinant
    } else {
        // All wheels on one line: only the moment along that line can be balanced.
        slopeX = if (xx > 1.0e-9) momentX / xx else 0.0
        slopeZ = if (zz > 1.0e-9) momentZ / zz else 0.0
    }

    val loads = DoubleArray(wheels.size) {
        mean + slopeX * (wheels[it].x - centreX) + slopeZ * (wheels[it].z - centreZ)
    }
    val floor = mean * MIN_LOAD_SHARE
    if (loads.all { it >= floor }) return loads
    val clamped = DoubleArray(loads.size) { maxOf(loads[it], floor) }
    val scale = weightN / clamped.sum()
    return DoubleArray(clamped.size) { clamped[it] * scale }
}

private const val MIN_LOAD_SHARE = 0.2
