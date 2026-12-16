package com.atsuishio.superbwarfare.physics.tracked

import cn.solarmoon.spark_core.physics.PhysicsHost
import cn.solarmoon.spark_core.physics.body.name
import cn.solarmoon.spark_core.physics.body.owner
import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import cn.solarmoon.spark_core.physics.terrain.TerrainRevisionToken
import com.jme3.bullet.collision.shapes.MeshCollisionShape
import com.jme3.bullet.collision.shapes.infos.IndexedMesh
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Vector3f
import java.util.Collections
import java.util.WeakHashMap

/**
 * Owns stable world-grid Bullet mesh tiles for one ground vehicle, backed by a
 * per-[PhysicsLevel] reference-counted spatial tile pool so nearby tracked and
 * wheeled vehicles share identical `MeshCollisionShape` rigid bodies instead of
 * duplicating terrain meshes per vehicle.
 */
enum class TerrainMeshInstallResult { REJECTED, REUSED, REPLACED }

/**
 * Physics-thread-confined world adapter for [SharedTrackedTerrainTilePool],
 * allowing both production [PhysicsLevel] and standalone native Bullet tests to
 * exercise identical multi-variant tile deduplication and broadphase pair refresh.
 */
internal interface SharedTerrainTileWorld {
    fun addBody(body: PhysicsRigidBody)
    fun removeBody(body: PhysicsRigidBody)
    fun refreshBroadphasePairs(body: PhysicsRigidBody)
}

private class LevelTerrainTileWorld(private val level: PhysicsLevel) : SharedTerrainTileWorld {
    override fun addBody(body: PhysicsRigidBody) {
        level.addBody(body)
    }

    override fun removeBody(body: PhysicsRigidBody) {
        level.removeBody(body)
    }

    override fun refreshBroadphasePairs(body: PhysicsRigidBody) {
        val space = level.physicsSpace() ?: return
        if (!body.isInWorld) return
        // Re-inserting a static tile body drops stale overlapping pairs / manifolds
        // in Bullet's pair cache without rebuilding its MeshCollisionShape or Spark metadata.
        space.removeCollisionObject(body)
        space.addCollisionObject(body)
    }
}

/**
 * Physics-thread-confined multi-variant shared spatial tile cache.
 *
 * Each `(tileKey, wheelTerrainContact)` cell holds one or more deduplicated
 * geometric variants:
 * - Multiple vehicles with the same climb slope ratio that generate identical
 *   ramp geometry share one [PhysicsRigidBody] and [MeshCollisionShape].
 * - Distinct variants in the same cell (e.g. a stationary vehicle's flat wall
 *   and a moving vehicle's ramp, or two vehicles with different slope ratios)
 *   coexist with bidirectional `allowedOwners` isolation via [TrackedTerrainCollision].
 * - Uncontested non-ramp tiles (the ~90%+ flat-ground common case) remain
 *   unregistered on [TrackedTerrainCollision] for zero per-pair EventBus overhead.
 */
internal class SharedTrackedTerrainTilePool(private val world: SharedTerrainTileWorld) {
    data class PoolKey(val tileKey: TrackedTerrainTiles.Key, val wheelTerrainContact: Boolean)

    class VariantEntry(
        val poolKey: PoolKey,
        val geometry: TrackedTerrainTiles.Tile,
        val body: PhysicsRigidBody,
        val ownerCounts: HashMap<PhysicsHost, Int> = HashMap(2),
        var refCount: Int = 0,
        var isolated: Boolean = false,
    )

    private val buckets = HashMap<PoolKey, MutableList<VariantEntry>>(64)

    fun acquire(
        tile: TrackedTerrainTiles.Tile,
        wheelTerrainContact: Boolean,
        host: PhysicsHost,
        createBody: (TrackedTerrainTiles.Tile) -> PhysicsRigidBody,
    ): VariantEntry {
        val poolKey = PoolKey(tile.key, wheelTerrainContact)
        val bucket = buckets.getOrPut(poolKey) { ArrayList(1) }
        val existing = bucket.firstOrNull { it.geometry.sameGeometry(tile) }
        if (existing != null) {
            existing.refCount++
            val prev = existing.ownerCounts[host] ?: 0
            existing.ownerCounts[host] = prev + 1
            syncBucketIsolation(bucket, ownerChangedEntry = if (prev == 0) existing else null)
            return existing
        }

        val body = createBody(tile)
        val created = VariantEntry(poolKey, tile, body, refCount = 1)
        created.ownerCounts[host] = 1
        bucket += created
        val shouldIsolate = bucketNeedsIsolation(bucket)
        if (shouldIsolate) {
            // Register filter before entering the broadphase so the very first pair test is exact.
            TrackedTerrainCollision.setAllowedOwners(created.body, created.ownerCounts.keys)
            created.isolated = true
        }
        try {
            world.addBody(created.body)
        } catch (error: Throwable) {
            bucket.remove(created)
            if (bucket.isEmpty()) buckets.remove(poolKey)
            if (created.isolated) {
                TrackedTerrainCollision.unregister(created.body)
                created.isolated = false
            }
            throw error
        }
        syncBucketIsolation(bucket, skipRefreshFor = created)
        return created
    }

