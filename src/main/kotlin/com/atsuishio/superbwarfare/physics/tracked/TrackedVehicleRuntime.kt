package com.atsuishio.superbwarfare.physics.tracked

import com.atsuishio.superbwarfare.physics.CollisionPart
import cn.solarmoon.spark_core.physics.PhysicsHost
import cn.solarmoon.spark_core.physics.PhysicsSuspensionRow
import cn.solarmoon.spark_core.physics.SuspensionRowSpec
import cn.solarmoon.spark_core.physics.SuspensionRowState
import cn.solarmoon.spark_core.physics.body.CollisionGroups
import cn.solarmoon.spark_core.physics.body.collideWithOwnerGroups
import cn.solarmoon.spark_core.physics.body.isColliding
import cn.solarmoon.spark_core.physics.body.name
import cn.solarmoon.spark_core.physics.body.onPostPhysicsTick
import cn.solarmoon.spark_core.physics.body.onResolvedContact
import cn.solarmoon.spark_core.physics.body.owner
import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import cn.solarmoon.spark_core.physics.level.SolverIterationRequests
import cn.solarmoon.spark_core.physics.track.TrackRunAssembly
import cn.solarmoon.spark_core.physics.track.TrackRunLinkSpec
import cn.solarmoon.spark_core.physics.track.TrackRunRuntime
import cn.solarmoon.spark_core.physics.track.TrackRunSpec
import cn.solarmoon.spark_core.event.PhysicsContactConceivedEvent
import cn.solarmoon.spark_core.event.PhysicsContactEvent
import cn.solarmoon.spark_core.event.PhysicsLevelTickEvent
import com.jme3.bullet.PhysicsSpace
import com.jme3.bullet.collision.ContactPointFlag
import com.jme3.bullet.collision.ManifoldPoints
import com.jme3.bullet.collision.PhysicsCollisionObject
import com.jme3.bullet.collision.shapes.BoxCollisionShape
import com.jme3.bullet.collision.shapes.CylinderCollisionShape
import com.jme3.bullet.joints.New6Dof
import com.jme3.bullet.objects.PhysicsRigidBody
import cn.solarmoon.spark_core.util.PPhase
import cn.solarmoon.spark_core.util.Subscription
import net.minecraftforge.common.MinecraftForge
import net.minecraftforge.eventbus.api.SubscribeEvent
import kotlin.math.abs
import kotlin.math.sqrt
import com.jme3.math.Matrix3f
import com.jme3.math.Quaternion
import com.jme3.math.Vector3f
import cn.solarmoon.spark_core.physics.terrain.TerrainRegionSnapshotResult
import cn.solarmoon.spark_core.physics.terrain.TerrainRevisionToken
import net.minecraft.world.level.Level
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.max

/**
 * S2 production runtime: one tracked vehicle's complete running gear.
 *
 * This is the first place the audited compiled mechanism is assembled **outside**
 * a test fixture. It composes exactly the same three production pieces the B2
 * fixtures use:
 *
 * ```
 * TrackedRunSpecs.compileRuns  ->  TrackRunRuntime   (Core link lifecycle)
 * TrackedJointFactory.create   ->  New6Dof           (mounts and run ends)
 * PhysicsSuspensionRow.force   ->  paired forces     (springs and dampers)
 * ```
 *
 * ## What this class owns
 *
 * - one dynamic wheel body per compiled wheel, per side;
 * - one mount constraint per compiled mount (spring, tensioner or fixed);
 * - one `TrackRunRuntime` per compiled run, created through the Core runtime so
 *   the production link lifecycle is the one being exercised;
 * - the external run-end constraints, created inside `withLinkBodies` — the
 *   documented composition point;
 * - the suspension rows, applied as internal action/reaction pairs each substep.
 *
 * ## What it deliberately does not do
 *
 * - It does not own the chassis. The caller creates and owns the hull body and
 *   passes it in; the runtime only constrains to it.
 * - Closed material loops use internal axle motors and passive ground contacts.
 *   Legacy layouts use belt-terrain surface-speed targets.
 * - It does not decide terrain policy. Terrain is Minecraft AABB collision, S3.
 *
 * ## Threading
 *
 * Construction stores data only. [create] and [closeAsync] queue work on the
 * owning [PhysicsLevel]'s physics thread and never block the caller.
 * The runtime prepares its suspension, drive and geometry after body Pre/input
 * callbacks and before collision generation, through the shared substep kernel.
 */
