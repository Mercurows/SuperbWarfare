package com.atsuishio.superbwarfare.entity.vehicle.utils

import java.io.File
import kotlin.math.*

/** Isolate the FORMER vertical-request caps under CURRENT servos/throttle, NOT an old-system replay. */
fun terrainLimitedAuthorityBaseline(output: File): Int {
    val directory = File(output, "terrain-avoidance").apply { mkdirs() }
    val config = AircraftLoiterController.Config(0.0, 100.0, 0.0, 400.0)
    val summary = StringBuilder("range,firstDemandTick,centerCollisionTick,minCenterClearance\n")
    var shortRangeCollision = -1
    for (range in listOf(200.0, 360.0)) {
        var state = AircraftLoiterController.State(-400.0, 100.0, -365.0,
            0.0, 0.0, 2.5, 0.0, 0.0, 0.0, 0.9)
        var demanded = false
        var firstDemand = -1
        var collisionTick = -1
        var minClearance = Double.POSITIVE_INFINITY
        val trace = StringBuilder("tick,x,y,z,vx,vy,vz,pitch,bank,power,maxDemand,centerClearance\n")
        repeat(400) { tick ->
            if (!demanded && tick % 5 == 0 && -state.z <= range) {
                demanded = true
                firstDemand = tick
            }
            // Old minClimb=1: request +.2*vH, preserve normal bank/power and +/-20deg pitch.
            // Changing ONLY altitude gives exactly the same capped desiredVy as that old branch.
            val limited = if (demanded && state.z <= 30.0) config.copy(
                altitude = max(config.altitude, state.y + .2 * hypot(state.vx, state.vz) / .025)) else config
            val command = AircraftLoiterController.step(state, limited)
            val accelerated = airborneStep(command.applyTo(state), config, 100 + tick)
            val next = accelerated.copy(x = state.x + accelerated.vx, y = state.y + accelerated.vy,
                z = state.z + accelerated.vz)
            var enter = 0.0
            var leave = 1.0
            fun slab(p: Double, d: Double, low: Double, high: Double): Boolean {
                if (abs(d) < 1E-12) return p in low..high
                val a = (low - p) / d
                val b = (high - p) / d
                enter = max(enter, min(a, b)); leave = min(leave, max(a, b))
                return enter <= leave
            }
            var clearance = Double.POSITIVE_INFINITY
            if (slab(state.x, next.x - state.x, -560.0, -239.0) && slab(state.z, next.z - state.z, 0.0, 10.0)) {
                clearance = min(state.y + (next.y - state.y) * enter,
                    state.y + (next.y - state.y) * leave) - 150.0
                minClearance = min(minClearance, clearance)
                if (clearance <= 0.0 && collisionTick < 0) collisionTick = tick
            }
            trace.append("$tick,${state.x},${state.y},${state.z},${state.vx},${state.vy},${state.vz},${state.pitch},${state.bank},${state.power},$demanded,$clearance\n")
            state = next
        }
        if (range == 200.0) shortRangeCollision = collisionTick
        summary.append("$range,$firstDemand,$collisionTick,$minClearance\n")
        File(directory, "limited_authority_${range.toInt()}.csv").writeText(trace.toString())
    }
    File(directory, "limited_authority_summary.csv").writeText(summary.toString())
    check(shortRangeCollision >= 0) { "Former .2*vH authority must reproduce center penetration of the +50m wall at 200m detection" }
    return 1
}
