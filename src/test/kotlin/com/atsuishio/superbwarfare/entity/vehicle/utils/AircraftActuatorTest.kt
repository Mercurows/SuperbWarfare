package com.atsuishio.superbwarfare.entity.vehicle.utils

import java.io.File
import kotlin.math.*

/**
 * Production actuator regression. Invoke aircraftActuatorRegression(output) from the headless
 * regression entry point; this file deliberately does not add a second package-level main.
 * Wall outcomes are measurements, NOT replacements for terrainAvoidanceRegression's required
 * collision-free matrix. Inertial/manual-input bounds remain required even when escape fails.
 */
fun aircraftActuatorRegression(output: File): Int {
    val directory = File(output, "aircraft-actuator").apply { mkdirs() }
    val failures = mutableListOf<String>()
    var checks = 0
    fun verify(condition: Boolean, message: String) {
        checks++
        if (!condition) failures += message
    }
    val c = AircraftLoiterController.Config(0.0, 100.0, 0.0, 600.0)
    val initial = AircraftLoiterController.State(-600.0, 100.0, 0.0,
        0.0, 0.0, 2.5, 0.0, 0.0, 0.0, 0.9)
    val attitudeTrace = StringBuilder("case,tick,angle,target,rate,acceleration\n")
    val summary = StringBuilder("section,case,metric,value\n")
    val epsilon = 1E-9

    // The independent expectations are the documented manual/inertial input equations, not a
    // second flight director. Check both signs and a non-default ramp, including settled tails.
    for (sign in listOf(-1.0, 1.0)) for (ramp in listOf(4.0, 8.0, 16.0)) {
        val name = "step_${sign.toInt()}_ramp${ramp.toInt()}"
        val target = sign * Math.toRadians(60.0)
        val cap = Math.toRadians(1.0)
        var angle = 0.0
        var rate = 0.0
        var peakRate = 0.0
        var firstRate = 0.0
        var tailRate = 0.0
        repeat(600) { tick ->
            val next = AircraftLoiterController.inertialAngle(angle, target, rate, 1.0, ramp)
            val nextRate = next - angle
            val targetRate = ((target - angle) / ramp).coerceIn(-cap, cap)
            val expectedRate = rate + (targetRate - rate).coerceIn(-cap / ramp, cap / ramp)
            verify(abs(nextRate - expectedRate) < epsilon, "$name tick $tick: inertial equation")
            verify(abs(nextRate) <= cap + epsilon, "$name tick $tick: rate cap")
            verify(abs(nextRate - rate) <= cap / ramp + epsilon, "$name tick $tick: acceleration cap")
            if (tick == 0) firstRate = abs(nextRate)
            peakRate = max(peakRate, abs(nextRate))
            if (tick >= 500) tailRate = max(tailRate, abs(nextRate))
            attitudeTrace.append("$name,$tick,$next,$target,$nextRate,${nextRate - rate}\n")
            angle = next
            rate = nextRate
        }
        verify(peakRate > firstRate * 2.5 && tailRate < peakRate * 0.01,
            "$name: step must be slow-fast-slow (first=$firstRate peak=$peakRate tail=$tailRate)")
        verify(abs(angle - target) < 1E-7, "$name: static target convergence")
        summary.append("attitude,$name,peakRate,$peakRate\nattitude,$name,tailRate,$tailRate\n")
    }
    run {
        var angle = 0.0
        var rate = 0.0
        val cap = Math.toRadians(1.0)
        var brakingTicks = 0
        repeat(160) { tick ->
            val target = Math.toRadians(if (tick < 30) 90.0 else -90.0)
            val next = AircraftLoiterController.inertialAngle(angle, target, rate, 1.0)
            val nextRate = next - angle
            verify(abs(nextRate - rate) <= cap / 8.0 + epsilon, "reversal tick $tick: acceleration cap")
            verify(abs(nextRate) <= cap + epsilon, "reversal tick $tick: rate cap")
            if (tick >= 30 && nextRate > 0.0) brakingTicks++
            attitudeTrace.append("reversal,$tick,$next,$target,$nextRate,${nextRate - rate}\n")
            angle = next
            rate = nextRate
        }
        verify(brakingTicks >= 6, "reversal must brake through zero rather than instantly reverse")
        verify(rate < 0.0, "reversal must eventually track negative target")
    }
    run {
        var angle = Math.toRadians(179.0)
        var rate = 0.0
        val target = Math.toRadians(-179.0)
        repeat(160) { tick ->
            val next = AircraftLoiterController.inertialAngle(angle, target, rate, 1.0, cyclic = true)
            val nextRate = AircraftLoiterController.wrap(next - angle)
            verify(abs(nextRate - rate) <= Math.toRadians(1.0) / 8.0 + epsilon,
                "yaw seam tick $tick: acceleration cap")
            if (tick == 0) verify(nextRate > 0.0, "yaw seam must take short positive route")
            angle = next
            rate = nextRate
        }
        verify(abs(AircraftLoiterController.wrap(target - angle)) < 1E-7, "yaw seam: convergence")
        for (configured in listOf(0.0, -1.0)) {
            verify(AircraftLoiterController.inertialAngle(0.3, 1.0, 0.01, configured) == 0.3,
                "zero/nonpositive attitude authority must freeze even with stored rate")
        }
    }

    data class ThrottleCase(val name: String, val current: Double, val target: Double,
        val config: AircraftLoiterController.Config, val expected: Double)
    val throttleCases = listOf(
        ThrottleCase("W", 0.5, 1.0, c, 0.506),
        ThrottleCase("boost", 0.9, 2.0, c, 0.9096),
        ThrottleCase("boost_above_one", 1.5, 2.0, c, 1.5096),
        ThrottleCase("reduce", 2.0, 0.0, c, 1.994),
        ThrottleCase("near_target", 0.999, 1.0, c, 1.0),
        ThrottleCase("target_at_one_not_boost", 0.9, 1.0, c, 0.906),
        ThrottleCase("zero_increment", 0.9, 2.0, c.copy(powerIncrement = 0.0), 0.9),
        ThrottleCase("zero_decrement", 0.9, 0.0, c.copy(powerDecrement = 0.0), 0.9),
        ThrottleCase("custom_increment", 0.9, 2.0, c.copy(powerIncrement = 2.5), 0.924),
        ThrottleCase("custom_decrement", 0.9, 0.0, c.copy(powerDecrement = 3.0), 0.882),
        ThrottleCase("upper_range", 2.999, 4.0, c, 3.0),
        ThrottleCase("lower_range", 0.001, -1.0, c, 0.0),
    )
    for (case in throttleCases) {
        val actual = AircraftLoiterController.throttle(case.current, case.target, case.config)
        // Production manual input uses Float increment arithmetic before returning a Double.
        verify(abs(actual - case.expected) < 1E-8, "throttle ${case.name}: $actual != ${case.expected}")
        summary.append("throttle,${case.name},nextPower,$actual\n")
    }

    // Shared checks use command angle displacement, not merely reported Motion: a command cannot
    // hide a discontinuity by reporting a smoother rate than the angle it actually applies.
    fun checkCommand(s: AircraftLoiterController.State, command: AircraftLoiterController.Command,
        config: AircraftLoiterController.Config, label: String) {
        val rates = listOf(AircraftLoiterController.wrap(command.yaw - s.yaw),
            command.pitch - s.pitch, command.bank - s.bank)
        val old = listOf(s.motion.yawRate, s.motion.pitchRate, s.motion.bankRate)
        val reported = listOf(command.motion.yawRate, command.motion.pitchRate, command.motion.bankRate)
        val caps = listOf(config.yawSpeed, config.pitchSpeed, config.rollSpeed).map { Math.toRadians(it.coerceAtLeast(0.0)) }
        verify((listOf(command.yaw, command.pitch, command.bank, command.power) + reported).all { it.isFinite() },
            "$label: finite command and motion")
        for (axis in 0..2) {
            verify(abs(rates[axis]) <= caps[axis] + epsilon, "$label axis $axis: rate cap")
            verify(abs(rates[axis] - reported[axis]) < epsilon, "$label axis $axis: actual/reported rate")
            verify(abs(rates[axis] - old[axis]) <= caps[axis] / config.attitudeRampTicks + epsilon,
                "$label axis $axis: acceleration cap (including mode transitions)")
        }
        val delta = command.power - s.power
        verify(command.power in 0.0..3.0 && delta <= 0.006 * config.powerIncrement * 1.6 + epsilon &&
            delta >= -0.006 * config.powerDecrement - epsilon, "$label: manual throttle bounds")
        val applied = command.applyTo(s)
        verify(applied.x == s.x && applied.y == s.y && applied.z == s.z &&
            applied.vx == s.vx && applied.vy == s.vy && applied.vz == s.vz,
            "$label: applyTo must not integrate position or forces")
        verify(applied.yaw == command.yaw && applied.pitch == command.pitch && applied.bank == command.bank &&
            applied.power == command.power.toFloat().toDouble() && applied.motion == command.motion,
            "$label: applyTo copies attitudes, Float-rounded power and motion")
    }

    // Real-controller repeated commands at fixed kinematics isolate mode transitions from physics.
    // Starting with a bank and switching guidance course forces nonzero rates across both edges.
    for ((name, config) in listOf("default" to c, "custom" to c.copy(powerIncrement = 0.25,
        powerDecrement = 2.0, attitudeRampTicks = 12.0))) {
        var state = initial.copy(bank = 0.2, yaw = 0.1)
        var transitionMoving = false
        repeat(320) { tick ->
            val active = tick in 40..179
            val guidance = if (active) AircraftTerrainAvoidance.Guidance(0.4, 170.0, 210.0) else null
            if (tick == 40 || tick == 180) transitionMoving = transitionMoving ||
                maxOf(abs(state.motion.yawRate), abs(state.motion.pitchRate), abs(state.motion.bankRate)) > 1E-6
            val command = AircraftLoiterController.step(state, config, guidance)
            checkCommand(state, command, config, "commands $name tick $tick active=$active")
            state = command.applyTo(state)
        }
        verify(transitionMoving, "commands $name: exercise mode transition with nonzero stored angular rate")
        val disabled = config.copy(powerIncrement = 0.0, powerDecrement = 0.0)
        for (guidance in listOf(null, AircraftTerrainAvoidance.Guidance(0.4, 170.0, 210.0))) {
            val command = AircraftLoiterController.step(initial, disabled, guidance)
            verify(command.power == initial.power, "commands $name: zero throttle authority in both modes")
        }
    }

    // Forecast must release its private exhausted latch, not fly an imaginary boosted climb for
    // the rest of the horizon. With an empty current footprint, its future equals normal loiter.
    run {
        val exhausted = AircraftTerrainAvoidance.Guidance(0.0, 170.0, 0.0, 150.0,
            remainingDistance = -100.0, lastX = initial.x, lastZ = initial.z)
        fun wallHeight(x: Int, z: Int): Double = if (z == 200) 150.0 else 0.0
        val released = AircraftTerrainAvoidance.scanFlightPath(initial, c, exhausted, 20.0, 360.0, 16.0, ::wallHeight)
        val normal = AircraftTerrainAvoidance.scanFlightPath(initial, c, null, 20.0, 360.0, 16.0, ::wallHeight)
        verify(released.isNotEmpty() && released == normal,
            "forecast: exhausted known passage must transition to normal throttle/altitude and retain angular memory")
    }

    // Exact R600 tangent start; unlike (-600, -365), its initial radius really is 600.
    // Second encounter intentionally demonstrates late detection, without weakening other suites.
    for ((name, nearZ) in listOf("r600_wall200" to 200.0, "diagnostic_late_wall45" to 45.0)) {
        val wall = ActuatorWall(-800.0, -400.0, nearZ, nearZ + 10.0, 150.0)
        var state = initial
        var guidance: AircraftTerrainAvoidance.Guidance? = null
        val corridor = sqrt(10.0 * 10.0 + 12.0 * 12.0 + 4.0 * 4.0)
        var detections = 0
        var releases = 0
        var firstRelease = -1
        var collisions = 0
        var firstCollision = -1
        var crossings = 0
        var maxRadius = 600.0
        var maxSpeed = 2.5
        var maxPower = state.power
        var maxRateDelta = 0.0
        var quietTicks = 0
        var recoveredTick = -1
        var settledTicks = 0
        var minimumClearance = Double.POSITIVE_INFINITY
        val trace = StringBuilder("tick,x,y,z,vx,vy,vz,yaw,pitch,bank,power,yawRate,pitchRate,bankRate,active,radius,speed,collision\n")
        fun terrain(x: Int, z: Int): Double = if (x.toDouble() >= wall.minX && x.toDouble() < wall.maxX &&
            z.toDouble() >= wall.nearZ && z.toDouble() < wall.farZ) wall.top else 0.0
        repeat(2500) { tick ->
            val observations = if (tick % 5 == 0) AircraftTerrainAvoidance.scanFlightPath(state, c, guidance,
                20.0, 360.0, corridor, ::terrain) else emptyList()
            val previous = guidance
            val tail = max(20.0, corridor + hypot(state.vx, state.vz) * 5.0)
            guidance = AircraftTerrainAvoidance.update(previous, state, observations, tail) {
                previous == null || AircraftTerrainAvoidance.isPassageClear(state, previous, corridor, ::terrain)
            }
            if (previous == null && guidance != null) detections++
            if (previous != null && guidance == null) {
                releases++
                if (firstRelease < 0) firstRelease = tick
                val remaining = previous.remainingDistance - hypot(state.x - previous.lastX, state.z - previous.lastZ)
                verify(remaining < -tail, "$name tick $tick: release arc-distance tail guard")
                verify(AircraftTerrainAvoidance.isPassageClear(state, previous, corridor, ::terrain),
                    "$name tick $tick: release passage guard")
            }
            val command = AircraftLoiterController.step(state, c, guidance)
            checkCommand(state, command, c, "$name tick $tick")
            maxRateDelta = max(maxRateDelta, maxOf(abs(command.motion.yawRate - state.motion.yawRate),
                abs(command.motion.pitchRate - state.motion.pitchRate), abs(command.motion.bankRate - state.motion.bankRate)))
            val accelerated = airborneStep(command.applyTo(state), c, tick + 100)
            verify(accelerated.x == state.x && accelerated.y == state.y && accelerated.z == state.z,
                "$name tick $tick: airborneStep must apply forces without moving position")
            val next = accelerated.copy(x = state.x + accelerated.vx, y = state.y + accelerated.vy,
                z = state.z + accelerated.vz)
            val clearance = actuatorWallClearance(state, next, wall)
            val collision = clearance != null && clearance <= 0.0
            if (clearance != null) {
                crossings++
                minimumClearance = min(minimumClearance, clearance)
            }
            if (collision) {
                collisions++
                if (firstCollision < 0) firstCollision = tick
            }
            val radius = hypot(next.x, next.z)
            val speed = sqrt(next.vx * next.vx + next.vy * next.vy + next.vz * next.vz)
            maxRadius = max(maxRadius, radius)
            maxSpeed = max(maxSpeed, speed)
            maxPower = max(maxPower, command.power)
            verify(listOf(next.x, next.y, next.z, speed, radius).all { it.isFinite() }, "$name tick $tick: finite flight")
            if (guidance == null && releases > 0) {
                quietTicks++
                settledTicks = if (quietTicks >= 400 && abs(next.y - c.altitude) < 0.1) settledTicks + 1 else 0
                if (settledTicks >= 100 && recoveredTick < 0) recoveredTick = tick
            } else {
                quietTicks = 0
                settledTicks = 0
            }
            trace.append("$tick,${next.x},${next.y},${next.z},${next.vx},${next.vy},${next.vz},${next.yaw},${next.pitch},${next.bank},${next.power},${next.motion.yawRate},${next.motion.pitchRate},${next.motion.bankRate},${guidance != null},$radius,$speed,$collision\n")
            state = next
        }
        verify(detections > 0, "$name: production scanner must exercise avoidance")
        if (name == "r600_wall200") {
            verify(collisions == 0 && crossings > 0, "$name: nominal R600 must clear the permanent wall")
            verify(maxRadius < 650.0, "$name: preserve orbit rather than escape past 800m; radius=$maxRadius")
            verify(recoveredTick >= 0, "$name: return to normal altitude after passage")
        }
        val outcome = when {
            collisions > 0 -> "MEASURED_COLLISION"
            crossings == 0 -> "NO_WALL_CROSSING_NOT_A_CLEARANCE_SUCCESS"
            else -> "MEASURED_COLLISION_FREE"
        }
        for ((metric, value) in linkedMapOf<String, Any>("outcome" to outcome, "ticks" to 2500,
            "bodyHalfWidth" to 10, "bodyHalfLength" to 12, "bodyHalfHeight" to 4,
            "maxOrbitRadius" to maxRadius, "maxSpeed" to maxSpeed, "maxPower" to maxPower,
            "maxAngularRateDelta" to maxRateDelta, "collisionTicks" to collisions,
            "firstCollisionTick" to firstCollision, "wallOverlapTicks" to crossings,
            "minimumEnvelopeClearance" to minimumClearance, "detections" to detections,
            "releases" to releases, "firstReleaseTick" to firstRelease, "recoveredTick" to recoveredTick)) {
            summary.append("coupled,$name,$metric,$value\n")
        }
        File(directory, "$name.csv").writeText(trace.toString())
        println("actuator $name: $outcome maxRadius=$maxRadius maxSpeed=$maxSpeed maxPower=$maxPower " +
            "maxRateDelta=$maxRateDelta collisionTicks=$collisions release=$firstRelease recovery=$recoveredTick")
    }
    summary.append("comparison,old_actuator,status,NOT_RUN_no_frozen_original_executed_no_old_data_invented\n")
    File(directory, "attitude.csv").writeText(attitudeTrace.toString())
    File(directory, "summary.csv").writeText(summary.toString())
    File(directory, "assertions.txt").writeText("$checks checks; ${failures.size} failures\n" +
        "Nominal R600 wall must be collision-free and radius<650m. Late detection is empirical.\n" +
        "Separate terrain matrix explicitly records the reduced-200m-sensor collision tradeoff.\n" +
        "OLD comparison not run: no frozen pre-turn controller was executed; no comparison values inferred.\n" +
        failures.joinToString("\n"))
    check(failures.isEmpty()) { "Aircraft actuator regression: ${failures.size}/$checks failed; " +
        "see ${File(directory, "assertions.txt")}:\n${failures.take(30).joinToString("\n")}" }
    return checks
}

