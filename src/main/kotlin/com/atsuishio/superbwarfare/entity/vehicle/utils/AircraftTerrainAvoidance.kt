package com.atsuishio.superbwarfare.entity.vehicle.utils

import kotlin.math.*

/** World-independent terrain corridor scan and latched escape guidance. No mouse-input blending. */
object AircraftTerrainAvoidance {
    // Bijective 64-bit mixing keeps column identity but avoids HashMap<Long,...>'s x XOR z hash
    // degenerating into large collision buckets for a dense curved flight corridor.
    private fun columnKey(x: Int, z: Int): Long {
        var key = (x.toLong() shl 32) xor (z.toLong() and 0xffffffffL)
        key = (key xor (key ushr 30)) * -4658895280553007687L
        key = (key xor (key ushr 27)) * -7723592293110705685L
        return key xor (key ushr 31)
    }

    /** Snapshot of the REAL aircraft, never the descending/turning forecast pose.
     * Raw terrain tops below Y-10 and columns under/behind us cannot start or extend avoidance.
     * Safety margin is applied only after this filter, so it cannot promote low roofs into threats.
     */
    private class ThreatWindow(state: AircraftLoiterController.State) {
        private val x = state.x
        private val z = state.z
        private val originX = floor(x).toInt()
        private val originZ = floor(z).toInt()
        private val minimumTop = state.y - 10.0
        private val course = if (hypot(state.vx, state.vz) > 0.01) atan2(-state.vx, state.vz) else state.yaw
        private val forwardX = -sin(course)
        private val forwardZ = cos(course)

        fun isAhead(bx: Int, bz: Int): Boolean =
            (bx != originX || bz != originZ) && (bx + 0.5 - x) * forwardX + (bz + 0.5 - z) * forwardZ > 0.0

        fun acceptsTop(top: Double): Boolean = top >= minimumTop
    }

    data class Obstacle(val x: Double, val z: Double, val clearanceAltitude: Double,
        val terrainTop: Double = clearanceAltitude, val pathDistance: Double = Double.NaN)

    /** Course/projection are diagnostic references ONLY, never steering commands.
     * The latch uses horizontal arc distance, so an orbit need not cross a fixed exit plane.
     */
    data class Guidance(val course: Double, val clearanceAltitude: Double, val exitProjection: Double,
        val minimumTerrainTop: Double = clearanceAltitude, val remainingDistance: Double = Double.NaN,
        val lastX: Double = Double.NaN, val lastZ: Double = Double.NaN)

    /** Owned by one VehicleEntity instance, never keyed by Entity.equals (which compares numeric IDs). */
    data class Cache(
        val guidance: Guidance?, val lastTick: Int, val lastScanTick: Int, val dimension: String,
        val lastX: Double, val lastY: Double, val lastZ: Double,
        val motion: AircraftLoiterController.Motion = AircraftLoiterController.Motion(),
    )

    /**
     * Hold the highest observed safe altitude until the aircraft AND its tail have passed the hazard.
     * An empty/unknown scan or having climbed above the wall is NOT evidence that it is behind us.
     */
    fun update(
        previous: Guidance?, state: AircraftLoiterController.State,
        obstacles: List<Obstacle>, clearanceDistance: Double = 20.0,
        passageClear: (() -> Boolean)? = null,
    ): Guidance? {
        if (previous == null && obstacles.isEmpty()) return null
        val course = previous?.course ?: if (hypot(state.vx, state.vz) > 0.01) {
            atan2(-state.vx, state.vz)
        } else state.yaw
        val fx = -sin(course)
        val fz = cos(course)
        var altitude = previous?.clearanceAltitude ?: Double.NEGATIVE_INFINITY
        var minimumTerrainTop = previous?.minimumTerrainTop ?: Double.POSITIVE_INFINITY
        var exit = previous?.exitProjection ?: (state.x * fx + state.z * fz)
        var remaining = if (previous == null) 0.0 else if (previous.remainingDistance.isFinite() &&
            previous.lastX.isFinite() && previous.lastZ.isFinite()) {
            previous.remainingDistance - hypot(state.x - previous.lastX, state.z - previous.lastZ)
        } else previous.exitProjection - (state.x * fx + state.z * fz)
        for (obstacle in obstacles) {
            altitude = max(altitude, obstacle.clearanceAltitude)
            minimumTerrainTop = min(minimumTerrainTop, obstacle.terrainTop)
            exit = max(exit, obstacle.x * fx + obstacle.z * fz)
            val ahead = if (obstacle.pathDistance.isFinite()) obstacle.pathDistance.coerceAtLeast(0.0)
                else hypot(obstacle.x - state.x, obstacle.z - state.z)
            remaining = max(remaining, ahead)
        }
        // Arc progress, not projection on the initial tangent: a full circle can cross a known wall
        // and return behind that tangent. The release-only footprint still covers hidden thick walls.
        if (obstacles.isEmpty() && remaining < -clearanceDistance.coerceAtLeast(0.0) &&
            passageClear?.invoke() != false) {
            return null
        }
        return Guidance(course, altitude, exit, minimumTerrainTop, remaining, state.x, state.z)
    }

