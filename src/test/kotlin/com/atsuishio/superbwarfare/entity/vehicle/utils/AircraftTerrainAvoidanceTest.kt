package com.atsuishio.superbwarfare.entity.vehicle.utils

import java.io.File
import kotlin.math.*

/** Production scan + latch + flight director, driven by the independent JOML Float engine. */
fun terrainAvoidanceRegression(output: File): Int {
    val directory = File(output, "terrain-avoidance").apply { mkdirs() }
    val failures = mutableListOf<String>()
    var checks = 0
    fun verify(ok: Boolean, message: String) {
        checks++
        if (!ok) failures += message
    }
    val base = AircraftLoiterController.Config(0.0, 100.0, 0.0, 400.0)
    val initial = AircraftLoiterController.State(-400.0, 100.0, -365.0,
        0.0, 0.0, 2.5, 0.0, 0.0, 0.0, 0.9)
    val margin = 20.0

    // A one-column wall BETWEEN old 20m sample locations, including negative grid coordinates.
    val scanState = initial.copy(x = -0.25, z = -21.5)
    val thin = AircraftTerrainAvoidance.scan(scanState, base.altitude, margin) { _, z ->
        if (z == -11) 150.0 else 0.0
    }
    verify(thin.isNotEmpty(), "scan: missed 1m wall between 20m samples at negative coordinates")
    verify(thin.any { floor(it.z).toInt() == -11 && abs(it.clearanceAltitude - 170.0) < 1E-8 },
        "scan: must preserve world cell and absolute top + margin")
    // Each of the nine specified bearings must visit its own isolated target cell.
    for (ray in 0..8) {
        val bearing = Math.toRadians(-15.0 + ray * 3.75)
        val targetX = floor(scanState.x - sin(bearing) * 200.0).toInt()
        val targetZ = floor(scanState.z + cos(bearing) * 200.0).toInt()
        val hits = AircraftTerrainAvoidance.scan(scanState, base.altitude, margin) { x, z ->
            if (x == targetX && z == targetZ) 150.0 else 0.0
        }
        verify(hits.isNotEmpty(), "scan: missing fan ray $ray at ${Math.toDegrees(bearing)} degrees")
    }
    val outside = Math.toRadians(20.0)
    val outsideX = floor(scanState.x - sin(outside) * 200.0).toInt()
    val outsideZ = floor(scanState.z + cos(outside) * 200.0).toInt()
    verify(AircraftTerrainAvoidance.scan(scanState, base.altitude, margin) { x, z ->
        if (x == outsideX && z == outsideZ) 150.0 else 0.0
    }.isEmpty(), "scan: isolated target outside +/-15 degree fan must not be fabricated")
    var queriedBeyondUnknown = false
    val occluded = AircraftTerrainAvoidance.scan(scanState, base.altitude, margin) { _, z ->
        if (z >= -14) queriedBeyondUnknown = true
        when {
            z == -15 -> null
            z == -11 -> 150.0
            else -> 0.0
        }
    }
    verify(!queriedBeyondUnknown && occluded.isEmpty(), "scan: unknown column must truncate each ray without querying behind it")
    verify(AircraftTerrainAvoidance.scan(scanState, base.altitude, margin) { _, _ -> null }.isEmpty(),
        "scan: unknown terrain must not manufacture an obstacle")
    var queriedBeyondUnknownCorner = false
    val unknownCorner = AircraftTerrainAvoidance.scan(
        initial.copy(x = 0.5, z = 0.5, vx = 1.0, vz = 1.0), base.altitude, margin, 20.0,
    ) { x, z ->
        when {
            (x == 1 && z == 0) || (x == 0 && z == 1) -> null
            x >= 1 && z >= 1 -> { queriedBeyondUnknownCorner = true; 150.0 }
            else -> 0.0
        }
    }
    verify(!queriedBeyondUnknownCorner && unknownCorner.isEmpty(),
        "scan: supercover corner unknown neighbors must truncate before diagonal terrain")
    val descendingScan = AircraftTerrainAvoidance.scan(scanState.copy(y = 250.0, vy = -0.8), base.altitude, margin) { _, z ->
        if (z == -11) 150.0 else 0.0
    }
    verify(descendingScan.isEmpty(), "scan: descent must not promote a raw wall top below current Y-10 into a threat")

    // Contract checks are independent of flight physics; do not let a climb hide a latch bug.
    val first = AircraftTerrainAvoidance.update(null, initial,
        listOf(AircraftTerrainAvoidance.Obstacle(initial.x, 0.0, 170.0)))
    verify(first != null, "update: first obstacle must latch")
    if (first != null) {
        val above = initial.copy(y = 300.0, yaw = 1.0, vx = -1.0, vz = 2.0)
        val retained = AircraftTerrainAvoidance.update(first, above, emptyList())
        verify(retained == first, "update: climb and temporary no observation must retain original guidance")
        val extended = AircraftTerrainAvoidance.update(first, initial.copy(yaw = 0.7), listOf(
            AircraftTerrainAvoidance.Obstacle(initial.x + 10.0, 80.0, 210.0),
            AircraftTerrainAvoidance.Obstacle(initial.x, 120.0, 160.0)))
        verify(extended != null && extended.course == first.course && extended.clearanceAltitude == 210.0 &&
            extended.exitProjection >= first.exitProjection + 119.0,
            "update: retain diagnostic reference, highest clearance and farthest known passage independently")
        if (extended != null) {
            fun atProjection(p: Double) = initial.copy(x = initial.x,
                z = p, y = 310.0)
            verify(AircraftTerrainAvoidance.update(extended, atProjection(extended.exitProjection + 19.9), emptyList()) != null,
                "update: must not release before farthest obstacle +20m")
            verify(AircraftTerrainAvoidance.update(extended, atProjection(extended.exitProjection + 20.1), emptyList()) == null,
                "update: must release after farthest obstacle +20m")
        }
        for (bank in listOf(-35.0, 35.0)) {
            val s = initial.copy(bank = Math.toRadians(bank))
            val command = AircraftLoiterController.step(s, base, first)
            val lateral = AircraftLoiterController.step(s.copy(power = command.power),
                base.copy(powerIncrement = 0.0, powerDecrement = 0.0))
            verify(abs(command.bank - lateral.bank) < 1E-12 && abs(command.yaw - lateral.yaw) < 1E-12,
                "controller: avoidance must retain original lateral director, not level/straighten ($bank)")
            verify(command.power > s.power && command.power <= 2.0, "controller: avoidance must increase power toward 2")
        }
        val capped = AircraftLoiterController.step(initial, base.copy(clampPitchDegrees = 2.0, pitchSpeed = 90.0), first)
        verify(abs(capped.pitch) <= Math.toRadians(2.0) + 1E-8, "controller: body pitch cap must override avoidance 40 degree limit")
    }

    // A latch must follow arc progress even after the orbit turns behind its initial tangent.
    run {
        val start = initial.copy(x = 0.0, z = 0.0)
        var latch = AircraftTerrainAvoidance.update(null, start, listOf(
            AircraftTerrainAvoidance.Obstacle(100.0 - 100.0 * cos(3.0), 100.0 * sin(3.0),
                170.0, 150.0, 300.0)))
        var earlyRelease = false
        var releaseZ = Double.NaN
        for (i in 1..100) {
            val theta = i * Math.toRadians(2.0)
            val pose = start.copy(x = 100.0 - 100.0 * cos(theta), z = 100.0 * sin(theta))
            latch = AircraftTerrainAvoidance.update(latch, pose, emptyList())
            if (latch == null) {
                earlyRelease = theta * 100.0 < 320.0
                releaseZ = pose.z
                break
            }
        }
        verify(!earlyRelease && releaseZ.isFinite() && releaseZ < 0.0,
            "update: curved passage must retain for 300m arc + tail, then release behind initial tangent")
        val a = AircraftLoiterController.step(initial, base, first)
        val b = AircraftLoiterController.step(initial, base, first?.copy(course = 2.5, exitProjection = 9000.0))
        verify(a == b, "controller: diagnostic initial course/exit must not influence original orbit guidance")
    }

    val models = listOf(
        "a10" to base,
        "ac130" to base.copy(yawSpeed = 0.9, pitchSpeed = 0.3, rollSpeed = 0.2, speedRate = 0.6, powerIncrement = 0.7, powerDecrement = 0.5),
        "ju87" to base.copy(yawSpeed = 1.2, pitchSpeed = 1.1, rollSpeed = 1.1, liftSpeed = 1.25, speedRate = 0.7, resistance = 1.2, powerIncrement = 1.3, powerDecrement = 0.7),
        "kv16" to base.copy(yawSpeed = 1.2, pitchSpeed = 0.8, rollSpeed = 1.1, liftSpeed = 1.4, speedRate = 0.6, resistance = 1.3, powerIncrement = 2.0, powerDecrement = 1.0))
    data class Wall(val minX: Double, val maxX: Double, val nearZ: Double, val farZ: Double, val top: Double)
    data class Scenario(val name: String, val config: AircraftLoiterController.Config, val state: AircraftLoiterController.State,
        val walls: List<Wall>, val diagnostic: Boolean = false, val expectsHigher: Boolean = false,
        val sensorRange: Double = 360.0, val expectedLimitedRangeLoss: Boolean = false)
    fun wall(s: AircraftLoiterController.State, thickness: Int, top: Double = 150.0, distance: Double = 365.0) =
        Wall(floor(s.x) - 160.0, floor(s.x) + 161.0, floor(s.z + distance), floor(s.z + distance) + thickness, top)
    val scenarios = mutableListOf<Scenario>()
    for ((name, config) in models) for (thickness in listOf(1, 10, 40)) {
        scenarios += Scenario("${name}_wall${thickness}", config, initial, listOf(wall(initial, thickness)))
    }
    for (thickness in listOf(100, 200)) {
        scenarios += Scenario("a10_wall${thickness}", base, initial, listOf(wall(initial, thickness)))
    }
    for (range in listOf(200.0, 250.0)) {
        // Explicit requested tradeoff: original orbit bank + manual-rate spool + inertial pitch.
        // The formerly clear 200m *reduced sensor* fixture now penetrates the virtual wall; retain
        // it as a REQUIRED loss characterization, not a silent pass or a generic diagnostic.
        scenarios += Scenario("a10_range${range.toInt()}", base, initial, listOf(wall(initial, 10)),
            sensorRange = range, expectedLimitedRangeLoss = range == 200.0)
    }
    for (bank in listOf(-35.0, 35.0)) {
        val s = initial.copy(bank = Math.toRadians(bank))
        scenarios += Scenario("a10_bank${bank.toInt()}", base, s, listOf(wall(s, 10)))
    }
    val descending = initial.copy(y = 180.0, vy = -0.6, pitch = Math.toRadians(10.0))
    scenarios += Scenario("a10_descending", base, descending, listOf(wall(descending, 10)))
    val negative = initial.copy(x = -2400.25, z = -2365.5)
    scenarios += Scenario("a10_negative_cells", base.copy(centerX = -2000.25, centerZ = -2000.5), negative,
        listOf(wall(negative, 1)))
    scenarios += Scenario("a10_later_higher_wall", base, initial,
        listOf(wall(initial, 10), wall(initial, 10, top = 190.0, distance = 455.0)), expectsHigher = true)
    scenarios += Scenario("diagnostic_late_detection_45m", base, initial,
        listOf(wall(initial, 10, distance = 45.0)), diagnostic = true)
    scenarios += Scenario("diagnostic_slow_attitude", base.copy(pitchSpeed = 0.02, rollSpeed = 0.02),
        initial.copy(bank = Math.toRadians(35.0), vy = -0.6), listOf(wall(initial, 10)), diagnostic = true)

    // Explicitly VIRTUAL box dimensions, NOT a claim about any entity's actual collision OBB.
    data class Body(val halfWidth: Double, val halfLength: Double, val halfHeight: Double)
    data class Extent(val x: Double, val y: Double, val z: Double)
    fun extent(s: AircraftLoiterController.State, body: Body): Extent {
        val sy = sin(s.yaw); val cy = cos(s.yaw)
        val sp = sin(s.pitch); val cp = cos(s.pitch)
        val sb = sin(s.bank); val cb = cos(s.bank)
        return Extent(
            abs(cy * cb - sy * sp * sb) * body.halfWidth + abs(-cy * sb - sy * sp * cb) * body.halfHeight + abs(-sy * cp) * body.halfLength,
            abs(cp * sb) * body.halfWidth + abs(cp * cb) * body.halfHeight + abs(sp) * body.halfLength,
            abs(sy * cb + cy * sp * sb) * body.halfWidth + abs(-sy * sb + cy * sp * cb) * body.halfHeight + abs(cy * cp) * body.halfLength)
    }
    fun sweptExtent(a: AircraftLoiterController.State, b: AircraftLoiterController.State, body: Body): Extent {
        val ea = extent(a, body); val eb = extent(b, body)
        val radius = sqrt(body.halfWidth.pow(2) + body.halfLength.pow(2) + body.halfHeight.pow(2))
        // Any box point moves <= radius * total Euler-angle travel. This covers intermediate
        // attitudes conservatively too, rather than pretending endpoint AABBs are an exact OBB sweep.
        val padding = radius * (abs(AircraftLoiterController.wrap(b.yaw - a.yaw)) + abs(b.pitch - a.pitch) + abs(b.bank - a.bank))
        return Extent(max(ea.x, eb.x) + padding, max(ea.y, eb.y) + padding, max(ea.z, eb.z) + padding)
    }
    // Minkowski-inflated wall slabs vs continuous center segment. Vertical inflation is checked below.
    fun segmentInterval(a: AircraftLoiterController.State, b: AircraftLoiterController.State, w: Wall, e: Extent): Pair<Double, Double>? {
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
        if (!slab(a.x, b.x - a.x, w.minX - e.x, w.maxX + e.x) ||
            !slab(a.z, b.z - a.z, w.nearZ - e.z, w.farZ + e.z)) return null
        return enter to leave
    }
    val summary = StringBuilder("case,classification,sensorRange,bodyHalfWidth,bodyHalfLength,bodyHalfHeight,firstDetectionTick,firstDetectionDistance,firstEnvelopeOverlapTick,fullBodyCrossingTick,collisionTick,minEnvelopeBottomClearance,peakAltitude,releaseTick,releaseCount,bestQuietAltitudeError,lastQuietAltitudeError,tailAltitudeError,sawHigherTarget,contractErrors\n")
    for (case in scenarios) {
        val body = if (case.name.startsWith("ac130")) Body(18.0, 18.0, 5.0) else Body(10.0, 12.0, 4.0)
        var state = case.state
        var guidance: AircraftTerrainAvoidance.Guidance? = null
        var firstDetection = -1
        var detectionDistance = Double.NaN
        var firstCrossing = -1
        var fullBodyCrossing = -1
        var collisionTick = -1
        var releaseTick = -1
        var releaseCount = 0
        var quietTicks = 0
        var bestQuietAltitudeError = Double.POSITIVE_INFINITY
        var lastQuietAltitudeError = Double.NaN
        val quietErrors = java.util.ArrayDeque<Double>()
        var minClearance = Double.POSITIVE_INFINITY
        var peak = state.y
        var tailError = 0.0
        var higher = false
        var contractErrors = 0
        val contractCounts = linkedMapOf<String, Int>()
        val contractLog = StringBuilder("tick,kind,x,y,z,yaw,pitch,bank,activeCourse,targetAltitude,exitProjection,detail\n")
        fun contractError(tick: Int, kind: String, detail: String = "") {
            contractErrors++
            contractCounts[kind] = (contractCounts[kind] ?: 0) + 1
            contractLog.append("$tick,$kind,${state.x},${state.y},${state.z},${state.yaw},${state.pitch},${state.bank},${guidance?.course ?: ""},${guidance?.clearanceAltitude ?: ""},${guidance?.exitProjection ?: ""},${detail.replace(',', ';')}\n")
        }
        val corridorRadius = sqrt(body.halfWidth.pow(2) + body.halfLength.pow(2) + body.halfHeight.pow(2))
        val trace = StringBuilder("tick,x,y,z,vx,vy,vz,yaw,pitch,bank,power,scanned,obstacles,active,course,targetAltitude,exitProjection,projection,commandYaw,commandPitch,commandBank,commandPower,sweptHalfX,sweptHalfY,sweptHalfZ,segmentEnvelopeBottomClearance,collision\n")
        fun terrainHeight(x: Int, z: Int): Double = case.walls.filter {
            x.toDouble() >= it.minX && x.toDouble() < it.maxX && z.toDouble() >= it.nearZ && z.toDouble() < it.farZ
        }.maxOfOrNull { it.top } ?: 0.0
        var detectionAltitude = Double.NaN
        repeat(6500) { tick ->
            val scanned = tick % 5 == 0
            val observations = if (scanned) AircraftTerrainAvoidance.scanFlightPath(state, case.config, guidance,
                margin, case.sensorRange, corridorRadius, ::terrainHeight) else emptyList()
            val previous = guidance
            val tailClearance = max(20.0, corridorRadius + hypot(state.vx, state.vz) * 5.0)
            guidance = AircraftTerrainAvoidance.update(previous, state, observations, tailClearance) {
                previous == null || AircraftTerrainAvoidance.isPassageClear(state, previous, corridorRadius, ::terrainHeight)
            }
            val active = guidance
            val projection = active?.let { -state.x * sin(it.course) + state.z * cos(it.course) }
            if (previous != null && active == null) {
                val remaining = previous.remainingDistance - hypot(state.x - previous.lastX, state.z - previous.lastZ)
                if (remaining >= -tailClearance) contractError(tick, "release_before_tail_clearance", "remainingArc=$remaining tailClearance=$tailClearance previous=$previous")
                val e = extent(state, body)
                if (case.walls.any { state.x + e.x >= it.minX && state.x - e.x <= it.maxX &&
                        state.z + e.z >= it.nearZ && state.z - e.z <= it.farZ }) contractError(tick, "release_body_overlaps_wall", "extent=$e previous=$previous")
                releaseCount++
                if (releaseTick < 0) releaseTick = tick
            }
            if (previous != null && active != null) {
                if (active.course != previous.course) contractError(tick, "course_changed", "previous=$previous active=$active")
                if (active.clearanceAltitude < previous.clearanceAltitude) contractError(tick, "target_decreased", "previous=$previous active=$active")
                if (active.exitProjection < previous.exitProjection) contractError(tick, "exit_decreased", "previous=$previous active=$active")
            }
            if (active != null && firstDetection < 0) {
                firstDetection = tick
                detectionAltitude = state.y
                detectionDistance = case.walls.first().nearZ - state.z
            }
            if (active != null && active.clearanceAltitude >= 210.0 - 1E-8) higher = true
            val command = AircraftLoiterController.step(state, case.config, active)
            if (!listOf(command.yaw, command.pitch, command.bank, command.power).all { it.isFinite() }) contractError(tick, "nonfinite_command", "$command")
            val pitchLimit = Math.toRadians(min(if (active != null) 40.0 else 20.0, case.config.clampPitchDegrees.coerceAtLeast(0.0)))
            val pitchRate = Math.toRadians(case.config.pitchSpeed.coerceAtLeast(0.0))
            // On release, angular inertia may coast outward while braking from the old envelope.
            // Allow only the previous outward rate, not an instantaneous 40->20deg attitude snap.
            if (abs(command.pitch - state.pitch) > pitchRate + 1E-6) contractError(tick, "pitch_rate", "command=${command.pitch} rate=$pitchRate")
            val coast = max(0.0, sign(state.pitch) * state.motion.pitchRate)
            if (abs(command.pitch) > max(pitchLimit, abs(state.pitch)) + coast + 1E-6) contractError(tick, "pitch_envelope", "command=${command.pitch} limit=$pitchLimit coast=$coast")
            if (abs(AircraftLoiterController.wrap(command.yaw - state.yaw)) > Math.toRadians(case.config.yawSpeed.coerceAtLeast(0.0)) + 1E-6) contractError(tick, "yaw_rate", "command=${command.yaw}")
            if (abs(command.bank - state.bank) > Math.toRadians(case.config.rollSpeed.coerceAtLeast(0.0)) + 1E-6) contractError(tick, "roll_rate", "command=${command.bank}")
            val rates = listOf(
                Triple(AircraftLoiterController.wrap(command.yaw - state.yaw), state.motion.yawRate, case.config.yawSpeed),
                Triple(command.pitch - state.pitch, state.motion.pitchRate, case.config.pitchSpeed),
                Triple(command.bank - state.bank, state.motion.bankRate, case.config.rollSpeed))
            if (rates.any { abs(it.first - it.second) > Math.toRadians(it.third) / case.config.attitudeRampTicks + 1E-6 })
                contractError(tick, "angular_acceleration", "$rates")
            val powerDelta = command.power - state.power
            if (powerDelta > 0.006 * case.config.powerIncrement * 1.6 + 1E-6 ||
                powerDelta < -0.006 * case.config.powerDecrement - 1E-6)
                contractError(tick, "manual_throttle_rate", "$command")
            if (active != null) {
                val lateral = AircraftLoiterController.step(state.copy(power = command.power),
                    case.config.copy(powerIncrement = 0.0, powerDecrement = 0.0))
                if (abs(command.bank - lateral.bank) > 1E-10 || abs(command.yaw - lateral.yaw) > 1E-10)
                    contractError(tick, "lateral_override", "avoidance=$command original=$lateral")
            }
            val accelerated = airborneStep(command.applyTo(state), case.config, 100 + tick)
            val next = accelerated.copy(x = state.x + accelerated.vx, y = state.y + accelerated.vy, z = state.z + accelerated.vz)
            val envelope = sweptExtent(state, next, body)
            if (fullBodyCrossing < 0 && firstCrossing >= 0 && next.z - envelope.z > case.walls.maxOf { it.farZ }) fullBodyCrossing = tick
            var segmentClearance = Double.POSITIVE_INFINITY
            var collision = false
            for (w in case.walls) {
                val interval = segmentInterval(state, next, w, envelope) ?: continue
                if (firstCrossing < 0) firstCrossing = tick
                val y0 = state.y + (next.y - state.y) * interval.first
                val y1 = state.y + (next.y - state.y) * interval.second
                segmentClearance = min(segmentClearance, min(y0, y1) - envelope.y - w.top)
                if (min(y0, y1) - envelope.y <= w.top && max(y0, y1) + envelope.y >= 0.0) collision = true
            }
            minClearance = min(minClearance, segmentClearance)
            if (collision && collisionTick < 0) collisionTick = tick
            peak = max(peak, next.y)
            if (tick >= 5500) tailError = max(tailError, abs(next.y - case.config.altitude))
            if (active == null && releaseCount > 0) {
                quietTicks++
                lastQuietAltitudeError = abs(next.y - case.config.altitude)
                quietErrors.addLast(lastQuietAltitudeError)
                if (quietErrors.size > 100) quietErrors.removeFirst()
                // A real 100-tick settled window after >=400 uninterrupted threat-free ticks.
                if (quietTicks >= 400 && quietErrors.size == 100) {
                    bestQuietAltitudeError = min(bestQuietAltitudeError, quietErrors.maxOrNull() ?: Double.POSITIVE_INFINITY)
                }
            } else {
                quietTicks = 0
                quietErrors.clear()
            }
            trace.append("$tick,${state.x},${state.y},${state.z},${state.vx},${state.vy},${state.vz},${state.yaw},${state.pitch},${state.bank},${state.power},$scanned,${observations.size},${active != null},${active?.course ?: ""},${active?.clearanceAltitude ?: ""},${active?.exitProjection ?: ""},${projection ?: ""},${command.yaw},${command.pitch},${command.bank},${command.power},${envelope.x},${envelope.y},${envelope.z},$segmentClearance,$collision\n")
            state = next
        }
        File(directory, "${case.name}.csv").writeText(trace.toString())
        File(directory, "${case.name}_contracts.csv").writeText(contractLog.toString())
        if (contractCounts.isNotEmpty()) println("terrain ${case.name} contract categories: $contractCounts")
        val classification = when {
            case.diagnostic && firstCrossing < 0 -> "DIAGNOSTIC_NO_WALL_CROSSING"
            case.diagnostic -> if (collisionTick >= 0) "DIAGNOSTIC_COLLISION" else "DIAGNOSTIC_CLEAR"
            case.expectedLimitedRangeLoss -> if (collisionTick >= 0) "EXPECTED_TRADEOFF_COLLISION" else "UNEXPECTED_TRADEOFF_CLEAR"
            collisionTick >= 0 -> "FAIL_COLLISION"
            else -> "REQUIRED"
        }
        summary.append("${case.name},$classification,${case.sensorRange},${body.halfWidth},${body.halfLength},${body.halfHeight},$firstDetection,$detectionDistance,$firstCrossing,$fullBodyCrossing,$collisionTick,$minClearance,$peak,$releaseTick,$releaseCount,$bestQuietAltitudeError,$lastQuietAltitudeError,$tailError,$higher,$contractErrors\n")
        println("terrain ${case.name}: $classification detection=$detectionDistance crossing=$firstCrossing collision=$collisionTick clearance=$minClearance release=$releaseTick tailAltitudeError=$tailError")
        verify(contractErrors == 0, "${case.name}: $contractErrors guidance/controller contract violations")
        if (!case.diagnostic) {
            val firstWallTop = case.walls.first().top
            val eligibleAtStart = case.state.y <= firstWallTop + 10.0
            verify(firstDetection >= 0 && detectionDistance > 0.0 &&
                (!eligibleAtStart || detectionDistance >= case.sensorRange - 40.0) &&
                detectionDistance <= case.sensorRange + corridorRadius + 0.5 && detectionAltitude <= firstWallTop + 10.0,
                "${case.name}: first detection must respect range AND raw top >= current Y-10; distance=$detectionDistance y=$detectionAltitude")
            verify(firstCrossing >= 0, "${case.name}: flight must actually cross wall footprint, not evade test geometry")
            if (case.expectedLimitedRangeLoss) {
                verify(collisionTick >= 0 && minClearance < 0.0,
                    "${case.name}: explicitly retain measured limited-range smoothing tradeoff, not a safety success; tick=$collisionTick clearance=$minClearance")
            } else verify(collisionTick < 0 && minClearance > 0.0,
                "${case.name}: continuous segment/AABB collision at tick $collisionTick; clearance=$minClearance")
            verify(fullBodyCrossing >= 0 && releaseTick > fullBodyCrossing,
                "${case.name}: complete virtual body must cross farthest wall before cache releases; crossing=$fullBodyCrossing release=$releaseTick")
            verify(releaseCount > 0 && bestQuietAltitudeError < 0.1,
                "${case.name}: needs a settled 100tick altitude window after >=400 quiet ticks following release; releases=$releaseCount bestError=$bestQuietAltitudeError")
            if (case.expectsHigher) verify(higher, "${case.name}: later higher obstacle must raise latched target")
        }
    }
    File(directory, "summary.csv").writeText(summary.toString())
    File(directory, "assertions.txt").writeText("$checks checks; ${failures.size} failures\n" +
        "20 nominal collision-free cases; 1 explicitly required reduced-200m-sensor collision characterization; 2 diagnostics.\n" +
        "Zero assertion failures does NOT mean zero collisions in the tradeoff/diagnostic cases.\n" + failures.joinToString("\n"))
    check(failures.isEmpty()) { "Terrain avoidance regression: ${failures.size}/$checks failed; see ${File(directory, "summary.csv")}:\n${failures.joinToString("\n")}" }
    return checks
}
