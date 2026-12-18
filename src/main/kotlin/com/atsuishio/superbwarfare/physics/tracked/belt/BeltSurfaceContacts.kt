package com.atsuishio.superbwarfare.physics.tracked.belt

import com.atsuishio.superbwarfare.physics.tracked.TrackedContactDrive
import com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainSurface
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.sqrt

/** Support on the exposed straight belt between two pulley tangencies, in world metres. */
internal data class BeltSurfaceContact(
    val span: Int,
    val station: Double,
    val point: Vec3,
    val normal: Vec3,
    val gap: Double,
    /** Fraction of the straight run's exposed area covered by this plane. */
    val coverage: Double,
)

/** Read-only overlap of the animated path with the installed terrain (zero-allocation primitive polygon clipper). */
internal class BeltSurfaceContacts {
    private class Run(
        var index: Int = 0,
        var alongX: Double = 0.0, var alongY: Double = 0.0, var alongZ: Double = 0.0,
        var inwardX: Double = 0.0, var inwardY: Double = 0.0, var inwardZ: Double = 0.0,
        var midX: Double = 0.0, var midY: Double = 0.0, var midZ: Double = 0.0,
        var length: Double = 0.0, var first: Double = 0.0,
        var lower: Double = 0.0, var upper: Double = 0.0, var level: Double = 0.0,
    )

    private class PolyBuffer {
        var size = 0
        val x = DoubleArray(24)
        val y = DoubleArray(24)
        val z = DoubleArray(24)

        fun clear() { size = 0 }
        fun add(px: Double, py: Double, pz: Double) {
            val i = size
            x[i] = px; y[i] = py; z[i] = pz
            size = i + 1
        }
    }

    private val runPool = Array(16) { Run() }
    private var runCount = 0
    private val polyA = PolyBuffer()
    private val polyB = PolyBuffer()
    private val strip = PolyBuffer()
    private val contacts = ArrayList<BeltSurfaceContact>(8)
    private var patchPointX = 0.0
    private var patchPointY = 0.0
    private var patchPointZ = 0.0
    private var patchArea = 0.0

