package com.atsuishio.superbwarfare.physics.tracked

import kotlin.math.floor
import kotlin.math.roundToLong
import kotlin.math.sqrt

/** Stable world-grid triangle ownership. Moving the sample window must not replace ground under the vehicle. */
internal object TrackedTerrainTiles {
    private const val SIZE = 4.0
    private const val PRECISION = 10_000.0 // Same identity precision as the terrain planner.
    data class Key(val x: Int, val y: Int, val z: Int) {
        val originX get() = x * SIZE
        val originY get() = y * SIZE
        val originZ get() = z * SIZE
    }
    class Tile(
        val key: Key,
        val vertices: FloatArray,
        val identity: LongArray,
        /** Unit outward face normal per triangle (`triangleIndex * 3 + 0..2`), matching Bullet's `m_index`. */
        val normals: FloatArray = computeNormals(vertices),
        /** True when at least one triangle in this tile belongs to a dynamically generated ramp. */
        val hasRamps: Boolean = false,
    ) {
        val triangleCount: Int get() = vertices.size / 9
        fun sameGeometry(other: Tile): Boolean = hasRamps == other.hasRamps && identity.contentEquals(other.identity)
    }

    private fun computeNormals(vertices: FloatArray): FloatArray {
        val count = vertices.size / 9
        val out = FloatArray(count * 3)
        for (tri in 0 until count) {
            val base = tri * 9
            val ax = vertices[base]; val ay = vertices[base + 1]; val az = vertices[base + 2]
            val abx = vertices[base + 3] - ax; val aby = vertices[base + 4] - ay; val abz = vertices[base + 5] - az
            val acx = vertices[base + 6] - ax; val acy = vertices[base + 7] - ay; val acz = vertices[base + 8] - az
            val nx = aby * acz - abz * acy
            val ny = abz * acx - abx * acz
            val nz = abx * acy - aby * acx
            val len = sqrt((nx * nx + ny * ny + nz * nz).toDouble()).toFloat()
            val dst = tri * 3
            if (len > 1.0e-7f) {
                out[dst] = nx / len
                out[dst + 1] = ny / len
                out[dst + 2] = nz / len
            }
        }
        return out
    }
    private class Triangle(val identity: LongArray, val world: DoubleArray, val isRamp: Boolean)

    /**
     * World-space tile reuse across overlapping windows and discrete speed bands.
     * Each 4x4x4 m cell keeps up to [MAX_VARIANTS_PER_KEY] distinct static variants
     * (e.g. speed bands 0 / 1 / 2) simultaneously so band transitions and multi-speed
     * fleets hit the cache without recomputing normals or allocating vertex buffers.
     */
    class Cache {
        private val tiles = object : LinkedHashMap<Key, ArrayList<Tile>>(2048, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, ArrayList<Tile>>): Boolean = size > 2048
        }

        @Synchronized
        fun lookup(key: Key, identity: LongArray, hasRamps: Boolean): Tile? {
            val variants = tiles[key] ?: return null
            for (i in 0 until variants.size) {
                val candidate = variants[i]
                if (candidate.hasRamps == hasRamps && candidate.identity.contentEquals(identity)) {
                    return candidate
                }
            }
            return null
        }

        @Synchronized
        fun store(tile: Tile) {
            val variants = tiles.getOrPut(tile.key) { ArrayList(2) }
            for (i in 0 until variants.size) {
                if (variants[i].sameGeometry(tile)) {
                    variants[i] = tile
                    return
                }
            }
            if (variants.size >= MAX_VARIANTS_PER_KEY) {
                variants.removeAt(0)
            }
            variants.add(tile)
        }

        private companion object {
            const val MAX_VARIANTS_PER_KEY = 4
        }
    }

    fun split(plan: TerrainMeshPlan, cache: Cache? = null): Map<Key, Tile> {
        val grouped = linkedMapOf<Key, MutableList<Triangle>>()
        val rampFlags = plan.rampTriangles
        for (offset in plan.indices.indices step 3) {
            val triIndex = offset / 3
            val isRamp = triIndex < rampFlags.size && rampFlags[triIndex]
            val triangle = LongArray(9)
            val world = DoubleArray(9)
            for (corner in 0..2) {
                val index = plan.indices[offset + corner] * 3
                world[corner * 3] = plan.originX + plan.vertices[index]
                world[corner * 3 + 1] = plan.originY + plan.vertices[index + 1]
                world[corner * 3 + 2] = plan.originZ + plan.vertices[index + 2]
                for (axis in 0..2) triangle[corner * 3 + axis] = (world[corner * 3 + axis] * PRECISION).roundToLong()
            }
            // Canonical cyclic vertex order preserves winding and ignores mesh indexing.
            var first = 0
            for (corner in 1..2) {
                if (compare(triangle, triangle, corner * 3, first * 3, 3) < 0) first = corner
            }
            val canonical = if (first == 0) triangle else LongArray(9) { triangle[(it + first * 3) % 9] }
            val canonicalWorld = if (first == 0) world else DoubleArray(9) { world[(it + first * 3) % 9] }
            fun cell(axis: Int) = floor((triangle[axis] + triangle[axis + 3] + triangle[axis + 6]) /
                (3 * PRECISION * SIZE)).toInt()
            grouped.getOrPut(Key(cell(0), cell(1), cell(2))) { arrayListOf() }.add(Triangle(canonical, canonicalWorld, isRamp))
        }
        return grouped.mapValues { (key, triangles) ->
            triangles.sortWith { a, b -> compare(a.identity, b.identity) }
            val identity = LongArray(triangles.size * 9) { triangles[it / 9].identity[it % 9] }
            val hasRamps = triangles.any { it.isRamp }
            cache?.lookup(key, identity, hasRamps)?.let { return@mapValues it }
            val origins = doubleArrayOf(key.originX, key.originY, key.originZ)
            // Quantize identity only; retain the actual planner geometry.
            Tile(
                key = key,
                vertices = FloatArray(identity.size) { (triangles[it / 9].world[it % 9] - origins[it % 3]).toFloat() },
                identity = identity,
                hasRamps = hasRamps,
            ).also { cache?.store(it) }
        }
    }

    private fun compare(a: LongArray, b: LongArray, startA: Int = 0, startB: Int = 0, size: Int = a.size): Int {
        for (i in 0 until size) {
            val result = a[startA + i].compareTo(b[startB + i])
            if (result != 0) return result
        }
        return 0
    }
}
