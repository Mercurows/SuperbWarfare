package com.atsuishio.superbwarfare.entity.vehicle.utils

import org.joml.Quaternionf
import org.joml.Vector3f
import java.io.File
import kotlin.math.*
import kotlin.random.Random

/** Standalone JVM regression: calls the PRODUCTION controller, not a Python translation of it. */
fun main(args: Array<String>) {
    val orbitOnly = System.getenv("SBW_LOITER_ORBIT_ONLY") == "1"
    val outputPath = args.firstOrNull() ?: "build/aircraft-loiter-regression"
    val output = File(if (orbitOnly) "$outputPath-orbit-debug" else outputPath).apply { mkdirs() }
    var checks = 0
    val random = Random(491)
    repeat(300) {
        val s = AircraftLoiterController.State(800.0, 1000.0, 0.0,
            random.nextDouble(-3.0, 3.0), random.nextDouble(-0.8, 0.8), random.nextDouble(-3.0, 3.0),
            random.nextDouble(-PI, PI), random.nextDouble(-0.3, 0.3), random.nextDouble(-0.6, 0.6),
            random.nextDouble(0.7, 2.0))
        val c = AircraftLoiterController.Config(0.0, 1000.0, 0.0, 400.0,
            liftSpeed = random.nextDouble(0.7, 1.5), speedRate = random.nextDouble(0.6, 1.2),
            resistance = random.nextDouble(0.7, 1.4), damageMultiplier = listOf(1.0, 0.96, 0.96 * 0.96)[it % 3],
            allowPotentialConversion = it % 2 == 0)
        val predicted = AircraftLoiterController.predictVelocity(s, c, s.yaw, s.pitch, s.bank, s.power)
        val actual = airborneStep(s, c, if (c.allowPotentialConversion) 100 else 0)
        check(maxOf(abs(predicted.x - actual.vx), abs(predicted.y - actual.vy), abs(predicted.z - actual.vz)) < 2E-6)
        checks++
    }
    val defaults = AircraftLoiterController.Config(0.0, 1000.0, 0.0, 400.0)
    val level = AircraftLoiterController.State(800.0, 1000.0, 0.0, 0.0, 0.0, -2.5, PI, 0.0, 0.0, 0.9)
    for (bank in listOf(170.0, -170.0)) {
        val s = level.copy(bank = Math.toRadians(bank))
        val cmd = AircraftLoiterController.step(s, defaults)
        check(abs(cmd.bank) < abs(s.bank)) { "Recovery must go through level, not across inversion" }
        checks++
    }
    val zeroRates = AircraftLoiterController.step(level.copy(bank = 0.2), defaults.copy(yawSpeed = 0.0, pitchSpeed = 0.0, rollSpeed = 0.0))
    check(zeroRates.yaw == level.yaw && zeroRates.pitch == level.pitch && zeroRates.bank == 0.2)
    checks++
    val limited = AircraftLoiterController.step(level, defaults.copy(clampPitchDegrees = 2.0, clampRollDegrees = 3.0))
    check(abs(limited.pitch) <= Math.toRadians(2.0) && abs(limited.bank) <= Math.toRadians(3.0))
    checks++
    if (!orbitOnly) {
        checks += aircraftActuatorRegression(output)
        checks += terrainThreatFilterRegression(output)
        checks += terrainAvoidanceRegression(output)
        checks += terrainLimitedAuthorityBaseline(output)
    }

    data class Case(val name: String, val s: AircraftLoiterController.State, val c: AircraftLoiterController.Config = defaults,
        val expectedPowerLimitedDescent: Boolean = false)
    val cases = mutableListOf(
        Case("a10_outer800", level),
        Case("a10_inner200", level.copy(x = 200.0)),
        Case("a10_on400", level.copy(x = 400.0)),
        Case("a10_outward", level.copy(vx = 2.5, vz = 0.0, yaw = -PI / 2)),
        Case("a10_opposite", level.copy(vz = 2.5, yaw = 0.0)),
        Case("a10_low_speed", level.copy(vz = -0.25)),
        Case("a10_high_speed", level.copy(vz = -5.0)),
        Case("a10_low_altitude", level.copy(y = 900.0)),
        Case("a10_high_altitude", level.copy(y = 1100.0)),
        Case("a10_center", level.copy(x = 0.0)),
        Case("a10_bank60", level.copy(bank = Math.toRadians(60.0))),
        Case("a10_bank170", level.copy(bank = Math.toRadians(170.0))),
        Case("a10_bank_negative170", level.copy(bank = Math.toRadians(-170.0))),
        Case("a10_near_vertical", level.copy(pitch = Math.toRadians(89.0))),
        Case("a10_negative_coordinates", level.copy(x = -1200.0, z = -800.0), defaults.copy(centerX = -2000.0, centerZ = -800.0)),
        Case("a10_radius200", level, defaults.copy(radius = 200.0)),
        Case("a10_radius1000", level.copy(x = 1600.0), defaults.copy(radius = 1000.0)),
        Case("ac130_outer800", level, defaults.copy(yawSpeed = 0.9, pitchSpeed = 0.3, rollSpeed = 0.2, speedRate = 0.6, powerIncrement = 0.7, powerDecrement = 0.5)),
        Case("ju87_outer800", level, defaults.copy(yawSpeed = 1.2, pitchSpeed = 1.1, rollSpeed = 1.1, liftSpeed = 1.25, speedRate = 0.7, resistance = 1.2, powerIncrement = 1.3, powerDecrement = 0.7)),
        Case("kv16_outer800", level, defaults.copy(yawSpeed = 1.2, pitchSpeed = 0.8, rollSpeed = 1.1, liftSpeed = 1.4, speedRate = 0.6, resistance = 1.3, powerIncrement = 2.0, powerDecrement = 1.0)),
        Case("gravity009", level, defaults.copy(gravity = 0.09)),
        Case("lift2", level, defaults.copy(liftSpeed = 2.0)),
        // Both failed engine branches drain power by .96 each tick AFTER input. With manual-rate
        // boost, P[n+1]=.9216*(P[n]+.0096), so P tends to .112849, not healthy trim power.
        // The old faster AI throttle masked this. Retain its descent explicitly, never inject power.
        Case("both_engines_damaged", level, defaults.copy(damageMultiplier = 0.96 * 0.96),
            expectedPowerLimitedDescent = true),
    )
    val summary = StringBuilder("case,ticks,minAltitude,maxAbsBank,tailMeanRadius,tailMaxRadiusError,tailMaxAltitudeError\n")
    for (case in cases) {
        var state = case.s
        var minAltitude = state.y
        var maxBank = abs(state.bank)
        var maxRadiusError = 0.0
        var maxAltitudeError = 0.0
        var radiusSum = 0.0
        var tailMaxPower = 0.0
        val trace = if (case.name in listOf("a10_outer800", "ac130_outer800")) StringBuilder("tick,x,y,z,vx,vy,vz,yaw,pitch,bank,power,radius\n") else null
        repeat(6000) { tick ->
            val cmd = AircraftLoiterController.step(state, case.c.copy(allowPotentialConversion = tick > 10))
            check(listOf(cmd.yaw, cmd.pitch, cmd.bank, cmd.power).all { it.isFinite() })
            check(abs(AircraftLoiterController.wrap(cmd.yaw - state.yaw)) <= Math.toRadians(case.c.yawSpeed) + 1E-9)
            check(abs(cmd.pitch - state.pitch) <= Math.toRadians(case.c.pitchSpeed) + 1E-9)
            check(abs(cmd.bank - state.bank) <= Math.toRadians(case.c.rollSpeed) + 1E-9)
            state = airborneStep(cmd.applyTo(state), case.c, tick)
            state = state.copy(x = state.x + state.vx, y = state.y + state.vy, z = state.z + state.vz)
            val radius = hypot(state.x - case.c.centerX, state.z - case.c.centerZ)
            minAltitude = min(minAltitude, state.y)
            maxBank = max(maxBank, abs(state.bank))
            if (tick >= 5000) {
                radiusSum += radius
                tailMaxPower = max(tailMaxPower, state.power)
                maxRadiusError = max(maxRadiusError, abs(radius - case.c.radius))
                maxAltitudeError = max(maxAltitudeError, abs(state.y - case.c.altitude))
            }
            trace?.append("$tick,${state.x},${state.y},${state.z},${state.vx},${state.vy},${state.vz},${state.yaw},${state.pitch},${state.bank},${state.power},$radius\n")
        }
        summary.append("${case.name},6000,$minAltitude,${Math.toDegrees(maxBank)},${radiusSum / 1000},$maxRadiusError,$maxAltitudeError\n")
        println("${case.name}: minAltitude=$minAltitude bank=${Math.toDegrees(maxBank)} tailRadiusError=$maxRadiusError tailAltitudeError=$maxAltitudeError")
        trace?.let { File(output, "${case.name}.csv").writeText(it.toString()) }
        check(maxRadiusError < 12.0) { "${case.name}: orbit failed: $maxRadiusError" }
        if (case.expectedPowerLimitedDescent) {
            val boostStep = (0.006f * (case.c.powerIncrement.toFloat() * 1.6f)).toDouble()
            val equilibrium = boostStep * case.c.damageMultiplier / (1.0 - case.c.damageMultiplier)
            check(tailMaxPower <= equilibrium + 1E-6 && minAltitude < case.s.y - 100.0 && maxAltitudeError > 100.0) {
                "${case.name}: retain manual-rate power-limited descent, not fictitious altitude hold; power=$tailMaxPower cap=$equilibrium"
            }
            println("${case.name}: EXPECTED_POWER_LIMITED_DESCENT; tailMaxPower=$tailMaxPower manualEquilibrium=$equilibrium; NOT_ALTITUDE_HOLD_SUCCESS")
        } else check(maxAltitudeError < 0.1) { "${case.name}: altitude failed: $maxAltitudeError" }
        check(maxBank <= max(abs(case.s.bank), Math.toRadians(35.0)) + 1E-5)
        checks++
    }
    File(output, "summary.csv").writeText(summary.toString())
    println("Aircraft loiter production JVM regression passed: $checks checks (includes individual actuator assertions); " +
        "${cases.size * 6000} orbit physics ticks; terrain suites ${if (orbitOnly) "NOT_RUN_ORBIT_DEBUG" else "executed (see terrain-avoidance/summary.csv)"}.")
}

