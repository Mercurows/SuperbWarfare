package com.atsuishio.superbwarfare.physics.tracked

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap
import it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import net.minecraft.world.phys.Vec3
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.abs

/** A supported block top. Height is part of its identity across decks and overhangs. */
internal data class RampGround(val x: Int, val z: Int, val y: Double)

/** A validated solid riser and its supported approach, independent of driving direction. */
internal data class RegionalRise(
    val low: RampGround, val high: RampGround, val run: Double,
) {
    val dx = high.x - low.x
    val dz = high.z - low.z
    val face = when {
        dx > 0 -> high.x
        dx < 0 -> low.x
        dz > 0 -> high.z
        else -> low.z
    }

    fun approach(index: Int) = RampGround(low.x - index * dx, low.z - index * dz, low.y)
}

/** Build one collision sheet for interconnected terraces, keeping an explicit bottom between opposing banks. */
internal class TrackedTerrainRegion {
    val panels = LinkedHashSet<TerrainRampPanel>()
    val replaced = HashSet<Pair<RampGround, RampGround>>()
    var hasRises = false
        private set

    /** A fractional toe can end against an unsplit panel, particularly where
     * two cuts cross. Give both triangles the same edge before removing free
     * vertices, without extending the cut across the rest of the terrain. */
    fun emit(sheet: SupportedRampMesh) {
        val cuts = HashMap<RampGround, MutableSet<Vec3>>()
        fun register(x: Double, z: Double, y: Double, panel: TerrainRampPanel) {
            if (x == floor(x) && z == floor(z)) return
            val adjacent = when {
                x == floor(x) -> RampGround(x.toInt() - if (x == panel.x0) 1 else 0, floor(z).toInt(), panel.floorY)
                z == floor(z) -> RampGround(floor(x).toInt(), z.toInt() - if (z == panel.z0) 1 else 0, panel.floorY)
                else -> return
            }
            cuts.getOrPut(adjacent) { LinkedHashSet() }.add(Vec3(x, y, z))
        }
        for (p in panels) {
            register(p.x0, p.z0, p.y00, p)
            register(p.x0, p.z1, p.y01, p)
            register(p.x1, p.z1, p.y11, p)
            register(p.x1, p.z0, p.y10, p)
        }
        for (p in panels) {
            val points = if (cuts.isEmpty()) null else cuts[RampGround(floor(p.x0).toInt(), floor(p.z0).toInt(), p.floorY)]
            val a = Vec3(p.x0, p.y00, p.z0)
            val b = Vec3(p.x0, p.y01, p.z1)
            val c = Vec3(p.x1, p.y11, p.z1)
            val d = Vec3(p.x1, p.y10, p.z0)
            if (p.otherDiagonal) {
                emitTriangle(sheet, points, b, c, d)
                emitTriangle(sheet, points, d, a, b)
            } else {
                emitTriangle(sheet, points, a, b, c)
                emitTriangle(sheet, points, c, d, a)
            }
        }
    }

    private fun emitTriangle(sheet: SupportedRampMesh, cuts: Set<Vec3>?, a: Vec3, b: Vec3, c: Vec3) {
        fun between(p: Vec3, u: Vec3, v: Vec3): Boolean =
            (p.x == u.x && p.x == v.x && p.z > minOf(u.z, v.z) && p.z < maxOf(u.z, v.z)) ||
                (p.z == u.z && p.z == v.z && p.x > minOf(u.x, v.x) && p.x < maxOf(u.x, v.x))

        for (p in cuts.orEmpty()) {
            if (between(p, a, b)) {
                emitTriangle(sheet, cuts, a, p, c)
                emitTriangle(sheet, cuts, p, b, c)
                return
            }
            if (between(p, b, c)) return emitTriangle(sheet, cuts, b, c, a)
            if (between(p, c, a)) return emitTriangle(sheet, cuts, c, a, b)
        }
        sheet.triangle(a, b, c)
    }

    private data class LimitKey(val x: Double, val z: Double, val floorY: Double)
    private class RiseProfile(val rise: RegionalRise, val run: Double)