    /** Release-only footprint check for the KNOWN wall, not a new threat scan.
     * Once Y-10 hides a thick wall, its unseen far edge must not allow release while still over it.
     * Only the current body-radius disk is checked, including its tail; lower roofs cannot block it.
     * This never raises target altitude/exit or starts avoidance. Unknown footprint retains the latch.
     */
    fun isPassageClear(
        state: AircraftLoiterController.State, guidance: Guidance, bodyRadius: Double,
        terrainHeight: (Int, Int) -> Double?,
    ): Boolean {
        if (!bodyRadius.isFinite() || bodyRadius < 0.0 || bodyRadius > 128.0) return false
        for (bx in floor(state.x - bodyRadius).toInt()..floor(state.x + bodyRadius).toInt()) {
            val dx = (abs(bx + 0.5 - state.x) - 0.5).coerceAtLeast(0.0)
            for (bz in floor(state.z - bodyRadius).toInt()..floor(state.z + bodyRadius).toInt()) {
                val dz = (abs(bz + 0.5 - state.z) - 0.5).coerceAtLeast(0.0)
                if (dx * dx + dz * dz > bodyRadius * bodyRadius) continue
                val top = terrainHeight(bx, bz) ?: return false
                if (!top.isFinite() || top >= guidance.minimumTerrainTop) return false
            }
        }
        return true
    }

