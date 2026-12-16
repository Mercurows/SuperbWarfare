package com.atsuishio.superbwarfare.physics.tracked

import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class TrackedTerrainTilesTest {
    private fun plan(minX: Int, maxX: Int, origin: Double = 0.0, raised: Boolean = false): TerrainMeshPlan =
        TrackedTerrainMeshPlanner.build((minX until maxX).map { x ->
            TerrainBox(x.toDouble(), -1.0, 0.0, x + 1.0, if (raised && x == 0) .5 else 0.0, 1.0)
        }, CompiledTerrain(false, 1.0, 1.0, 12, 3, 4), origin, 0.0, 0.0, 1)

    @Test
    fun matchingPlansShareFeaturesAndMovingWindowsReuseOnlyUnchangedTiles() {
        val cache = TrackedTerrainSampler.SectionCache()
        val first = plan(-12, 12, -12.0).also(cache::attachGeometry)
        val same = plan(-12, 12, -12.0).also(cache::attachGeometry)
        assertSame(first.surface, same.surface)
        assertSame(first.tiles, same.tiles)

        val key = TrackedTerrainTiles.Key(0, -1, 0)
        val shifted = plan(-10, 14, -10.0).also(cache::attachGeometry)
        assertNotSame(first.surface, shifted.surface)
        assertSame(first.tiles.getValue(key), shifted.tiles.getValue(key))
        // This fixture deliberately supplies the same content hash after an edit.
        val edited = plan(-10, 14, -10.0, raised = true).also(cache::attachGeometry)
        assertNotSame(shifted.surface, edited.surface)
        assertNotSame(shifted.tiles.getValue(key), edited.tiles.getValue(key))
    }

    @Test fun aMovingWindowReusesTheUnchangedSupportTiles() {
        val a = TrackedTerrainTiles.split(plan(-12, 12, -12.1234))
        val b = TrackedTerrainTiles.split(plan(-10, 14, -10.1234))
        val key = TrackedTerrainTiles.Key(0, -1, 0)
        assertNotNull(a[key]); assertNotNull(b[key])
        assertTrue(a.getValue(key).sameGeometry(b.getValue(key)), "support under the vehicle must keep its native body")
        val changed = TrackedTerrainTiles.split(plan(-10, 14, -10.1234, raised = true))
        assertFalse(b.getValue(key).sameGeometry(changed.getValue(key)), "a real edited surface must replace the affected tile")
        assertEquals(plan(-12, 12).indices.size, a.values.sumOf { it.vertices.size / 3 })
    }

    @Test fun tileTrianglesPreserveThePlannedSurfaceAndWinding() {
        val p = TrackedTerrainMeshPlanner.build(listOf(TerrainBox(-.32123, -.98, .12567, .81892, .21789, 1.03123)),
            CompiledTerrain(false, 1.0, 1.0, 12, 3, 4), -.12345, -.23456, -.34567, 2)
        fun signature(vertices: List<Vec3>): String = vertices.map { v ->
            listOf(v.x, v.y, v.z).joinToString(",") { "%.4f".format(java.util.Locale.ROOT, it) }
        }.let { points -> (points.indices).map { start -> (points.indices).joinToString(";") { points[(it + start) % 3] } }.min() }
        val expected = p.indices.toList().chunked(3).map { ids -> signature(ids.map { i ->
            Vec3(p.originX + p.vertices[i * 3], p.originY + p.vertices[i * 3 + 1], p.originZ + p.vertices[i * 3 + 2])
        }) }.sorted()
        val actual = TrackedTerrainTiles.split(p).values.flatMap { tile -> tile.vertices.toList().chunked(9).map { v ->
            signature((0..2).map { i -> Vec3(tile.key.originX + v[i * 3], tile.key.originY + v[i * 3 + 1], tile.key.originZ + v[i * 3 + 2]) })
        } }.sorted()
        assertEquals(expected, actual)
    }
}