    fun plan(
        rises: List<RegionalRise>,
        terrain: CompiledTerrain,
        gate: RampGate?,
        hasTop: (Int, Int, Double) -> Boolean,
        hasClearSupport: (Double, Double, Double, Double, Double, Double) -> Boolean,
        hasSolidStep: (RampGround, Double) -> Boolean = { _, _ -> true },
    ) {
        if (rises.isEmpty()) return
        hasRises = true
        // Deterministic 3D ordering so multi-deck structures never depend on box/hash traversal direction.
        val orderedRises = rises.sortedWith(
            compareBy<RegionalRise>({ it.low.y }, { it.high.y }, { it.low.x }, { it.low.z }, { it.high.x }, { it.high.z }),
        )
        val byGround = HashMap<RampGround, MutableList<RegionalRise>>()
        for (rise in orderedRises) {
            byGround.getOrPut(rise.high) { ArrayList() }.add(rise)
            for (i in 0 until ceil(rise.run).toInt()) {
                byGround.getOrPut(rise.approach(i)) { ArrayList() }.add(rise)
            }
        }
        val visited = HashSet<RegionalRise>()
        val expanded = HashSet<RampGround>()
        for (seed in orderedRises) {
            if (!visited.add(seed)) continue
            val todo = ArrayDeque<RegionalRise>()
            val group = ArrayList<RegionalRise>()
            todo.addLast(seed)
            fun connect(cell: RampGround) {
                if (!expanded.add(cell)) return
                fun enqueue(neighbour: RampGround) {
                    for (next in byGround[neighbour].orEmpty()) {
                        if (visited.add(next)) todo.addLast(next)
                    }
                }
                enqueue(cell)
                enqueue(cell.copy(x = cell.x - 1))
                enqueue(cell.copy(x = cell.x + 1))
                enqueue(cell.copy(z = cell.z - 1))
                enqueue(cell.copy(z = cell.z + 1))
            }
            while (todo.isNotEmpty()) {
                val rise = todo.removeFirst()
                group.add(rise)
                connect(rise.high)
                for (i in 0 until ceil(rise.run).toInt()) connect(rise.approach(i))
            }
            planGroup(group, byGround, terrain, gate, hasTop, hasClearSupport, hasSolidStep)
        }
    }

    /** Short inside arms end at a common outer corner. A long bank continues
     * beyond the adjacent approach and keeps its independent strip profile. */
    private fun cellsMeetOutsideCorner(a: RegionalRise, b: RegionalRise, hasTop: (Int, Int, Double) -> Boolean): Boolean =
        !hasTop(a.high.x - b.dx, a.high.z - b.dz, a.high.y) &&
            !hasTop(b.high.x - a.dx, b.high.z - a.dz, b.high.y)

    /**
     * Partition a 3D connected group into minimal single-valued height sheets when stacked
     * decks, spiral ramps or switchback staircases share an (x, z) column at different elevations.
     * Single-layer terrain (no column conflict) passes through unchanged as one sheet.
     */
    private fun partitionIntoSingleValuedSheets(
        rises: List<RegionalRise>,
        runs: Map<RegionalRise, Double>,
        byGround: Map<RampGround, List<RegionalRise>>,
    ): List<List<RegionalRise>> {
        if (rises.size <= 1) return if (rises.isEmpty()) emptyList() else listOf(rises)
        val probe = Long2DoubleOpenHashMap(rises.size * 3).apply { defaultReturnValue(Double.NaN) }
        var hasColumnConflict = false
        outer@ for (rise in rises) {
            val run = runs[rise] ?: continue
            val highKey = xzKey(rise.high.x, rise.high.z)
            val prevHigh = probe.get(highKey)
            if (prevHigh.isNaN()) {
                probe.put(highKey, rise.high.y)
            } else if (abs(prevHigh - rise.high.y) > EPS) {
                hasColumnConflict = true
                break@outer
            }
            for (i in 0 until ceil(run).toInt()) {
                val cell = rise.approach(i)
                val key = xzKey(cell.x, cell.z)
                val prev = probe.get(key)
                if (prev.isNaN()) {
                    probe.put(key, cell.y)
                } else if (abs(prev - cell.y) > EPS) {
                    hasColumnConflict = true
                    break@outer
                }
            }
        }
        if (!hasColumnConflict) return listOf(rises)

        val remaining = LinkedHashSet(rises)
        val sheets = ArrayList<List<RegionalRise>>(2)
        fun compatible(rise: RegionalRise, sheetXZ: Long2DoubleOpenHashMap): Boolean {
            val run = runs[rise] ?: return false
            val hPrev = sheetXZ.get(xzKey(rise.high.x, rise.high.z))
            if (!hPrev.isNaN() && abs(hPrev - rise.high.y) > EPS) return false
            for (i in 0 until ceil(run).toInt()) {
                val cell = rise.approach(i)
                val prev = sheetXZ.get(xzKey(cell.x, cell.z))
                if (!prev.isNaN() && abs(prev - cell.y) > EPS) return false
            }
            return true
        }
        fun record(rise: RegionalRise, sheetXZ: Long2DoubleOpenHashMap) {
            val run = runs.getValue(rise)
            sheetXZ.put(xzKey(rise.high.x, rise.high.z), rise.high.y)
            for (i in 0 until ceil(run).toInt()) {
                val cell = rise.approach(i)
                sheetXZ.put(xzKey(cell.x, cell.z), cell.y)
            }
        }
        while (remaining.isNotEmpty()) {
            val seed = remaining.first()
            remaining.remove(seed)
            val sheet = ArrayList<RegionalRise>()
            val sheetXZ = Long2DoubleOpenHashMap(32).apply { defaultReturnValue(Double.NaN) }
            val queue = ArrayDeque<RegionalRise>()
            sheet.add(seed)
            record(seed, sheetXZ)
            queue.addLast(seed)
            while (queue.isNotEmpty()) {
                val current = queue.removeFirst()
                val run = runs.getValue(current)
                val anchors = ArrayList<RampGround>(1 + ceil(run).toInt())
                anchors.add(current.high)
                for (i in 0 until ceil(run).toInt()) anchors.add(current.approach(i))
                for (anchor in anchors) {
                    val neighbours = listOf(
                        anchor,
                        anchor.copy(x = anchor.x - 1),
                        anchor.copy(x = anchor.x + 1),
                        anchor.copy(z = anchor.z - 1),
                        anchor.copy(z = anchor.z + 1),
                    )
                    for (nb in neighbours) {
                        for (candidate in byGround[nb].orEmpty()) {
                            if (candidate !in remaining) continue
                            if (!compatible(candidate, sheetXZ)) continue
                            remaining.remove(candidate)
                            sheet.add(candidate)
                            record(candidate, sheetXZ)
                            queue.addLast(candidate)
                        }
                    }
                }
            }
            sheets.add(sheet)
        }
        return sheets
    }