    fun release(entry: VariantEntry, host: PhysicsHost) {
        val bucket = buckets[entry.poolKey]
        entry.refCount--
        val prev = entry.ownerCounts[host] ?: 0
        val ownerRemoved = if (prev <= 1) {
            entry.ownerCounts.remove(host) != null
        } else {
            entry.ownerCounts[host] = prev - 1
            false
        }
        if (entry.refCount <= 0) {
            bucket?.remove(entry)
            if (bucket != null && bucket.isEmpty()) {
                buckets.remove(entry.poolKey)
            }
            world.removeBody(entry.body)
            if (entry.isolated) {
                TrackedTerrainCollision.unregister(entry.body)
                entry.isolated = false
            }
            if (bucket != null && bucket.isNotEmpty()) {
                syncBucketIsolation(bucket)
            }
        } else if (bucket != null && ownerRemoved) {
            syncBucketIsolation(bucket, ownerChangedEntry = entry)
        }
    }

    fun variantCount(tileKey: TrackedTerrainTiles.Key, wheelTerrainContact: Boolean = true): Int =
        buckets[PoolKey(tileKey, wheelTerrainContact)]?.size ?: 0

    fun totalBodyCount(): Int = buckets.values.sumOf { it.size }

    fun clear() {
        for (bucket in buckets.values) {
            for (entry in bucket) {
                if (entry.isolated) {
                    TrackedTerrainCollision.unregister(entry.body)
                    entry.isolated = false
                }
            }
        }
        buckets.clear()
    }

    private fun bucketNeedsIsolation(bucket: List<VariantEntry>): Boolean =
        bucket.size > 1 || bucket.any { it.geometry.hasRamps }

    private fun syncBucketIsolation(
        bucket: List<VariantEntry>,
        ownerChangedEntry: VariantEntry? = null,
        skipRefreshFor: VariantEntry? = null,
    ) {
        val shouldIsolate = bucketNeedsIsolation(bucket)
        for (variant in bucket) {
            if (shouldIsolate) {
                if (!variant.isolated || variant === ownerChangedEntry) {
                    TrackedTerrainCollision.setAllowedOwners(variant.body, variant.ownerCounts.keys)
                    variant.isolated = true
                    if (variant !== skipRefreshFor) {
                        world.refreshBroadphasePairs(variant.body)
                    }
                }
            } else if (variant.isolated) {
                TrackedTerrainCollision.unregister(variant.body)
                variant.isolated = false
                if (variant !== skipRefreshFor) {
                    world.refreshBroadphasePairs(variant.body)
                }
            }
        }
    }
}

