package com.atsuishio.superbwarfare.compat.movingplatform

import cn.solarmoon.spark_core.physics.body.CollisionGroups
import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import com.atsuishio.superbwarfare.physics.VehicleBody
import com.jme3.bullet.collision.PersistentManifolds
import com.jme3.bullet.collision.PhysicsCollisionObject
import com.jme3.bullet.collision.shapes.BoxCollisionShape
import com.jme3.bullet.collision.shapes.CompoundCollisionShape
import com.jme3.bullet.objects.PhysicsRigidBody
import com.mojang.logging.LogUtils
import com.simsilica.mathd.Quatd
import com.simsilica.mathd.Vec3d
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import java.util.concurrent.ConcurrentHashMap

private const val DECK_GROUP = 1 shl 5

internal fun acceptsDeckPair(sameBody: Boolean, ready: Boolean, mask: Int) =
    sameBody && ready && mask and DECK_GROUP != 0

private fun shape(section: CollisionSection): CompoundCollisionShape {
    val compound = CompoundCollisionShape(section.boxes.size)
    for (box in section.boxes) {
        val half = box.xsize.toFloat() * .5f
        val height = box.ysize.toFloat() * .5f
        val depth = box.zsize.toFloat() * .5f
        val child = BoxCollisionShape(half, height, depth)
        child.margin = minOf(0.04f, minOf(half, height, depth) * .25f)
        val p = box.center
        compound.addChildShape(child, p.x.toFloat(), p.y.toFloat(), p.z.toFloat())
    }
    return compound
}

internal class DeckBody(val manager: PlatformWorld, val section: CollisionSection, initial: PlatformFrame) :
    PhysicsRigidBody(shape(section), 0f) {
    var pose = initial
        private set

    init {
        isKinematic = true
        collisionGroup = DECK_GROUP
        collideWithGroups = CollisionGroups.PHYSICS_BODY
        friction = 1f
        restitution = 0f
        setEnableSleep(false)
        move(initial)
    }

    // Bullet saves kinematic state before prePhysicsTick. Write pose first, then the explicit twist.
    fun move(frame: PlatformFrame) {
        pose = frame
        val p = frame.world(section.region.center)
        val v = frame.motion.velocityAt(p)
        val q = frame.rotation.copy()
        setPhysicsLocationDp(Vec3d(p.x, p.y, p.z))
        setPhysicsRotationDp(Quatd(q.x, q.y, q.z, q.w))
        setLinearVelocityDp(Vec3d(v.x, v.y, v.z))
        setAngularVelocityDp(Vec3d(frame.omega.x, frame.omega.y, frame.omega.z))
    }
}

/** One server producer, one physics consumer. Only immutable snapshots cross the volatile handoff. */
internal class PlatformWorld(val physics: PhysicsLevel, val source: PlatformSource) {
    private val assemblies = ConcurrentHashMap<VehicleBody, PlatformAssembly>()

    private data class Preparation(val bounds: AABB, val tick: Long)

    private val preparing = ConcurrentHashMap<VehicleBody, Preparation>()

    @Volatile
    private var installedTick = Long.MIN_VALUE
    private val bodies = HashMap<Long, BodySupport>()
    val reactions = PlatformReactions()
    private val reader = ContactReader(reactions)
    private val proxies = HashMap<Region, DeckBody>()
    private val terrain = HashMap<PlatformKey, PlatformTerrain>()
    private var poses: Map<PlatformKey, PlatformFrame> = emptyMap()
    fun surface(key: PlatformKey) = terrain[key]

    fun scan(
        from: Vec3, to: Vec3, reach: Double, speed: Double, stepHeight: Double,
        ground: (Int, Int, Int) -> Double, crests: MutableList<Double>
    ):
            com.atsuishio.superbwarfare.physics.ground.RampClearance? {
        for ((key, geometry) in terrain) {
            val frame = poses[key] ?: continue
            if (frame.rotation.rotate(Vec3(0.0, 1.0, 0.0)).y < .70) continue
            geometry.scan(frame, from, to, reach, speed, stepHeight, ground, crests)?.let { return it }
        }
        return null
    }

    private val previous = HashMap<PlatformKey, PlatformFrame>()

    @Volatile
    private var pending: PlatformSnapshot? = null

    @Volatile
    private var disabled = false
    fun frame(key: PlatformKey): PlatformFrame? = pending?.frames?.get(key)

    /** Server callback. The next Spark Pre drops the removed generation before solving. */
    fun invalidate(key: PlatformKey) {
        val snapshot = pending ?: return
        if (key !in snapshot.frames) return
        val frames = snapshot.frames - key
        reactions.retain(frames.keys)
        pending = snapshot.copy(frames = frames, sections = snapshot.sections.filterNot { it.region.key == key },
            complete = false)
        installedTick = Long.MIN_VALUE
    }