    private fun planGroup(
        group: List<RegionalRise>,
        byGround: Map<RampGround, List<RegionalRise>>,
        terrain: CompiledTerrain,
        gate: RampGate?,
        hasTop: (Int, Int, Double) -> Boolean,
        hasClearSupport: (Double, Double, Double, Double, Double, Double) -> Boolean,
        hasSolidStep: (RampGround, Double) -> Boolean,
    ) {
        val multipleLevels = group.any { it.low.y != group.first().low.y }
        val turns = group.any { it.dx != 0 } && group.any { it.dz != 0 }
        // Two banks facing each other share a supported floor. Their toes meet
        // at its midpoint, including in the first cell of a one-block groove.
        val runs = HashMap<RegionalRise, Double>()
        val valleyToes = HashSet<RegionalRise>()
        val terrace = if (multipleLevels && turns) group.mapTo(HashSet()) { it.high } else emptySet()
        for (rise in group) {
            // A tread already approached from below is part of the main slope.
            // Lengthening a higher step here would raise the preceding crest.
            val onTread = rise.low in terrace || byGround[rise.high].orEmpty().any { it.low == rise.high }
            var run = if (onTread && terrace.isNotEmpty()) {
                minOf(rise.run, terrain.targetRunFor(rise.high.y - rise.low.y, gate?.speedBand ?: 0))
            } else rise.run
            for (i in 0 until ceil(rise.run).toInt()) {
                for (other in byGround[rise.approach(i)].orEmpty()) {
                    if (other.low.y != rise.low.y || other.dx != -rise.dx || other.dz != -rise.dz) continue
                    val width = (rise.face - other.face) * (rise.dx + rise.dz)
                    if (width <= 0 || width > rise.run + other.run + EPS) continue
                    if (width * 0.5 <= rise.run) valleyToes.add(rise)
                    run = minOf(run, width * 0.5)
                }
            }
            if (!terrain.acceptsRun(rise.high.y - rise.low.y, run)) continue
            runs[rise] = run
        }
        val activeRises = group.filter { it in runs }
        if (activeRises.isEmpty()) return
        for (sheetRises in partitionIntoSingleValuedSheets(activeRises, runs, byGround)) {
            planSheet(sheetRises, runs, valleyToes, byGround, terrain, gate, hasTop, hasClearSupport, hasSolidStep)
        }
    }