class TrackedVehicleRuntime(
    private val level: PhysicsLevel,
    private val host: PhysicsHost,
    val spec: TrackedVehicleSpec,
    private val chassis: PhysicsRigidBody,
    /**
     * Gravity applied to every running-gear body, m/s².
     *
     * The chassis is integrated by the caller with its own explicit force, so
     * the running gear must not silently inherit a different world value. Wheel
     * ends and runs are both protected with this vector; exactly one path owns
     * a body's gravity.
     */
    private val gravity: Vector3f = Vector3f(0f, -9.81f, 0f),
    private val terrainPolicy: CompiledTerrain = spec.terrain,
) : AutoCloseable, TrackedLocalTerrainParticipant, TrackedDebugInspectable {

    private enum class State { NEW, CREATING, ACTIVE, CLOSING, CLOSED, FAILED }

    private val state = AtomicReference(State.NEW)
    private val createFuture = AtomicReference<CompletableFuture<Void>?>()
    /** The only terrain collision this runtime is allowed to use. */
    private val terrainProxy = TrackedTerrainMeshProxyRuntime(level, host, spec.vehicleId,
        wheelTerrainContact = spec.sides.values.any { !it.segmentedEnvelopeRuns && it.envelope?.closedChain == null })
    private val pendingTerrainPlan = AtomicReference<TerrainMeshPlan?>()
    private val terrainApplyQueued = AtomicBoolean(false)
    /** Covers both worker build and physics-thread installation, not just sampling. */
    private val terrainBuildQueued = AtomicBoolean(false)
    private val terrainRebuildRequested = AtomicBoolean(false)
    private val terrainInvalidationQueued = AtomicBoolean(false)
    private val terrainBodiesHeld = AtomicBoolean(false)
    private val terrainRegionRequestId = TrackedTerrainSampler.allocateRegionRequestId()
    @Volatile private var terrainReady = false
    @Volatile private var terrainMissingReason: String? = null
    @Volatile private var terrainSampledAtTick = Long.MIN_VALUE
    /** Earliest tick at which a failed sample may be retried. */
    @Volatile private var terrainRetryAtTick = Long.MIN_VALUE
    /** Number of installed mesh plans; a rebuild is expected as the window moves. */
    @Volatile var terrainInstallCount: Long = 0
        private set
    /** Number of times the assembly was held because terrain was unavailable. */
    @Volatile var terrainHoldCount: Long = 0
        private set
    /** Desired cache coverage is never used as proof of installed mesh coverage. */
    @Volatile private var requestedTerrainWindow: AABB? = null
    @Volatile private var installedTerrainWindow: AABB? = null
    /** Heading bucket of the installed ramp gate. Distinct from the window. */
    @Volatile private var installedRampBucket: Int = Int.MIN_VALUE
    @Volatile private var installedTerrainRevision: TerrainRevisionToken? = null
    @Volatile private var terrainBuildNanos: Long = 0
    @Volatile private var terrainBuildCount: Long = 0
    @Volatile private var terrainStalePlanCount: Long = 0
    /** Terrain-cache revision the installed mesh was built from. */
    @Volatile var terrainAppliedRevision: Long = Long.MIN_VALUE
        private set
    /** Request id of the installed plan; older plans are discarded on arrival. */
    @Volatile private var terrainAppliedRequestId: Long = -1L
    /** Monotonic request counter; ordering across builds. */
    private val terrainRequestId = java.util.concurrent.atomic.AtomicLong(0)
    /** Bodies whose motion is factor-locked while the mesh is missing. */
    private val terrainWait = TrackedTerrainWaitController()
    /** Every assembly body the wait controller is allowed to touch. */
    private val terrainBodies = ConcurrentHashMap.newKeySet<PhysicsRigidBody>()
    /** Conservative local sampling envelope, derived once from compiled geometry. */
    private val terrainEnvelope: TerrainEnvelope by lazy(LazyThreadSafetyMode.PUBLICATION) {
        TerrainEnvelope.of(spec)
    }
    private val closeFuture = AtomicReference<CompletableFuture<Void>?>()
    private val rollbackFuture = AtomicReference<CompletableFuture<Void>?>()
    /**
     * Bumped by every close. A create stage captures it before doing native work
     * and refuses to commit if a close started meanwhile, so a late stage can
     * never resurrect a runtime that is being torn down.
     */
    private val generation = java.util.concurrent.atomic.AtomicLong(0)
    /** Generation captured when [create] entered [State.CREATING]. */
    private val createGeneration = java.util.concurrent.atomic.AtomicLong(0)

    /** Every native object created by [create], recorded before configuration. */
    private val ledger = TrackedVehicleAssemblyLedger(level)

    /** Wheel bodies per side, in compiled wheel order. */
    @Volatile private var wheelBodies: Map<TrackedSide, List<PhysicsRigidBody>> = emptyMap()
    /** Mount constraints, one per compiled mount that declares a joint. */
    @Volatile private var mountJoints: List<New6Dof> = emptyList()
    /** One runtime per run, in compiled run order, per side. */
    @Volatile private var runtimes: Map<TrackedSide, List<TrackRunRuntime>> = emptyMap()
    /** Envelope belts, one per side whose spec has one. Physics thread only, except the counts. */
    @Volatile private var belts: Map<TrackedSide, TrackedDynamicBelt> = emptyMap()
    private val continuousBelts = java.util.concurrent.ConcurrentHashMap<TrackedSide, TrackedContinuousBelt>()
    private var nativeMechanism: TrackedNativeMechanism? = null
    private var worldRebuildSubscription: Subscription? = null
    /** Includes the caller-owned chassis: removing created bodies cannot retire
     * its listeners. Registration and retirement share the lifecycle lock. */
    private val resolvedContactSubscriptions = HashMap<PhysicsRigidBody, Subscription>()
    internal fun resolvedContactSubscriptionCount(): Int = synchronized(this) { resolvedContactSubscriptions.size }
    private var nativeWorldReserved = false
    /** Physics-thread diagnostic around the synchronous admission operation. */
    internal var nativeAdmissionObservation: ((after: Boolean) -> Unit)? = null
    /** One-shot basic-structure fault injection, consumed before native install. */
    internal var rejectNextNativePreparation = false

    private fun reserveNativeWorld() {
        if (!spec.sides.values.all { it.segmentedEnvelopeRuns }) return
        synchronized(NATIVE_WORLDS) {
            if (nativeWorldReserved) return
            val hulls = NATIVE_WORLDS.getOrPut(level) { java.util.Collections.newSetFromMap(java.util.IdentityHashMap()) }
            check(hulls.add(chassis)) { "This chassis already owns a tracked native mechanism" }
            nativeWorldReserved = true
        }
    }

    private fun releaseNativeWorld() {
        synchronized(NATIVE_WORLDS) {
            if (nativeWorldReserved) NATIVE_WORLDS[level]?.let { hulls ->
                hulls.remove(chassis)
                if (hulls.isEmpty()) NATIVE_WORLDS.remove(level)
            }
            nativeWorldReserved = false
        }
    }
    /** Wheels whose spring and damper live in the mount joint (envelope belts); the rest are explicit rows. */
    private val jointSprungWheels = java.util.concurrent.ConcurrentHashMap.newKeySet<Pair<TrackedSide, Int>>()
    private val fixedSuspensionJoints = HashMap<Pair<TrackedSide, Int>, New6Dof>()
    private val closedDriveJoints = HashMap<TrackedSide, New6Dof>()
    private val closedTensionerJoints = HashMap<TrackedSide, New6Dof>()
    private var lastSegmentationTick = -1L
    /** External run-end constraints, two per run. */
    @Volatile private var endJoints: List<New6Dof> = emptyList()
    private val endJointLock = Any()
    /** Suspension rows per side, keyed by wheel index. */
    @Volatile private var rows: Map<TrackedSide, Map<Int, SuspensionRowSpec>> = emptyMap()

    /** Telemetry of the last applied suspension step; not a pass criterion. */
    private val telemetry = ConcurrentLinkedQueue<SuspensionSample>()

    @Volatile private var lastError: String? = null

    val isCreated: Boolean get() = state.get() == State.ACTIVE
    /** True only when teardown finished; a failed create is not a clean close. */
    val isClosed: Boolean get() = state.get() == State.CLOSED
    /** True when assembly or teardown failed and may still own native objects. */
    val isFailed: Boolean get() = state.get() == State.FAILED
    fun lastError(): String? = lastError

    /** True only when a complete terrain mesh (possibly known-empty) is installed. */
    override fun terrainReady(): Boolean = terrainReady && state.get() == State.ACTIVE
    override fun terrainRampCount(): Int = terrainProxy.rampCount
    fun terrainTriangleCount(): Int = terrainProxy.triangleCount
    /** Physics-thread diagnostics: stable terrain tile identities, never a world query. */
    internal fun terrainBodyIds(): Set<Long> = terrainProxy.installedBodyIds
    fun terrainWallQuadCount(): Int = terrainProxy.wallQuadCount
    override fun terrainInstalledHash(): Long = terrainProxy.installedHash
    /** Immutable copy of the mesh installed in Bullet, or null while waiting. */
    override fun terrainDebugMesh(): TrackedTerrainDebugMesh? = terrainProxy.debugMesh
    /** Changes when that mesh is installed or removed. */
    override fun terrainDebugEpoch(): Long = terrainProxy.debugEpoch
    fun terrainMissingReason(): String? = terrainMissingReason

    /** Compact native/contact state for GameTest diagnostics; never a pass proof. */
    fun terrainDiagnostics(): String {
        val runs = runSides.entries.joinToString(";") { (body, side) ->
            "$side group=${body.collisionGroup} mask=${body.collideWithGroups} " +
                "ownerMask=${body.collideWithOwnerGroups} kinematic=${body.isKinematic} colliding=${body.isColliding}"
        }
        val window = requestedTerrainWindow
        return "ready=$terrainReady hash=${terrainProxy.installedHash} ramps=${terrainProxy.rampCount} " +
            "rampBucket=$installedRampBucket " +
            "triangles=${terrainProxy.triangleCount} installs=$terrainInstallCount holds=$terrainHoldCount " +
            "held=${terrainWait.size} revision=$terrainAppliedRevision " +
            "request=$terrainAppliedRequestId pending=${terrainRequestId.get()} " +
            "window=[${window?.minX},${window?.minY},${window?.minZ}..${window?.maxX},${window?.maxY},${window?.maxZ}] " +
            "installedWindow=$installedTerrainWindow building=${terrainBuildQueued.get()} " +
            "builds=$terrainBuildCount buildNanos=$terrainBuildNanos stale=$terrainStalePlanCount " +
            "physicsTick=${level.tickCount} coalescedRequests=${level.droppedFrameCount} " +
                "beltExtensionM=${belts.mapValues { it.value.publishedPinExtensionM }} " +
                "stepNanos=${level.latestFrame.stepNanos} stepMetrics=${level.latestFrame.metrics} " +
                "terrainCache={${level.terrainManager.getStats()}} " +
            "contactMotions=$contactMotions conceivedMotions=$conceivedMotions " +
            "support=$supportContacts " +
            "left=${sideWindows[TrackedSide.LEFT]} right=${sideWindows[TrackedSide.RIGHT]} " +
            "missing=$terrainMissingReason runs=[$runs]"
    }

    /**
     * Sample and queue a fresh local mesh. **Game thread only.**
     *
     * No Minecraft world read happens here any more. The sampling window is
     * turned into a detached region request that the terrain cache answers from
     * its own cached section snapshots, so a pass costs a few map lookups instead
     * of a thousand `getBlockState`/`toAabbs` calls. That is what removes the
     * per-tick stall which used to drop physics frames and silently weaken
     * traction.
     *
     * A rebuild still resets every Bullet contact manifold of the vehicle, so the
     * window is snapped to a coarse grid: an idling or slowly rolling hull keeps
     * exactly one mesh. [force] is used by tests after editing terrain.
     */
    /**
     * Keep this vehicle's sampling region alive in the terrain cache. **Game
     * thread only.**
     *
     * The tracked assembly is masked away from block terrain, so it never appears
     * in the activation query that decides which sections the cache builds. Without
     * this declaration the cache would hold no geometry for the vehicle and every
     * region request would answer "missing" forever. It is cheap: one box, one map
     * write, no world read. Call it every tick, independent of the rebuild budget.
     */
    override fun maintainTerrainRequest() {
        if (state.get() != State.ACTIVE) return
        val pose = publishedTerrainPose ?: return
        val window = samplingWindow(pose.center) ?: return
        requestedTerrainWindow = window
        level.terrainManager.requestRegion(terrainRegionRequestId, window)
        if (!terrainReady) return
        val installedCenter = installedTerrainCenter
        val installed = installedTerrainWindow
        if (installedCenter == null || installed == null ||
            !TrackedTerrainSampler.coversAssembly(installed, pose.center, terrainEnvelope)
        ) {
            // The vehicle drove off the installed mesh before its replacement
            // arrived. This is the only case that may hold the assembly.
            markTerrainInvalid()
            return
        }
        // A moved window or an edited block only asks for a new mesh. The old
        // mesh still covers the running gear and stays installed until the swap,
        // so the vehicle keeps its contacts and is never frozen for a rebuild.
        if (!TrackedTerrainSampler.sameWindow(installed, window) ||
            installedTerrainRevision != level.terrainManager.revisionTokenAt(window)
        ) {
            terrainRebuildRequested.set(true)
        }
    }

    /** Centre of the window currently requested; it moves only past [TrackedTerrainSampler.REBUILD_DISTANCE]. */
    @Volatile private var terrainWindowCenter: Vec3? = null

    /** Centre of the window the installed mesh was built for. */
    @Volatile private var installedTerrainCenter: Vec3? = null

    private fun windowCenterFor(center: Vec3): Vec3 {
        val current = terrainWindowCenter
        if (current != null && !TrackedTerrainSampler.wantsRebuild(current, center)) return current
        val next = TrackedTerrainSampler.snap(center)
        terrainWindowCenter = next
        return next
    }

    private fun samplingWindow(center: Vec3): AABB? = try {
        TrackedTerrainSampler.window(windowCenterFor(center), terrainEnvelope, terrainPolicy)
    } catch (error: IllegalArgumentException) {
        terrainMissingReason = error.message
        markTerrainInvalid()
        null
    }

    /**
     * A plan could not be installed (stale window, changed revision, rejected).
     * While an installed mesh still covers the vehicle this only asks for a new
     * build; removing the mesh here is what used to freeze the vehicle on every
     * race between the builder and a moving window.
     */
    private fun dropTerrainPlan() {
        val center = installedTerrainCenter
        val pose = publishedTerrainPose
        val installed = installedTerrainWindow
        if (terrainReady && center != null && pose != null && installed != null &&
            TrackedTerrainSampler.coversAssembly(installed, pose.center, terrainEnvelope)) {
            terrainRebuildRequested.set(true)
        } else {
            markTerrainInvalid()
        }
    }

    fun sampleAndApplyTerrain(world: Level, center: Vec3, force: Boolean = false) {
        if (state.get() != State.ACTIVE || !belongsTo(world)) return
        val now = level.tickCount
        val window = samplingWindow(center) ?: return
        level.terrainManager.requestRegion(terrainRegionRequestId, window)
        requestedTerrainWindow = window
        val previous = installedTerrainWindow
        val sameWindow = previous != null && TrackedTerrainSampler.sameWindow(previous, window)
        val gate = rampGateFor(window)
        // A ready vehicle inside the same snapped window needs nothing. A waiting
        // one must retry, but under a short backoff so a genuinely unloaded area
        // cannot spin the tick away. Turning far enough to change which face is
        // "front" must rebuild even when the window has not moved; that rebuild
        // does not hold the vehicle, the previous mesh stays until the swap.
        if (force) terrainRebuildRequested.set(true)
        if (terrainBuildQueued.get()) return
        if (!force && !terrainRebuildRequested.get() && sameWindow && terrainReady &&
            installedRampBucket == gate.headingBucket &&
            installedTerrainRevision == level.terrainManager.revisionTokenAt(window)) return
        if (!force && now < terrainRetryAtTick) return
        if (force) terrainRetryAtTick = Long.MIN_VALUE
        terrainSampledAtTick = now
        when (val result = level.terrainManager.snapshotRegion(window)) {
            is TerrainRegionSnapshotResult.Missing -> {
                // Keep the installed mesh while it still covers the assembly.
                // A not-yet-ready outer window must not freeze an airborne hull.
                terrainMissingReason = result.reason
                terrainRetryAtTick = now + RETRY_BACKOFF_TICKS
                dropTerrainPlan()
            }
            is TerrainRegionSnapshotResult.Ready -> {
                if (!terrainBuildQueued.compareAndSet(false, true)) return
                terrainRebuildRequested.set(false)
                val snapshot = result.snapshot
                val requestId = terrainRequestId.incrementAndGet()
                val buildGeneration = generation.get()
                val started = System.nanoTime()
                terrainBuildCount += 1
                terrainMissingReason = null
                TrackedTerrainAutoSampler.buildAsync(
                    level = level,
                    snapshot = snapshot,
                    terrain = terrainPolicy,
                    requestId = requestId,
                    runtimeGeneration = buildGeneration,
                    rampGate = gate,
                ) { built ->
                    terrainBuildNanos = System.nanoTime() - started
                    if (built is TrackedTerrainSampleResult.Ready) {
                        // Re-checked again on the physics thread; this is only the
                        // cheap early-out for a runtime that closed mid-build.
                        if (generation.get() == buildGeneration && state.get() == State.ACTIVE) {
                            submitTerrainPlan(built.plan)
                        } else {
                            terrainBuildQueued.set(false)
                        }
                    } else {
                        terrainMissingReason = (built as TrackedTerrainSampleResult.Missing).reason
                        terrainRetryAtTick = level.tickCount + RETRY_BACKOFF_TICKS
                        terrainBuildQueued.set(false)
                    }
                }
            }
        }
    }

    /**
     * Install an already-built plan. Safe from any thread; native work is queued
     * on the physics thread and coalesced.
     *
     * Two guards keep a slow build from winning a race it already lost:
     * a plan from an older runtime generation is dropped, and a plan older than
     * the one already installed is dropped. Without them a background builder
     * that finishes late can silently reinstall terrain the vehicle has already
     * driven off.
     */
    fun submitTerrainPlan(plan: TerrainMeshPlan) {
        if (state.get() != State.ACTIVE || plan.runtimeGeneration != generation.get() ||
            plan.requestId <= terrainAppliedRequestId) {
            terrainBuildQueued.set(false)
            return
        }
        pendingTerrainPlan.getAndUpdate { current ->
            if (current == null || current.isSupersededBy(plan)) plan else current
        }
        queueTerrainApplyIfNeeded()
    }

    private fun queueTerrainApplyIfNeeded() {
        if (!terrainApplyQueued.compareAndSet(false, true)) return
        try {
            level.submitTask("tracked terrain mesh ${spec.vehicleId}") {
                try {
                    while (true) {
                        val next = pendingTerrainPlan.getAndSet(null) ?: break
                        if (state.get() != State.ACTIVE) break
                        if (next.runtimeGeneration != generation.get()) continue
                        if (next.requestId <= terrainAppliedRequestId) continue
                        val window = next.region.let { AABB(it.minX, it.minY, it.minZ, it.maxX, it.maxY, it.maxZ) }
                        val revision = next.terrainRevision
                        // A moving vehicle can request its next window while a
                        // valid earlier one is building. Install that plan if it
                        // still contains the gear; revision checks remain exact.
                        fun coversCurrentAssembly(): Boolean = publishedTerrainPose?.let {
                            TrackedTerrainSampler.coversAssembly(window, it.center, terrainEnvelope)
                        } == true
                        if (!coversCurrentAssembly() || revision == null) {
                            terrainStalePlanCount += 1
                            terrainMissingReason = "stale terrain plan:${next.requestId}"
                            dropTerrainPlan()
                            continue
                        }
                        val installed = level.terrainManager.withRevisionToken(window, revision) {
                            val result = terrainProxy.install(
                                next, next.requestId, next.runtimeGeneration, revision,
                                beforeInstall = {
                                    coversCurrentAssembly() &&
                                        state.get() == State.ACTIVE &&
                                        generation.get() == next.runtimeGeneration &&
                                        terrainRequestId.get() == next.requestId
                                },
                            )
                            if (result != TerrainMeshInstallResult.REJECTED) {
                                terrainAppliedRequestId = next.requestId
                                terrainAppliedRevision = next.terrainRevisionHash
                                installedTerrainRevision = next.terrainRevision
                                installedTerrainWindow = window
                                installedTerrainCenter =
                                    TrackedTerrainSampler.centerOf(window, terrainEnvelope, terrainPolicy)
                                installedRampBucket = next.rampHeadingBucket
                                terrainReady = true
                                terrainMissingReason = null
                                if (terrainBodiesHeld.get()) releaseTerrainHold(restoreVelocity = true)
                                // A sleeping vehicle is not woken by its ground being replaced: wake the
                                // assembly when the mesh really changed, so it settles on the new surface.
                                if (result != TerrainMeshInstallResult.REUSED) wakeAssembly()
                            }
                            result
                        }
                        if (installed == null) {
                            terrainStalePlanCount += 1
                            terrainMissingReason = "terrain revision changed before install:${next.requestId}"
                            dropTerrainPlan()
                            continue
                        }
                        if (installed == TerrainMeshInstallResult.REJECTED) {
                            dropTerrainPlan()
                            continue
                        }
                        if (installed == TerrainMeshInstallResult.REPLACED) {
                            com.atsuishio.superbwarfare.Mod.LOGGER.debug(
                                "[tracked-terrain] {} installed #{} tris={} ramps={} walls={} region={}",
                                spec.vehicleId, next.requestId, next.triangleCount, next.rampCount,
                                next.wallQuadCount, next.region,
                            )
                            terrainInstallCount += 1
                        }
                    }
                } finally {
                    // Clearing the flag and re-reading the slot must not lose a
                    // plan: a submit that arrived between `getAndSet` and this
                    // line saw `true` and did not queue a task of its own.
                    terrainApplyQueued.set(false)
                    terrainBuildQueued.set(false)
                    if (pendingTerrainPlan.get() != null && state.get() == State.ACTIVE) {
                        queueTerrainApplyIfNeeded()
                    }
                }
            }.whenComplete { _, error ->
                if (error != null) {
                    terrainApplyQueued.set(false)
                    terrainBuildQueued.set(false)
                    terrainMissingReason = "mesh apply failed: ${error.message}"
                    markTerrainInvalid()
                }
            }
        } catch (error: Throwable) {
            terrainApplyQueued.set(false)
            terrainBuildQueued.set(false)
            terrainMissingReason = "mesh submit failed: ${error.message}"
            markTerrainInvalid()
        }
    }

    /** True while the local mesh is being built or replaced. */
    fun terrainWaiting(): Boolean = !terrainReady

    /** Last terrain-cache revision the installed mesh was built from. */
    fun terrainRevision(): Long = terrainAppliedRevision

    /** Request id of the installed mesh, for diagnostics only. */
    fun terrainInstalledRequestId(): Long = terrainAppliedRequestId

    /**
     * Longitudinal corridor for this window.
     *
     * Nose and tail rises inside the track width may become ramps. Side rises
     * stay walls. The origin is the snapped window centre, not the live chassis
     * position: a few centimetres of travel must not change the corridor and
     * force another mesh swap. Heading is quantized inside [RampGate].
     */
    private fun rampGateFor(window: AABB): RampGate {
        val pose = publishedTerrainPose
        // The window centre may be up to COVER_DISTANCE from the vehicle before
        // the next rebuild, so the corridor carries that slack too.
        val lateral = maxOf(terrainEnvelope.halfX, 1.0) + 0.75 + TrackedTerrainSampler.COVER_DISTANCE
        return RampGate.forVehicle(
            (window.minX + window.maxX) * 0.5,
            (window.minZ + window.maxZ) * 0.5,
            pose?.forwardX ?: 0.0,
            pose?.forwardZ ?: 1.0,
            lateral,
            previousBucket = installedRampBucket.takeIf { it != Int.MIN_VALUE },
        )
    }

    /** Conservative local sampling envelope; never a pass criterion. */
    fun terrainSamplingEnvelope(): TerrainEnvelope = terrainEnvelope

    /** Bodies currently factor-locked because the mesh is unavailable. */
    fun terrainHeldBodyCount(): Int = terrainWait.size

    private fun markTerrainInvalid() {
        terrainReady = false
        if (terrainBodiesHeld.get() || !terrainInvalidationQueued.compareAndSet(false, true)) return
        try {
            level.submitImmediateTask {
                try {
                    if (state.get() == State.ACTIVE && !terrainReady) {
                        terrainProxy.invalidate()
                        holdTerrainBodies()
                        terrainBodiesHeld.set(true)
                    }
                } finally {
                    terrainInvalidationQueued.set(false)
                }
            }
        } catch (_: Throwable) {
            // Level teardown already owns the bodies.
            terrainInvalidationQueued.set(false)
        }
    }

    private fun holdTerrainBodies() {
        level.assertPhysicsThread()
        nativeMechanism?.suspend()
        if (terrainWait.isEmpty) terrainHoldCount += 1
        // Never kinematic: a tracked assembly already has mounts and run-end
        // joints, and Bullet rejects a joint between two kinematic bodies.
        terrainWait.holdAll(terrainBodies)
    }

    /** Wake the hull, every wheel and every belt body. Physics thread. */
    private fun wakeAssembly() {
        if (!chassis.isActive) chassis.activate(true)
        for (bodies in wheelBodies.values) for (body in bodies) if (!body.isActive) body.activate(true)
        for (belt in belts.values) for (piece in belt.pieces) if (!piece.body.isActive) piece.body.activate(true)
        for (body in debugRunBodies.values) if (!body.isActive) body.activate(true)
    }

    /** Register a body as part of the assembly and hold it if terrain is missing. */
    private fun trackTerrainBody(body: PhysicsRigidBody) {
        terrainBodies += body
        if (!terrainReady) {
            terrainWait.hold(body)
            terrainBodiesHeld.set(true)
        }
    }

    private fun releaseTerrainHold(restoreVelocity: Boolean) {
        level.assertPhysicsThread()
        terrainWait.releaseAll(terrainBodies, restoreVelocity)
        terrainBodiesHeld.set(false)
    }

    /** Number of dynamic wheel bodies currently registered, zero before create. */
    val wheelCount: Int get() = wheelBodies.values.sumOf { it.size }
    val physicsTickCount: Long get() = level.tickCount
    /** Number of live run runtimes, zero before create. */
    val runCount: Int get() = runtimes.values.sumOf { it.size } + belts.values.sumOf { it.publishedBodyCount }
    /** Core run bodies are owned by each run runtime, outside the wheel-body ledger. */
    val physicalRunBodyCount: Int get() = runtimes.values.sumOf { runs -> runs.sumOf { it.linkCount } } +
        belts.values.sumOf { it.publishedBodyCount }
    /** Number of external end constraints, zero before create. */
    val endJointCount: Int get() = endJoints.size + belts.values.sumOf { it.publishedJointCount }

    /** Bottom pieces per side of the envelope belt; empty for the other topologies. */
    override fun beltBottomPieces(): Map<TrackedSide, Int> = belts.mapValues { it.value.publishedBottomPieces }

    /** Current suspension position snapshot, sampled on the physics thread. */
    fun suspensionTravelSnapshot(): Map<TrackedSide, List<Pair<Int, Double>>> {
        level.assertPhysicsThread()
        val bodies = wheelBodies
        return TrackedSide.entries.associateWith { side ->
            spec.side(side).wheels.mapIndexedNotNull { index, wheel ->
                val body = bodies[side]?.getOrNull(index) ?: return@mapIndexedNotNull null
                wheel.index to travelOf(wheel, body).toDouble()
            }
        }
    }

    /** Bounded physics-thread evidence, captured only on a failed basic gate. */
    internal fun nativeFailureDiagnostic(): String {
        level.assertPhysicsThread()
        return "terrain=${terrainDiagnostics()} suspension=${suspensionTravelSnapshot()} " +
            "path=${nativeMechanism?.pathState()} folds=${continuousBelts.mapValues { it.value.observeFolds() }}"
    }

    /** Rest-arc topology of the envelope bottom pieces, for deterministic diagnostics. */
    fun beltTopology(): Map<TrackedSide, String> = belts.mapValues { it.value.publishedTopology }

    /** Repartition event totals since belt construction. */
    fun beltRepartitionCounts(): Map<TrackedSide, String> = belts.mapValues { it.value.publishedRepartitionCounts }

    /** Last segmentation summary per side. */
    fun beltSegmentation(): Map<TrackedSide, String> = belts.mapValues { it.value.publishedSegmentation }

    /** Actual physical joint gap, including incline collider ends, metres. */
    override fun beltWorstPinGaps(): Map<TrackedSide, Double> = belts.mapValues { it.value.publishedWorstGapM } +
        splitDiagnostics.mapValues { it.value.constraintErrorM }
    fun beltLateralOffsets(): Map<TrackedSide, Double> = belts.mapValues { it.value.publishedLateralOffsetM } +
        splitDiagnostics.mapValues { it.value.lateralM }
    fun beltPinExtensions(): Map<TrackedSide, Double> = belts.mapValues { it.value.publishedPinExtensionM } +
        splitDiagnostics.mapValues { it.value.axialM }
    internal fun continuousJointGapsM(): Map<TrackedSide, List<Double>> {
        level.assertPhysicsThread()
        return continuousBelts.mapValues { it.value.jointGapsM() }
    }

    private data class SplitDiagnostic(val constraintErrorM: Double, val lateralM: Double, val axialM: Double)
    @Volatile private var splitDiagnostics: Map<TrackedSide, SplitDiagnostic> = emptyMap()

    /** Measure collider endpoints. Extension cannot be subtracted from a gap. */
    private fun captureSplitDiagnostics() {
        splitDiagnostics = continuousBelts.mapValues { (_, belt) ->
            SplitDiagnostic(belt.worstGapM(), belt.lateralM(chassis), belt.maxInclineLengthChangeM())
        }
    }

    private val traceLimit = Integer.getInteger("superbwarfare.physics.traceSteps", 0).coerceIn(0, 3600)
    private var tracedSubsteps = 0

    private fun traceSubstep() {
        if (tracedSubsteps >= traceLimit) return
        tracedSubsteps++
        com.atsuishio.superbwarfare.Mod.LOGGER.info(
            "[tracked-substep] vehicle={} stamp={} renderRevision={} terrainHash={} terrainRevision={} request={} " +
                "demand={} sideSpeeds={} support={} left={} right={} folds={}",
            spec.vehicleId, level.substepStamp, renderRevision, terrainProxy.installedHash,
            terrainProxy.installedRevision, terrainProxy.installedRequestId, lastDemand, beltSurfaceSpeeds(),
            supportContacts, sideWindows[TrackedSide.LEFT], sideWindows[TrackedSide.RIGHT],
            continuousBelts.mapValues { it.value.observeFolds() })
    }

    /**
     * Native objects this runtime still owns, counted from the rollback ledger.
     *
     * Published maps can be cleared before removal finishes; the ledger is the
     * source of truth for "is anything still in the world".
     */
    val residualJointCount: Int get() = ledger.jointCount
    val residualBodyCount: Int get() = ledger.bodyCount
    val residualRuntimeCount: Int get() = ledger.runtimeCount
    val hasResidual: Boolean get() = ledger.hasRemaining

    /**
     * Assemble every native object.
     *
     * Stages are chained rather than nested because each Core call enqueues work
     * for the next physics task cycle; blocking on the physics thread would
     * deadlock the level.
     */
    fun create(): CompletableFuture<Void> {
        val result: CompletableFuture<Void>
        synchronized(this) {
            when (state.get()) {
                State.ACTIVE -> return CompletableFuture.completedFuture(null)
                State.CREATING -> return createFuture.get()
                    ?: CompletableFuture.failedFuture(IllegalStateException("create is in progress"))
                State.CLOSING, State.CLOSED, State.FAILED -> return CompletableFuture.failedFuture(
                    IllegalStateException("TrackedVehicleRuntime '${spec.vehicleId}' is closed"),
                )
                State.NEW -> state.set(State.CREATING)
            }
            // Published inside the lock so a concurrent close always observes the
            // future it must wait for instead of a half-created runtime.
            result = CompletableFuture()
            createFuture.set(result)
            createGeneration.set(generation.get())
        }

        // Stage 1: wheel bodies and mount constraints, on the physics thread.
        //
        // Every stage is flattened to `CompletableFuture<Void>` before the next
        // one is chained. Leaving a `CompletableFuture<CompletableFuture<...>>`
        // unflattened makes the chain advance while the inner work is still
        // queued, and the next stage then sees a half-built runtime.
        val bodiesStage: CompletableFuture<Void> = level
            .submitTask("tracked vehicle bodies ${spec.vehicleId}") {
                level.assertPhysicsThread()
                ensureCreating()
                nativeAdmissionObservation?.invoke(false)
                try { reserveNativeWorld() } finally { nativeAdmissionObservation?.invoke(true) }
                // The chassis is caller-owned but must not fall while the first
                // local mesh is still being built. The previous raw AABB floor
                // existed immediately; a mesh needs one sampling cycle, and a
                // falling hull would meet it with a penetration impulse.
                trackTerrainBody(chassis)
                // Articulation remains joined to the hull during terrain waits.
                // Holding only the running gear lets the turret/barrel pull on
                // locked joints, then releases stored constraint error at once.
                host.allPhysicsBodies.values.filterIsInstance<PhysicsRigidBody>()
                    .filter { it.isDynamic && it !== chassis }.forEach(::trackTerrainBody)
                registerResolvedContact(chassis) { event -> noteTerrainSupport(SupportSource.CHASSIS, null, event) }
                val (origin, rotation) = chassisPose()
                val wheels = LinkedHashMap<TrackedSide, List<PhysicsRigidBody>>()
                val mounts = ArrayList<New6Dof>()
                for (side in TrackedSide.entries) {
                    val compiled = spec.side(side)
                    val created = ArrayList<PhysicsRigidBody>(compiled.wheels.size)
                    for (wheel in compiled.wheels) {
                        val body = createWheelBody(side, wheel, origin, rotation)
                        // Record before registration: a failing addBody must
                        // still leave the body reachable by rollback.
                        ledger.recordBody(body)
                        level.addBody(body)
                        created += body
                    }
                    wheels[side] = created
                    val byIndex = compiled.wheels.indices.associate { compiled.wheels[it].index to created[it] }
                    for (mount in compiled.mounts) {
                        val plan = mount.joint ?: continue
                        val wheelBody = byIndex.getValue(mount.wheelIndex)
                        val joint = TrackedJointFactory.create(plan, chassis, wheelBody) { created ->
                            ledger.recordJoint(created)
                        }
                        val springRow = mount.springRow
                        if (compiled.envelope != null && springRow != null) {
                            TrackedSuspensionSprings.configure(joint, springRow)
                            jointSprungWheels += side to mount.wheelIndex
                            if (compiled.envelope.bottomLayout == TrackBottomLayout.EQUAL_WHEEL_PLATES ||
                                compiled.envelope.closedChain != null || compiled.segmentedEnvelopeRuns)
                                fixedSuspensionJoints[side to mount.wheelIndex] = joint
                        }
                        if (compiled.envelope?.closedChain != null && !compiled.segmentedEnvelopeRuns) {
                            val wheel = compiled.wheels.single { it.index == mount.wheelIndex }
                            wheel.tensioner?.let { tensioner ->
                                TrackedTensionerSpring.configure(joint, tensioner,
                                    compiled.envelope.closedChain.idlerOffsetM * tensioner.axis.z)
                                closedTensionerJoints[side] = joint
                            }
                            if (wheel.receivesDrive) closedDriveJoints[side] = joint
                        }
                        level.addJoint(joint)
                        mounts += joint
                    }
                }
                wheelBodies = wheels
                mountJoints = mounts
                rows = TrackedSide.entries.associateWith { side ->
                    spec.side(side).mounts.mapNotNull { mount ->
                        mount.springRow?.let { mount.wheelIndex to it }
                    }.toMap()
                }
            }
            .thenApply<Void> { null }

        // Stage 2: one TrackRunRuntime per run, placed at the chassis world pose.
        val runsStage: CompletableFuture<Void> = bodiesStage
            .thenCompose {
                level.submitTask("tracked vehicle runs ${spec.vehicleId}") {
                    level.assertPhysicsThread()
                    ensureCreating()
                    if (failCreateAfterBodies) {
                        failCreateAfterBodies = false
                        error("injected failure after wheel bodies")
                    }
                    val (origin, rotation) = chassisPose()
                    val created = LinkedHashMap<TrackedSide, List<TrackRunRuntime>>()
                    val futures = ArrayList<CompletableFuture<Void>>()
                    val createdBelts = LinkedHashMap<TrackedSide, TrackedDynamicBelt>()
                    for (side in TrackedSide.entries) {
                        val compiled = spec.side(side)
                        val envelope = compiled.envelope
                        if (envelope != null && !compiled.segmentedEnvelopeRuns) {
                            // The envelope belt owns its bodies; no core TrackRun.
                            val sideWheels = wheelBodies[side] ?: error("no wheels for $side")
                            val byIndex = compiled.wheels.indices.associate { compiled.wheels[it].index to sideWheels[it] }
                            val belt = TrackedDynamicBelt(
                                compiled, envelope, RuntimeBeltWorld(side), chassis, byIndex,
                                "sbw_track_${spec.vehicleId}_${side.name.lowercase()}_belt",
                            )
                            createdBelts[side] = belt
                            belt.build(origin, rotation, chassis.getLinearVelocity(null), chassis.getAngularVelocity(null))
                            // Assign the belt's drive slot
                            // to every member wheel; PhysGear sends that slot's
                            // surface speed to all carriers. Road-wheel terrain
                            // contacts must not become passive locked brakes when
                            // the load transfers from a plate onto a wheel.
                            created[side] = emptyList()
                            continue
                        }
                        val specs = TrackedRunSpecs.compilePhysicalRuns(compiled, spec.vehicleId, spec.drivetrain.friction)
                        val list = ArrayList<TrackRunRuntime>(specs.size)
                        specs.forEach { local ->
                            val placed = place(local, origin, rotation)
                            val runtime = TrackRunRuntime(level, placed, host)
                            // Record before create(): a run that fails midway
                            // still has native links the ledger must close.
                            ledger.recordRuntime(runtime)
                            list += runtime
                            futures += runtime.create()
                        }
                        created[side] = list
                    }
                    runtimes = created
                    belts = createdBelts
                    if (failCreateAfterRuns) {
                        failCreateAfterRuns = false
                        error("injected failure after runs")
                    }
                    ensureCreating()
                    CompletableFuture.allOf(*futures.toTypedArray())
                }
            }
            .thenCompose { it }

        // Stage 3: external run ends, inside withLinkBodies.
        val endsStage: CompletableFuture<Void> = runsStage
            .thenCompose {
                if (failCreateAfterEnds) {
                    failCreateAfterEnds = false
                    return@thenCompose CompletableFuture.failedFuture<Void>(
                        IllegalStateException("injected failure before end joints"),
                    )
                }
                val futures = ArrayList<CompletableFuture<*>>()
                for (side in TrackedSide.entries) {
                    val compiled = spec.side(side)
                    if (compiled.envelope != null && !compiled.segmentedEnvelopeRuns) continue
                    val list = runtimes[side] ?: error("no runtimes for $side")
                    val wheels = wheelBodies[side] ?: error("no wheels for $side")
                    val byIndex = compiled.wheels.indices.associate { compiled.wheels[it].index to wheels[it] }
                    compiled.physicalRuns.forEachIndexed { index, run ->
                        val runtime = list[index]
                        futures += runtime.withLinkBodies { bodies ->
                            ensureCreating()
                            if (compiled.segmentedEnvelopeRuns) {
                                continuousBelts[side] = TrackedContinuousBelt(compiled, bodies, byIndex, chassis,
                                    nativeEndpoints = true, terrainCorners = terrainProxy::surfaceCorners)
                            }
                            for ((linkIndex, runBody) in bodies.withIndex()) {
                                debugRunBodies["${side.name}:$index:$linkIndex"] = runBody
                                if (run.inertiaScale != 1.0 && run.inertiaScale.isFinite() && run.inertiaScale > 0.0) {
                                    // Statics are unchanged; only rotational response is
                                    // slowed so a light unit under a heavy wheel does not
                                    // spin out of its pins inside one solver step.
                                    val inverse = runBody.getInverseInertiaLocal(null)
                                    runBody.setInverseInertiaLocal(inverse.mult((1.0 / run.inertiaScale).toFloat()))
                                }
                                trackTerrainBody(runBody)
                                registerRunBody(runBody, side)
                            }
                            for (external in run.externals) {
                                val plan = external.plan
                                val linkBody = bodies[external.link]
                                val bodyA = resolve(plan.bodyA, linkBody, byIndex, side)
                                val bodyB = resolve(plan.bodyB, linkBody, byIndex, side)
                                val joint = TrackedJointFactory.create(plan, bodyA, bodyB) { created ->
                                    ledger.recordJoint(created)
                                }
                                level.addJoint(joint)
                                if (external.tangentWheel != null)
                                    continuousBelts[side]?.attachTangentJoint(external.link, joint)
                                if (external.tangentCaptureWheel != null)
                                    continuousBelts[side]?.attachCaptureJoint(external.link, joint)
                                synchronized(endJointLock) { endJoints = endJoints + joint }
                            }
                        }
                    }
                }
                CompletableFuture.allOf(*futures.toTypedArray())
            }
            .thenCompose {
                level.submitTask("tracked native mechanism ${spec.vehicleId}") {
                    ensureCreating()
                    if (spec.sides.values.all { it.segmentedEnvelopeRuns }) {
                        val runs = TrackedSide.entries.associateWith { side ->
                            spec.side(side).physicalRuns.single().links.indices.map { link ->
                                debugRunBodies.getValue("${side.name}:0:$link")
                            }
                        }
                        val mechanismJoints = mountJoints + endJoints + level.world.jointList.filterIsInstance<New6Dof>()
                            .filter { it.bodyA in runs.values.flatten() && it.bodyB in runs.values.flatten() }
                        nativeMechanism = TrackedNativeMechanism(level.world, chassis, spec, wheelBodies, runs,
                            continuousBelts, mechanismJoints.distinct(), terrainProxy::surfaceCorners,
                            host.allPhysicsBodies.values.filterIsInstance<PhysicsRigidBody>()
                                .filter { it !== chassis && it.isDynamic && it !in runs.values.flatten() && it !in wheelBodies.values.flatten() })
                        worldRebuildSubscription = level.addWorldRebuildParticipant(object : cn.solarmoon.spark_core.physics.level.PhysicsLevel.WorldRebuildParticipant {
                            override fun beforeWorldDestroy() { nativeMechanism?.suspend() }
                            override fun afterWorldRebuild(world: cn.solarmoon.spark_core.physics.level.PhysicsWorld) {
                                nativeMechanism?.rebind(world)
                            }
                        })
                    }
                    null
                }
            }
            .thenApply<Void> { null }

        endsStage.whenComplete { _, error ->
            if (error == null) {
                val committed = synchronized(this) {
                    // Register the listener in the same lock as the ACTIVE
                    // transition. A close that wins the lock first cannot miss it.
                    if (state.get() != State.CREATING || generation.get() != createGeneration.get()) {
                        false
                    } else {
                        state.set(State.ACTIVE)
                        ACTIVE_RUNTIMES += this
                        if (spec.solverSubsteps > 1) level.solverSubsteps.request(this, spec.solverSubsteps)
                        if (spec.solverIterations > SolverIterationRequests.DEFAULT) level.solverIterations.request(this, spec.solverIterations)
                        lastError = null
                        registerContactListener()
                        registerSupportWindow()
                        true
                    }
                }
                if (committed) {
                    result.complete(null)
                } else {
                    result.completeExceptionally(
                        IllegalStateException("TrackedVehicleRuntime '${spec.vehicleId}' closed before assembly committed"),
                    )
                }
            } else {
                lastError = error.message ?: error::class.java.simpleName
                // Roll back before reporting failure: a create that "failed"
                // must not leave wheels, runs or joints in the world.
                rollbackOnce().whenComplete { _, cleanupError ->
                    if (cleanupError != null) error.addSuppressed(cleanupError)
                    synchronized(this) {
                        ACTIVE_RUNTIMES -= this
                        level.solverSubsteps.release(this)
                        level.solverIterations.release(this)
                        clearPublishedState()
                        state.set(State.FAILED)
                    }
                    result.completeExceptionally(error)
                }
            }
            createFuture.set(null)
        }
        return result
    }

    /**
     * Roll back every native object this runtime created.
     *
     * Idempotent and shared by the create-failure path and [closeAsync], so a
     * failed assembly is torn down exactly once and a close that races a create
     * does not repeat the work.
     */
    private fun ensureCreating() {
        if (state.get() != State.CREATING || generation.get() != createGeneration.get()) {
            error("TrackedVehicleRuntime '${spec.vehicleId}' closed before this create stage committed")
        }
    }

    private fun rollbackOnce(): CompletableFuture<Void> {
        synchronized(this) {
            rollbackFuture.get()?.let { existing ->
                if (!existing.isCompletedExceptionally) return existing
            }
            val closeTerrain = level.submitTask("tracked terrain mesh close ${spec.vehicleId}") {
                unregisterContactListener()
                worldRebuildSubscription?.dispose(); worldRebuildSubscription = null
                nativeMechanism?.close(); nativeMechanism = null
                releaseNativeWorld()
                continuousBelts.values.forEach { it.close() }
                level.terrainManager.releaseRegion(terrainRegionRequestId)
                terrainReady = false
                terrainWait.clear(dropMotion = true)
                terrainProxy.closeNow()
            }
            val future = closeTerrain.thenCompose { ledger.rollback() }
            rollbackFuture.set(future)
            return future
        }
    }

    private fun clearPublishedState() {
        pendingTerrainPlan.set(null)
        requestedTerrainWindow = null
        installedTerrainWindow = null
        installedTerrainCenter = null
        terrainWindowCenter = null
        installedTerrainRevision = null
        installedRampBucket = Int.MIN_VALUE
        publishedTerrainPose = null
        publishedRender = null
        lastRenderSeconds = null
        collisionDebug = null
        renderPhase.fill(0.0)
        renderTravel.fill(0.0)
        renderPhaseSeeded.fill(false)
        wheelBodies = emptyMap()
        mountJoints = emptyList()
        closedDriveJoints.clear()
        closedTensionerJoints.clear()
        runtimes = emptyMap()
        // The ledger owns and removes every belt body and joint; only drop the views.
        belts = emptyMap()
        continuousBelts.clear()
        nativeMechanism = null
        splitDiagnostics = emptyMap()
        jointSprungWheels.clear()
        fixedSuspensionJoints.clear()
        lastSegmentationTick = -1L
        synchronized(endJointLock) { endJoints = emptyList() }
        rows = emptyMap()
        runSides.clear()
        debugRunBodies.clear()
        beltSupported = false
        sideAccum.values.forEach { it.reset() }
        sideWindows = emptyMap()
        sideSupport.values.forEach { it.reset() }
        chassisSupportCount = 0
        chassisSupportImpulse = 0.0
        supportContacts = SupportContactWindow.EMPTY
        terrainWait.clear(dropMotion = false)
        terrainBodiesHeld.set(false)
        terrainBodies.clear()
    }

    /**
     * Move the whole assembly to a new chassis pose.
     *
     * Used by spawn placement, NBT reload and teleport. The chassis itself is
     * the caller's; this method only re-seats the running gear relative to it so
     * the mounts and run ends keep describing the same relative mechanism.
     *
     * Wheels and runs are teleported, not simulated there: a reset must not
     * leave the assembly half-solved at the old pose.
     */
    fun reset(): CompletableFuture<Void> {
        if (state.get() != State.ACTIVE) {
            return CompletableFuture.failedFuture(IllegalStateException("runtime is not active"))
        }
        if (level.isPhysicsThread()) {
            return try {
                resetNow()
                CompletableFuture.completedFuture(null)
            } catch (error: Throwable) {
                CompletableFuture.failedFuture(error)
            }
        }
        val future = CompletableFuture<Void>()
        level.submitTask("tracked vehicle reset ${spec.vehicleId}") {
            resetNow()
        }.whenComplete { _, error ->
            if (error == null) future.complete(null) else future.completeExceptionally(error)
        }
        return future
    }

    /**
     * Re-seat wheels and runs at the current hull pose. Physics thread only.
     *
     * The hull must already be at the destination. This does not submit another
     * task, so a caller that has just moved the hull cannot observe a mixed pose.
     */
    fun resetNow() {
        level.assertPhysicsThread()
        if (state.get() != State.ACTIVE) return
        renderRevision++
        nativeMechanism?.reset()
        val wheels = wheelBodies
        val currentRuntimes = runtimes
        val (origin, rotation) = chassisPose()
            // The hull's own motion must propagate into the running gear, not be
            // discarded: a teleport that keeps the hull moving but zeroes every
            // wheel and run would inject a step change in the constraints.
            val hullVelocity = chassis.getLinearVelocity(null)
            val hullAngular = chassis.getAngularVelocity(null)
            val rotationMatrix = rotation.toRotationMatrix()
            for (side in TrackedSide.entries) {
                val compiled = spec.side(side)
                val bodies = wheels[side] ?: continue
                compiled.wheels.forEachIndexed { index, wheel ->
                    val body = bodies[index]
                    val seat = seatCenter(compiled, wheel)
                    val local = Vector3f(seat.x.toFloat(), seat.y.toFloat(), seat.z.toFloat())
                    val worldOffset = rotationMatrix.mult(local, Vector3f())
                    body.clearForces()
                    body.setPhysicsLocation(origin.add(worldOffset))
                    body.setPhysicsRotation(rotation)
                    body.setLinearVelocity(hullVelocity.add(hullAngular.cross(worldOffset, Vector3f())))
                    body.setAngularVelocity(hullAngular)
                    body.activate(true)
                    wheel.tensioner?.let { tensioner ->
                        closedTensionerJoints[side]?.let { joint ->
                            TrackedTensionerSpring.configure(joint, tensioner,
                                compiled.envelope!!.closedChain!!.idlerOffsetM * tensioner.axis.z)
                        }
                    }
                }
                // The envelope belt is rebuilt at rest around the re-seated wheels:
                // one bottom piece again, every joint at zero error.
                belts[side]?.rebuild(origin, rotation, hullVelocity, hullAngular)
                // Runs are re-seated through the Core runtime so its snapshot and
                // pose epoch stay authoritative rather than being written behind
                // its back.
                currentRuntimes[side]?.forEachIndexed { index, runtime ->
                    val run = compiled.physicalRuns[index]
                    runtime.resetNow(
                        run.links.map { link ->
                            val offset = Vector3f(link.center.x.toFloat(), link.center.y.toFloat(), link.center.z.toFloat())
                            val worldOffset = rotationMatrix.mult(offset, Vector3f())
                            val world = origin.add(worldOffset)
                            val combined = Quaternion(rotation).mult(
                                Quaternion(link.rotation.x, link.rotation.y, link.rotation.z, link.rotation.w),
                            )
                            combined.normalizeLocal()
                            cn.solarmoon.spark_core.physics.track.TrackRunLinkFrame(
                                position = Vec3(world.x.toDouble(), world.y.toDouble(), world.z.toDouble()),
                                rotationX = combined.x,
                                rotationY = combined.y,
                                rotationZ = combined.z,
                                rotationW = combined.w,
                                linearVelocity = Vec3(
                                    hullVelocity.x.toDouble() + hullAngular.y * worldOffset.z - hullAngular.z * worldOffset.y,
                                    hullVelocity.y.toDouble() + hullAngular.z * worldOffset.x - hullAngular.x * worldOffset.z,
                                    hullVelocity.z.toDouble() + hullAngular.x * worldOffset.y - hullAngular.y * worldOffset.x,
                                ),
                                angularVelocity = Vec3(
                                    hullAngular.x.toDouble(),
                                    hullAngular.y.toDouble(),
                                    hullAngular.z.toDouble(),
                                ),
                                active = true,
                                colliding = false,
                            )
                        },
                    )
                }
            }
            if (terrainReady) nativeMechanism?.prepare(level.stepSeconds, 0.0 to 0.0)
            continuousBelts.values.forEach { it.update() }
            // The reset future must not report success until every run has
            // actually been re-seated; otherwise a caller that immediately reads
            // the assembly can observe half-reset runs.
            appliedDriveN = 0f
    }

    /**
     * Apply every mount force for one substep: suspension rows, tensioner
     * preload/damping, and nothing for a fixed mount.
     *
     * Must be called on the physics thread before the solver runs. Two details
     * matter for correctness:
     *
     * - the compression rate is the **relative** rate at the mount, so the
     *   chassis's own rotation about its centre is included. Using the hull's
     *   centre velocity alone would read a pitching vehicle as compressing every
     *   station at once.
     * - a tensioned idler is a real mechanism. The compiled preload and damping
     *   are applied along the authored travel axis; a fixed sprocket or roller
     *   gets no invented spring.
     */
    fun applySuspension() {
        if (nativeMechanism != null) return
        if (state.get() != State.ACTIVE) return
        level.assertPhysicsThread()
        val wheels = wheelBodies
        val currentRows = rows
        for (side in TrackedSide.entries) {
            val compiled = spec.side(side)
            val bodies = wheels[side] ?: continue
            val sideRows = currentRows[side] ?: continue
            compiled.wheels.forEachIndexed { index, wheel ->
                val body = bodies[index]
                val mount = compiled.mounts.firstOrNull { it.wheelIndex == wheel.index } ?: return@forEachIndexed
                if (mount.kind != WheelMountKind.PRISMATIC) return@forEachIndexed
                val axis = rowAxis(wheel)
                val sample = TrackedSuspensionSprings.sample(chassis, body, mount.joint!!.frameInA)
                val relative = sample.velocityMps

                val row = sideRows[wheel.index]
                if (row != null) {
                    val travel = sample.travelM
                    val force = PhysicsSuspensionRow.force(row, SuspensionRowState(travel, relative))
                    // A joint-sprung wheel already carries its spring and mean damper in the
                    // mount joint; only the rest of the row is applied from here.
                    val fixedJoint = fixedSuspensionJoints[side to wheel.index]
                    val applied = if (fixedJoint != null) {
                        TrackedSuspensionSprings.update(fixedJoint, row, travel, relative)
                        0f
                    } else if ((side to wheel.index) in jointSprungWheels) {
                        TrackedSuspensionSprings.residual(row, travel, relative)
                    } else {
                        force
                    }
                    applyMountForce(chassis, body, axis, applied, body.getPhysicsLocation(null))
                    recordTelemetry(wheel.index, travel, force)
                } else {
                    if (compiled.envelope?.closedChain != null) return@forEachIndexed // recoil spring is solved in the mount joint
                    // Tensioned idler. applyMountForce pushes the wheel along
                    // -axis for a positive force, exactly as a compressed spring
                    // row does, so the authored axis points into the belt loop and
                    // the preload pushes the idler outward. Damping must add to the
                    // force when the wheel moves along +axis, like a row's
                    // compression damping; subtracting it fed motion instead.
                    val preload = mount.preloadN?.toFloat() ?: return@forEachIndexed
                    val damping = mount.dampingNsPerM?.toFloat() ?: 0f
                    val force = preload + damping * relative
                    if (force.isFinite()) {
                        applyMountForce(chassis, body, axis, force, body.getPhysicsLocation(null))
                        recordTelemetry(wheel.index, sample.travelM, force)
                    }
                }
            }
        }
    }

    /** Drain the telemetry recorded since the last call. */
    fun drainTelemetry(): List<SuspensionSample> {
        val out = ArrayList<SuspensionSample>()
        while (true) out += telemetry.poll() ?: break
        return out
    }

    /**
     * Remove every native object this runtime created, in reverse order.
     *
     * External joints first (they reference both a run and a wheel), then the
     * run runtimes, then the mount constraints, then the wheel bodies. The
     * chassis belongs to the caller and is never touched.
     *
     * The teardown is the same [ledger] rollback the create-failure path uses,
     * so a close racing a create cannot remove half of an assembly twice. A
     * create that is still queued is cancelled by the state transition; once it
     * fails it rolls itself back. The returned future completes only after the
     * last native object is actually gone.
     */
    fun closeAsync(): CompletableFuture<Void> {
        synchronized(this) {
            closeFuture.get()?.let { if (!it.isDone) return it }
            val result = CompletableFuture<Void>()
            closeFuture.set(result)
            generation.incrementAndGet()
            level.terrainManager.releaseRegion(terrainRegionRequestId)
            when (state.get()) {
                State.CLOSED -> {
                    unregisterContactListener()
                    result.complete(null)
                    return result
                }
                State.NEW -> {
                    state.set(State.CLOSED)
                    unregisterContactListener()
                    result.complete(null)
                    return result
                }
                State.ACTIVE -> {
                    ACTIVE_RUNTIMES -= this
                    level.solverSubsteps.release(this)
                    level.solverIterations.release(this)
                    state.set(State.CLOSING)
                    // Published views are dropped *after* teardown decided what
                    // to remove; clearing them early would hide objects from the
                    // ledger and let a failed removal look like success.
                }
                State.CREATING -> {
                    ACTIVE_RUNTIMES -= this
                    level.solverSubsteps.release(this)
                    level.solverIterations.release(this)
                    // The create chain keeps running, but it cannot commit
                    // against a closing state and will roll itself back. Wait
                    // for that before tearing the ledger down a second time.
                    state.set(State.CLOSING)
                }
                State.CLOSING, State.FAILED -> {
                    // A failed close or a partially failed create may still own
                    // native objects; a retry must be able to remove them.
                    state.set(State.CLOSING)
                }
            }
            unregisterContactListener()

            val pendingCreate = createFuture.get()
            val settled = if (pendingCreate != null) {
                // Mirror the create's own exception so a waiter observes the
                // original failure rather than an unrelated cancellation.
                pendingCreate.handle { _, _ -> null }
            } else {
                CompletableFuture.completedFuture(null)
            }

            val teardown = settled.thenCompose { rollbackOnce() }
            teardown.whenComplete { _, error ->
                synchronized(this) {
                    clearPublishedState()
                    if (error == null) {
                        state.set(State.CLOSED)
                        lastError = null
                        result.complete(null)
                    } else {
                        state.set(State.FAILED)
                        lastError = error.message ?: error::class.java.simpleName
                        result.completeExceptionally(error)
                    }
                }
            }
            return result
        }
    }

    override fun close() {
        closeAsync()
    }

    /**
     * Remove this assembly on the physics thread without queueing another task.
     *
     * Level shutdown calls this from a shutdown participant. [closeAsync] cannot
     * be used there: admission is already closed, so a submitted removal is
     * rejected and must not be reported as a finished close.
     */
    fun closeNow() {
        level.assertPhysicsThread()
        level.terrainManager.releaseRegion(terrainRegionRequestId)
        synchronized(this) {
            generation.incrementAndGet()
            if (state.get() == State.CLOSED && !ledger.hasRemaining) {
                unregisterContactListener()
                closeFuture.get()?.let { if (!it.isDone) it.complete(null) }
                return
            }
            ACTIVE_RUNTIMES -= this
            level.solverSubsteps.release(this)
            level.solverIterations.release(this)
            state.set(State.CLOSING)
            unregisterContactListener()
        }
        try {
            worldRebuildSubscription?.dispose(); worldRebuildSubscription = null
            nativeMechanism?.close(); nativeMechanism = null
            releaseNativeWorld()
            continuousBelts.values.forEach { it.close() }
            terrainReady = false
            terrainWait.clear(dropMotion = true)
            terrainProxy.closeNow()
            ledger.rollbackNow()
            synchronized(this) {
                clearPublishedState()
                state.set(State.CLOSED)
                lastError = null
                val existing = closeFuture.get()
                if (existing == null) closeFuture.set(CompletableFuture.completedFuture(null))
                else if (!existing.isDone) existing.complete(null)
            }
        } catch (error: Throwable) {
            synchronized(this) {
                state.set(State.FAILED)
                lastError = error.message ?: error::class.java.simpleName
                closeFuture.get()?.let { if (!it.isDone) it.completeExceptionally(error) }
            }
            throw error
        }
    }

    // ---------------------------------------------------------------- helpers

    private fun chassisPose(): Pair<Vector3f, Quaternion> =
        chassis.getPhysicsLocation(null).clone() to chassis.getPhysicsRotation(null).clone()

    private fun createWheelBody(
        side: TrackedSide,
        wheel: CompiledWheel,
        origin: Vector3f,
        rotation: Quaternion,
    ): PhysicsRigidBody {
        val compiled = spec.side(side)
        // A guide wheel the envelope belt wraps carries its wrap chords.
        val shape = TrackedDynamicBelt.wheelShape(compiled, wheel)
        val seat = seatCenter(compiled, wheel)
        val local = Vector3f(seat.x.toFloat(), seat.y.toFloat(), seat.z.toFloat())
        val world = origin.add(rotation.toRotationMatrix().mult(local, Vector3f()))
        return PhysicsRigidBody(shape, wheel.massKg.toFloat()).apply {
            name = "sbw_track_${spec.vehicleId}_${side.name.lowercase()}_wheel_${wheel.index}"
            owner = host
            val hasFixedBottom = compiled.envelope?.bottomLayout == TrackBottomLayout.EQUAL_WHEEL_PLATES &&
                !compiled.segmentedEnvelopeRuns
            // Fixed-layout road wheels load the plates, never terrain directly.
            // Guides still carry their terrain-facing wrap chords. Adaptive
            // layouts retain the previous wheel/terrain and owner masks.
            val supportOrdinal = compiled.wheels.filter { it.role == TrackWheelRole.SUPPORT }
                .indexOfFirst { it.index == wheel.index }
            (if (compiled.segmentedEnvelopeRuns) TrackedEnvelopeCollision.continuousWheel(wheel.role)
                else if (compiled.envelope?.closedChain != null) TrackedEnvelopeCollision.closedWheel()
                else TrackedEnvelopeCollision.wheel(hasFixedBottom, side, wheel.role, supportOrdinal)).applyTo(this)
            friction = if (compiled.segmentedEnvelopeRuns) {
                TrackedEnvelopeCollision.CONTINUOUS_WHEEL_FRICTION
            } else if (compiled.envelope?.closedChain != null) {
                TrackedClosedBeltDrive.wheelFriction(wheel.role, spec.drivetrain.friction)
            } else spec.drivetrain.friction.toFloat()
            restitution = 0f
            setDamping(.05f, .1f)
            // A zero threshold treats any numerical noise as motion, so the
            // wheel can never sleep and the suspension keeps the hull twitching.
            // 0.02 is below the chassis threshold and still lets a real shove
            // wake the wheel.
            setSleepingThresholds(0.02f, 0.02f)
            // Explicit gravity, not a protected zero: the runtime is the only
            // owner of this body's gravity and it must match the hull's.
            setProtectGravity(true)
            setGravity(gravity)
            isContactResponse = true
            // The cylinder's own inertia; wrap chords are massless belt surface.
            if (compiled.envelope != null) setInverseInertiaLocal(TrackedDynamicBelt.wheelInverseInertia(wheel))
            setPhysicsLocation(world)
            setPhysicsRotation(rotation)
        }.also {
            trackTerrainBody(it)
            registerResolvedContact(it) { event -> noteTerrainSupport(SupportSource.WHEEL, side, event) }
        }
    }

    /**
     * Where a wheel is seated at creation and reset: the envelope belt's fitted
     * centre (road wheels at their static sag) when the side has one, otherwise
     * the bind pose. Mount frames stay at the bind pose; a sprung wheel simply
     * starts part-way up its free travel, already carrying its share.
     */
    private fun seatCenter(compiled: CompiledTrackSide, wheel: CompiledWheel): Vec3 =
        compiled.envelope?.wheelCenters?.get(wheel.index) ?: wheel.assemblyCenter

    /** Physics-thread [BeltWorld] for one side: level, rollback ledger, terrain hold and contact drive. */
    private inner class RuntimeBeltWorld(private val side: TrackedSide) : BeltWorld {
        override fun configure(body: PhysicsRigidBody) {
            // Record first so a failure in configuration still leaves an owner.
            ledger.recordBody(body)
            body.owner = host
            body.collisionGroup = CollisionGroups.TRACK_LINK
            val hasFixedBottom = spec.side(side).envelope?.bottomLayout == TrackBottomLayout.EQUAL_WHEEL_PLATES
            // Only fixed-layout support wheels opt into same-owner span contact.
            // Neither guides, sibling links nor the hull opt into it.
            (if (spec.side(side).envelope?.closedChain != null && !spec.side(side).segmentedEnvelopeRuns) TrackedEnvelopeCollision.closedLink()
                else TrackedEnvelopeCollision.span(hasFixedBottom)).applyTo(body)
            body.friction = spec.drivetrain.friction.toFloat()
            body.setSleepingThresholds(.05f, .05f)
            body.setProtectGravity(true)
            body.setGravity(gravity)
            body.isContactResponse = true
        }

        override fun addBody(body: PhysicsRigidBody) {
            level.addBody(body)
            trackTerrainBody(body)
            registerRunBody(body, side)
        }

        override fun removeBody(body: PhysicsRigidBody) {
            runSides.remove(body)
            synchronized(this@TrackedVehicleRuntime) { resolvedContactSubscriptions.remove(body)?.dispose() }
            terrainBodies -= body
            terrainWait.release(body)
            level.removeBody(body)
            ledger.releaseBody(body)
        }

        override fun recordJoint(joint: New6Dof) = ledger.recordJoint(joint)

        override fun addJoint(joint: New6Dof) {
            level.addJoint(joint)
        }

        override fun removeJoint(joint: New6Dof) {
            level.removeJoint(joint)
            ledger.releaseJoint(joint)
        }

        override fun terrainRay(from: Vector3f, to: Vector3f): Float? {
            return level.world.rayTest(from, to).filter { terrainProxy.ownsBody(it.collisionObject) }.minOfOrNull { it.hitFraction }
        }
    }

    /**
     * Split and merge the envelope belts once per game frame, before its first
     * substep. Topology never changes inside a Bullet update.
     */
    private fun scheduleSegmentation() {
        if (belts.values.none { !it.hasFixedBottom && !it.hasClosedLoop }) return
        level.submitDeduplicatedTask("tracked belt segmentation ${spec.vehicleId}@${System.identityHashCode(this)}", PPhase.FRAME_PRE) {
            if (state.get() != State.ACTIVE || belts.isEmpty()) return@submitDeduplicatedTask
            val now = level.tickCount
            val elapsed = if (lastSegmentationTick < 0) 0L else now - lastSegmentationTick
            lastSegmentationTick = now
            if (!terrainReady) return@submitDeduplicatedTask
            val dt = elapsed.toDouble() / PhysicsLevel.TPS
            for (belt in belts.values) if (!belt.hasFixedBottom && !belt.hasClosedLoop) belt.updateSegmentation(dt)
        }
    }

    /**
     * Run gravity used by the running gear, as a native vector.
     *
     * The production caller passes the same value its hull integration uses.
     * [TrackedRunSpec.explicitGravity] is set from it so a run never silently
     * inherits the world gravity while its wheels are protected.
     */
    private fun runGravity(): Vec3 = Vec3(gravity.x.toDouble(), gravity.y.toDouble(), gravity.z.toDouble())

    /** Transform one chassis-local run spec into world space. */
    /** Mark [runBody] as a belt body of [side] and listen for its terrain support. */
    private fun registerRunBody(runBody: PhysicsRigidBody, side: TrackedSide) {
        if (runSides.putIfAbsent(runBody, side) != null) return
        registerResolvedContact(runBody) { event ->
            val other = event.other
            val terrain = other.collisionGroup and TrackedTerrainCollision.TERRAIN_MESH != 0
            if (!terrain) return@registerResolvedContact
            val snapshot = event.snapshot
            val impulse = snapshot.normalImpulse
            val accum = sideAccum.getValue(side)
            if (spec.side(side).envelope?.closedChain != null) {
                val forward = TrackedVehicleFrame.worldForward(chassis.getPhysicsRotation(null).toRotationMatrix())
                val v = runBody.getLinearVelocity(null)
                // Passive contacts still contribute observations. No target or
                // invented conveyor slip is written on a material shoe.
                accum.command(v.dot(forward).toDouble(), 0.0)
            }
            val forward = TrackedVehicleFrame.worldForward(chassis.getPhysicsRotation(null).toRotationMatrix())
            val tangent = accum.resolved(impulse.toDouble(), snapshot.normal, snapshot.impulse,
                Vec3(forward.x.toDouble(), forward.y.toDouble(), forward.z.toDouble()), snapshot.substepStamp)
            if (tangent != null) {
                // Wheel support is already reported by createWheelBody. Drive
                // slot membership must not reclassify or double-count that load.
                if (!TrackedEnvelopeCollision.isSupportWheelGroup(runBody.collisionGroup) &&
                    runBody.collisionGroup and CollisionGroups.WHEEL == 0) {
                    noteRunSupport(side, impulse.toDouble(), tangent)
                }
            }
        }
    }

    private fun registerResolvedContact(body: PhysicsRigidBody,
        listener: (cn.solarmoon.spark_core.physics.body.PhysicsBodyEvent.ResolvedContact) -> Unit) {
        synchronized(this) {
            if (state.get() != State.CREATING && state.get() != State.ACTIVE) return
            if (resolvedContactSubscriptions.containsKey(body)) return
            resolvedContactSubscriptions[body] = body.onResolvedContact { event ->
                // CopyOnWrite listener dispatch may already hold an old snapshot
                // when close/quarantine retires it. Do not enter a stale window.
                // Active owners still enforce the exact native substep stamp.
                if (state.get() == State.ACTIVE) listener(event)
            }
        }
    }

    private fun place(local: TrackRunSpec, origin: Vector3f, rotation: Quaternion): TrackRunSpec {
        val links = local.links.map { link ->
            val offset = Vector3f(
                link.position.x.toFloat(),
                link.position.y.toFloat(),
                link.position.z.toFloat(),
            )
            val world = origin.add(rotation.toRotationMatrix().mult(offset, Vector3f()))
            val combined = Quaternion(rotation).mult(
                Quaternion(link.rotationX, link.rotationY, link.rotationZ, link.rotationW),
            )
            combined.normalizeLocal()
            TrackRunLinkSpec(
                massKg = link.massKg,
                shape = link.shape,
                position = Vec3(world.x.toDouble(), world.y.toDouble(), world.z.toDouble()),
                rotationX = combined.x,
                rotationY = combined.y,
                rotationZ = combined.z,
                rotationW = combined.w,
            )
        }
        return TrackRunSpec(
            name = local.name,
            links = links,
            joints = local.joints,
            collisionGroup = local.collisionGroup,
            collideWithGroups = local.collideWithGroups,
            collideWithOwnerGroups = local.collideWithOwnerGroups,
            linearDamping = local.linearDamping,
            angularDamping = local.angularDamping,
            friction = local.friction,
            restitution = local.restitution,
            continuousCollision = local.continuousCollision,
            // Preserve whatever the adapter declared, but the production path
            // always supplies the runtime's gravity so wheels and runs agree.
            explicitGravity = local.explicitGravity ?: runGravity(),
            maxLinkForceN = local.maxLinkForceN,
            maxLinkTorqueImpulseNms = local.maxLinkTorqueImpulseNms,
        )
    }

    private fun resolve(
        ref: CompiledBodyRef,
        runBody: PhysicsRigidBody,
        wheels: Map<Int, PhysicsRigidBody>,
        side: TrackedSide,
    ): PhysicsRigidBody = when (ref.kind) {
        CompiledBodyKind.WHEEL -> wheels.getValue(ref.ordinal)
        CompiledBodyKind.RUN -> runBody
        CompiledBodyKind.CHASSIS -> chassis
    }

    /**
     * Signed compression travel of one station, metres.
     *
     * Measured in the mount constraint's own frame so the value means the same
     * thing as the B2 fixtures' `travelOf`: positive toward the chassis.
     */
    private fun travelOf(wheel: CompiledWheel, body: PhysicsRigidBody): Float {
        val plan = spec.side(wheel.side).mount(wheel.index).joint ?: return 0f
        val chassisInverse = chassis.getPhysicsRotation(null).inverse().toRotationMatrix()
        val relative = body.getPhysicsLocation(null).subtract(chassis.getPhysicsLocation(null))
        val inChassisFrame = chassisInverse.mult(relative, Vector3f())
        val anchor = Vector3f(
            plan.frameInA.origin.x.toFloat(),
            plan.frameInA.origin.y.toFloat(),
            plan.frameInA.origin.z.toFloat(),
        )
        val fromAnchor = inChassisFrame.subtract(anchor)
        val frameInverse = Quaternion(
            plan.frameInA.rotation.x,
            plan.frameInA.rotation.y,
            plan.frameInA.rotation.z,
            plan.frameInA.rotation.w,
        ).normalizeLocal().inverse().toRotationMatrix()
        return frameInverse.mult(fromAnchor, Vector3f()).y
    }

    /** The row's axis in world space, from the mount's own frame. */
    private fun rowAxis(wheel: CompiledWheel): Vector3f {
        val plan = spec.side(wheel.side).mount(wheel.index).joint
            ?: return chassis.getPhysicsRotation(null).toRotationMatrix().mult(Vector3f(0f, 1f, 0f), Vector3f())
        val local = Quaternion(
            plan.frameInA.rotation.x,
            plan.frameInA.rotation.y,
            plan.frameInA.rotation.z,
            plan.frameInA.rotation.w,
        ).normalizeLocal().toRotationMatrix().mult(Vector3f(0f, 1f, 0f), Vector3f())
        return chassis.getPhysicsRotation(null).toRotationMatrix().mult(local, Vector3f()).normalize()
    }

    private fun recordTelemetry(wheelIndex: Int, travel: Float, force: Float) {
        // Bounded: telemetry must never become an unbounded leak on a long-lived
        // vehicle. A caller that wants every sample drains it each step.
        if (telemetry.size > 4096) return
        telemetry += SuspensionSample(wheelIndex, travel, force, level.tickCount)
    }

    /** One suspension reading, for diagnostics and tests. */
    data class SuspensionSample(
        val wheelIndex: Int,
        val travelM: Float,
        val forceN: Float,
        val tick: Long,
    )

    // ------------------------------------------------------- visible gear snapshot

    private val renderPhase = doubleArrayOf(0.0, 0.0)
    private var renderRevision = 0L
    private val renderTravel = doubleArrayOf(0.0, 0.0)
    private val renderPhaseSeeded = booleanArrayOf(false, false)
    @Volatile private var publishedRender: TrackedRenderState? = null
    private var lastRenderSeconds: Double? = null
    /** Physics-thread GameTest observation; does not alter collision or body activation. */
    internal var captureCollisionForDiagnostics: Boolean = false

    fun latestRenderState(): TrackedRenderState? = publishedRender

    internal fun physicalRunBodyIds(): Map<String, Long> {
        level.assertPhysicsThread()
        return debugRunBodies.mapValues { it.value.nativeId() }
    }

    /**
     * Copy the wheel centres and belt phase for the renderer.
     *
     * Physics thread only. The result contains no native handle. Visible plate
     * count is fixed from the first solvable envelope; later suspension changes
     * only the path, not the plate count.
     */
    fun captureRenderState(frame: Long, update: Long = frame, simulationSeconds: Double = frame / 60.0): TrackedRenderState? {
        level.assertPhysicsThread()
        if (state.get() != State.ACTIVE) return publishedRender
        // Body post callbacks are ordered by registration. The hull's publisher
        // can run before our post callback, so refresh collider lengths here as
        // well to keep the complete snapshot at the same solved substep.
        continuousBelts.values.forEach { it.update(solveFoldSupport = false) }
        val measured = beltSurfaceSpeeds()
        // Publication may run less often than solver callbacks. Keep the belt
        // phase in simulation seconds instead of dropping skipped substeps.
        val dt = lastRenderSeconds?.let { (simulationSeconds - it).coerceAtLeast(0.0) }
            ?: minOf(simulationSeconds.coerceAtLeast(0.0), 1.0 / PhysicsLevel.TPS)
        val left = captureSide(TrackedSide.LEFT, measured.first, dt) ?: return publishedRender
        val right = captureSide(TrackedSide.RIGHT, measured.second, dt) ?: return publishedRender
        val snapshot = TrackedRenderState(
            frame = frame,
            update = update,
            simulationSeconds = simulationSeconds,
            revision = renderRevision,
            originX = spec.chassisOriginX,
            originY = spec.chassisOriginY,
            originZ = spec.chassisOriginZ,
            renderScale = spec.renderScale,
            left = left,
            right = right,
            collision = if (captureCollisionForDiagnostics || TrackedTerrainDebugService.watchingAnyone())
                publishCollisionDebug(update, mapOf(TrackedSide.LEFT to left.segments, TrackedSide.RIGHT to right.segments)) else null,
        )
        publishedRender = snapshot
        lastRenderSeconds = simulationSeconds
        return snapshot
    }

    private fun captureSide(
        side: TrackedSide,
        measuredSpeed: Double,
        dt: Double,
    ): TrackedSideRenderState? {
        val compiled = spec.side(side)
        val bodies = wheelBodies[side] ?: return null
        if (bodies.size != compiled.wheels.size) return null
        val inverse = chassis.getPhysicsRotation(null).inverse().toRotationMatrix()
        val origin = chassis.getPhysicsLocation(null)
        val byIndex = HashMap<Int, Pair<CompiledWheel, PhysicsRigidBody>>(compiled.wheels.size)
        compiled.wheels.forEachIndexed { index, wheel ->
            byIndex[wheel.index] = wheel to bodies[index]
        }
        val template = spec.renders[side]
        val count = template?.visibleCount ?: 0
        val rest = template?.restPitchM ?: 0.0
        val ordinal = if (side == TrackedSide.LEFT) 0 else 1
        // Measured run velocity, never the commanded target. A target keeps the
        // visible belt and wheels turning while the hull is stuck, which hides
        // a missing contact. Coast and brake already used this value.
        val speed = measuredSpeed
        if (!renderPhaseSeeded[ordinal]) {
            renderPhase[ordinal] = template?.initialPhase ?: 0.0
            renderPhaseSeeded[ordinal] = true
        }
        if (count > 0 && rest > 1.0e-6 && speed.isFinite() && dt.isFinite()) {
            // Phase advances in fixed rest-pitch units. Plate spacing uses the
            // current path length for uniform link spacing.
            renderPhase[ordinal] = wrapPhase(renderPhase[ordinal] + speed * dt / rest, count.toDouble())
            renderTravel[ordinal] += speed * dt
        }
        val travel = renderTravel[ordinal]
        val poses = ArrayList<TrackedWheelRenderPose>(compiled.members.size)
        for (member in compiled.members) {
            val (wheel, body) = byIndex[member.wheelIndex] ?: return null
            val local = inverse.mult(body.getPhysicsLocation(null).subtract(origin), Vector3f())
            val suspended = wheel.isSuspended
            val suspension = if (suspended) travelOf(wheel, body).toDouble() else 0.0
            val tension = tensionTravel(wheel, local)
            val wheelRotation = chassis.getPhysicsRotation(null).inverse().mult(body.getPhysicsRotation(null))
            val spin = if (compiled.envelope?.closedChain != null && !compiled.segmentedEnvelopeRuns) {
                val q = chassis.getPhysicsRotation(null).inverse().mult(body.getPhysicsRotation(null))
                wrapAngle(2.0 * kotlin.math.atan2(q.x.toDouble(), q.w.toDouble()))
            } else if (wheel.radius > 1.0e-4 && travel.isFinite()) {
                wrapAngle(-travel / wheel.radius)
            } else {
                0.0
            }
            poses += TrackedWheelRenderPose(
                index = wheel.index,
                bone = wheel.bone,
                x = local.x.toDouble(),
                y = local.y.toDouble(),
                z = local.z.toDouble(),
                radius = wheel.radius,
                outside = member.wrap == TrackWrap.OUTSIDE,
                suspended = suspended,
                suspension = suspension,
                tension = tension,
                spin = spin,
                boneOffsetX = wheel.renderOffset.x,
                boneOffsetY = wheel.renderOffset.y,
                boneOffsetZ = wheel.renderOffset.z,
                halfWidth = wheel.halfWidth,
                qx = wheelRotation.x.toDouble(), qy = wheelRotation.y.toDouble(),
                qz = wheelRotation.z.toDouble(), qw = wheelRotation.w.toDouble(),
            )
        }
        // Physical belt pins, chassis frame. Each pin is shared by two links; the
        // drawn point is the mean of both ends so a solver gap of a few
        // millimetres is not shown as a hole.
        val beltY = ArrayList<Double>()
        val beltZ = ArrayList<Double>()
        fun pinEnds(): List<Pair<Vector3f, Vector3f>>? {
            val ends = ArrayList<Pair<Vector3f, Vector3f>>()
            for ((runIndex, run) in compiled.physicalRuns.withIndex()) for ((linkIndex, link) in run.links.withIndex()) {
                val body = debugRunBodies["${side.name}:$runIndex:$linkIndex"] ?: return null
                val matrix = body.getPhysicsRotation(null).toRotationMatrix()
                val location = body.getPhysicsLocation(null)
                fun pin(local: Vec3) = inverse.mult(
                    location.add(matrix.mult(Vector3f(local.x.toFloat(), local.y.toFloat(), local.z.toFloat()), Vector3f()))
                        .subtract(origin),
                    Vector3f(),
                )
                ends += pin(link.startPin) to pin(link.endPin)
            }
            return ends
        }
        val ends = when {
            compiled.segmentedEnvelopeRuns -> null // exact physical spans retain their own endpoints
            compiled.chain != null -> pinEnds()
            else -> null
        }
        belts[side]?.takeUnless { it.hasRigidSnapshots }?.let { belt ->
            // The envelope belt's centre line, resampled to a fixed count so the
            // client can interpolate across a split or merge.
            val loop = belt.loopWorld().map { inverse.mult(it.subtract(origin), Vector3f()) }
            val (ys, zs) = TrackedDynamicBelt.resample(loop.map { it.y.toDouble() }, loop.map { it.z.toDouble() }, RENDER_LOOP_POINTS)
            beltY += ys
            beltZ += zs
        }
        if (ends != null) {
            for (index in ends.indices) {
                val previous = ends[(index - 1 + ends.size) % ends.size].second
                val start = ends[index].first
                beltY += ((previous.y + start.y) * 0.5).toDouble()
                beltZ += ((previous.z + start.z) * 0.5).toDouble()
            }
        }
        return TrackedSideRenderState(
            phase = renderPhase[ordinal],
            beltSpeed = if (speed.isFinite()) speed else 0.0,
            planeX = compiled.belt.centerPlaneX,
            visibleCount = count,
            restPitch = rest,
            templateBone = template?.linkTemplateBone.orEmpty(),
            thickness = compiled.belt.thicknessM,
            seatAlong = template?.seatAlongM ?: 0.0,
            seatNormal = template?.seatNormalM ?: 0.0,
            seatAngle = template?.seatAngleRad ?: 0.0,
            wheels = poses,
            hiddenBones = template?.hiddenBones.orEmpty(),
            beltY = beltY,
            beltZ = beltZ,
            segments = continuousBelts[side]?.renderSegments(chassis) ?:
                belts[side]?.takeIf { it.hasRigidSnapshots }?.renderSegments().orEmpty(),
            travelM = travel,
            widthM = compiled.belt.widthM,
        )
    }

    private fun tensionTravel(wheel: CompiledWheel, local: Vector3f): Double {
        val axis = wheel.tensioner?.axis ?: return 0.0
        val length = axis.length()
        if (length < 1.0e-6) return 0.0
        val dx = local.x.toDouble() - wheel.bindCenter.x
        val dy = local.y.toDouble() - wheel.bindCenter.y
        val dz = local.z.toDouble() - wheel.bindCenter.z
        return (dx * axis.x + dy * axis.y + dz * axis.z) / length
    }

    private fun wrapPhase(value: Double, cycle: Double): Double {
        if (cycle <= 0.0 || !value.isFinite()) return 0.0
        var result = value % cycle
        if (result < 0.0) result += cycle
        return result
    }

    private fun wrapAngle(value: Double): Double {
        if (!value.isFinite()) return 0.0
        val cycle = Math.PI * 2.0
        var result = value % cycle
        if (result > Math.PI) result -= cycle
        if (result <= -Math.PI) result += cycle
        return result
    }

    // ------------------------------------------------------------------ S4 drive

    /** Drive demand for one substep, in normalized units. */
    data class DriveCommand(
        /** -1 reverse .. +1 forward, the centre demand shared by both sides. */
        val throttle: Float = 0f,
        /** -1 left .. +1 right. Positive steers right, matching the entity input. */
        val steer: Float = 0f,
        /** True while the driver is braking rather than coasting. */
        val brake: Boolean = false,
        /** False when no driver is aboard: the vehicle coasts. */
        val powered: Boolean = false,
    ) {
        companion object {
            val COAST = DriveCommand()
        }
    }

    /**
     * Stateful control-response layer. Kept separate from the stateless
     * [TrackedDriveController.resolve] so the control contract can still be
     * tested in isolation; it only carries the steer lever and per-side slew.
     */
    private val driveController = TrackedDriveController.Controller()

    @Volatile private var driveCommand = DriveCommand.COAST
    private var consumedDriveCommand: DriveCommand? = null
    private var driveConsumedNanos = 0L
    internal fun lastConsumedDriveCommand() = consumedDriveCommand
    internal fun lastDriveConsumedNanos() = driveConsumedNanos
    @Volatile private var lastLeftDemand = 0.0
    @Volatile private var lastRightDemand = 0.0
    @Volatile private var lastSpeedMps = 0.0
    /**
     * Control quantity requested during the last [applyDrive], newtons.
     *
     * **Not** a measurement of traction: Bullet clears applied forces at the end
     * of every substep, so this is the value the controller asked the contact
     * drive layer for, not a native read-back and not proof the ground carried it.
     */
    @Volatile private var appliedDriveN = 0f
    /** Last control demand resolved by [applyDrive]; diagnostics and tests. */
    @Volatile private var lastDemand: TrackedDriveController.Demand = TrackedDriveController.Demand.COAST

    /** Last computed per-side demand, for diagnostics. -1..+1 each. */
    fun lastDriveDemand(): Pair<Double, Double> = lastLeftDemand to lastRightDemand
    /** Last measured forward speed, m/s. */
    fun lastSpeed(): Double = lastSpeedMps
    /** Last resolved control demand; never a force measurement. */
    fun lastDemand(): TrackedDriveController.Demand = lastDemand

    /**
     * Publish this substep's drive demand. Cheap and thread-safe: the actual
     * forces are computed in [applyDrive] on the physics thread.
     */
    fun setDriveCommand(command: DriveCommand) {
        driveCommand = command
    }

    /**
     * Control quantity requested by the last [applyDrive], newtons.
     *
     * Positive is forward. This is the value handed to the drive layer, **not** a
     * native read-back: Bullet clears applied forces at the end of every substep,
     * and a fixed wheel-end body does not translate freely, so neither
     * `totalAppliedForce` nor belt speed can prove traction. Kept for control
     * diagnostics only.
     */
    fun driveForceN(): Float = appliedDriveN

    private val substepKernel = TrackedSubstepKernel()
    internal fun lastPreparedSubstep() = substepKernel.lastPrepared
    private val substepOperations = object : TrackedSubstepKernel.Operations {
        override fun beginContactWindow() = beginSupportWindow()
        override fun suspension() { if (terrainReady) applySuspension() }
        override fun drive() { if (terrainReady) applyDrive() }
        override fun geometry() {
            publishStepPose()
            continuousBelts.forEach { (side, belt) ->
                belt.update(stepSeconds = level.stepSeconds, requestedSpeed =
                    if (side == TrackedSide.LEFT) lastDemand.leftTargetSpeedMps else lastDemand.rightTargetSpeedMps)
            }
            if (terrainReady) {
                if (rejectNextNativePreparation) {
                    rejectNextNativePreparation = false
                    nativeMechanism?.suspend()
                    throw TrackedNativeMechanism.PreparationFailure(IllegalStateException("injected native preparation failure"))
                }
                nativeMechanism?.prepare(level.stepSeconds, lastDemand.leftTargetSpeedMps to lastDemand.rightTargetSpeedMps)
            }
            belts.values.forEach { it.updateWheelSupports() }
            if (terrainReady) belts.values.forEach { it.applyClosedGuides(level.stepSeconds) }
            scheduleSegmentation()
        }
    }

    private fun prepareSubstep() {
        if (state.get() != State.ACTIVE) return
        val stamp = level.substepStamp ?: return
        try { substepKernel.prepare(stamp, substepOperations) }
        catch (failure: TrackedNativeMechanism.PreparationFailure) {
            // The rejected geometry/rows are already detached. Quarantine only
            // this assembly; the world's other bodies keep their solver.
            synchronized(this) {
                if (!state.compareAndSet(State.ACTIVE, State.FAILED)) return
                generation.incrementAndGet()
                lastError = failure.message
                unregisterContactListener()
            }
            com.atsuishio.superbwarfare.Mod.LOGGER.error("Tracked mechanism {} quarantined at {}", spec.vehicleId, stamp, failure)
            nativeMechanism?.close(); nativeMechanism = null
            worldRebuildSubscription?.dispose(); worldRebuildSubscription = null
            releaseNativeWorld()
            level.solverSubsteps.release(this)
            level.solverIterations.release(this)
            terrainReady = false
            terrainMissingReason = "mechanism preparation failed: ${failure.cause?.message}"
            terrainWait.holdAll(terrainBodies)
            terrainBodiesHeld.set(true)
            ACTIVE_RUNTIMES -= this
        }
    }

    /**
     * Publish the chassis centre for the game-thread terrain sampler.
     *
     * Physics thread only. The game thread must never read a Bullet body just
     * to ask where the local terrain window is.
     */
    private data class TerrainPose(
        val center: Vec3,
        val forwardX: Double,
        val forwardZ: Double,
    )
    @Volatile private var publishedTerrainPose: TerrainPose? = null
    /** Hull parts used only to draw the installed chassis OBBs. */
    @Volatile private var debugCollisionParts: List<CollisionPart> = emptyList()
    @Volatile private var collisionDebug: TrackedCollisionDebug.Snapshot? = null
    private val collisionDebugEpoch = java.util.concurrent.atomic.AtomicLong(0)

    override fun collisionDebugSnapshot(): TrackedCollisionDebug.Snapshot? = collisionDebug

    internal fun setDebugCollisionParts(parts: List<CollisionPart>) {
        debugCollisionParts = parts
    }

    /** Articulated bodies (turret, barrel) and their parts in each body's own frame. */
    @Volatile private var debugArticulation: () -> List<Pair<PhysicsRigidBody, List<CollisionPart>>> = { emptyList() }

    /** Chassis body origin in the vehicle data frame; the client draws relative to it. */
    @Volatile private var debugFrameOrigin: net.minecraft.world.phys.Vec3 = net.minecraft.world.phys.Vec3.ZERO

    /** Live run bodies, keyed `SIDE:index`, for the debug view only. */
    private val debugRunBodies = java.util.concurrent.ConcurrentHashMap<String, PhysicsRigidBody>()

    internal fun setDebugFrame(
        origin: net.minecraft.world.phys.Vec3,
        articulation: () -> List<Pair<PhysicsRigidBody, List<CollisionPart>>>,
    ) {
        debugFrameOrigin = origin
        debugArticulation = articulation
    }

    fun publishStepPose() {
        level.assertPhysicsThread()
        if (state.get() != State.ACTIVE) return
        val location = chassis.getPhysicsLocation(null)
        val forward = TrackedVehicleFrame.worldForward(chassis.getPhysicsRotation(null).toRotationMatrix())
        val previous = publishedTerrainPose
        val fx = forward.x.toDouble()
        val fz = forward.z.toDouble()
        val flat = if (fx * fx + fz * fz < 1.0e-8) {
            (previous?.forwardX ?: 0.0) to (previous?.forwardZ ?: 1.0)
        } else {
            fx to fz
        }
        publishedTerrainPose = TerrainPose(
            Vec3(location.x.toDouble(), location.y.toDouble(), location.z.toDouble()),
            flat.first,
            flat.second,
        )
    }

    /**
     * Apply a suspension pair without resetting an already-active body's sleep timer.
     *
     * The shared paired-force helper calls `activate(true)` on every use. That
     * resets Bullet's deactivation timer, so a static spring force keeps the
     * hull and every road wheel awake forever. Waking only a sleeping body
     * still starts a parked vehicle when the driver asks it to move.
     */
    private fun applyMountForce(
        hull: PhysicsRigidBody,
        wheel: PhysicsRigidBody,
        upWorld: Vector3f,
        forceN: Float,
        anchorWorld: Vector3f,
    ) {
        if (!forceN.isFinite() || abs(forceN) < 1.0e-4f) return
        val wakes = abs(forceN) >= WAKE_FORCE_N
        if (!upWorld.x.isFinite() || !upWorld.y.isFinite() || !upWorld.z.isFinite()) return
        if (!anchorWorld.x.isFinite() || !anchorWorld.y.isFinite() || !anchorWorld.z.isFinite()) return
        val up = Vector3f(upWorld)
        val length = up.length()
        if (length < 1.0e-6f) up.set(0f, 1f, 0f) else up.multLocal(1f / length)
        val force = up.mult(forceN, Vector3f())
        val relative = Vector3f(anchorWorld).subtractLocal(hull.getPhysicsLocation(null))
        hull.applyForce(force, relative)
        wheel.applyCentralForce(force.mult(-1f, Vector3f()))
        // A near-zero residual must not keep a parked, sleeping vehicle awake.
        if (wakes) {
            if (!hull.isActive) hull.activate(true)
            if (!wheel.isActive) wheel.activate(true)
        }
    }

    /**
     * Physics thread. Copies the installed hull, wheel and run shapes into a
     * plain edge list. Opening the view does not activate a body.
     */
    private fun publishCollisionDebug(update: Long, physicalSpans: Map<TrackedSide, List<TrackedBeltRenderSegment>>): TrackedCollisionDebug.Snapshot {
        val segments = ArrayList<Float>(256)
        val (origin, rotation) = chassisPose()
        val inverse = Quaternion(rotation).inverse()
        val inverseMatrix = inverse.toRotationMatrix()
        // Every pose below is read in this same call, so relative poses are
        // consistent even though the absolute pose keeps moving.
        fun toLocal(world: Vector3f): Vector3f = inverseMatrix.mult(world.subtract(origin), Vector3f())
        fun toLocal(world: Quaternion): Quaternion = Quaternion(inverse).mult(world)

        for (part in debugCollisionParts) {
            TrackedCollisionDebug.appendBox(
                segments,
                Vector3f(part.center.x.toFloat(), part.center.y.toFloat(), part.center.z.toFloat()),
                Quaternion(part.rotation.x, part.rotation.y, part.rotation.z, part.rotation.w),
                Vector3f(part.half.x.toFloat(), part.half.y.toFloat(), part.half.z.toFloat()),
                TrackedCollisionDebug.KIND_HULL,
            )
        }
        for (side in spec.sides.values) for (support in side.returnSupports) {
            TrackedCollisionDebug.appendBox(segments,
                Vector3f(support.center.x.toFloat(), support.center.y.toFloat(), support.center.z.toFloat()),
                Quaternion(), Vector3f(support.halfExtents.x.toFloat(), support.halfExtents.y.toFloat(), support.halfExtents.z.toFloat()),
                TrackedCollisionDebug.KIND_HULL)
        }
        for ((body, parts) in debugArticulation()) {
            val bodyLocation = body.getPhysicsLocation(null)
            val bodyRotation = body.getPhysicsRotation(null)
            val bodyMatrix = bodyRotation.toRotationMatrix()
            for (part in parts) {
                val partCenter = Vector3f(part.center.x.toFloat(), part.center.y.toFloat(), part.center.z.toFloat())
                val world = bodyMatrix.mult(partCenter, Vector3f()).addLocal(bodyLocation)
                val worldRotation = Quaternion(bodyRotation)
                    .mult(Quaternion(part.rotation.x, part.rotation.y, part.rotation.z, part.rotation.w))
                TrackedCollisionDebug.appendBox(
                    segments,
                    toLocal(world),
                    toLocal(worldRotation),
                    Vector3f(part.half.x.toFloat(), part.half.y.toFloat(), part.half.z.toFloat()),
                    TrackedCollisionDebug.KIND_ARTICULATION,
                )
            }
        }
        for (side in TrackedSide.entries) {
            val compiled = spec.side(side)
            // Wheel/link shapes are reconstructed from the same immutable body
            // poses already in the packet. Do not allocate or send their edges
            // a second time (158 links at every solver substep).
            if (compiled.envelope?.closedChain != null) continue
            val bodies = wheelBodies[side].orEmpty()
            compiled.wheels.forEachIndexed { index, wheel ->
                val body = bodies.getOrNull(index) ?: return@forEachIndexed
                TrackedCollisionDebug.appendCylinder(
                    segments,
                    toLocal(body.getPhysicsLocation(null)),
                    toLocal(body.getPhysicsRotation(null)),
                    wheel.halfWidth.toFloat(),
                    wheel.radius.toFloat(),
                    TrackedCollisionDebug.KIND_WHEEL,
                )
            }
            continuousBelts[side]?.let {
                // Incline lengths and guide arcs use the actual collider path.
                for (span in physicalSpans.getValue(side).filter { it.id.startsWith("span_") && it.length > 0.0 }) {
                    TrackedCollisionDebug.appendBox(segments,
                        Vector3f(span.x.toFloat(), span.y.toFloat(), span.z.toFloat()),
                        Quaternion(span.qx.toFloat(), span.qy.toFloat(), span.qz.toFloat(), span.qw.toFloat()),
                        Vector3f((compiled.belt.widthM / 2).toFloat(), compiled.belt.halfThicknessM.toFloat(),
                            (span.length / 2).toFloat()), TrackedCollisionDebug.KIND_RUN,
                        span.startShear.toFloat(), span.endShear.toFloat())
                }
            }
            if (continuousBelts.containsKey(side)) continue
            belts[side]?.let { belt ->
                for (piece in belt.pieces) {
                    TrackedCollisionDebug.appendBox(
                        segments,
                        toLocal(piece.body.getPhysicsLocation(null)),
                        toLocal(piece.body.getPhysicsRotation(null)),
                        Vector3f((belt.belt.widthM * 0.5).toFloat(), (belt.belt.thicknessM * 0.5).toFloat(), (piece.lengthM * 0.5).toFloat()),
                        TrackedCollisionDebug.KIND_RUN,
                    )
                }
                for ((wheelIndex, chords) in belt.belt.wraps) {
                    val listIndex = compiled.wheels.indexOfFirst { it.index == wheelIndex }
                    val body = bodies.getOrNull(listIndex) ?: continue
                    val wheel = compiled.wheels[listIndex]
                    val matrix = body.getPhysicsRotation(null).toRotationMatrix()
                    val dx = (compiled.belt.centerPlaneX - wheel.assemblyCenter.x).toFloat()
                    for (chord in chords) {
                        val offset = matrix.mult(Vector3f(dx, chord.center.y.toFloat(), chord.center.z.toFloat()), Vector3f())
                        val half = chord.pitchRad * 0.5
                        val rotation = Quaternion(body.getPhysicsRotation(null)).mult(
                            Quaternion(kotlin.math.sin(half).toFloat(), 0f, 0f, kotlin.math.cos(half).toFloat()),
                        )
                        TrackedCollisionDebug.appendBox(
                            segments,
                            toLocal(body.getPhysicsLocation(null).add(offset)),
                            toLocal(rotation),
                            Vector3f((belt.belt.widthM * 0.5).toFloat(), (belt.belt.thicknessM * 0.5).toFloat(), chord.halfLengthM.toFloat()),
                            TrackedCollisionDebug.KIND_RUN,
                        )
                    }
                }
            }
            val runs = runtimes[side].orEmpty()
            compiled.physicalRuns.forEachIndexed { index, run ->
                run.links.forEachIndexed { linkIndex, link ->
                    // Read the live body, not the per-substep run snapshot, so the
                    // pose belongs to the same instant as the chassis and wheels.
                    val body = debugRunBodies["${side.name}:$index:$linkIndex"]?.takeIf { runs.getOrNull(index) != null }
                    val center: Vector3f
                    val bodyRotation: Quaternion
                    if (body != null) {
                        center = toLocal(body.getPhysicsLocation(null))
                        bodyRotation = toLocal(body.getPhysicsRotation(null))
                    } else {
                        center = Vector3f(link.center.x.toFloat(), link.center.y.toFloat(), link.center.z.toFloat())
                        bodyRotation = Quaternion(link.rotation.x, link.rotation.y, link.rotation.z, link.rotation.w)
                    }
                    TrackedCollisionDebug.appendBox(
                        segments,
                        center,
                        bodyRotation,
                        Vector3f(link.halfExtents.x.toFloat(), link.halfExtents.y.toFloat(), link.halfExtents.z.toFloat()),
                        TrackedCollisionDebug.KIND_RUN,
                    )
                }
            }
        }
        val truncated = segments.size / TrackedCollisionDebug.FLOATS_PER_SEGMENT >= TrackedCollisionDebug.MAX_SEGMENTS
        val frameOrigin = debugFrameOrigin
        return TrackedCollisionDebug.Snapshot(
            collisionDebugEpoch.incrementAndGet(),
            FloatArray(segments.size) { segments[it] },
            truncated,
            frameOrigin.x.toFloat(),
            frameOrigin.y.toFloat(),
            frameOrigin.z.toFloat(),
            update,
        ).also { collisionDebug = it }
    }

    /** True when this runtime belongs to [world]; the sampler must not cross levels. */
    override fun belongsTo(world: Level): Boolean = level.mcLevel === world

    /** Game-thread entry used by the auto sampler and by tests. */
    override fun samplePublishedTerrain(world: Level, force: Boolean) {
        val pose = publishedTerrainPose ?: return
        sampleAndApplyTerrain(world, pose.center, force)
    }

    /**
     * S4: resolve drive demand, then hand it to the belt contact layer.
     *
     * The previous implementation applied a central force to the fixed wheel-end
     * bodies. A drive sprocket is a fixed mount whose wheel-end body cannot spin
     * or translate freely, so a force there is an external push on the whole
     * mechanism: it changes the vehicle's momentum even with no ground contact,
     * and it produces no load feedback or measurable slip. That is exactly the
     * "directly push the wheel/chassis" fallback the plan forbids.
     *
     * The contact path writes a per-side surface-speed target in
     * [onContactProcessed]. [contactDriveEnabled] turns that write off for tests
     * of the control law. This method itself applies no net force.
     */
    fun applyDrive() {
        if (state.get() != State.ACTIVE) return
        level.assertPhysicsThread()
        val command = driveCommand
        if (consumedDriveCommand !== command) driveConsumedNanos = System.nanoTime()
        consumedDriveCommand = command
        val drivetrain = spec.drivetrain
        // Surface speed of the belt, measured on the run bodies. This is the
        // quantity a slip/surface-motion controller must compare against
        // [TrackedDriveController.Demand.targetSpeedMps]; the wheel centres are
        // fixed to the hull and would report the hull speed instead.
        val sideSpeeds = beltSurfaceSpeeds()

        val demand = TrackedContactKernel.resolve(driveController, command, drivetrain, level.stepSeconds.toDouble(), sideSpeeds)
        lastDemand = demand
        lastLeftDemand = demand.left
        lastRightDemand = demand.right
        appliedDriveN = 0f
        for ((side, joint) in closedTensionerJoints) {
            val compiled = spec.side(side)
            val idler = compiled.wheels.single { it.tensioner != null }
            val body = wheelBodies.getValue(side)[compiled.wheels.indexOf(idler)]
            val travel = travelOf(idler, body).toDouble()
            val target = if (side == TrackedSide.LEFT) demand.leftTargetSpeedMps else demand.rightTargetSpeedMps
            val measured = if (side == TrackedSide.LEFT) sideSpeeds.first else sideSpeeds.second
            val torque = when (demand.state) {
                TrackedDriveController.DriveState.DRIVE -> drivetrain.maxDriveTorqueNm
                TrackedDriveController.DriveState.BRAKE -> drivetrain.maxBrakeTorqueNm
                TrackedDriveController.DriveState.COAST -> 0.0
            }
            val driveRadius = compiled.wheels.single { it.receivesDrive }.radius
            val pull = TrackedClosedBeltDrive.requestedForce(target, measured, torque, driveRadius)
            TrackedTensionerSpring.regulate(joint, idler.tensioner!!, travel, pull, level.stepSeconds,
                belts[side]?.closedSlackM() ?: 0.0, belts[side]?.publishedPinExtensionM ?: 0.0)
        }
        for ((side, joint) in closedDriveJoints) {
            val wheel = spec.side(side).wheels.single { it.receivesDrive }
            val wheelBody = wheelBodies[side]?.getOrNull(spec.side(side).wheels.indexOf(wheel)) ?: continue
            val belt = belts[side] ?: continue
            val measured = if (side == TrackedSide.LEFT) sideSpeeds.first else sideSpeeds.second
            val target = if (side == TrackedSide.LEFT) demand.leftTargetSpeedMps else demand.rightTargetSpeedMps
            val torque = when (demand.state) {
                TrackedDriveController.DriveState.DRIVE -> drivetrain.maxDriveTorqueNm
                TrackedDriveController.DriveState.BRAKE -> drivetrain.maxBrakeTorqueNm
                TrackedDriveController.DriveState.COAST -> 0.0
            }
            if (contactDriveEnabled) {
                TrackedClosedBeltDrive.applyWrapForce(chassis, wheelBody, wheel.radius, spec.side(side).belt.thicknessM,
                    belt.closedBodies, target, measured, torque, level.stepSeconds)
            }
            // Hold the sprocket at the belt speed already achieved. Commanding the
            // unreached target here is what made the smooth wheel freewheel.
            val sync = if (demand.state == TrackedDriveController.DriveState.COAST) 0.0 else TrackedClosedBeltDrive.SYNC_TORQUE_NM
            TrackedClosedBeltDrive.configure(joint, wheel.radius, measured, sync)
        }
        // A slept assembly must wake when the driver asks it to move, but an
        // already active body must not have its deactivation timer reset every
        // substep. That reset is what kept a parked hull twitching.
        if (demand.state != TrackedDriveController.DriveState.COAST) {
            wakeAssembly()
        }

        // No external drive force. Closed loops use the axle motors above;
        // legacy layouts use pre-solver contact motion on belt-terrain points.
        lastSpeedMps = (sideSpeeds.first + sideSpeeds.second) / 2.0
    }

    /** Clear the support bit at the start of a substep so a lost contact cannot stick. */
    fun beginSupportWindow() {
        val stamp = level.substepStamp
        val seconds = stamp?.dtSeconds ?: level.stepSeconds.toDouble()
        sideAccum.values.forEach { it.begin(seconds, stamp) }
        beltSupported = false
    }

    /** True when a belt run touched terrain during the current substep. */
    fun beltSupported(): Boolean = beltSupported

    /** Terrain normal impulse from the last completed substep, N·s. Not a joint force. */
    fun sideTerrainImpulseNs(): Pair<Double, Double> {
        val left = sideWindows[TrackedSide.LEFT]?.normalImpulseNs ?: 0.0
        val right = sideWindows[TrackedSide.RIGHT]?.normalImpulseNs ?: 0.0
        return left to right
    }

    /** Last completed per-side contact window. Empty until the first substep finishes. */
    fun lastSideContact(side: TrackedSide): SideContactWindow =
        sideWindows[side] ?: SideContactWindow.EMPTY

    /**
     * Wheel centers versus their bind pose. Physics thread only.
     *
     * This is a measurement for the static-mechanism check, not a force and not
     * a placement correction.
     */
    fun sampleStaticGear(): StaticGearSample {
        level.assertPhysicsThread()
        val (origin, rotation) = chassisPose()
        val matrix = rotation.toRotationMatrix()
        val samples = ArrayList<WheelSample>()
        for (side in TrackedSide.entries) {
            val compiled = spec.side(side).wheels
            val bodies = wheelBodies[side] ?: continue
            compiled.forEachIndexed { index, wheel ->
                val body = bodies.getOrNull(index) ?: return@forEachIndexed
                val expected = matrix.mult(
                    Vector3f(
                        wheel.bindCenter.x.toFloat(),
                        wheel.bindCenter.y.toFloat(),
                        wheel.bindCenter.z.toFloat(),
                    ),
                    Vector3f(),
                ).addLocal(origin)
                val actual = body.getPhysicsLocation(Vector3f())
                val delta = actual.subtract(expected)
                val axis = wheel.tensioner?.axis
                val axisWorld = if (axis == null) {
                    Vector3f()
                } else {
                    matrix.mult(
                        Vector3f(axis.x.toFloat(), axis.y.toFloat(), axis.z.toFloat()),
                        Vector3f(),
                    )
                }
                val axisLength = axisWorld.length().toDouble()
                val projection = if (axisLength > 1.0e-6) delta.dot(axisWorld) / axisLength else 0.0
                val along = if (axisLength > 1.0e-6) axisWorld.mult(projection.toFloat() / axisWorld.length()) else Vector3f()
                val orthogonal = delta.subtract(along).length().toDouble()
                samples += WheelSample(
                    side = side,
                    index = index,
                    role = wheel.role,
                    bindErrorM = actual.distance(expected).toDouble(),
                    actualY = actual.y.toDouble(),
                    tensionTravelM = wheel.tensioner?.travel,
                    tensionAxisLength = axis?.length() ?: 0.0,
                    axisProjectionM = projection,
                    orthogonalErrorM = orthogonal,
                )
            }
        }
        return StaticGearSample(samples, runtimes.values.sumOf { it.size } + belts.values.sumOf { it.bodyCount })
    }

    /**
     * Belt-terrain contact, written during collision dispatch.
     *
     * Timing, verified against Bullet's solver and the shipped Libbulletjme
     * (Core 1.3.3 pins 23.2.0):
     *
     * - `onContactProcessed` is invoked from `btPersistentManifold::refreshContactPoints`.
     *   The algorithm calls that from `processCollision`, i.e. inside
     *   `performDiscreteCollisionDetection`, before `solveConstraints`.
     * - `onContactConceived` is invoked from `btManifoldResult::addContactPoint`
     *   **before** the point enters the manifold, so it also covers a brand-new
     *   point's first substep. Both callbacks share [applyBeltContact].
     * - `m_contactMotion1` is only read later by
     *   `btSequentialImpulseConstraintSolver::convertContact` when it builds the
     *   friction row, then used as the row's target relative velocity.
     *
     * The normal is never rewritten; only the tangential target, friction
     * coefficient and lateral friction directions are.
     */
    fun onContactProcessed(event: PhysicsContactEvent) {
        applyBeltContact(event.bodyA, event.bodyB, event.pointA.nativePointId(), "processed")
    }

    /**
     * First-chance variant for a contact point that is about to be created.
     *
     * Bullet has already computed the normal and local points but has not yet
     * stored the point, so a target written here applies to the same substep's
     * solver. This is what covers a brand-new belt-terrain contact;
     * [onContactProcessed] only covers points that survived the previous
     * refresh.
     */
    fun onContactConceived(event: PhysicsContactConceivedEvent) {
        applyBeltContact(event.bodyA, event.bodyB, event.pointA.nativePointId(), "conceived")
    }

    /**
     * Shared belt-terrain contact configuration.
     *
     * Both callbacks must behave identically, or a fresh contact would get a
     * different target than a persistent one. The only difference is timing.
     */
    private fun applyBeltContact(
        bodyA: PhysicsCollisionObject,
        bodyB: PhysicsCollisionObject,
        pointId: Long,
        phase: String,
    ) {
        if (state.get() != State.ACTIVE) return
        val runIsA = runSides.containsKey(bodyA)
        val runBody = when {
            runIsA -> bodyA
            runSides.containsKey(bodyB) -> bodyB
            else -> return
        }
        val other = if (runBody === bodyA) bodyB else bodyA
        if (other === chassis && spec.sides.values.any { it.returnSupports.isNotEmpty() }) {
            ManifoldPoints.setCombinedFriction(pointId, TrackedClosedBeltDrive.PASSIVE_WHEEL_FRICTION * runBody.friction)
            return
        }
        if (!isTerrainMesh(other)) return
        beltSupported = true
        if (!contactDriveEnabled) return
        val side = runSides[runBody] ?: return
        if (spec.side(side).envelope?.closedChain != null && !spec.side(side).segmentedEnvelopeRuns) return // legacy circulating belt
        val rigid = runBody as? PhysicsRigidBody ?: return
        val demand = currentDemand()
        val window = lastSideContact(side)
        val result = TrackedContactKernel.apply(pointId, rigid, runBody === bodyA, chassis, spec.side(side),
            spec.drivetrain, spec.massKg, demand, TrackedContactKernel.Feedback(window.contactCount,
                window.normalImpulseNs, window.tractionImpulseNs, window.dtSeconds),
            if (terrainReady) nativeMechanism?.let { it::surfaceVelocity } else null,
            coupledFriction = terrainReady && nativeMechanism != null)
        lastContactTarget = result.targetSpeedMps.toFloat()
        recordContact(side, result.tangentSpeedMps, result.targetSpeedMps)
        if (!result.driven) {
            if (demand.state == TrackedDriveController.DriveState.COAST) lastCoastTarget = 0f
            return
        }
        contactMotions += 1
        if (phase == "conceived") conceivedMotions += 1
        // Sample only a driven contact: coast and brake write a zero target and
        // would otherwise be counted as enormous slip.
        if (abs(result.targetSpeedMps) > 0.0) {
            slipAccum.computeIfAbsent(side) { SlipAccum() }.add(result.tangentSpeedMps - result.targetSpeedMps, result.targetSpeedMps)
            lastContactDir1 = result.frame!!.dir1
        }
    }

    /**
     * Chassis velocity at a world [point], projected on the canonical vehicle
     * [direction]. Measurements must not flip with manifold A/B ordering; only
     * the solver's contact-motion command uses that sign.
     *
     * Kept for diagnostics and the traction comparison. It is deliberately not
     * used as the coast target: the point term of a constrained run/hull pair
     * does not describe the vehicle's travel and using it injected energy.
     */
    private fun hullPointSpeed(
        point: Vector3f,
        direction: Vector3f,
    ): Double {
        val angular = chassis.getAngularVelocity(null)
        val lever = point.subtract(chassis.getPhysicsLocation(null), Vector3f())
        val velocity = chassis.getLinearVelocity(null).add(angular.cross(lever, Vector3f()))
        return velocity.dot(direction).toDouble()
    }

    /**
     * Demand the contact path should write.
     *
     * With the response layer enabled, [lastDemand] is the exact value the
     * stateful controller produced for this substep; recomputing would advance
     * the steer lever and slew twice. Without it the historical stateless
     * resolution is kept, because a bare runtime fixture may drive contacts
     * without ever calling [applyDrive].
     */
    private fun currentDemand(): TrackedDriveController.Demand {
        if (spec.drivetrain.hasResponse) return lastDemand
        val command = driveCommand
        return TrackedDriveController.resolve(
            command.throttle,
            command.steer,
            command.brake,
            command.powered,
            spec.drivetrain.differential,
            spec.drivetrain.maxSpeedMps,
        )
    }

    private fun clearContactMotion(pointId: Long) {
        ManifoldPoints.setContactMotion1(pointId, 0f)
        ManifoldPoints.setContactMotion2(pointId, 0f)
        ManifoldPoints.setFlags(pointId, ManifoldPoints.getFlags(pointId) and ContactPointFlag.LATERAL_FRICTION.inv())
    }

    private fun contactFriction(side: TrackedSide, braking: Boolean): Double {
        val torque = if (braking) spec.drivetrain.maxBrakeTorqueNm else spec.drivetrain.maxDriveTorqueNm
        val radius = spec.side(side).wheels.firstOrNull { it.receivesDrive }?.radius ?: 0.3
        return TrackedContactDrive.frictionCoefficient(
            authoredFriction = spec.drivetrain.friction,
            torqueNm = torque,
            radiusM = radius,
            supportedMassKg = spec.massKg / 2.0,
        )
    }

    private fun tangentialSpeed(
        runBody: PhysicsCollisionObject,
        forward: Vector3f,
        point: Vector3f,
    ): Double {
        val rigid = runBody as? PhysicsRigidBody ?: return 0.0
        if (!rigid.isDynamic) return 0.0
        val velocity = rigid.getLinearVelocity(null).add(
            rigid.getAngularVelocity(null).cross(point.subtract(rigid.getPhysicsLocation(null)), Vector3f()),
        )
        return velocity.dot(forward).toDouble()
    }

    private fun recordContact(side: TrackedSide, tangentSpeed: Double, target: Double) {
        sideAccum.getValue(side).command(tangentSpeed, target)
    }

    private fun publishContactWindow() {
        val published = TrackedSide.entries.associateWith { side ->
            val window = sideAccum.getValue(side).snapshot()
            val feedback = window.feedback
            val tangent = window.tangentialSpeedMps
            val target = window.targetSpeedMps
            SideContactWindow(
                normalImpulseNs = feedback.normalImpulseNs,
                tangentialSpeedMps = tangent,
                targetSpeedMps = target,
                slipMps = tangent - target,
                contactCount = feedback.count,
                tractionImpulseNs = feedback.tractionImpulseNs,
                dtSeconds = feedback.dtSeconds,
                stamp = window.stamp,
            )
        }
        sideWindows = published
        publishSupportWindow()
    }

    /** Last completed terrain-support split. Empty until a substep finishes. */
    fun lastSupportContacts(): SupportContactWindow = supportContacts
    override fun debugSupportSummary(): String = supportContacts.toString()

    private fun noteTerrainSupport(
        source: SupportSource,
        side: TrackedSide?,
        event: cn.solarmoon.spark_core.physics.body.PhysicsBodyEvent.ResolvedContact,
    ) {
        if (!isTerrainMesh(event.other)) return
        val impulse = event.snapshot.normalImpulse
        if (impulse <= 0f || !impulse.isFinite() || event.snapshot.normal.y <= 0.4f) return
        noteSupport(
            source,
            side,
            impulse.toDouble(),
            tangentialForwardNs(event.snapshot.impulse, event.snapshot.normal),
        )
    }

    private fun noteRunSupport(side: TrackedSide, impulseNs: Double, tangentNs: Double) {
        noteSupport(SupportSource.RUN, side, impulseNs, tangentNs)
    }

    private fun noteSupport(source: SupportSource, side: TrackedSide?, impulseNs: Double, tangentNs: Double) {
        if (impulseNs <= 0.0 || !impulseNs.isFinite()) return
        val tangent = if (tangentNs.isFinite()) tangentNs else 0.0
        when (source) {
            SupportSource.CHASSIS -> {
                chassisSupportCount += 1
                chassisSupportImpulse += impulseNs
            }
            SupportSource.RUN, SupportSource.WHEEL -> {
                val accum = side?.let { sideSupport[it] } ?: return
                if (source == SupportSource.RUN) {
                    accum.runCount += 1
                    accum.runImpulse += impulseNs
                    accum.runTangent += tangent
                } else {
                    accum.wheelCount += 1
                    accum.wheelImpulse += impulseNs
                    accum.wheelTangent += tangent
                }
            }
        }
    }

    /**
     * Friction impulse on this body, projected on the chassis nose.
     *
     * Positive means the ground pushed the body forward. A locked road wheel
     * sliding on the mesh shows up as a tangent opposing the run's tangent.
     * This is an observation, not a torque and not a pass threshold.
     */
    private fun tangentialForwardNs(impulse: Vec3, normal: Vec3): Double {
        val forward = TrackedVehicleFrame.worldForward(chassis.getPhysicsRotation(null).toRotationMatrix())
        return TrackedContactKernel.traction(impulse, normal, Vec3(forward.x.toDouble(), forward.y.toDouble(), forward.z.toDouble()))
    }

    private fun publishSupportWindow() {
        val left = sideSupport.getValue(TrackedSide.LEFT).snapshot()
        val right = sideSupport.getValue(TrackedSide.RIGHT).snapshot()
        val heights = sampleSupportHeights()
        val motion = sampleChassisMotion()
        val window = SupportContactWindow(
            left = left,
            right = right,
            chassisCount = chassisSupportCount,
            chassisImpulseNs = chassisSupportImpulse,
            lowestRunY = heights.lowestRunY,
            lowestWheelBottomY = heights.lowestWheelBottomY,
            chassisBottomY = heights.chassisBottomY,
            terrainFloorMinY = terrainProxy.installedFloorMinY,
            terrainFloorMaxY = terrainProxy.installedFloorMaxY,
            forwardSpeedMps = motion.first,
            yawRateRadPerSec = motion.second,
        )
        supportContacts = window
        sideSupport.values.forEach { it.reset() }
        chassisSupportCount = 0
        chassisSupportImpulse = 0.0
        val wheelsThroughFloor = window.terrainFloorMinY.isFinite() &&
            window.lowestWheelBottomY.isFinite() &&
            window.lowestWheelBottomY < window.terrainFloorMinY - 0.15
        val hullOnly = window.chassisImpulseNs > 1.0 && window.runImpulseNs <= 0.0 && window.wheelImpulseNs <= 0.0
        val wheelDrag = lastDemand.state == TrackedDriveController.DriveState.DRIVE &&
            window.wheelImpulseNs > 1.0 &&
            abs(window.wheelTangentNs) > abs(window.runTangentNs) + 1.0
        if (hullOnly || wheelsThroughFloor || wheelDrag) {
            val now = level.tickCount
            if (now - lastSupportWarnTick >= PhysicsLevel.TPS) {
                lastSupportWarnTick = now
                com.atsuishio.superbwarfare.Mod.LOGGER.warn(
                    "[tracked-support] {} support split: {}",
                    spec.vehicleId,
                    window,
                )
            }
        }
    }

    private fun sampleSupportHeights(): SupportHeights {
        var lowestRun = Double.POSITIVE_INFINITY
        var lowestWheel = Double.POSITIVE_INFINITY
        for (body in runSides.keys) {
            val y = lowestPointY(body) ?: continue
            if (y < lowestRun) lowestRun = y
        }
        for (bodies in wheelBodies.values) {
            for (body in bodies) {
                val y = lowestPointY(body) ?: continue
                if (y < lowestWheel) lowestWheel = y
            }
        }
        return SupportHeights(
            lowestRunY = lowestRun.takeIf { it.isFinite() } ?: Double.NaN,
            lowestWheelBottomY = lowestWheel.takeIf { it.isFinite() } ?: Double.NaN,
            chassisBottomY = lowestPointY(chassis) ?: Double.NaN,
        )
    }

    private fun sampleChassisMotion(): Pair<Double, Double> {
        if (!chassis.isInWorld) return Double.NaN to Double.NaN
        val rotation = chassis.getPhysicsRotation(null).toRotationMatrix()
        val forward = TrackedVehicleFrame.worldForward(rotation)
        val linear = chassis.getLinearVelocity(null)
        val forwardSpeed = linear.x * forward.x + linear.y * forward.y + linear.z * forward.z
        val up = rotation.mult(Vector3f(0f, 1f, 0f), Vector3f())
        val angular = chassis.getAngularVelocity(null)
        val yawRate = angular.x * up.x + angular.y * up.y + angular.z * up.z
        return forwardSpeed.toDouble() to yawRate.toDouble()
    }

    private fun lowestPointY(body: PhysicsRigidBody): Double? {
        if (!body.isInWorld) return null
        val box = body.boundingBox(null) ?: return null
        return box.getMin(null).y.toDouble()
    }

    /** How many belt-terrain points received a contact-motion target this session. */
    fun contactMotionCount(): Int = contactMotions

    /**
     * How many of those targets were written before the point entered the
     * manifold.
     *
     * A non-zero value is the observable difference between the first-chance
     * hook and the refresh-only path: only this counter can cover a brand-new
     * contact on its first substep.
     */
    fun conceivedContactMotionCount(): Int = conceivedMotions

    /** Last belt-terrain contact-motion target, m/s. Positive is forward. */
    fun lastContactTarget(): Float = lastContactTarget

    /** `lateralFrictionDir1` written on the last driven contact. */
    fun lastContactDir1(): Vec3 = lastContactDir1

    /** Last free-roll target written while coasting, m/s. Zero means no loss. */
    fun lastCoastTarget(): Float = lastCoastTarget

    /** Number of real coasting contacts that received a free-roll target. */
    fun coastContactCount(): Int = coastContacts

    /**
     * A contact belongs to the vehicle's terrain authority when it is the
     * private bullet mesh. It is intentionally owned by the same host, so an
     * owner check would hide exactly the terrain this runtime must use.
     */
    private fun isTerrainMesh(body: PhysicsCollisionObject): Boolean =
        body.collisionGroup and TrackedTerrainCollision.TERRAIN_MESH != 0

    private val contactListener = object {
        @SubscribeEvent
        fun onPreSolve(event: PhysicsLevelTickEvent.Pre) {
            // Core dispatches this after all body Pre/input publishers, before
            // collision generation. Native fixtures use the same kernel order.
            if (event.physicsLevel === level) prepareSubstep()
        }

        @SubscribeEvent
        fun onContact(event: PhysicsContactEvent) {
            onContactProcessed(event)
        }

        @SubscribeEvent
        fun onConceived(event: PhysicsContactConceivedEvent) {
            onContactConceived(event)
        }
    }

    private var guidePostWindow: Subscription? = null

    private fun registerSupportWindow() {
        if (guidePostWindow != null) return
        guidePostWindow = chassis.onPostPhysicsTick {
            if (state.get() == State.ACTIVE) {
                // Resolved callbacks for every body finished before any Post
                // callback. Publish here so the next hull Pre sees exactly
                // the preceding solve, regardless of listener registration order.
                publishContactWindow()
            }
            if (state.get() == State.ACTIVE && terrainReady) {
                continuousBelts.values.forEach { it.update(solveFoldSupport = false) }
                belts.values.forEach { it.applyClosedGuides(level.stepSeconds, afterSolve = true) }
                if (spec.sides.values.any { it.segmentedEnvelopeRuns }) captureSplitDiagnostics()
                traceSubstep()
            }
        }
    }

    private fun registerContactListener() {
        if (contactRegistered) return
        MinecraftForge.EVENT_BUS.register(contactListener)
        contactRegistered = true
    }

    private fun unregisterContactListener() {
        synchronized(this) {
            if (contactRegistered) {
                MinecraftForge.EVENT_BUS.unregister(contactListener)
                contactRegistered = false
            }
            guidePostWindow?.dispose()
            guidePostWindow = null
            resolvedContactSubscriptions.values.forEach { it.dispose() }
            resolvedContactSubscriptions.clear()
        }
    }

    /**
     * Mean forward speed of each side's belt, from the run bodies.
     *
     * Read on the physics thread. When a run is unavailable the side reads zero,
     * which is an honest "unknown/stopped" value rather than a stale speed.
     */
    private fun beltSurfaceSpeeds(): Pair<Double, Double> {
        val forward = TrackedVehicleFrame.worldForward(chassis.getPhysicsRotation(null).toRotationMatrix())
        fun sideSpeed(side: TrackedSide): Double {
            val compiled = spec.side(side)
            if (compiled.envelope?.closedChain != null && !compiled.segmentedEnvelopeRuns) {
                val belt = belts[side] ?: return 0.0
                return TrackedClosedBeltDrive.circulationSpeed(chassis, belt.closedBodies)
            }
            if (compiled.segmentedEnvelopeRuns) {
                // These bodies deform in place; their local folding velocity
                // is not material circulation and must not spin stationary wheels.
                return TrackedContactKernel.travelSpeed(chassis, compiled)
            }
            belts[side]?.let { belt ->
                val velocity = belt.bottomVelocity()
                return (velocity.x * forward.x + velocity.y * forward.y + velocity.z * forward.z).toDouble()
            }
            val samples = runtimes[side].orEmpty().flatMap { runtime ->
                (0 until runtime.snapshot().links.size.coerceAtLeast(1)).mapNotNull { link ->
                    runtime.linkVelocity(link)?.let { velocity ->
                        velocity.x * forward.x + velocity.y * forward.y + velocity.z * forward.z
                    }
                }
            }
            return if (samples.isEmpty()) 0.0 else samples.average()
        }
        return sideSpeed(TrackedSide.LEFT) to sideSpeed(TrackedSide.RIGHT)
    }

    /**
     * Pre-solver belt contact motion. A straight-ahead GameTest showed the hull
     * moves from this path alone. Brake and steering use the same write; they
     * are not separately proven. Tests of the control law turn this off.
     */
    @Volatile var contactDriveEnabled = true

    /**
     * Test hook. When set, [create] fails after the wheel bodies exist so the
     * rollback ledger can be observed. Not a production control.
     */
    @Volatile var failCreateAfterBodies = false

    /** Test hook. Fails after run runtimes are recorded, before end joints. */
    @Volatile var failCreateAfterRuns = false

    /** Test hook. Fails after runs exist and before external end joints are created. */
    @Volatile var failCreateAfterEnds = false

    data class WheelSample(
        val side: TrackedSide,
        val index: Int,
        val role: TrackWheelRole,
        val bindErrorM: Double,
        val actualY: Double,
        val tensionTravelM: Double?,
        val tensionAxisLength: Double,
        val axisProjectionM: Double = 0.0,
        val orthogonalErrorM: Double = 0.0,
    )

    data class StaticGearSample(
        val wheels: List<WheelSample>,
        val runCount: Int,
    )

    /**
     * Terrain support split for one completed substep.
     *
     * A sunk hull shows up here as chassis impulse with no run or wheel impulse.
     * These are contact observations, not joint forces and not a pass threshold.
     */
    data class SideSupportWindow(
        val runCount: Int = 0,
        val runImpulseNs: Double = 0.0,
        val wheelCount: Int = 0,
        val wheelImpulseNs: Double = 0.0,
        /** Friction impulse along the chassis nose, N·s. Positive pushes forward. */
        val runTangentNs: Double = 0.0,
        /** Same projection for wheel-terrain friction. A locked wheel drags here. */
        val wheelTangentNs: Double = 0.0,
    )

    data class SupportContactWindow(
        val left: SideSupportWindow = SideSupportWindow(),
        val right: SideSupportWindow = SideSupportWindow(),
        val chassisCount: Int = 0,
        val chassisImpulseNs: Double = 0.0,
        /** World Y of the lowest run-box point. NaN before the first sample. */
        val lowestRunY: Double = Double.NaN,
        /** World Y of the lowest wheel-collider point. */
        val lowestWheelBottomY: Double = Double.NaN,
        /** World Y of the lowest chassis-collider point. */
        val chassisBottomY: Double = Double.NaN,
        /** Lowest upward face of the installed terrain mesh, world Y. */
        val terrainFloorMinY: Double = Double.NaN,
        /** Highest upward face of the installed terrain mesh, world Y. */
        val terrainFloorMaxY: Double = Double.NaN,
        /** Chassis velocity along its nose, m/s. NaN before the body is in the world. */
        val forwardSpeedMps: Double = Double.NaN,
        /** Chassis angular velocity about its up axis, rad/s. */
        val yawRateRadPerSec: Double = Double.NaN,
    ) {
        val runCount: Int get() = left.runCount + right.runCount
        val runImpulseNs: Double get() = left.runImpulseNs + right.runImpulseNs
        val runTangentNs: Double get() = left.runTangentNs + right.runTangentNs
        val wheelCount: Int get() = left.wheelCount + right.wheelCount
        val wheelImpulseNs: Double get() = left.wheelImpulseNs + right.wheelImpulseNs
        val wheelTangentNs: Double get() = left.wheelTangentNs + right.wheelTangentNs

        companion object {
            val EMPTY = SupportContactWindow()
        }
    }

    private data class SupportHeights(
        val lowestRunY: Double,
        val lowestWheelBottomY: Double,
        val chassisBottomY: Double,
    )

    private enum class SupportSource { RUN, WHEEL, CHASSIS }

    private class SideSupportAccum {
        var runCount = 0
        var runImpulse = 0.0
        var runTangent = 0.0
        var wheelCount = 0
        var wheelImpulse = 0.0
        var wheelTangent = 0.0

        fun snapshot() = SideSupportWindow(
            runCount, runImpulse, wheelCount, wheelImpulse, runTangent, wheelTangent,
        )

        fun reset() {
            runCount = 0
            runImpulse = 0.0
            runTangent = 0.0
            wheelCount = 0
            wheelImpulse = 0.0
            wheelTangent = 0.0
        }
    }

    /** One completed substep of belt-terrain contact on one side. */
    data class SideContactWindow(
        val normalImpulseNs: Double,
        val tangentialSpeedMps: Double,
        val targetSpeedMps: Double,
        val slipMps: Double,
        val contactCount: Int,
        /**
         * Sum of resolved contact impulses projected on the chassis forward
         * axis, N·s. This is the measured longitudinal traction for the
         * completed substep, not a commanded force. Positive means the contact
         * pushed the vehicle forward.
         */
        val tractionImpulseNs: Double = 0.0,
        val dtSeconds: Double = 0.0,
        val stamp: cn.solarmoon.spark_core.physics.level.SubstepStamp? = null,
    ) {
        companion object {
            val EMPTY = SideContactWindow(0.0, 0.0, 0.0, 0.0, 0)
        }
    }

    private val runSides = java.util.concurrent.ConcurrentHashMap<PhysicsRigidBody, TrackedSide>()
    private val sideAccum = TrackedSide.entries.associateWith { TrackedContactKernel.Accumulator() }
    @Volatile private var sideWindows: Map<TrackedSide, SideContactWindow> = emptyMap()
    private val sideSupport = TrackedSide.entries.associateWith { SideSupportAccum() }
    private var chassisSupportCount = 0
    private var chassisSupportImpulse = 0.0
    @Volatile private var supportContacts: SupportContactWindow = SupportContactWindow.EMPTY
    private var lastSupportWarnTick = Long.MIN_VALUE
    @Volatile private var beltSupported = false
    @Volatile private var contactMotions = 0
    @Volatile private var conceivedMotions = 0
    @Volatile private var lastContactTarget = 0f
    /** `lateralFrictionDir1` actually written on the last driven contact. */
    @Volatile private var lastContactDir1: Vec3 = Vec3.ZERO
    /** Last free-roll target written on a coasting belt contact, m/s. */
    @Volatile private var lastCoastTarget = 0f
    @Volatile private var coastContacts = 0
    @Volatile private var contactRegistered = false

    /**
     * Bounded slip observation for one side.
     *
     * `slipMps` is `tangentialSpeed - targetSpeed`, so it is a *measurement* of
     * how far the belt is from its commanded surface speed, not an error to
     * drive to zero. A tracked vehicle under load always slips; the question a
     * gate can answer is whether that slip stays inside a declared band.
     *
     * Sampled only while the side has a nonzero contact target, so coast and
     * braking do not pollute the band.
     */
    data class SlipBand(
        val samples: Int,
        val minMps: Double,
        val maxMps: Double,
        val meanMps: Double,
        /** Largest target observed while sampling; 0 when nothing was driven. */
        val maxTargetMps: Double = 0.0,
    ) {
        companion object {
            val EMPTY = SlipBand(0, 0.0, 0.0, 0.0, 0.0)
        }
    }

    private class SlipAccum {
        var samples = 0
        var sum = 0.0
        var min = Double.POSITIVE_INFINITY
        var max = Double.NEGATIVE_INFINITY
        var maxTarget = 0.0
        fun add(value: Double, target: Double) {
            if (!value.isFinite()) return
            samples += 1
            sum += value
            if (value < min) min = value
            if (value > max) max = value
            if (target > maxTarget) maxTarget = target
        }
        fun snapshot(): SlipBand =
            if (samples == 0) SlipBand.EMPTY
            else SlipBand(samples, min, max, sum / samples, maxTarget)
    }

    private val slipAccum = java.util.concurrent.ConcurrentHashMap<TrackedSide, SlipAccum>()

    /** Reset the slip band so a test can measure one steady phase only. */
    fun resetSlipBand() {
        slipAccum.clear()
    }

    /** Slip band observed since the last [resetSlipBand], per side. */
    fun slipBand(side: TrackedSide): SlipBand =
        slipAccum[side]?.snapshot() ?: SlipBand.EMPTY

    companion object {
        /** Ticks before a failed terrain region request may be retried. */
        private const val RETRY_BACKOFF_TICKS = 10L

        /** A mount force below this does not wake a sleeping hull or wheel, newtons. */
        private const val WAKE_FORCE_N = 1.0f

        /** Points the envelope belt's centre line is resampled to for the client. */
        private const val RENDER_LOOP_POINTS = 96
        private val NATIVE_WORLDS = java.util.IdentityHashMap<PhysicsLevel, MutableSet<PhysicsRigidBody>>()

        /**
         * Active runtimes are the only game-thread sampling targets. The
         * auto-sampler never scans the Level for hidden physics objects.
         */
        internal val ACTIVE_RUNTIMES: MutableSet<TrackedVehicleRuntime> =
            java.util.concurrent.ConcurrentHashMap.newKeySet()
    }

}