    private var current: PlatformSnapshot? = null
    private var elapsed = 0.0
    private var solved = false
    private var hadContacts = false
    private val diagnostics = java.lang.Boolean.getBoolean("sbw.platform.diagnostics")
    private var steps = 0
    private var timeouts = 0L
    private var createdCount = 0L
    private var removedCount = 0L
    private var updateNanos = 0L
    private var contactNanos = 0L
    private val world get() = physics.world
    val empty get() = assemblies.isEmpty() && preparing.isEmpty()

    // Start collecting while Spark prepares static terrain. A new hull must not
    // free-fall during the first budgeted geometry builds on a cold deck.
    fun prepare(session: VehicleBody, bounds: AABB, tick: Long): Boolean {
        if (disabled) return true
        val request = preparing.computeIfAbsent(session) { Preparation(bounds, tick) }
        if (installedTick >= request.tick) return true
        if (diagnostics && tick - request.tick == 10L) {
            LogUtils.getLogger().warn("Platform preparation timeouts={} vehicle={}", ++timeouts, session.vehicleId)
        }
        return tick - request.tick >= 10
    }

    fun stop() {
        disabled = true
        reactions.retain(emptySet())
        pending = null
    }

    fun close() {
        preparing.clear()
        for (session in assemblies.keys.toList()) detach(session)
        if (proxies.isNotEmpty()) clearProxies()
    }

    fun attach(session: VehicleBody, parts: List<PhysicsRigidBody>, radius: Double) {
        val assembly = PlatformAssembly(session, radius, parts)
        for (part in assembly.parts) {
            bodies[part.body.nativeId()] = part
            MovingPlatformCompat.register(part, this)
            if (part.body.collideWithGroups != 0) part.body.addCollideWithGroup(DECK_GROUP)
        }
        assemblies[session] = assembly
        preparing.remove(session)
    }

    fun detach(session: VehicleBody) {
        preparing.remove(session)
        val assembly = assemblies.remove(session) ?: run {
            if (empty && proxies.isNotEmpty()) clearProxies()
            return
        }
        for (part in assembly.parts) {
            bodies.remove(part.body.nativeId())
            MovingPlatformCompat.unregister(part)
            part.body.removeCollideWithGroup(DECK_GROUP)
        }
        if (empty) {
            clearProxies()
        }
    }

    fun accepts(other: PhysicsCollisionObject): Boolean {
        val part = bodies[other.nativeId()] ?: return false
        return !disabled && acceptsDeckPair(part.body === other, part.assembly.session.ready, other.collideWithGroups)
    }

    fun dirty(pos: net.minecraft.core.BlockPos) = source.dirty(pos)

    fun collect(tick: Long) {
        preparing.keys.removeIf { it.closed || it.failed || it.ready }
        if (disabled || empty) return
        val sweeps = ArrayList<AABB>()
        for (request in preparing.values) sweeps.add(request.bounds)
        for (assembly in assemblies.values) {
            if (!assembly.session.ready) continue
            val sample = assembly.session.currentSample
            val center = sample.position
            val sweep = AABB(center, center).inflate(assembly.radius + 4.0)
                .expandTowards(sample.linearVelocity.scale(0.2))
            val index = sweeps.indexOfFirst { it.intersects(sweep) && it.minmax(sweep).size < 64 }
            if (index < 0) sweeps.add(sweep) else sweeps[index] = sweeps[index].minmax(sweep)
        }
        try {
            val snapshot = source.collect(tick, sweeps)
            if (disabled) return
            reactions.retain(snapshot.frames.keys)
            pending = snapshot
        } catch (e: Exception) {
            disable(e)
        }
    }

    private fun disable(error: Throwable) {
        if (!disabled) LogUtils.getLogger().error("Disabled moving platform proxies for this physics world", error)
        disabled = true
    }

    private fun clearProxies() {
        reactions.clear()
        for (proxy in proxies.values) if (proxy.isInWorld) world.detachBody(proxy)
        removedCount += proxies.size
        proxies.clear()
        terrain.clear()
        poses = emptyMap()
        previous.clear()
        current = null
        pending = null
        installedTick = Long.MIN_VALUE
        for (assembly in assemblies.values) {
            assembly.clear()
            assembly.wake()
        }
    }

