package com.atsuishio.superbwarfare.entity.vehicle.utils

import kotlin.math.abs

/** Standalone entry point: VehicleCrushResponseTestKt; no Minecraft or test framework required. */
fun main() {
    VehicleCrushResponseChecks.run()
}

private object VehicleCrushResponseChecks {
    private fun response(clearance: Double, mass: Double) = VehicleCrushResponse.evaluate(clearance, 1.0, mass)

    private fun near(actual: Double, expected: Double, tolerance: Double = 1e-12) {
        check(actual.isFinite() && abs(actual - expected) <= tolerance) { "Expected $expected, got $actual" }
    }

    private fun safe(result: VehicleCrushResponse.Response) {
        check(result == VehicleCrushResponse.Response(0.0, 1.0, 0.0)) { "Not unrestricted: $result" }
        check(!result.pinned)
    }

    private fun bounded(result: VehicleCrushResponse.Response) {
        check(result.pressure.isFinite() && result.pressure in 0.0..1.0)
        check(result.movementScale.isFinite() && result.movementScale in 0.0..1.0)
        check(result.damageScale.isFinite() && result.damageScale in 0.0..1.0)
        check(result.pinned == (result.pressure >= 0.85)) { "Incorrect pin threshold: $result" }
        near(result.damageScale, (1.0 - result.movementScale) * (1.0 - result.movementScale))
    }

    fun run() {
        contactAndCurve()
        monotonicSpaceAndMass()
        lightAndHeavy()
        thresholdContinuity()
        defensiveInputs()
        println("VehicleCrushResponse checks passed")
    }

    private fun contactAndCurve() {
        for (mass in listOf(0.001, 0.05, 1.0, 50.0, Double.MAX_VALUE)) {
            safe(response(1.0, mass))
            safe(response(2.0, mass))
            val touching = response(1.0 - 1e-6, mass)
            check(touching.pressure > 0.0 && touching.movementScale > 0.999999)
            check(touching.damageScale < 1e-20 && !touching.pinned)
        }
        val mass = 12.0
        val compression = 0.4
        val weight = mass / (mass + 0.05) * (0.35 + 0.65 * mass / (mass + 5.0))
        val pressure = compression * weight
        val normalized = pressure / 0.85
        val smooth = normalized * normalized * (3.0 - 2.0 * normalized)
        val actual = response(0.6, mass)
        near(actual.pressure, pressure)
        near(actual.movementScale, 1.0 - smooth)
        near(actual.damageScale, smooth * smooth)
        check(!actual.pinned && actual.movementScale in 0.0..1.0 && actual.damageScale > 0.0)
    }

    private fun monotonicSpaceAndMass() {
        for (mass in listOf(0.0001, 0.05, 0.5, 5.0, 50.0, 1000.0)) {
            var previous = response(1.0, mass)
            for (step in 1..1000) {
                val next = response(1.0 - step / 1000.0, mass)
                bounded(next)
                check(next.pressure >= previous.pressure)
                check(next.movementScale <= previous.movementScale)
                check(next.damageScale >= previous.damageScale)
                previous = next
            }
        }
        for (clearance in listOf(0.0, 0.2, 0.5, 0.99, 1.0)) {
            var previous = response(clearance, 0.0)
            for (step in 1..1000) {
                val next = response(clearance, step / 10.0)
                bounded(next)
                check(next.pressure >= previous.pressure)
                check(next.movementScale <= previous.movementScale)
                check(next.damageScale >= previous.damageScale)
                previous = next
            }
        }
    }

    private fun lightAndHeavy() {
        val light = response(0.0, 0.05)
        val heavy = response(0.0, 50.0)
        check(light.movementScale > 0.8 && !light.pinned)
        check(light.damageScale < 0.02)
        check(heavy.pressure > light.pressure && heavy.pinned)
        near(heavy.damageScale, 1.0)
        near(heavy.movementScale, 0.0)
        val progressive = response(0.5, 50.0)
        check(!progressive.pinned && progressive.movementScale > 0.0)
        check(progressive.damageScale > 0.0 && progressive.damageScale < 1.0)
        check(response(-100.0, 0.05) == light) // Negative finite clearance is zero, not invalid.
        check(response(-Double.MAX_VALUE, 50.0) == heavy)
    }

    private fun thresholdContinuity() {
        val mass = 50.0
        val weight = response(0.0, mass).pressure
        val thresholdClearance = 1.0 - 0.85 / weight
        val below = response(thresholdClearance + 1e-6, mass)
        val above = response(thresholdClearance - 1e-6, mass)
        check(below.pressure < 0.85 && !below.pinned && below.movementScale > 0.0)
        check(below.damageScale < 1.0)
        check(above.pressure > 0.85 && above.pinned && above.damageScale == 1.0)
        near(below.movementScale, above.movementScale, 1e-10)
        near(below.damageScale, above.damageScale, 1e-10)
        // Probe rounding immediately around the threshold, where smoothstep may round to one.
        for (offset in listOf(-1e-14, -1e-15, 0.0, 1e-15, 1e-14)) {
            bounded(response(thresholdClearance + offset, mass))
        }
    }

    private fun defensiveInputs() {
        val nonfinite = listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)
        for (value in nonfinite) {
            safe(VehicleCrushResponse.evaluate(value, 1.0, 50.0))
            safe(VehicleCrushResponse.evaluate(0.0, value, 50.0))
            safe(VehicleCrushResponse.evaluate(0.0, 1.0, value))
        }
        for (mass in listOf(0.0, -0.0, -1.0, -Double.MAX_VALUE)) {
            safe(response(0.0, mass))
            safe(response(-1.0, mass))
        }
        for (required in listOf(0.0, -0.0, -1.0)) {
            safe(VehicleCrushResponse.evaluate(0.0, required, 50.0))
        }
        bounded(VehicleCrushResponse.evaluate(0.0, Double.MIN_VALUE, Double.MIN_VALUE))
        safe(VehicleCrushResponse.evaluate(Double.MAX_VALUE, Double.MIN_VALUE, 50.0))
        bounded(VehicleCrushResponse.evaluate(0.0, Double.MAX_VALUE, Double.MAX_VALUE))
    }
}