private data class ActuatorWall(val minX: Double, val maxX: Double, val nearZ: Double,
    val farZ: Double, val top: Double)

/** Continuous segment vs wall inflated by a conservative swept AABB of the virtual 10/12/4 body. */
private fun actuatorWallClearance(a: AircraftLoiterController.State, b: AircraftLoiterController.State,
    wall: ActuatorWall): Double? {
    fun extent(s: AircraftLoiterController.State): DoubleArray {
        val sy = sin(s.yaw); val cy = cos(s.yaw)
        val sp = sin(s.pitch); val cp = cos(s.pitch)
        val sb = sin(s.bank); val cb = cos(s.bank)
        return doubleArrayOf(
            abs(cy * cb - sy * sp * sb) * 10.0 + abs(-cy * sb - sy * sp * cb) * 4.0 + abs(-sy * cp) * 12.0,
            abs(cp * sb) * 10.0 + abs(cp * cb) * 4.0 + abs(sp) * 12.0,
            abs(sy * cb + cy * sp * sb) * 10.0 + abs(-sy * sb + cy * sp * cb) * 4.0 + abs(cy * cp) * 12.0)
    }
    val ea = extent(a)
    val eb = extent(b)
    val padding = sqrt(260.0) * (abs(AircraftLoiterController.wrap(b.yaw - a.yaw)) +
        abs(b.pitch - a.pitch) + abs(b.bank - a.bank))
    val e = DoubleArray(3) { max(ea[it], eb[it]) + padding }
    var enter = 0.0
    var leave = 1.0
    fun slab(p: Double, d: Double, lo: Double, hi: Double): Boolean {
        if (abs(d) < 1E-12) return p in lo..hi
        val t0 = (lo - p) / d
        val t1 = (hi - p) / d
        enter = max(enter, min(t0, t1))
        leave = min(leave, max(t0, t1))
        return enter <= leave
    }
    if (!slab(a.x, b.x - a.x, wall.minX - e[0], wall.maxX + e[0]) ||
        !slab(a.z, b.z - a.z, wall.nearZ - e[2], wall.farZ + e[2])) return null
    val y0 = a.y + (b.y - a.y) * enter
    val y1 = a.y + (b.y - a.y) * leave
    // A wall occupies ground..top. An entirely underground box is not a wall intersection.
    if (max(y0, y1) + e[1] < 0.0) return null
    return min(y0, y1) - e[1] - wall.top
}