    /**
     * Scan every crossed X/Z block column, not every 20 metres (which misses thin player-built walls).
     * The nine-ray fan covers +/-15deg around the velocity course. Heightmap lookup must NOT load
     * chunks: null means unknown and truncates only that ray. Retain existing guidance on unknowns.
     * Only current forward columns with RAW terrain top >= current Y-10 may create observations.
     * Then check the LOWER of current/route altitude, including descent, with safety margin added.
     * This intentionally ignores low terrain even if a long-range descent forecast would reach it.
     * Passage memory for already latched walls belongs to update(), not to repeated low-roof hits.
     * Fan rays are a conservative sensor, not a proof of complete swept-volume/overhang clearance.
     */
    fun scan(
        state: AircraftLoiterController.State, routeAltitude: Double, safetyMargin: Double,
        range: Double = 360.0, terrainHeight: (Int, Int) -> Double?,
    ): List<Obstacle> {
        val speed = hypot(state.vx, state.vz)
        if (speed < 0.1 || !range.isFinite() || range <= 0.0) return emptyList()
        val course = atan2(-state.vx, state.vz)
        val window = ThreatWindow(state)
        val result = mutableListOf<Obstacle>()
        val heights = HashMap<Long, Double?>()
        for (ray in 0..8) {
            val bearing = course + Math.toRadians(-15.0 + ray * 3.75)
            val dx = -sin(bearing)
            val dz = cos(bearing)
            var bx = floor(state.x).toInt()
            var bz = floor(state.z).toInt()
            val sx = if (dx > 1E-12) 1 else if (dx < -1E-12) -1 else 0
            val sz = if (dz > 1E-12) 1 else if (dz < -1E-12) -1 else 0
            val deltaX = if (sx == 0) Double.POSITIVE_INFINITY else abs(1.0 / dx)
            val deltaZ = if (sz == 0) Double.POSITIVE_INFINITY else abs(1.0 / dz)
            var nextX = if (sx == 0) Double.POSITIVE_INFINITY else (bx + (if (sx > 0) 1 else 0) - state.x) / dx
            var nextZ = if (sz == 0) Double.POSITIVE_INFINITY else (bz + (if (sz > 0) 1 else 0) - state.z) / dz
            var distance = 0.0
            var first: Obstacle? = null
            var highest: Obstacle? = null
            var last: Obstacle? = null
            while (distance <= range) {
                if (window.isAhead(bx, bz)) {
                    val key = columnKey(bx, bz)
                    val height = heights.getOrPut(key) { terrainHeight(bx, bz) } ?: break
                    if (!height.isFinite()) break
                    val altitude = min(routeAltitude, state.y + min(0.0, state.vy) * distance / speed)
                    val clearance = height + safetyMargin
                    if (window.acceptsTop(height) && clearance > altitude) {
                        val hit = Obstacle(bx + 0.5, bz + 0.5, clearance, height, distance)
                        if (first == null) first = hit
                        if (highest == null || clearance > highest.clearanceAltitude) highest = hit
                        last = hit
                    }
                }
                // Supercover at grid corners: visit BOTH adjacent cells as well as the diagonal.
                if (nextX <= range && abs(nextX - nextZ) < 1E-9) {
                    var unknownCorner = false
                    for ((cx, cz) in listOf(Pair(bx + sx, bz), Pair(bx, bz + sz))) {
                        if (!window.isAhead(cx, cz)) continue
                        val cornerKey = columnKey(cx, cz)
                        val cornerHeight = heights.getOrPut(cornerKey) { terrainHeight(cx, cz) }
                        if (cornerHeight == null || !cornerHeight.isFinite()) {
                            unknownCorner = true
                            continue
                        }
                        if (nextX <= range) {
                            val cornerAltitude = min(routeAltitude, state.y + min(0.0, state.vy) * nextX / speed)
                            val cornerClearance = cornerHeight + safetyMargin
                            if (window.acceptsTop(cornerHeight) && cornerClearance > cornerAltitude) {
                                val hit = Obstacle(cx + 0.5, cz + 0.5, cornerClearance, cornerHeight, nextX)
                                if (first == null) first = hit
                                if (highest == null || cornerClearance > highest.clearanceAltitude) highest = hit
                                last = hit
                            }
                        }
                    }
                    if (unknownCorner) break
                    distance = nextX
                    bx += sx
                    bz += sz
                    nextX += deltaX
                    nextZ += deltaZ
                } else if (nextX < nextZ) {
                    distance = nextX
                    bx += sx
                    nextX += deltaX
                } else {
                    distance = nextZ
                    bz += sz
                    nextZ += deltaZ
                }
            }
            // Bound guidance memory: nearest, highest and farthest threat on each ray, not a point cloud.
            if (first != null) result.add(first)
            if (highest != null && highest != first) result.add(highest)
            if (last != null && last != first && last != highest) result.add(last)
        }
        return result
    }