    fun beforeSolve() {
        solved = false
        if (preparing.isNotEmpty()) preparing.keys.removeIf { it.closed || it.failed || it.ready }
        if (empty) {
            if (proxies.isNotEmpty()) clearProxies()
            return
        }
        if (disabled || !world.isOverlapFilterEnabled) {
            if (proxies.isNotEmpty()) clearProxies()
            return
        }
        try {
            val start = if (diagnostics) System.nanoTime() else 0L
            update(1.0 / physics.tps.coerceAtLeast(20))
            if (diagnostics) updateNanos = System.nanoTime() - start
        } catch (e: Exception) {
            disable(e)
            clearProxies()
        }
    }

    private fun update(dt: Double) {
        val snapshot = pending ?: return
        var changed = false
        if (snapshot !== current) {
            val old = current
            previous.clear()
            for ((key, frame) in snapshot.frames) {
                val before = old?.frames?.get(key) ?: continue
                if (frame.continuousFrom(before)) previous[key] = before
            }
            val wanted = snapshot.sections.associateBy { it.region }
            proxies.entries.removeIf { (region, body) ->
                val stale = wanted[region] !== body.section || region.key !in previous
                if (stale) {
                    world.detachBody(body)
                    removedCount++
                    changed = true
                }
                stale
            }
            current = snapshot
            elapsed = 0.0
        }
        elapsed += dt
        if (elapsed > 0.20) {
            if (proxies.isNotEmpty()) clearProxies()
            return
        }
        if (snapshot.sections.isEmpty() && !changed) {
            if (snapshot.complete) installedTick = snapshot.tick
            return
        }
        poses = snapshot.frames.mapValues { (key, frame) -> frame.sample(previous[key], elapsed) }
        val removed = changed
        val start = System.nanoTime()
        var created = 0
        for (section in snapshot.sections) {
            val frame = poses[section.region.key] ?: continue
            val body = proxies[section.region]
            if (body == null) {
                if (created >= 6 || (created > 0 && System.nanoTime() - start > 500_000)) continue
                val proxy = DeckBody(this, section, frame)
                proxies[section.region] = proxy
                world.attachBody(proxy)
                createdCount++
                created++
                changed = true
            } else {
                val old = body.pose
                if (old.velocity != frame.velocity || old.omega != frame.omega ||
                    old.worldPivot.distanceToSqr(frame.worldPivot) > 1e-12 || old.rotation.dot(frame.rotation) < 1 - 1e-12
                ) {
                    body.move(frame)
                    changed = true
                }
            }
        }
        if (snapshot.complete && proxies.size == snapshot.sections.size) installedTick = snapshot.tick
        if (created > 0 || removed) {
            terrain.clear()
            for ((region, body) in proxies) terrain.getOrPut(region.key) { PlatformTerrain(region.key) }
                .add(body.section)
        }
        if (changed) for (assembly in assemblies.values) {
            if (removed) assembly.clear()
            assembly.wake()
        }
        if (proxies.isNotEmpty()) for (part in bodies.values) {
            val mask = part.body.collideWithGroups
            if (mask != 0 && mask and DECK_GROUP == 0) part.body.addCollideWithGroup(DECK_GROUP)
        }
    }

    // Spark dispatches hull post-step events before the later space listeners. Read once at the first hull.
    fun afterSolve() {
        if (solved) return
        solved = true
        if (proxies.isEmpty() && !hadContacts) return
        for (assembly in assemblies.values) assembly.clear()
        hadContacts = proxies.isNotEmpty()
        if (!hadContacts) return
        val start = if (diagnostics) System.nanoTime() else 0L
        for (id in world.listManifoldIds()) {
            val a = PersistentManifolds.getBodyAId(id)
            val b = PersistentManifolds.getBodyBId(id)
            val part = bodies[a] ?: bodies[b] ?: continue
            val isA = part.body.nativeId() == a
            val other = PhysicsCollisionObject.findInstance(if (isA) b else a) ?: continue
            reader.read(id, part, other, isA)
        }
        reactions.publish()
        if (diagnostics) contactNanos = System.nanoTime() - start
        if (diagnostics && ++steps % physics.tps.coerceAtLeast(20) == 0) {
            LogUtils.getLogger().info("Platform {} hz={} age={} created={} removed={} updateNs={} contactsNs={}",
                poses.keys.firstOrNull()?.dimension, physics.tps, elapsed, createdCount, removedCount, updateNanos, contactNanos)
            for (assembly in assemblies.values) {
                LogUtils.getLogger().info(
                    "Platform {} sections={} supported={} impulse={} surfaceVelocity={}",
                    assembly.session.vehicleId, proxies.size, assembly.parts.count { it.onDeck },
                    assembly.total.deckImpulseNs, assembly.parts.first().velocity()
                )
            }
        }
    }

}