    private fun planSheet(
        group: List<RegionalRise>,
        runs: Map<RegionalRise, Double>,
        valleyToes: Set<RegionalRise>,
        byGround: Map<RampGround, List<RegionalRise>>,
        terrain: CompiledTerrain,
        gate: RampGate?,
        hasTop: (Int, Int, Double) -> Boolean,
        hasClearSupport: (Double, Double, Double, Double, Double, Double) -> Boolean,
        hasSolidStep: (RampGround, Double) -> Boolean,
    ) {
        val multipleLevels = group.any { it.low.y != group.first().low.y }
        val turns = group.any { it.dx != 0 } && group.any { it.dz != 0 }
        // Production builds use full sheets even on isolated or opposing banks.
        val insideTurn = !multipleLevels && turns && group.any { rise ->
            byGround[rise.low].orEmpty().any { it.low == rise.low && it.dx != rise.dx && it.dz != rise.dz &&
                    cellsMeetOutsideCorner(rise, it, hasTop) }
        }
        if (gate?.regionalSurface != true && !insideTurn && !(multipleLevels && turns)) return

        val cells = Long2ObjectLinkedOpenHashMap<RampGround>(maxOf(32, group.size * 4))
        val profiles = Long2ObjectOpenHashMap<ArrayList<RiseProfile>>(maxOf(32, group.size * 3))
        val xCuts = Int2ObjectOpenHashMap<MutableSet<Double>>()
        val zCuts = Int2ObjectOpenHashMap<MutableSet<Double>>()
        val toes = HashSet<Pair<Double, Double>>()
        val valleyX = HashMap<Pair<Double, Int>, Double>()
        val valleyZ = HashMap<Pair<Double, Int>, Double>()
        val includedRises = ArrayList<RegionalRise>(group.size)
        fun addCell(cell: RampGround): Boolean {
            val k = xzKey(cell.x, cell.z)
            val previous = cells.get(k)
            if (previous == null) {
                cells.put(k, cell)
                return true
            }
            return previous == cell
        }
        for (rise in group) {
            val run = runs[rise] ?: continue
            if (!addCell(rise.high)) continue
            val toe = rise.face - (rise.dx + rise.dz) * run
            if (rise in valleyToes) {
                // Continue the low line through the mouth into the open floor.
                // Otherwise the last half-cell has both maximum transverse grade
                // and a longitudinal height jump towards a disappearing bank.
                val axis = if (rise.dx != 0) valleyX else valleyZ
                val lateral = if (rise.dx != 0) rise.low.z else rise.low.x
                for (lane in lateral - 1..lateral + 1) axis[toe to lane] = rise.low.y
            }
            val index = floor(toe).toInt()
            if (toe > index + EPS && toe < index + 1 - EPS) {
                val cuts = if (rise.dx != 0) xCuts else zCuts
                var set = cuts.get(index)
                if (set == null) {
                    set = sortedSetOf()
                    cuts.put(index, set)
                }
                set.add(toe)
                for (offset in 0..1) {
                    val point = if (rise.dx != 0) toe to (rise.low.z + offset).toDouble()
                        else (rise.low.x + offset).toDouble() to toe
                    toes.add(point)
                }
            }
            var addedApproach = false
            val profile = RiseProfile(rise, run)
            for (i in 0 until ceil(run).toInt()) {
                val cell = rise.approach(i)
                if (!addCell(cell)) continue
                val ck = xzKey(cell.x, cell.z)
                var list = profiles.get(ck)
                if (list == null) {
                    list = ArrayList(2)
                    profiles.put(ck, list)
                }
                list.add(profile)
                addedApproach = true
            }
            if (addedApproach) includedRises.add(rise)
        }

        // Only static sheets taper into adjacent lanes. A dynamic strip ends at the
        // block edge; the extra ring would lift wheels passing alongside the block.
        val initialCells = ArrayList<RampGround>(cells.size)
        if (gate?.wheelSelection == null) {
            val it = cells.values.iterator()
            while (it.hasNext()) initialCells.add(it.next())
        }
        for (i in 0 until initialCells.size) {
            val cell = initialCells[i]
            for (x in cell.x - 1..cell.x + 1) for (z in cell.z - 1..cell.z + 1) {
                if (cells.containsKey(xzKey(x, z)) || !hasTop(x, z, cell.y)) continue
                val neighbour = RampGround(x, z, cell.y)
                if (hasClearSupport(x.toDouble(), x + 1.0, z.toDouble(), z + 1.0, cell.y, cell.y + EPS)) addCell(neighbour)
            }
        }

        // Two consecutive equal steps along each axis define a plane through the
        // downhill tread corners. Continue it to the outer rim, capped at the crest.
        val planes = Long2DoubleOpenHashMap(16).apply { defaultReturnValue(Double.NaN) }
        if (multipleLevels && turns) {
            var highest = Double.NEGATIVE_INFINITY
            run {
                val it = cells.values.iterator()
                while (it.hasNext()) highest = maxOf(highest, it.next().y)
            }
            if (!highest.isFinite()) return
            val it = cells.values.iterator()
            while (it.hasNext()) {
                val cell = it.next()
                for (dx in listOf(-1, 1)) for (dz in listOf(-1, 1)) {
                    val xLow = cells.get(xzKey(cell.x - dx, cell.z)) ?: continue
                    val zLow = cells.get(xzKey(cell.x, cell.z - dz)) ?: continue
                    val diagonal = cells.get(xzKey(cell.x - dx, cell.z - dz)) ?: continue
                    val gx = cell.y - xLow.y
                    val gz = cell.y - zLow.y
                    if (gx <= EPS || gz <= EPS || gx > terrain.maxClimbM || gz > terrain.maxClimbM) continue
                    if (abs(diagonal.y + gx + gz - cell.y) > EPS) continue
                    if (gx * gx + gz * gz > terrain.maxGrade * terrain.maxGrade + EPS) continue
                    val baseX = cell.x + if (dx < 0) 1 else 0
                    val baseZ = cell.z + if (dz < 0) 1 else 0
                    for (i in -1..1) for (j in -1..1) {
                        val key = xzKey(baseX + dx * i, baseZ + dz * j)
                        val y = minOf(highest, cell.y + i * gx + j * gz)
                        val prev = planes.get(key)
                        planes.put(key, if (prev.isNaN()) y else maxOf(prev, y))
                    }
                }
            }
        }
        if (gate?.regionalSurface != true && !insideTurn && planes.isEmpty()) return

        val hasValleys = valleyX.isNotEmpty() || valleyZ.isNotEmpty()
        val hasPlanes = !planes.isEmpty()

        // One height per shared knot. Sloping strips supply the approach
        // heights; the actual solid tops pin crests, ridges and plateaux.
        fun height(x: Double, z: Double, base: Double): Double {
            var top = Double.NEGATIVE_INFINITY
            var ground = Double.NEGATIVE_INFINITY
            var valleyFloor = Double.POSITIVE_INFINITY
            val ix0 = floor(x - EPS).toInt()
            val ix1 = floor(x + EPS).toInt()
            val iz0 = floor(z - EPS).toInt()
            val iz1 = floor(z + EPS).toInt()
            for (ix in ix0..ix1) {
                for (iz in iz0..iz1) {
                    val ck = xzKey(ix, iz)
                    val cell = cells.get(ck) ?: continue
                    if (cell.y > base + EPS) {
                        if (cell.y > base + terrain.climbCeilingFrom(base, cell.y) + EPS) continue
                        if (!hasSolidStep(cell, base)) continue
                    }
                    ground = maxOf(ground, cell.y)
                    top = maxOf(top, cell.y)
                    if (hasValleys && (valleyX[x to iz] == cell.y || valleyZ[z to ix] == cell.y)) {
                        valleyFloor = minOf(valleyFloor, cell.y)
                    }
                    val cellProfiles = profiles.get(ck)
                    if (cellProfiles != null) {
                        for (pi in 0 until cellProfiles.size) {
                            val entry = cellProfiles[pi]
                            val rise = entry.rise
                            if (rise.high.y > base + EPS && !hasSolidStep(rise.high, base)) continue
                            val along = if (rise.dx != 0) x else z
                            val distance = (rise.face - along) * (rise.dx + rise.dz)
                            val fraction = (1.0 - distance / entry.run).coerceIn(0.0, 1.0)
                            top = maxOf(top, cell.y + (rise.high.y - cell.y) * fraction)
                        }
                    }
                }
            }
            if (hasPlanes) {
                val ix = floor(x).toInt()
                val iz = floor(z).toInt()
                val cx = ceil(x).toInt()
                val cz = ceil(z).toInt()
                val a = planes.get(xzKey(ix, iz))
                val b = planes.get(xzKey(cx, iz))
                val c = planes.get(xzKey(ix, cz))
                val d = planes.get(xzKey(cx, cz))
                if (!a.isNaN() && !b.isNaN() && !c.isNaN() && !d.isNaN()) {
                    val u = x - ix
                    val v = z - iz
                    val plane = (a + (b - a) * u) * (1 - v) + (c + (d - c) * u) * v
                    if (abs(plane - ground) <= EPS) top = ground
                }
            }
            val climbCap = base + terrain.climbCeilingFrom(base, top)
            return maxOf(ground, minOf(top, valleyFloor, climbCap))
        }

        // Retain the installed knots in the footprint when a speed change
        // moves a toe. Neighbouring cells then meet the occupied cells exactly.
        val pinned = HashMap<Pair<Double, Double>, Double>()
        val occupied = Long2ObjectOpenHashMap<ArrayList<TerrainRampPanel>>()
        val footprint = gate?.exclusion
        if (footprint != null && gate.retainOccupiedPanels) for (old in gate.installedPanels) {
            if (!footprint.overlapsRect(old.x0, old.x1, old.z0, old.z1)) continue
            val ix = floor(old.x0).toInt()
            val iz = floor(old.z0).toInt()
            val occKey = xzKey(ix, iz)
            if (cells.get(occKey)?.y != old.floorY) continue
            if (!hasClearSupport(old.x0, old.x1, old.z0, old.z1, old.floorY, old.highest)) continue
            var occList = occupied.get(occKey)
            if (occList == null) {
                occList = ArrayList(2)
                occupied.put(occKey, occList)
            }
            occList.add(old)
            panels.add(old)
            for (x in listOf(old.x0, old.x1)) {
                if (x != floor(x)) {
                    var set = xCuts.get(ix)
                    if (set == null) {
                        set = sortedSetOf()
                        xCuts.put(ix, set)
                    }
                    set.add(x)
                }
            }
            for (z in listOf(old.z0, old.z1)) {
                if (z != floor(z)) {
                    var set = zCuts.get(iz)
                    if (set == null) {
                        set = sortedSetOf()
                        zCuts.put(iz, set)
                    }
                    set.add(z)
                }
            }
            pinned[old.x0 to old.z0] = old.y00
            pinned[old.x0 to old.z1] = old.y01
            pinned[old.x1 to old.z1] = old.y11
            pinned[old.x1 to old.z0] = old.y10
        }
        val limits = HashMap<LimitKey, Double>()
        val hasPinned = pinned.isNotEmpty()
        var cachedHeightBase = Double.NaN
        val intHeightCache = Long2DoubleOpenHashMap(maxOf(32, cells.size * 2)).apply {
            defaultReturnValue(Double.NaN)
        }
        fun cachedIntHeight(x: Double, z: Double, base: Double): Double {
            if (base != cachedHeightBase) {
                intHeightCache.clear()
                cachedHeightBase = base
            }
            val k = xzKey(x.toInt(), z.toInt())
            val cached = intHeightCache.get(k)
            if (!cached.isNaN()) return cached
            val computed = height(x, z, base)
            intHeightCache.put(k, computed)
            return computed
        }
        // A cut belonging to a different lane only subdivides the existing edge.
        // Interpolate from the final endpoints, including any clearance cuts.
        fun knot(x: Double, z: Double, base: Double): Double {
            if (hasPinned) {
                val old = pinned[x to z]
                if (old != null && old in base..base + terrain.climbCeilingFrom(base, old)) return old
            }
            if (limits.isNotEmpty()) {
                limits[LimitKey(x, z, base)]?.let { return it.coerceIn(base, height(x, z, base)) }
            }
            if (x != floor(x) || z != floor(z)) {
                val left = floor(x)
                val front = floor(z)
                // A toe shared with a longer lane normally follows the higher
                // profile. If clearance lowered an endpoint of this edge, the
                // subdivision must follow that change too, or a short remainder
                // can exceed the grade limit and leave a hole.
                val toe = (x to z) in toes
                if (toe && (limits.isEmpty() || (LimitKey(left, front, base) !in limits && LimitKey(ceil(x), ceil(z), base) !in limits))) {
                    return height(x, z, base)
                }
                val u = x - left
                val v = z - front
                fun row(at: Double): Double {
                    val a = knot(left, at, base)
                    return if (u == 0.0) a else a + (knot(left + 1.0, at, base) - a) * u
                }
                val a = row(front)
                val interpolated = if (v == 0.0) a else a + (row(front + 1.0) - a) * v
                return if (toe) minOf(interpolated, height(x, z, base)) else interpolated
            }
            return cachedIntHeight(x, z, base)
        }

        val candidates = ArrayList<TerrainRampPanel>(cells.size)
        val hasToes = toes.isNotEmpty()
        val hasXCuts = !xCuts.isEmpty()
        val hasZCuts = !zCuts.isEmpty()
        val hasOccupied = !occupied.isEmpty()
        val cellValuesIt = cells.values.iterator()
        while (cellValuesIt.hasNext()) {
            val cell = cellValuesIt.next()
            val retained = if (hasOccupied) occupied.get(xzKey(cell.x, cell.z)) else null
            // 快速路径：无任何非整格切分且无已占用面板时，直接构建整格单面板（0 列表分配）
            val xCutSet = if (hasXCuts) xCuts.get(cell.x) else null
            val zCutSet = if (hasZCuts) zCuts.get(cell.z) else null
            if (xCutSet == null && zCutSet == null && retained == null) {
                val x0 = cell.x.toDouble()
                val x1 = x0 + 1.0
                val z0 = cell.z.toDouble()
                val z1 = z0 + 1.0
                val y00 = knot(x0, z0, cell.y)
                val y01 = knot(x0, z1, cell.y)
                val y11 = knot(x1, z1, cell.y)
                val y10 = knot(x1, z0, cell.y)
                if (maxOf(y00, y01, y11, y10) > cell.y + EPS) {
                    candidates.add(TerrainRampPanel(x0, x1, z0, z1, cell.y, y00, y01, y11, y10))
                }
                continue
            }
            // Carry a split through the two cells sharing its endpoint. A remote
            // split across an unrelated saddle can make both diagonals too steep.
            fun splitAt(x: Double, z: Double): Boolean =
                (hasToes && (x to z) in toes) || (hasPinned && (x to z) in pinned)
            val xs = listOf(cell.x.toDouble()) + xCutSet.orEmpty().filter {
                splitAt(it, cell.z.toDouble()) || splitAt(it, cell.z + 1.0)
            } + (cell.x + 1.0)
            val zs = listOf(cell.z.toDouble()) + zCutSet.orEmpty().filter {
                splitAt(cell.x.toDouble(), it) || splitAt(cell.x + 1.0, it)
            } + (cell.z + 1.0)
            // Crossing two fractional cuts would create a knot inside a block face.
            // Use the four supported cell edges at that intersection instead.
            val rows = if (xs.size > 2 && zs.size > 2) listOf(zs.first(), zs.last()) else zs
            for ((x0, x1) in xs.zipWithNext()) for ((z0, z1) in rows.zipWithNext()) {
                if (retained != null && retained.any { x0 >= it.x0 && x1 <= it.x1 && z0 >= it.z0 && z1 <= it.z1 }) continue
                val panel = TerrainRampPanel(x0, x1, z0, z1, cell.y,
                    knot(x0, z0, cell.y), knot(x0, z1, cell.y), knot(x1, z1, cell.y), knot(x1, z0, cell.y))
                if (panel.highest > cell.y + EPS) candidates.add(panel)
            }
        }
        val gradeLimit = terrain.maxGrade * terrain.maxGrade + EPS
        // A blocked toe meets the original ground. Constrain its neighbours at
        // the same vertices before emitting any of the triangles around it.
        for (panel in candidates) {
            if (gate?.allowsPanel(panel) != false &&
                hasClearSupport(panel.x0, panel.x1, panel.z0, panel.z1, panel.floorY, panel.highest)
            ) continue
            for (x in listOf(panel.x0, panel.x1)) for (z in listOf(panel.z0, panel.z1)) {
                if ((x to z) !in pinned) {
                    val lKey = LimitKey(x, z, panel.floorY)
                    limits[lKey] = minOf(panel.floorY, limits[lKey] ?: panel.floorY)
                }
            }
        }
        for (candidate in candidates) {
            val constrained = if (limits.isEmpty()) candidate else with(candidate) {
                copy(y00 = knot(x0, z0, floorY), y01 = knot(x0, z1, floorY),
                    y11 = knot(x1, z1, floorY), y10 = knot(x1, z0, floorY))
            }
            val panel = constrained.splitAtCrest(gradeLimit, !multipleLevels && turns)
            if (panel.highest <= panel.floorY + EPS || panel.maxGradeSq > gradeLimit) continue
            if (gate?.allowsPanel(panel) == false) continue
            panels.add(panel)
        }
        for (rise in includedRises) replaced.add(rise.low to rise.high)
    }