    /**
     * The velocity fan alone cannot see the outside of a FUTURE turn early enough. Roll forward the
     * actual flight director/force model over [range] blocks of horizontal arc length, and raster a
     * padded body-width corridor along that curved path. This is a sensor forecast, NOT a guarantee
     * that a newly discovered wall is still physically reachable with the configured actuator rates.
     * The real aircraft's forward/raw-height window is fixed for the whole forecast: a future turn
     * or descent must not promote currently rear/low terrain back into a climb demand.
     * [corridorHalfWidth] is an origin-centred body bounding radius; widths above 128m are unsupported.
     */
    fun scanFlightPath(
        state: AircraftLoiterController.State, config: AircraftLoiterController.Config,
        guidance: Guidance?, safetyMargin: Double, range: Double = 360.0,
        corridorHalfWidth: Double = 20.0, terrainHeight: (Int, Int) -> Double?,
    ): List<Obstacle> {
        val heights = HashMap<Long, Double?>()
        fun height(x: Int, z: Int): Double? {
            val key = columnKey(x, z)
            if (!heights.containsKey(key)) heights[key] = terrainHeight(x, z)
            return heights[key]
        }
        val result = scan(state, config.altitude, safetyMargin, range, ::height).toMutableList()
        if (hypot(state.vx, state.vz) < 0.1 || !range.isFinite() || range <= 0.0 || !corridorHalfWidth.isFinite()) return result
        val window = ThreatWindow(state)
        val width = corridorHalfWidth.coerceIn(0.0, 128.0) + 2.0
        val crossSamples = ceil(width * 2.0).toInt().coerceAtLeast(1)
        var virtual = state
        var virtualGuidance = guidance
        var travelled = 0.0
        var highest: Obstacle? = null
        var farthest: Obstacle? = null
        var farthestDistance = Double.NEGATIVE_INFINITY
        forecast@ for (tick in 0 until 512) {
            // Evolve a private copy of the known latch, including post-passage return to loiter.
            // Future hits are observations only: never invent anticipatory controller overrides.
            val prior = virtualGuidance
            if (prior != null) {
                val tail = max(20.0, corridorHalfWidth.coerceAtLeast(0.0) + hypot(virtual.vx, virtual.vz) * 5.0)
                virtualGuidance = update(prior, virtual, emptyList(), tail) {
                    isPassageClear(virtual, prior, corridorHalfWidth, ::height)
                }
            }
            val command = AircraftLoiterController.step(virtual, config, virtualGuidance)
            val actuated = command.applyTo(virtual)
            val velocity = AircraftLoiterController.predictVelocity(actuated, config,
                actuated.yaw, actuated.pitch, actuated.bank, actuated.power)
            val length = hypot(velocity.x, velocity.z)
            if (!length.isFinite() || length < 0.01) break
            val fraction = min(1.0, (range - travelled) / length)
            if (fraction <= 0.0) break
            val nx = velocity.z / length
            val nz = -velocity.x / length
            val alongSamples = ceil(length * fraction).toInt().coerceAtLeast(1)
            for (along in 0..alongSamples) {
                val t = fraction * along / alongSamples
                val cx = virtual.x + velocity.x * t
                val cz = virtual.z + velocity.z * t
                val altitude = min(config.altitude, virtual.y + velocity.y * t)
                var unknown = false
                for (cross in 0..crossSamples) {
                    val offset = -width + 2.0 * width * cross / crossSamples
                    val bx = floor(cx + nx * offset).toInt()
                    val bz = floor(cz + nz * offset).toInt()
                    if (!window.isAhead(bx, bz)) continue
                    val top = height(bx, bz)
                    if (top == null || !top.isFinite()) {
                        unknown = true
                        continue
                    }
                    val clearance = top + safetyMargin
                    if (!window.acceptsTop(top) || clearance <= altitude) continue
                    val ahead = travelled + length * t
                    val obstacle = Obstacle(bx + 0.5, bz + 0.5, clearance, top, ahead)
                    if (highest == null || clearance > highest.clearanceAltitude) highest = obstacle
                    if (ahead > farthestDistance) {
                        farthest = obstacle
                        farthestDistance = ahead
                    }
                }
                if (unknown) break@forecast
            }
            travelled += length * fraction
            virtual = actuated.copy(x = virtual.x + velocity.x, y = virtual.y + velocity.y,
                z = virtual.z + velocity.z, vx = velocity.x, vy = velocity.y, vz = velocity.z,
                power = (actuated.power * config.damageMultiplier).toFloat().toDouble())
            if (travelled >= range) break
        }
        if (highest != null) result.add(highest)
        if (farthest != null && farthest != highest) result.add(farthest)
        return result
    }
}