    fun collect(
        surface: TrackedTerrainSurface, bounds: AABB, loop: BeltTautLoop,
        base: Vec3, axle: Vec3, up: Vec3, forward: Vec3,
        planeX: Double, halfWidth: Double, halfThickness: Double, tolerance: Double,
    ): List<BeltSurfaceContact> {
        contacts.clear()
        val ox = base.x + axle.x * planeX
        val oy = base.y + axle.y * planeX
        val oz = base.z + axle.z * planeX
        val centre = ox * axle.x + oy * axle.y + oz * axle.z
        val uniformFlat = surface.isUniformFlat
        val flatSkinTopY = if (uniformFlat) {
            surface.uniformFlatY + tolerance + surface.contactMargin + halfWidth * abs(axle.y) + 0.05
        } else {
            Double.POSITIVE_INFINITY
        }

        // A span's frame and wheel exclusion distances are shared by all terrain triangles.
        runCount = 0
        val spans = loop.spans
        val pulleys = loop.pulleys
        for (index in spans.indices) {
            val span = spans[index]
            if (span.crests.isNotEmpty()) continue
            val dy = span.end.y - span.start.y
            val dz = span.end.z - span.start.z
            val lengthSq = dy * dy + dz * dz
            if (lengthSq <= 1.0e-24) continue
            val length = sqrt(lengthSq)
            val lower = sqrt(2.0 * pulleys[index].radius * tolerance)
            val upper = length - sqrt(2.0 * pulleys[index + 1].radius * tolerance)
            if (upper <= lower) continue
            val invLen = 1.0 / length
            val dirY = dy * invLen
            val dirZ = dz * invLen
            val inwX = up.x * (-dirZ) + forward.x * dirY
            val inwY = up.y * (-dirZ) + forward.y * dirY
            val inwZ = up.z * (-dirZ) + forward.z * dirY
            if (uniformFlat && inwY <= 0.0) continue
            val alX = up.x * dirY + forward.x * dirZ
            val alY = up.y * dirY + forward.y * dirZ
            val alZ = up.z * dirY + forward.z * dirZ
            val stX = ox + up.x * span.start.y + forward.x * span.start.z - inwX * halfThickness
            val stY = oy + up.y * span.start.y + forward.y * span.start.z - inwY * halfThickness
            val stZ = oz + up.z * span.start.y + forward.z * span.start.z - inwZ * halfThickness
            val endY = stY + alY * length
            if (uniformFlat && minOf(stY, endY) > flatSkinTopY) continue

            val first = stX * alX + stY * alY + stZ * alZ
            val slot = if (runCount < runPool.size) runPool[runCount] else Run()
            slot.index = index
            slot.alongX = alX; slot.alongY = alY; slot.alongZ = alZ
            slot.inwardX = inwX; slot.inwardY = inwY; slot.inwardZ = inwZ
            slot.midX = stX + alX * (length * 0.5)
            slot.midY = stY + alY * (length * 0.5)
            slot.midZ = stZ + alZ * (length * 0.5)
            slot.length = length
            slot.first = first
            slot.lower = first + lower
            slot.upper = first + upper
            slot.level = stX * inwX + stY * inwY + stZ * inwZ
            if (runCount < runPool.size) runCount++
        }
        if (runCount == 0) return contacts

        fun processPolygonAgainstRuns(nx: Double, ny: Double, nz: Double, cachedNormalVec: Vec3?) {
            if (nx * up.x + ny * up.y + nz * up.z <= 0.0) return
            clip(polyA, polyB, axle.x, axle.y, axle.z, centre - halfWidth, 1.0)
            clip(polyB, strip, axle.x, axle.y, axle.z, centre + halfWidth, -1.0)
            if (strip.size < 3) return
            var normalObj = cachedNormalVec
            for (rIdx in 0 until runCount) {
                val run = runPool[rIdx]
                val alignment = nx * run.inwardX + ny * run.inwardY + nz * run.inwardZ
                if (alignment <= 0.0) continue
                clip(strip, polyB, run.alongX, run.alongY, run.alongZ, run.lower, 1.0)
                if (polyB.size < 3) continue
                clip(polyB, polyA, run.alongX, run.alongY, run.alongZ, run.upper, -1.0)
                if (polyA.size < 3) continue
                val level = run.level
                clip(polyA, polyB, run.inwardX, run.inwardY, run.inwardZ, level - tolerance, 1.0)
                if (polyB.size < 3) continue
                // Only the skin touching the straight run can support it. Deeper
                // intrusions belong to the deflected belt and its tension rows.
                val upperSkin = level + tolerance + surface.contactMargin * alignment
                clip(polyB, polyA, run.inwardX, run.inwardY, run.inwardZ, upperSkin, -1.0)
                if (polyA.size < 3) continue
                if (!measure(polyA, nx, ny, nz, run.midX, run.midY, run.midZ)) continue
                val px = patchPointX; val py = patchPointY; val pz = patchPointZ
                val gap = (level - (px * run.inwardX + py * run.inwardY + pz * run.inwardZ)) * alignment
                val station = (((px * run.alongX + py * run.alongY + pz * run.alongZ) - run.first) / run.length).coerceIn(0.0, 1.0)
                val index = run.index
                val exposedArea = (run.upper - run.lower) * 2.0 * halfWidth
                val coverage = (patchArea * alignment / exposedArea).coerceIn(0.0, 1.0)
                val norm = normalObj ?: Vec3(nx, ny, nz).also { normalObj = it }
                val point = Vec3(px, py, pz)
                val candidate = BeltSurfaceContact(index, station, point, norm, gap, coverage)
                var match = -1
                for (cIdx in contacts.indices) {
                    val existing = contacts[cIdx]
                    if (existing.span == index &&
                        (existing.normal.x * nx + existing.normal.y * ny + existing.normal.z * nz) > 0.99999 &&
                        abs((existing.point.x - px) * nx + (existing.point.y - py) * ny + (existing.point.z - pz) * nz) < 1e-5
                    ) {
                        match = cIdx
                        break
                    }
                }
                if (match >= 0) {
                    // Retain a point on the polygon. Averaging disjoint patches can put it in a hole.
                    val previous = contacts[match]
                    val dNew = sqrDist(px, py, pz, run.midX, run.midY, run.midZ)
                    val dOld = sqrDist(previous.point.x, previous.point.y, previous.point.z, run.midX, run.midY, run.midZ)
                    val closest = if (dNew < dOld) candidate else previous
                    contacts[match] = closest.copy(coverage = minOf(1.0, previous.coverage + coverage))
                } else {
                    var sameSpanCount = 0
                    var shallowIdx = -1
                    var shallowGap = Double.NEGATIVE_INFINITY
                    for (cIdx in contacts.indices) {
                        val c = contacts[cIdx]
                        if (c.span == index) {
                            sameSpanCount++
                            if (c.gap > shallowGap) {
                                shallowGap = c.gap
                                shallowIdx = cIdx
                            }
                        }
                    }
                    if (sameSpanCount < 2) {
                        contacts.add(candidate)
                    } else if (shallowIdx >= 0 && gap < shallowGap) {
                        contacts[shallowIdx] = candidate
                    }
                }
            }
        }

        // 平坦无洞单层矩形地面精确快径：内部水平支重段直接求闭合解析解，斜升段或近边界段走单四边形精确裁剪
        if (uniformFlat) {
            val flatY = surface.uniformFlatY
            if (flatY >= bounds.minY - 0.05 && flatY <= bounds.maxY + 0.05) {
                var fallbackCount = 0
                val levelHull = abs(axle.y) <= 1.0e-5 && up.y >= 0.999999
                for (rIdx in 0 until runCount) {
                    val run = runPool[rIdx]
                    val halfSpan = run.length * 0.5
                    val lowerLocal = run.lower - run.first
                    val upperLocal = run.upper - run.first
                    val horizRun = levelHull &&
                        abs(run.alongY) <= 1.0e-6 &&
                        abs(run.inwardX) <= 1.0e-6 &&
                        abs(run.inwardZ) <= 1.0e-6 &&
                        run.inwardY >= 0.999999 &&
                        halfSpan >= lowerLocal && halfSpan <= upperLocal
                    if (horizRun) {
                        val reachX = abs(run.alongX) * halfSpan + abs(axle.x) * halfWidth
                        val reachZ = abs(run.alongZ) * halfSpan + abs(axle.z) * halfWidth
                        val insideFloor = run.midX - reachX >= surface.flatMinX &&
                            run.midX + reachX <= surface.flatMaxX &&
                            run.midZ - reachZ >= surface.flatMinZ &&
                            run.midZ + reachZ <= surface.flatMaxZ
                        if (insideFloor) {
                            val skinLow = run.level - tolerance
                            val skinHigh = run.level + tolerance + surface.contactMargin * run.inwardY
                            if (flatY >= skinLow && flatY <= skinHigh) {
                                val gap = (run.level - flatY * run.inwardY) * run.inwardY
                                contacts.add(
                                    BeltSurfaceContact(
                                        span = run.index,
                                        station = 0.5,
                                        point = Vec3(run.midX, flatY, run.midZ),
                                        normal = UP_NORMAL,
                                        gap = gap,
                                        coverage = run.inwardY.coerceIn(0.0, 1.0),
                                    ),
                                )
                            }
                            continue
                        }
                    }
                    if (fallbackCount != rIdx) {
                        val tmp = runPool[fallbackCount]
                        runPool[fallbackCount] = run
                        runPool[rIdx] = tmp
                    }
                    fallbackCount++
                }
                if (fallbackCount > 0) {
                    runCount = fallbackCount
                    polyA.clear()
                    polyA.add(surface.flatMinX, flatY, surface.flatMinZ)
                    polyA.add(surface.flatMinX, flatY, surface.flatMaxZ)
                    polyA.add(surface.flatMaxX, flatY, surface.flatMaxZ)
                    polyA.add(surface.flatMaxX, flatY, surface.flatMinZ)
                    processPolygonAgainstRuns(0.0, 1.0, 0.0, UP_NORMAL)
                }
            }
            return contacts
        }

        surface.forEachUpwardSurfaceTriangle(bounds, TrackedContactDrive.MIN_SUPPORT_NORMAL_Y.toFloat()) {
                ax, ay, az, bx, by, bz, cx, cy, cz ->
            val abx = bx - ax; val aby = by - ay; val abz = bz - az
            val acx = cx - ax; val acy = cy - ay; val acz = cz - az
            val crx = aby * acz - abz * acy
            val cry = abz * acx - abx * acz
            val crz = abx * acy - aby * acx
            val nLenSq = crx * crx + cry * cry + crz * crz
            if (nLenSq <= 1.0e-20) return@forEachUpwardSurfaceTriangle
            val invN = 1.0 / sqrt(nLenSq)
            polyA.clear()
            polyA.add(ax, ay, az)
            polyA.add(bx, by, bz)
            polyA.add(cx, cy, cz)
            processPolygonAgainstRuns(crx * invN, cry * invN, crz * invN, null)
        }
        return contacts
    }