class TrackedTerrainMeshProxyRuntime(
    private val level: PhysicsLevel,
    private val host: PhysicsHost,
    private val vehicleId: String,
    private val wheelTerrainContact: Boolean = true,
) {
    private class Installed(
        val geometry: TrackedTerrainTiles.Tile,
        val body: PhysicsRigidBody,
        val entry: SharedTrackedTerrainTilePool.VariantEntry,
    )

    private val tiles = linkedMapOf<TrackedTerrainTiles.Key, Installed>()
    private val bodyTiles = HashMap<Long, TrackedTerrainTiles.Tile>()
    private var surface: TrackedTerrainSurface? = null

    internal fun installedSurface(): TrackedTerrainSurface? = surface
    internal fun triangleNormal(
        body: com.jme3.bullet.collision.PhysicsCollisionObject,
        triangleIndex: Int,
        out: Vector3f,
    ): Boolean {
        val tile = bodyTiles[body.nativeId()] ?: return false
        if (triangleIndex < 0 || triangleIndex >= tile.triangleCount) return false
        val base = triangleIndex * 3
        out.set(tile.normals[base], tile.normals[base + 1], tile.normals[base + 2])
        return out.lengthSquared() > 1.0e-6f
    }
    internal fun surfaceRay(from: Vector3f, to: Vector3f): Float? = surface?.ray(from, to)
    internal fun surfaceCorners(a: Vector3f, b: Vector3f, normal: Vector3f, axle: Vector3f,
                                halfWidth: Float, halfThickness: Float): List<TrackedTerrainSurface.Corner> =
        surface?.corners(a, b, normal, axle, halfWidth, halfThickness).orEmpty()

    /** Identity reads stay on the physics thread; no triangle or native pose is modified. */
    fun ownsBody(body: com.jme3.bullet.collision.PhysicsCollisionObject): Boolean = tiles.values.any { it.body === body }
    val installedBodyIds: Set<Long> get() = tiles.values.mapTo(linkedSetOf()) { it.body.nativeId() }
    @Volatile var installedHash: Long = Long.MIN_VALUE
        private set
    @Volatile var rampCount: Int = 0
        private set
    @Volatile var triangleCount: Int = 0
        private set
    @Volatile var wallQuadCount: Int = 0
        private set
    @Volatile var ready: Boolean = false
        private set
    /** World Y of the lowest and highest upward mesh faces. NaN until a mesh is installed. */
    @Volatile var installedFloorMinY: Double = Double.NaN
        private set
    @Volatile var installedFloorMaxY: Double = Double.NaN
        private set
    @Volatile var debugMesh: TrackedTerrainDebugMesh? = null
        private set
    @Volatile var debugEpoch: Long = 0
        private set
    @Volatile var installedRevision: Long = Long.MIN_VALUE
        private set
    @Volatile var installedRequestId: Long = -1L
        private set

    fun install(
        plan: TerrainMeshPlan,
        expectedRequestId: Long,
        expectedGeneration: Long,
        currentRevision: TerrainRevisionToken?,
        beforeInstall: () -> Boolean,
    ): TerrainMeshInstallResult {
        level.assertPhysicsThread()
        if (!plan.complete || plan.terrainRevision == null || plan.terrainRevision != currentRevision ||
            plan.requestId != expectedRequestId || plan.runtimeGeneration != expectedGeneration ||
            plan.requestId <= installedRequestId || !beforeInstall()) return TerrainMeshInstallResult.REJECTED
        if (ready && installedHash == plan.contentHash) {
            installedRequestId = plan.requestId
            installedRevision = plan.terrainRevisionHash
            return TerrainMeshInstallResult.REUSED
        }

        val pool = poolFor(level)
        val geometry = plan.tiles
        val nextSurface = plan.surface
        val replacements = linkedMapOf<TrackedTerrainTiles.Key, Installed>()
        val removed = linkedMapOf<TrackedTerrainTiles.Key, Installed>()
        try {
            // Release tiles whose key is leaving or changing geometry BEFORE acquiring new ones
            // so a sole vehicle updating a modified cell replaces its variant cleanly.
            for ((key, old) in tiles) {
                val next = geometry[key]
                if (next != null && old.geometry.sameGeometry(next)) continue
                pool.release(old.entry, host)
                removed[key] = old
            }
            for ((key, next) in geometry) {
                if (tiles[key]?.geometry?.sameGeometry(next) == true) continue
                val acquired = pool.acquire(next, wheelTerrainContact, host) { createSharedBody(it) }
                replacements[key] = Installed(next, acquired.body, acquired)
            }
        } catch (error: Throwable) {
            for (replacement in replacements.values) {
                try {
                    pool.release(replacement.entry, host)
                } catch (cleanupError: Throwable) {
                    error.addSuppressed(cleanupError)
                }
            }
            for ((key, old) in removed) {
                try {
                    val restored = pool.acquire(old.geometry, wheelTerrainContact, host) { createSharedBody(it) }
                    bodyTiles.remove(old.body.nativeId())
                    tiles[key] = Installed(old.geometry, restored.body, restored)
                    bodyTiles[restored.body.nativeId()] = old.geometry
                } catch (restoreError: Throwable) {
                    error.addSuppressed(restoreError)
                }
            }
            throw error
        }
        removed.keys.forEach { key ->
            tiles.remove(key)?.let { bodyTiles.remove(it.body.nativeId()) }
        }
        for ((key, installed) in replacements) {
            tiles[key] = installed
            bodyTiles[installed.body.nativeId()] = installed.geometry
        }
        surface = nextSurface
        installedHash = plan.contentHash
        installedRevision = plan.terrainRevisionHash
        installedRequestId = plan.requestId
        rampCount = plan.rampCount
        triangleCount = plan.triangleCount
        wallQuadCount = plan.wallQuadCount
        val floor = upwardFloorRange(plan)
        installedFloorMinY = floor?.first ?: Double.NaN
        installedFloorMaxY = floor?.second ?: Double.NaN
        debugMesh = if (plan.isEmpty) null else TrackedTerrainDebugMesh.from(vehicleId, plan)
        debugEpoch++
        ready = true
        return if (replacements.isEmpty() && removed.isEmpty()) TerrainMeshInstallResult.REUSED else TerrainMeshInstallResult.REPLACED
    }

    fun invalidate() {
        level.assertPhysicsThread()
        ready = false
    }

    fun closeNow() {
        level.assertPhysicsThread()
        val pool = poolFor(level)
        for (key in tiles.keys.toList()) {
            val old = tiles.getValue(key)
            pool.release(old.entry, host)
            bodyTiles.remove(old.body.nativeId())
            tiles.remove(key)
        }
        ready = false
        installedHash = Long.MIN_VALUE
        surface = null
        installedRevision = Long.MIN_VALUE
        installedRequestId = -1L
        rampCount = 0
        triangleCount = 0
        wallQuadCount = 0
        installedFloorMinY = Double.NaN
        installedFloorMaxY = Double.NaN
        debugMesh = null
        debugEpoch++
    }

    private fun upwardFloorRange(plan: TerrainMeshPlan): Pair<Double, Double>? {
        val vertices = plan.vertices
        val indices = plan.indices
        if (indices.size < 3 || vertices.size < 9) return null
        var minTop = Double.POSITIVE_INFINITY
        var maxTop = Double.NEGATIVE_INFINITY
        var found = false
        var cursor = 0
        while (cursor + 2 < indices.size) {
            val a = indices[cursor]
            val b = indices[cursor + 1]
            val c = indices[cursor + 2]
            cursor += 3
            val a3 = a * 3
            val b3 = b * 3
            val c3 = c * 3
            if (a3 < 0 || c3 + 2 >= vertices.size) continue
            val ax = vertices[a3].toDouble()
            val ay = vertices[a3 + 1].toDouble()
            val az = vertices[a3 + 2].toDouble()
            val bx = vertices[b3].toDouble()
            val by = vertices[b3 + 1].toDouble()
            val bz = vertices[b3 + 2].toDouble()
            val cx = vertices[c3].toDouble()
            val cy = vertices[c3 + 1].toDouble()
            val cz = vertices[c3 + 2].toDouble()
            val nx = (by - ay) * (cz - az) - (bz - az) * (cy - ay)
            val ny = (bz - az) * (cx - ax) - (bx - ax) * (cz - az)
            val nz = (bx - ax) * (cy - ay) - (by - ay) * (cx - ax)
            if (ny <= 0.0 || ny * ny <= 0.25 * (nx * nx + ny * ny + nz * nz)) continue
            val top = plan.originY + maxOf(ay, by, cy)
            minTop = minOf(minTop, top)
            maxTop = maxOf(maxTop, top)
            found = true
        }
        return if (found) minTop to maxTop else null
    }

    private fun createSharedBody(tile: TrackedTerrainTiles.Tile): PhysicsRigidBody =
        createTileBody(tile, wheelTerrainContact)

    companion object {
        /** Narrowphase tolerance in metres. Vertices stay at their exact world elevations. */
        const val MESH_MARGIN = 0.0001f

        internal fun createTileBody(tile: TrackedTerrainTiles.Tile, wheelTerrainContact: Boolean = true): PhysicsRigidBody {
            val count = tile.vertices.size / 3
            val points = Array(count) { index ->
                Vector3f(
                    tile.vertices[index * 3],
                    tile.vertices[index * 3 + 1],
                    tile.vertices[index * 3 + 2],
                )
            }
            val shape = MeshCollisionShape(true, IndexedMesh(points, IntArray(count) { it })).apply { margin = MESH_MARGIN }
            return PhysicsRigidBody(shape, 0f).apply {
                name = "sbw_shared_terrain_${tile.key}"
                owner = null
                TrackedEnvelopeCollision.terrain(wheelTerrainContact).applyTo(this)
                friction = .5f
                restitution = 0f
                setPhysicsLocationDp(com.simsilica.mathd.Vec3d(tile.key.originX.toDouble(), tile.key.originY.toDouble(), tile.key.originZ.toDouble()))
            }
        }

        private val pools = Collections.synchronizedMap(WeakHashMap<PhysicsLevel, SharedTrackedTerrainTilePool>())

        private fun poolFor(level: PhysicsLevel): SharedTrackedTerrainTilePool {
            return pools.computeIfAbsent(level) {
                val created = SharedTrackedTerrainTilePool(LevelTerrainTileWorld(it))
                it.addCloseListener {
                    created.clear()
                    pools.remove(it)
                }
                created
            }
        }
    }
}