    private fun TerrainRampPanel.splitAtCrest(gradeLimit: Double, joiningBanks: Boolean): TerrainRampPanel {
        // Where two equal banks meet, follow the common fall line from the rim
        // to the low corner. A cut between the other two corners adds a flat lip.
        if (joiningBanks) {
            val low = minOf(y00, y01, y11, y10)
            val diagonal = when {
                y01 == highest && y10 == highest && (y00 == highest || y11 == highest) -> false
                y00 == highest && y11 == highest && (y01 == highest || y10 == highest) -> true
                else -> null
            }
            if (diagonal != null && low < highest) return copy(crestSplit = diagonal)
        }
        // Meet the plateau on the line between its two crest vertices.
        val split = when {
            y00 == highest && y11 == highest -> false
            y01 == highest && y10 == highest -> true
            else -> return this
        }
        if (split == otherDiagonal) return this
        val capped = copy(crestSplit = split)
        return if (capped.maxGradeSq <= gradeLimit) capped else this
    }

    companion object {
        private const val EPS = 1e-6
        private fun xzKey(x: Int, z: Int): Long = (x.toLong() shl 32) xor (z.toLong() and 0xffffffffL)
    }
}

/** Intersection of the final sheet with one outward-facing, axis-aligned block wall. */
internal class RegionalWallCuts(panels: Set<TerrainRampPanel>) {
    private class Edge(val start: Double, val end: Double, val floor: Double, val a: Double, val b: Double) {
        fun height(at: Double) = a + (b - a) * (at - start) / (end - start)
    }