/** Independent transcription of the controlled branch using actual JOML float quaternions/axes. */
internal fun airborneStep(s: AircraftLoiterController.State, c: AircraftLoiterController.Config, tick: Int): AircraftLoiterController.State {
    val q = Quaternionf().rotationY(-s.yaw.toFloat()).rotateX(s.pitch.toFloat()).rotateZ(s.bank.toFloat()).normalize()
    val f = q.transformPositiveZ(Vector3f())
    val u = q.transformPositiveY(Vector3f())
    val speed = sqrt(s.vx * s.vx + s.vy * s.vy + s.vz * s.vz)
    val dot = s.vx * f.x + s.vy * f.y + s.vz * f.z
    val alignment = if (speed >= 1E-4) dot / speed else 0.0
    val damping = (0.96 - 0.0017 * c.resistance * speed * speed - 0.00001 * (1 - abs(alignment.toFloat())))
        .coerceIn(0.01, 0.99).toFloat()
    var vx = (s.vx + f.x * 0.04 * abs(dot)) * damping
    var vy = (s.vy + f.y * 0.04 * abs(dot)) * damping
    var vz = (s.vz + f.z * 0.04 * abs(dot)) * damping
    val dampedSpeed = sqrt(vx * vx + vy * vy + vz * vz)
    val upDot = if (dampedSpeed >= 1E-4) (vx * u.x + vy * u.y + vz * u.z) / dampedSpeed else 0.0
    val lift = (1 - abs(upDot.toFloat())) * speed * 0.008 * c.liftSpeed * (4 - 0.25 * abs(dot.toFloat())).coerceIn(1.0, 4.0)
    val damagedPower = (s.power * c.damageMultiplier).toFloat().toDouble()
    val thrust = 0.047 * damagedPower * c.speedRate
    vx += lift * u.x + thrust * f.x
    vy += lift * u.y + thrust * f.y
    vz += lift * u.z + thrust * f.z
    val vd = -0.05 * (vx * u.x + vy * u.y + vz * u.z)
    if (tick > 10 && abs(s.pitch) < Math.toRadians(25.0) && vd > 0.05) {
        vx += vd * f.x
        vy += vd * f.y
        vz += vd * f.z
    }
    val pitch = asin((-f.y.toDouble()).coerceIn(-1.0, 1.0))
    val yaw = atan2(-f.x.toDouble(), f.z.toDouble())
    val leftX = cos(yaw)
    val leftZ = sin(yaw)
    val upX = -sin(yaw) * sin(pitch)
    val upY = cos(pitch)
    val upZ = cos(yaw) * sin(pitch)
    val bank = atan2(-(u.x * leftX + u.z * leftZ), u.x * upX + u.y * upY + u.z * upZ)
    return s.copy(vx = vx, vy = vy - c.gravity, vz = vz, yaw = yaw, pitch = pitch, bank = bank, power = damagedPower)
}