    private fun sqrDist(ax: Double, ay: Double, az: Double, bx: Double, by: Double, bz: Double): Double {
        val dx = ax - bx; val dy = ay - by; val dz = az - bz
        return dx * dx + dy * dy + dz * dz
    }

    /** Project onto the convex patch, keeping the same lever arm across coplanar triangle seams. */
    private fun measure(polygon: PolyBuffer, nx: Double, ny: Double, nz: Double, cx: Double, cy: Double, cz: Double): Boolean {
        val n = polygon.size
        if (n < 3) return false
        var ax = polygon.x[n - 1]
        var ay = polygon.y[n - 1]
        var az = polygon.z[n - 1]
        val projShift = (ax - cx) * nx + (ay - cy) * ny + (az - cz) * nz
        val px = cx + nx * projShift
        val py = cy + ny * projShift
        val pz = cz + nz * projShift
        var nearX = px; var nearY = py; var nearZ = pz
        var best = Double.POSITIVE_INFINITY
        var twiceArea = 0.0
        for (i in 0 until n) {
            val bx = polygon.x[i]
            val by = polygon.y[i]
            val bz = polygon.z[i]
            val ex = bx - ax; val ey = by - ay; val ez = bz - az
            val ox = px - ax; val oy = py - ay; val oz = pz - az
            val crx = ey * oz - ez * oy
            val cry = ez * ox - ex * oz
            val crz = ex * oy - ey * ox
            val signedArea = crx * nx + cry * ny + crz * nz
            twiceArea += signedArea
            if (signedArea < -1e-12) {
                val eLenSq = ex * ex + ey * ey + ez * ez
                val t = if (eLenSq > 1e-24) ((ox * ex + oy * ey + oz * ez) / eLenSq).coerceIn(0.0, 1.0) else 0.0
                val candX = ax + ex * t
                val candY = ay + ey * t
                val candZ = az + ez * t
                val dist = sqrDist(candX, candY, candZ, px, py, pz)
                if (dist < best) {
                    best = dist
                    nearX = candX; nearY = candY; nearZ = candZ
                }
            }
            ax = bx; ay = by; az = bz
        }
        if (twiceArea <= 1e-12) return false
        patchPointX = nearX; patchPointY = nearY; patchPointZ = nearZ
        patchArea = twiceArea * 0.5
        return true
    }

    private fun clip(
        input: PolyBuffer, output: PolyBuffer,
        axisX: Double, axisY: Double, axisZ: Double,
        limit: Double, sign: Double,
    ) {
        output.clear()
        val n = input.size
        if (n == 0) return
        var prevX = input.x[n - 1]
        var prevY = input.y[n - 1]
        var prevZ = input.z[n - 1]
        var distance = ((prevX * axisX + prevY * axisY + prevZ * axisZ) - limit) * sign
        for (i in 0 until n) {
            val curX = input.x[i]
            val curY = input.y[i]
            val curZ = input.z[i]
            val next = ((curX * axisX + curY * axisY + curZ * axisZ) - limit) * sign
            if ((distance < 0.0) != (next < 0.0)) {
                val t = distance / (distance - next)
                output.add(
                    prevX + (curX - prevX) * t,
                    prevY + (curY - prevY) * t,
                    prevZ + (curZ - prevZ) * t,
                )
            }
            if (next >= 0.0) output.add(curX, curY, curZ)
            prevX = curX; prevY = curY; prevZ = curZ
            distance = next
        }
    }

    private companion object {
        val UP_NORMAL = Vec3(0.0, 1.0, 0.0)
    }
}
