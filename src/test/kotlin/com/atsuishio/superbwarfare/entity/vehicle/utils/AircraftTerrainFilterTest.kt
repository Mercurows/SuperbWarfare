package com.atsuishio.superbwarfare.entity.vehicle.utils

import java.io.File
import kotlin.math.*

/** Regression for the player's forward-only, raw terrain-top >= current Y-10 policy. */
fun terrainThreatFilterRegression(output: File): Int {
    val directory = File(output, "terrain-filter").apply { mkdirs() }
    var checks = 0
    val failures = mutableListOf<String>()
    fun verify(ok: Boolean, message: String) {
        checks++
        if (!ok) failures += message
    }
    val config = AircraftLoiterController.Config(0.0, 100.0, 0.0, 400.0)
    val initial = AircraftLoiterController.State(-400.0, 100.0, 0.0,
        0.0, 0.0, 2.5, 0.0, 0.0, 0.0, 0.9)
    for (top in listOf(89.999, 90.0, 90.001)) {
        val hits = AircraftTerrainAvoidance.scan(initial, 100.0, 200.0, 100.0) { _, z ->
            if (z == 40) top else 0.0
        }
        verify(hits.isNotEmpty() == (top >= 90.0), "raw top boundary: $top; margin must not affect Y-10")
    }
    val tallAfterLow = AircraftTerrainAvoidance.scan(initial, 100.0, 20.0, 100.0) { _, z ->
        when (z) { 20 -> 89.0; 40 -> 150.0; else -> 0.0 }
    }
    verify(tallAfterLow.any { floor(it.z).toInt() == 40 }, "ignored low roofs must not truncate a later high wall")
    val cornerState = initial.copy(x = 0.5, z = 0.5, vx = 1.0, vz = 1.0)
    verify(AircraftTerrainAvoidance.scan(cornerState, 100.0, 200.0, 20.0) { x, z ->
        if ((x == 1 && z == 0) || (x == 0 && z == 1)) 89.999 else 0.0
    }.isEmpty(), "DDA supercover corner must apply raw-top filter too")
    val descending = initial.copy(y = 160.0, vy = -0.8)
    verify(AircraftTerrainAvoidance.scanFlightPath(descending, config, null, 50.0) { _, _ -> 149.999 }.isEmpty(),
        "descending forecast must use real current Y-10, not virtual Y or route altitude")
    verify(AircraftTerrainAvoidance.scanFlightPath(descending, config, null, 50.0) { _, z ->
        if (z == 40) 150.0 else 0.0
    }.isNotEmpty(), "front obstacle exactly current Y-10 remains eligible")
    var readRear = false
    val rear = AircraftTerrainAvoidance.scanFlightPath(initial.copy(yaw = PI), config, null, 20.0, 900.0) { _, z ->
        if (z < 0) { readRear = true; 150.0 } else 0.0
    }
    verify(rear.isEmpty() && !readRear, "forecast must ignore current velocity rear half-plane, even with opposite yaw")
    var readUnderneath = false
    val underfoot = AircraftTerrainAvoidance.scanFlightPath(initial, config, null, 20.0) { x, z ->
        if (x == -400 && z == 0) { readUnderneath = true; 150.0 } else 0.0
    }
    verify(underfoot.isEmpty() && !readUnderneath, "current origin column is not a forward obstacle")
    var readRearUnknown = false
    val front = AircraftTerrainAvoidance.scanFlightPath(initial, config, null, 20.0) { _, z ->
        when { z < 0 -> { readRearUnknown = true; null }; z == 50 -> 150.0; else -> 0.0 }
    }
    verify(!readRearUnknown && front.isNotEmpty(), "rear unknowns must not truncate valid forward sensing")

    // A prior REAL wall still owns passage clearance; filtering is not permission to release over it.
    val latch = AircraftTerrainAvoidance.update(null, initial,
        listOf(AircraftTerrainAvoidance.Obstacle(initial.x, 30.0, 170.0, 150.0)))!!
    val aboveWall = initial.copy(y = 200.0, z = 10.0)
    val lowObservations = AircraftTerrainAvoidance.scanFlightPath(aboveWall, config, latch, 20.0) { _, _ -> 150.0 }
    val retained = AircraftTerrainAvoidance.update(latch, aboveWall, lowObservations)
    verify(lowObservations.isEmpty() && retained != null && retained.exitProjection == latch.exitProjection &&
        retained.clearanceAltitude == latch.clearanceAltitude && abs(retained.remainingDistance - 20.0) < 1E-9,
        "low observations must not extend known passage; only actual arc progress reduces remaining distance")
    verify(AircraftTerrainAvoidance.update(latch, aboveWall.copy(z = 51.0), lowObservations) == null,
        "known wall releases after exit plus tail, despite ignored low roofs")

    val stillOverWall = aboveWall.copy(z = 51.0)
    verify(AircraftTerrainAvoidance.update(latch, stillOverWall, emptyList()) {
        AircraftTerrainAvoidance.isPassageClear(stillOverWall, latch, 16.0) { _, z -> if (z in 30..80) 150.0 else 0.0 }
    }?.let { it.clearanceAltitude == latch.clearanceAltitude && it.minimumTerrainTop == latch.minimumTerrainTop } == true,
        "body still over unseen thick-wall continuation must retain known passage")
    verify(AircraftTerrainAvoidance.update(latch, stillOverWall, emptyList()) {
        AircraftTerrainAvoidance.isPassageClear(stillOverWall, latch, 16.0) { _, _ -> 88.0 }
    } == null, "low roofs under body must not hold/extend a known higher wall")
    verify(!AircraftTerrainAvoidance.isPassageClear(stillOverWall, latch, 16.0) { _, _ -> null },
        "unknown body footprint must not clear a known wall")
    val higherLatch = AircraftTerrainAvoidance.update(latch, initial,
        listOf(AircraftTerrainAvoidance.Obstacle(initial.x, 60.0, 210.0, 190.0)))!!
    verify(higherLatch.minimumTerrainTop == 150.0 && higherLatch.clearanceAltitude == 210.0,
        "release guard must retain lower known walls independently of highest climb demand")

    // Coupled A-10 control + independent Float engine. Ground/roofs are raw Y85/Y88.
    // This checks false-trigger/radius recovery, NOT actual model/OBB clearance for ignored terrain.
    File(directory, "summary.csv").printWriter().use { summary ->
        summary.println("case,ticks,avoidanceTicks,maxRadius,tailRadiusError,tailAltitudeError")
        for ((name, start) in listOf("low_roofs_on_orbit" to initial,
            "post_wall_descent" to initial.copy(y = 180.0, z = 40.0, vy = -0.6))) {
            var state = start
            var guidance: AircraftTerrainAvoidance.Guidance? = null
            var avoidanceTicks = 0
            var maxRadius = 0.0
            var tailRadiusError = 0.0
            var tailAltitudeError = 0.0
            File(directory, "$name.csv").printWriter().use { trace ->
                trace.println("tick,x,y,z,radius,avoiding")
                repeat(2000) { tick ->
                    val observations = if (tick % 5 == 0) AircraftTerrainAvoidance.scanFlightPath(
                        state, config, guidance, 20.0, corridorHalfWidth = 20.0,
                    ) { x, z -> if ((Math.floorDiv(x, 24) xor Math.floorDiv(z, 24)) and 3 == 0) 88.0 else 85.0 }
                    else emptyList()
                    guidance = AircraftTerrainAvoidance.update(guidance, state, observations, 35.0)
                    if (guidance != null) avoidanceTicks++
                    val command = AircraftLoiterController.step(state, config, guidance)
                    state = airborneStep(command.applyTo(state), config, tick + 100)
                    state = state.copy(x = state.x + state.vx, y = state.y + state.vy, z = state.z + state.vz)
                    val radius = hypot(state.x, state.z)
                    maxRadius = max(maxRadius, radius)
                    if (tick >= 1500) {
                        tailRadiusError = max(tailRadiusError, abs(radius - 400.0))
                        tailAltitudeError = max(tailAltitudeError, abs(state.y - 100.0))
                    }
                    trace.println("$tick,${state.x},${state.y},${state.z},$radius,${guidance != null}")
                }
            }
            summary.println("$name,2000,$avoidanceTicks,$maxRadius,$tailRadiusError,$tailAltitudeError")
            verify(avoidanceTicks == 0, "$name: ground/low buildings must not start avoidance during recovery")
            verify(tailRadiusError < 5.0 && tailAltitudeError < 0.1, "$name: must return to requested orbit/height")
            if (name == "low_roofs_on_orbit") verify(maxRadius < 420.0, "$name: false threats must not inflate orbit radius")
        }
    }
    File(directory, "assertions.txt").writeText("$checks checks; ${failures.size} failures\n" + failures.joinToString("\n"))
    check(failures.isEmpty()) { "Terrain threat filter regression failed:\n" + failures.joinToString("\n") }
    return checks
}