    private val edges = Long2ObjectOpenHashMap<ArrayList<Edge>>(maxOf(16, panels.size))

    private fun faceKey(alongX: Boolean, plane: Int, sign: Int): Long =
        (plane.toLong() shl 2) or (if (alongX) 2L else 0L) or (if (sign > 0) 1L else 0L)

    init {
        fun add(alongX: Boolean, plane: Double, sign: Int, start: Double, end: Double, floorY: Double, a: Double, b: Double) {
            if (plane != floor(plane) || maxOf(a, b) <= floorY) return
            val k = faceKey(alongX, plane.toInt(), sign)
            var bucket = edges.get(k)
            if (bucket == null) {
                bucket = ArrayList(4)
                edges.put(k, bucket)
            }
            bucket.add(Edge(start, end, floorY, a, b))
        }
        for (p in panels) {
            add(true, p.x0, 1, p.z0, p.z1, p.floorY, p.y00, p.y01)
            add(true, p.x1, -1, p.z0, p.z1, p.floorY, p.y10, p.y11)
            add(false, p.z0, 1, p.x0, p.x1, p.floorY, p.y00, p.y10)
            add(false, p.z1, -1, p.x0, p.x1, p.floorY, p.y01, p.y11)
        }
    }

    /** Emit the exposed trapezoids in lateral/Y coordinates; each endpoint has a bottom and a top. */
    fun exposed(alongX: Boolean, plane: Double, sign: Int, start: Double, end: Double, low: Double, high: Double,
                emit: (Double, Double, Double, Double, Double, Double) -> Unit) {
        val onFace = if (edges.isEmpty() || plane != floor(plane)) null else edges.get(faceKey(alongX, plane.toInt(), sign))
        if (onFace == null) {
            emit(start, end, low, high, low, high)
            return
        }
        var cuts: ArrayList<Edge>? = null
        for (i in 0 until onFace.size) {
            val it = onFace[i]
            if (it.start < end && it.end > start && it.floor < high && maxOf(it.a, it.b) > low) {
                if (cuts == null) cuts = ArrayList(4)
                cuts.add(it)
            }
        }
        if (cuts == null) {
            emit(start, end, low, high, low, high)
            return
        }
        val times = sortedSetOf(start, end)
        for (i in 0 until cuts.size) {
            val edge = cuts[i]
            val a = maxOf(start, edge.start)
            val b = minOf(end, edge.end)
            times.add(a)
            times.add(b)
            if (edge.a == edge.b) continue
            val invSpan = (edge.end - edge.start) / (edge.b - edge.a)
            val tLow = edge.start + (low - edge.a) * invSpan
            if (tLow > a && tLow < b) times.add(tLow)
            val tHigh = edge.start + (high - edge.a) * invSpan
            if (tHigh > a && tHigh < b) times.add(tHigh)
        }
        if (cuts.size > 1) cuts.sortBy { it.floor }
        var prev = Double.NaN
        for (cur in times) {
            if (!prev.isNaN()) {
                val a = prev
                val b = cur
                val middle = (a + b) * 0.5
                var bottomA = low
                var bottomB = low
                for (i in 0 until cuts.size) {
                    val edge = cuts[i]
                    if (middle <= edge.start || middle >= edge.end || edge.height(middle) <= low) continue
                    val base = edge.floor.coerceIn(low, high)
                    if (base > bottomA && base > bottomB) emit(a, b, bottomA, base, bottomB, base)
                    bottomA = maxOf(bottomA, edge.height(a).coerceIn(low, high))
                    bottomB = maxOf(bottomB, edge.height(b).coerceIn(low, high))
                }
                if (bottomA < high || bottomB < high) emit(a, b, bottomA, high, bottomB, high)
            }
            prev = cur
        }
    }
}
