package com.atsuishio.superbwarfare.physics.tracked

import cn.solarmoon.spark_core.physics.PhysicsHost
import cn.solarmoon.spark_core.physics.body.PhysicsBodyEvent
import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import cn.solarmoon.spark_core.physics.level.SubstepStamp
import cn.solarmoon.spark_core.physics.terrain.TerrainRegionSnapshotResult
import com.atsuishio.superbwarfare.Mod
import com.jme3.bullet.collision.ManifoldPoints
import com.jme3.bullet.collision.PhysicsCollisionObject
import com.jme3.math.Vector3f
import net.minecraft.world.level.Level
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.hypot

/** 局部地形刷新的紧急分级（数值越小优先级越高）。 */
internal enum class TerrainRefreshUrgency(val rank: Int) {
    /** 首次无网待建，或载具即将越出已安装窗口覆盖边界。 */
    CRITICAL_BOUNDARY(0),
    /** 已安装覆盖窗口内发生方块编辑（地形版本变化）。 */
    LOCAL_BLOCK_EDIT(1),
    /** 高速载具逼近换窗边缘（需提前准备新窗口）。 */
    HIGH_SPEED_APPROACH(2),
    /** 普通移动换窗。 */
    NORMAL_SHIFT(3),
    /** 低优先级预热。 */
    LOW_PREWARM(4),
}

internal data class TerrainRefreshPriority(
    val urgency: TerrainRefreshUrgency,
    /** 预计到达已安装覆盖边界的剩余安全时间（秒，越小越紧急）。 */
    val timeToBoundarySeconds: Double,
)

/**
 * Game-thread contract for any tracked vehicle runtime that maintains a private
 * local Bullet triangle mesh through [TrackedTerrainAutoSampler].
 */
internal interface TrackedLocalTerrainParticipant {
    fun belongsTo(world: Level): Boolean
    fun maintainTerrainRequest()
    fun terrainReady(): Boolean
    /** Seconds to the installed coverage boundary. Null when no refresh is needed or one is in flight. */
    fun refreshDeadlineSeconds(): Double? = 1.0
    /** Graded refresh priority used by [TrackedTerrainAutoSampler]; null means no rebuild needed right now. */
    fun refreshPriority(): TerrainRefreshPriority? {
        if (!terrainReady()) return TerrainRefreshPriority(TerrainRefreshUrgency.CRITICAL_BOUNDARY, 0.0)
        val deadline = refreshDeadlineSeconds() ?: return null
        val urgency = when {
            deadline <= 0.25 -> TerrainRefreshUrgency.CRITICAL_BOUNDARY
            deadline <= 0.85 -> TerrainRefreshUrgency.HIGH_SPEED_APPROACH
            else -> TerrainRefreshUrgency.NORMAL_SHIFT
        }
        return TerrainRefreshPriority(urgency, deadline.coerceAtLeast(0.0))
    }
    fun samplePublishedTerrain(world: Level, force: Boolean = false)
}

/**
 * Read-only diagnostics contract consumed by [TrackedTerrainDebugService]
 * (`/sbwtest bt show|hide|status`) for both rigid-body and multibody tracked vehicles.
 */
interface TrackedDebugInspectable {
    fun terrainDebugMesh(): TrackedTerrainDebugMesh?
    fun terrainDebugEpoch(): Long
    fun terrainInstalledHash(): Long
    fun terrainRampCount(): Int
    fun terrainReady(): Boolean
    fun collisionDebugSnapshot(): TrackedCollisionDebug.Snapshot?
    fun debugSupportSummary(): String
    fun beltBottomPieces(): Map<TrackedSide, Int> = emptyMap()
    fun beltWorstPinGaps(): Map<TrackedSide, Double> = emptyMap()
}

/**
 * Manages the per-vehicle local Bullet terrain mesh (with [TrackedTerrainMeshPlanner]
 * planar ramps) for an articulated ground vehicle: [AnimatedBeltRuntime] and the wheeled
 * [com.atsuishio.superbwarfare.physics.wheeled.WheeledTreeRuntime].
 *
 * Keeps a world-space surface until coverage or section revisions change.
 * [RampGate] checks new material against the current running gear, including
 * when a previously obstructed surface becomes usable.
 */
internal class TrackedLocalTerrainController(
    private val level: PhysicsLevel,
    host: PhysicsHost,
    private val vehicleId: String,
    private val terrain: CompiledTerrain,
    private val envelope: TerrainEnvelope,
    private val regionRequestId: Long,
    private val onMeshReplaced: () -> Unit = {},
) : TrackedLocalTerrainParticipant {

    private data class TerrainPose(
        val center: Vec3,
        val forwardX: Double,
        val forwardZ: Double,
        val velX: Double,
        val velZ: Double,
        val climbVelY: Double,
        val driveInput: Double,
        val pivotDirection: Int,
        val up: Vec3,
        val stamp: SubstepStamp?,
    )

    private val proxy = TrackedTerrainMeshProxyRuntime(
        level = level,
        host = host,
        vehicleId = vehicleId,
        wheelTerrainContact = true,
    )

    private val active = AtomicBoolean(true)
    private val generation = AtomicLong(1L)
    private val requestId = AtomicLong(0L)
    private val buildQueued = AtomicBoolean(false)
    private val applyQueued = AtomicBoolean(false)
    private val rebuildRequested = AtomicBoolean(false)
    private val terrainEditPending = AtomicBoolean(false)
    private val pendingPlan = AtomicReference<TerrainMeshPlan?>(null)
    private val requestStartedNanos = ConcurrentHashMap<Long, Long>()
    private val poseAxis = org.joml.Vector3f()

    @Volatile private var publishedPose: TerrainPose? = null
    @Volatile private var windowCenter: Vec3? = null
    @Volatile private var installedWindow: AABB? = null
    @Volatile private var installedPlan: TerrainMeshPlan? = null
    @Volatile private var currentSpeedBand: Int = 0
    @Volatile private var lastSpeedBandChangeTick: Long = Long.MIN_VALUE
    @Volatile private var appliedRequestId: Long = -1L
    @Volatile private var ready: Boolean = false
    @Volatile private var retryAtTick: Long = Long.MIN_VALUE
    @Volatile private var buildLatencySeconds = 0.05
    private val maxPreviewShiftM = TrackedTerrainSampler.maxPreviewShift(envelope, terrain)
    @Volatile private var missingReason: String? = null
    private val traceRequests = Integer.getInteger("superbwarfare.physics.traceSteps", 0).coerceIn(0, 3600)
    private var waitingWindow: AABB? = null
    private var waitStartedNanos = 0L
    private var refreshDueNanos = 0L
    private var lastBlockingRequest = Long.MIN_VALUE
    private var lastBlockingInstalled = Long.MIN_VALUE
    private var meshInstalledAtNanos = 0L

    private fun tracing(request: Long) = traceRequests > 0 && request in 0L..traceRequests.toLong()

    /** Physics thread. Pair the first opposing, near-vertical terrain impulse with the mesh actually in use. */
    fun traceBlockingContact(event: PhysicsBodyEvent.ResolvedContact) {
        if (traceRequests == 0) return
        val request = requestId.get()
        if (!tracing(request) || (request == lastBlockingRequest && appliedRequestId == lastBlockingInstalled) ||
            event.other.collisionGroup and TrackedTerrainCollision.TERRAIN_MESH == 0) return
        val pose = publishedPose ?: return
        val contact = event.snapshot
        if (contact.normalImpulse <= 0f || abs(contact.normal.y) >= 0.40 ||
            pose.velX * contact.normal.x + pose.velZ * contact.normal.z >= -0.05) return
        lastBlockingRequest = request
        lastBlockingInstalled = appliedRequestId
        Mod.LOGGER.info(
            "[ground-mesh] region={} request={} installed={} stage=first-opposing-contact atNs={} stamp={} point={} normal={} impulseNs={}",
            regionRequestId, request, appliedRequestId, System.nanoTime(), contact.substepStamp,
            contact.point, contact.normal, contact.normalImpulse,
        )
    }

    private fun traceInstall(plan: TerrainMeshPlan, result: String) {
        if (tracing(plan.requestId)) {
            val pose = publishedPose
            Mod.LOGGER.info("[ground-mesh] region={} request={} stage={} atNs={} stamp={} hash={} ramps={} poseStamp={} center={}",
                regionRequestId, plan.requestId, result, System.nanoTime(), level.substepStamp,
                plan.contentHash, plan.rampCount, pose?.stamp, pose?.center)
        }
    }

    /** Live world-space triangle surface installed in Bullet; physics thread only. */
    fun installedSurface(): TrackedTerrainSurface? = proxy.installedSurface()

    private val faceNormalScratch = Vector3f()

    /**
     * Eliminate ghost tilted normals on internal coplanar mesh seams (1x1 m flat block
     * boundaries, triangle diagonals, 4x4 m tile seams, internal planar ramp diagonals)
     * while preserving real convex ridges and vertical wall contacts. Physics thread only.
     */
    fun adjustInternalEdgeContact(other: PhysicsCollisionObject, pointId: Long, terrainIsB: Boolean): Float =
        adjustInternalEdgeAndReadNormal(other, pointId, terrainIsB, null)

    /**
     * 合并内接缝修正与接触法线读取：若 [outUnitNormalOnB] 非空，顺带写入修正后的归一化 `normalWorldOnB`，
     * 省去调用方重复调用 `ManifoldPoints.getNormalWorldOnB`；平坦共面地面且法线已朝上时零索引查询直接完成。
     */
    fun adjustInternalEdgeAndReadNormal(
        other: PhysicsCollisionObject,
        pointId: Long,
        terrainIsB: Boolean,
        outUnitNormalOnB: Vector3f?,
    ): Float {
        val surface = proxy.installedSurface()
        if (surface == null) {
            if (outUnitNormalOnB != null) {
                ManifoldPoints.getNormalWorldOnB(pointId, outUnitNormalOnB)
                val len = outUnitNormalOnB.length()
                if (len > 1.0e-6f) outUnitNormalOnB.divideLocal(len) else outUnitNormalOnB.zero()
            }
            return 0f
        }
        if (surface.isUniformFlat && outUnitNormalOnB != null) {
            ManifoldPoints.getNormalWorldOnB(pointId, outUnitNormalOnB)
            val len = outUnitNormalOnB.length()
            if (len > 1.0e-6f) {
                outUnitNormalOnB.divideLocal(len)
                val sign = if (terrainIsB) 1f else -1f
                if (outUnitNormalOnB.y * sign >= FACE_ALIGNED_COS) {
                    return 1.0f
                }
            } else {
                outUnitNormalOnB.zero()
                return 0f
            }
        }
        val triIndex = if (terrainIsB) ManifoldPoints.getIndex1(pointId) else ManifoldPoints.getIndex0(pointId)
        val faceNormal = faceNormalScratch
        if (!proxy.triangleNormal(other, triIndex, faceNormal)) {
            if (outUnitNormalOnB != null) {
                ManifoldPoints.getNormalWorldOnB(pointId, outUnitNormalOnB)
                val len = outUnitNormalOnB.length()
                if (len > 1.0e-6f) outUnitNormalOnB.divideLocal(len) else outUnitNormalOnB.zero()
            }
            return 0f
        }
        adjustInternalEdgeContact(faceNormal, surface, pointId, terrainIsB, outUnitNormalOnB)
        return faceNormal.y
    }

    fun terrainDebugMesh(): TrackedTerrainDebugMesh? = proxy.debugMesh
    fun terrainDebugEpoch(): Long = proxy.debugEpoch
    fun terrainInstalledHash(): Long = proxy.installedHash
    fun terrainRampCount(): Int = proxy.rampCount
    fun terrainTriangleCount(): Int = proxy.triangleCount
    fun terrainWallQuadCount(): Int = proxy.wallQuadCount
    fun terrainMissingReason(): String? = missingReason

    override fun belongsTo(world: Level): Boolean = level.mcLevel === world
    override fun terrainReady(): Boolean = ready && active.get()

    /**
     * Install the bootstrap plan built before multibody placement so the very first
     * solved step already has a complete local mesh and ramp surface. Physics thread only.
     */
    fun installInitialPlan(
        plan: TerrainMeshPlan,
        window: AABB,
        center: Vec3,
        rotation: Quaternionf,
        velocity: Vec3,
        driveInput: Double,
        pivotDirection: Int,
    ): TerrainMeshInstallResult {
        level.assertPhysicsThread()
        val pose = terrainPose(center, rotation, velocity, driveInput, pivotDirection)
        publishedPose = pose
        windowCenter = TrackedTerrainSampler.centerOf(window, envelope, terrain)
        val gen = plan.runtimeGeneration
        generation.set(gen)
        requestId.set(plan.requestId)
        val revision = plan.terrainRevision ?: return TerrainMeshInstallResult.REJECTED
        val installed = level.terrainManager.withRevisionToken(window, revision) {
            proxy.install(
                plan = plan,
                expectedRequestId = plan.requestId,
                expectedGeneration = gen,
                currentRevision = revision,
                beforeInstall = { active.get() },
            )
        } ?: TerrainMeshInstallResult.REJECTED
        if (installed != TerrainMeshInstallResult.REJECTED) {
            appliedRequestId = plan.requestId
            if (tracing(appliedRequestId)) meshInstalledAtNanos = System.nanoTime()
            installedWindow = window
            installedPlan = plan
            currentSpeedBand = plan.rampSpeedBand.coerceIn(0, RampGate.RAMP_SPEED_BANDS)
            lastSpeedBandChangeTick = Long.MIN_VALUE
            ready = true
            missingReason = null
            TrackedTerrainAutoSampler.register(this)
        }
        traceInstall(plan, installed.name)
        return installed
    }

    /** Publish the integrated pose before the next native mesh commit. Physics thread only. */
    fun publishSolvedPose(center: Vec3, rotation: Quaternionf, velocity: Vec3, driveInput: Double, pivotDirection: Int) {
        val previous = publishedPose
        val pose = terrainPose(center, rotation, velocity, driveInput, pivotDirection)
        publishedPose = pose
        if (previous != null && meshInstalledAtNanos != 0L && tracing(appliedRequestId)) {
            traceRampArrival(previous, pose)
        }
    }

    /** Trace the first wheel envelope crossing the toe, using the installed geometry and solved poses. */
    private fun traceRampArrival(previous: TerrainPose, pose: TerrainPose) {
        if (hypot(pose.velX, pose.velZ) <= 0.05) return
        for (ramp in installedPlan?.ramps.orEmpty()) {
            val alongX = ramp.direction == RampDirection.EAST || ramp.direction == RampDirection.WEST
            val sign = if (ramp.direction == RampDirection.EAST || ramp.direction == RampDirection.SOUTH) 1.0 else -1.0
            if (sign * (if (alongX) pose.velX else pose.velZ) <= 0.05) continue
            fun extent(state: TerrainPose, xAxis: Boolean, side: Double): Double {
                val z = side * (if (xAxis) state.forwardX else state.forwardZ)
                val x = side * (if (xAxis) state.forwardZ else -state.forwardX)
                val center = if (xAxis) state.center.x else state.center.z
                return side * center + maxOf(z * envelope.minZ, z * envelope.maxZ) +
                    maxOf(x * envelope.minX, x * envelope.maxX)
            }
            val toe = sign * (if (alongX) ramp.lowX else ramp.lowZ)
            if (extent(previous, alongX, sign) >= toe || extent(pose, alongX, sign) < toe) continue
            if (extent(pose, !alongX, 1.0) < ramp.lateralMin || -extent(pose, !alongX, -1.0) > ramp.lateralMax) continue
            val now = System.nanoTime()
            Mod.LOGGER.info("[ground-mesh] region={} request={} stage=ramp-arrival atNs={} leadNs={} stamp={} toe={} direction={}",
                regionRequestId, appliedRequestId, now, now - meshInstalledAtNanos, pose.stamp, toe * sign, ramp.direction)
        }
    }

    private fun terrainPose(center: Vec3, rotation: Quaternionf, velocity: Vec3, driveInput: Double, pivotDirection: Int): TerrainPose {
        rotation.transformPositiveZ(poseAxis)
        val forwardX = poseAxis.x.toDouble()
        val forwardZ = poseAxis.z.toDouble()
        rotation.transformPositiveY(poseAxis)
        val up = Vec3(poseAxis.x.toDouble(), poseAxis.y.toDouble(), poseAxis.z.toDouble())
        val climbVy = if (velocity.y.isFinite() && velocity.y > 0.0) velocity.y else 0.0
        return TerrainPose(center, forwardX, forwardZ, velocity.x, velocity.z, climbVy, driveInput, pivotDirection, up, level.substepStamp)
    }

    override fun refreshDeadlineSeconds(): Double? {
        return refreshPriority()?.timeToBoundarySeconds
    }

    override fun refreshPriority(): TerrainRefreshPriority? {
        if (!active.get() || buildQueued.get()) return null
        val pose = publishedPose ?: return null
        val window = installedWindow ?: return TerrainRefreshPriority(TerrainRefreshUrgency.CRITICAL_BOUNDARY, 0.0)
        val installed = installedPlan
        if (!ready || installed == null) return TerrainRefreshPriority(TerrainRefreshUrgency.CRITICAL_BOUNDARY, 0.0)

        val candidateWindow = peekSamplingWindow(pose)
        if (!hasPendingRefreshReason(pose, window, installed, candidateWindow)) {
            return null
        }

        val speed = hypot(pose.velX, pose.velZ)
        val radius = hypot(envelope.halfX, envelope.halfZ) + terrain.stepM
        val dx = if (pose.velX >= 0.0) window.maxX - pose.center.x else pose.center.x - window.minX
        val dz = if (pose.velZ >= 0.0) window.maxZ - pose.center.z else pose.center.z - window.minZ
        val tx = if (abs(pose.velX) < 1.0e-4) Double.POSITIVE_INFINITY else (dx - radius) / abs(pose.velX)
        val tz = if (abs(pose.velZ) < 1.0e-4) Double.POSITIVE_INFINITY else (dz - radius) / abs(pose.velZ)
        val rawTtc = minOf(tx, tz) - buildLatencySeconds
        val ttc = if (rawTtc.isFinite()) rawTtc.coerceAtLeast(0.0) else 2.0

        if (!TrackedTerrainSampler.coversAssembly(window, pose.center, envelope)) {
            return TerrainRefreshPriority(TerrainRefreshUrgency.CRITICAL_BOUNDARY, 0.0)
        }
        if (terrainEditPending.get()) {
            return TerrainRefreshPriority(TerrainRefreshUrgency.LOCAL_BLOCK_EDIT, ttc.coerceAtMost(0.25))
        }
        if (speed >= 0.05 && ttc <= 0.25) {
            return TerrainRefreshPriority(TerrainRefreshUrgency.CRITICAL_BOUNDARY, ttc)
        }
        if (speed >= 6.0 && ttc <= 0.90) {
            return TerrainRefreshPriority(TerrainRefreshUrgency.HIGH_SPEED_APPROACH, ttc)
        }
        return TerrainRefreshPriority(TerrainRefreshUrgency.NORMAL_SHIFT, ttc.coerceAtMost(1.5))
    }

    private fun clearanceGate(window: AABB, pose: TerrainPose, installed: TerrainMeshPlan?): RampGate {
        val band = if (terrain.speedGraded) currentSpeedBand else 0
        val gate = rampGateForMotion(
            window, pose.center, pose.forwardX, pose.forwardZ, pose.velX, pose.velZ,
            envelope, driveInput = pose.driveInput, pivotDirection = pose.pivotDirection, up = pose.up,
            installedRamps = installed?.ramps.orEmpty(), previousSpeedBand = band,
        ).copy(speedBand = band)
        if (installed == null) return gate
        return gate.copy(installedCorners = installed.corners, installedJoins = installed.joins,
            installedBlends = installed.blends, installedPanels = installed.panels)
    }

    /** Game thread: keep the sampling region alive and flag rebuilds when needed. */
    override fun maintainTerrainRequest() {
        if (!active.get()) return
        val pose = publishedPose ?: return
        val window = samplingWindow(pose) ?: return
        level.terrainManager.requestRegion(regionRequestId, window, requireCollisionBodies = false)
        // 离散三档速度梯度滞回更新（<=15 km/h -> 0, 15..40 km/h -> 1, >40 km/h -> 2），
        // 同档位内完全静态，仅在真正跨过滞回阈值且冷却结束后才切档。
        if (terrain.speedGraded) {
            // 计入正向爬升竖直分量还原真实沿坡车速（排除下坠负分量防自由落体误升档），避免爬坡时水平 cos(θ) 投影误降建坡底边档位
            val speed = hypot(hypot(pose.velX, pose.velZ), pose.climbVelY)
            val desiredBand = RampGate.speedBandFor(speed, currentSpeedBand)
            val nowTick = level.tickCount
            if (desiredBand != currentSpeedBand &&
                (lastSpeedBandChangeTick == Long.MIN_VALUE || nowTick - lastSpeedBandChangeTick >= SPEED_BAND_COOLDOWN_TICKS)
            ) {
                currentSpeedBand = desiredBand
                lastSpeedBandChangeTick = nowTick
            }
        }
        // The queued plan already supersedes the installed revision. Once it
        // finishes, compare against the result and detect any later edits.
        if (!ready || buildQueued.get()) return
        val installed = installedWindow
        if (installed == null || !TrackedTerrainSampler.coversAssembly(installed, pose.center, envelope)) {
            rebuildRequested.set(true)
            if (refreshDueNanos == 0L) refreshDueNanos = System.nanoTime()
            return
        }
        val revisionChanged = installedPlan?.terrainRevision != level.terrainManager.revisionTokenAt(window)
        val speedBandChanged = terrain.speedGraded && installedPlan?.rampSpeedBand != currentSpeedBand
        if (revisionChanged) {
            terrainEditPending.set(true)
            rebuildRequested.set(true)
            if (refreshDueNanos == 0L) refreshDueNanos = System.nanoTime()
        } else if (speedBandChanged || !TrackedTerrainSampler.sameWindow(installed, window)) {
            rebuildRequested.set(true)
            if (refreshDueNanos == 0L) refreshDueNanos = System.nanoTime()
        }
    }

    /** Game thread: sample the cached terrain region and queue an async mesh rebuild. */
    override fun samplePublishedTerrain(world: Level, force: Boolean) {
        if (!active.get() || !belongsTo(world)) return
        val pose = publishedPose ?: return
        val now = level.tickCount
        val previous = installedWindow
        val installed = installedPlan
        if (force) rebuildRequested.set(true)
        if (buildQueued.get()) return
        if (!force && now < retryAtTick) return
        if (force) retryAtTick = Long.MIN_VALUE
        if (!force && previous != null && installed != null &&
            !hasPendingRefreshReason(pose, previous, installed, peekSamplingWindow(pose))
        ) {
            level.terrainManager.requestRegion(regionRequestId, previous, requireCollisionBodies = false)
            return
        }
        val window = samplingWindow(pose) ?: return
        level.terrainManager.requestRegion(regionRequestId, window, requireCollisionBodies = false)

        when (val result = level.terrainManager.snapshotRegion(window)) {
            is TerrainRegionSnapshotResult.Missing -> {
                if (waitStartedNanos == 0L) waitStartedNanos = System.nanoTime()
                if (tracing(requestId.get() + 1) && waitingWindow != window) {
                    waitingWindow = window
                    Mod.LOGGER.info("[ground-mesh] region={} stage=waiting atNs={} window={} reason={}",
                        regionRequestId, waitStartedNanos, window, result.reason)
                }
                missingReason = result.reason
                retryAtTick = now + 1L
                if (ready) rebuildRequested.set(true)
            }
            is TerrainRegionSnapshotResult.Ready -> {
                val buildPriority = refreshPriority()
                    ?: TerrainRefreshPriority(TerrainRefreshUrgency.NORMAL_SHIFT, 1.0)
                if (!buildQueued.compareAndSet(false, true)) return
                rebuildRequested.set(false)
                terrainEditPending.set(false)
                val nextRequestId = requestId.incrementAndGet()
                val buildGen = generation.get()
                val submitted = System.nanoTime()
                val started = when {
                    refreshDueNanos > 0L -> refreshDueNanos
                    waitStartedNanos > 0L -> waitStartedNanos
                    else -> submitted
                }
                val trace = tracing(nextRequestId)
                if (trace) {
                    val wait = if (waitStartedNanos > 0L) submitted - waitStartedNanos else 0L
                    Mod.LOGGER.info("[ground-mesh] region={} request={} stage=submitted atNs={} sectionWaitNs={} window={}",
                        regionRequestId, nextRequestId, submitted, wait, window)
                }
                waitingWindow = null
                waitStartedNanos = 0L
                refreshDueNanos = 0L
                missingReason = null
                // An edited riser may have disappeared while its old toe still
                // has a solid floor. Recompute occupied panels on such edits.
                // A window shift alone adds and removes sections without editing them.
                val revisions = result.snapshot.revision.sectionRevisions
                val edited = installed?.terrainRevision?.sectionRevisions?.any { (section, old) ->
                    val current = revisions[section]
                    current != null && current != old
                } == true
                val gate = clearanceGate(window, pose, installed)
                TrackedTerrainAutoSampler.buildAsync(
                    level = level,
                    snapshot = result.snapshot,
                    terrain = terrain,
                    requestId = nextRequestId,
                    runtimeGeneration = buildGen,
                    rampGate = if (edited) gate.copy(retainOccupiedPanels = false) else gate,
                    traceRegionId = if (trace) regionRequestId else null,
                    priority = buildPriority,
                    isStillValid = {
                        active.get() && generation.get() == buildGen && requestId.get() == nextRequestId
                    },
                ) { built ->
                    if (built is TrackedTerrainSampleResult.Ready) {
                        if (active.get() && generation.get() == buildGen) {
                            requestStartedNanos[nextRequestId] = started
                            submitPlan(built.plan)
                        } else {
                            buildQueued.set(false)
                        }
                    } else {
                        missingReason = (built as TrackedTerrainSampleResult.Missing).reason
                        retryAtTick = level.tickCount + RETRY_BACKOFF_TICKS
                        buildQueued.set(false)
                    }
                }
            }
        }
    }

    private fun submitPlan(plan: TerrainMeshPlan) {
        if (!active.get() || plan.runtimeGeneration != generation.get() || plan.requestId <= appliedRequestId) {
            requestStartedNanos.remove(plan.requestId)
            buildQueued.set(false)
            return
        }
        pendingPlan.getAndUpdate { current ->
            if (current == null || current.isSupersededBy(plan)) plan else current
        }
        queueApplyIfNeeded()
    }

    private fun queueApplyIfNeeded() {
        if (!applyQueued.compareAndSet(false, true)) return
        try {
            level.submitTask("tracked animated terrain mesh $vehicleId") {
                try {
                    while (true) {
                        val next = pendingPlan.getAndSet(null) ?: break
                        if (!active.get()) break
                        if (next.runtimeGeneration != generation.get()) continue
                        if (next.requestId <= appliedRequestId) continue
                        val window = next.region.let { AABB(it.minX, it.minY, it.minZ, it.maxX, it.maxY, it.maxZ) }
                        val revision = next.terrainRevision
                        fun coversCurrentAssembly(): Boolean = publishedPose?.let {
                            TrackedTerrainSampler.coversAssembly(window, it.center, envelope)
                        } == true
                        // Only new geometry can intersect the running gear. Recheck after the
                        // asynchronous build, using the pose now on the physics thread.
                        val latest = publishedPose ?: continue
                        if (!coversCurrentAssembly() || revision == null) {
                            traceInstall(next, "rejected-coverage-or-token")
                            requestStartedNanos.remove(next.requestId)
                            missingReason = "stale terrain plan:${next.requestId}"
                            rebuildRequested.set(true)
                            continue
                        }
                        traceInstall(next, "install-start")
                        val installed = level.terrainManager.withRevisionToken(window, revision) {
                            val result = proxy.install(
                                plan = next,
                                expectedRequestId = next.requestId,
                                expectedGeneration = next.runtimeGeneration,
                                currentRevision = revision,
                                beforeInstall = {
                                    coversCurrentAssembly() &&
                                        active.get() &&
                                        generation.get() == next.runtimeGeneration &&
                                        requestId.get() == next.requestId
                                },
                            )
                            if (result != TerrainMeshInstallResult.REJECTED) {
                                val started = requestStartedNanos.remove(next.requestId)
                                appliedRequestId = next.requestId
                                if (tracing(appliedRequestId)) meshInstalledAtNanos = System.nanoTime()
                                installedWindow = window
                                installedPlan = next
                                if (started != null) {
                                    val seconds = (System.nanoTime() - started) / 1.0e9
                                    // Keep a slow observation while subsequent requests converge.
                                    buildLatencySeconds = maxOf(seconds, buildLatencySeconds * 0.90)
                                }
                                ready = true
                                missingReason = null
                                if (result == TerrainMeshInstallResult.REPLACED) {
                                    onMeshReplaced()
                                }
                            }
                            result
                        }
                        traceInstall(next, installed?.name ?: "rejected-revision")
                        if (installed == null || installed == TerrainMeshInstallResult.REJECTED) {
                            requestStartedNanos.remove(next.requestId)
                            rebuildRequested.set(true)
                            continue
                        }
                        if (installed == TerrainMeshInstallResult.REPLACED) {
                            Mod.LOGGER.debug(
                                "[tracked-terrain-r1] {} installed #{} tris={} ramps={} walls={} region={}",
                                vehicleId, next.requestId, next.triangleCount, next.rampCount,
                                next.wallQuadCount, next.region,
                            )
                        }
                    }
                } finally {
                    applyQueued.set(false)
                    buildQueued.set(false)
                    if (pendingPlan.get() != null && active.get()) {
                        queueApplyIfNeeded()
                    }
                }
            }.whenComplete { _, error ->
                if (error != null) {
                    applyQueued.set(false)
                    buildQueued.set(false)
                    missingReason = "mesh apply failed: ${error.message}"
                    rebuildRequested.set(true)
                }
            }
        } catch (error: Throwable) {
            applyQueued.set(false)
            buildQueued.set(false)
            missingReason = "mesh submit failed: ${error.message}"
        }
    }

    /** Physics thread: remove all installed mesh tiles and unregister from the auto sampler. */
    fun closeNow() {
        level.assertPhysicsThread()
        active.set(false)
        ready = false
        pendingPlan.set(null)
        requestStartedNanos.clear()
        installedPlan = null
        TrackedTerrainAutoSampler.unregister(this)
        proxy.closeNow()
    }

    private fun hasPendingRefreshReason(
        pose: TerrainPose,
        installedWin: AABB,
        installed: TerrainMeshPlan?,
        candidateWindow: AABB?,
    ): Boolean {
        if (!ready || installed == null) return true
        if (rebuildRequested.get() || terrainEditPending.get()) return true
        if (!TrackedTerrainSampler.coversAssembly(installedWin, pose.center, envelope)) return true
        if (terrain.speedGraded && installed.rampSpeedBand != currentSpeedBand) return true
        if (installed.terrainRevision != level.terrainManager.revisionTokenAt(installedWin)) return true
        if (candidateWindow != null && !TrackedTerrainSampler.sameWindow(installedWin, candidateWindow)) return true
        return false
    }

    private fun peekWindowCenterFor(center: Vec3): Vec3 {
        val current = windowCenter
        if (current != null && !TrackedTerrainSampler.wantsRebuild(current, center)) return current
        return TrackedTerrainSampler.snap(center)
    }

    private fun peekSamplingWindow(pose: TerrainPose): AABB? = try {
        val target = TrackedTerrainSampler.predictedCenter(
            pose.center, pose.velX, pose.velZ, buildLatencySeconds, maxPreviewShiftM,
        )
        val proposed = TrackedTerrainSampler.window(peekWindowCenterFor(target), envelope, terrain)
        if (TrackedTerrainSampler.coversAssembly(proposed, pose.center, envelope)) proposed else {
            TrackedTerrainSampler.window(TrackedTerrainSampler.snap(pose.center), envelope, terrain)
        }
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun windowCenterFor(center: Vec3): Vec3 {
        val current = windowCenter
        // 按 REBUILD_DISTANCE (2.0 m) 提前移动采样窗，保留到 COVER_DISTANCE (3.0 m) 的缓冲余量，
        // 避免高速轮式载具（20-30 m/s）在异步重建完成前撞入旧窗边界外的未建坡台阶。
        if (current != null && !TrackedTerrainSampler.wantsRebuild(current, center)) return current
        val next = TrackedTerrainSampler.snap(center)
        windowCenter = next
        return next
    }

    private fun samplingWindow(pose: TerrainPose): AABB? = try {
        val target = TrackedTerrainSampler.predictedCenter(
            pose.center, pose.velX, pose.velZ, buildLatencySeconds, maxPreviewShiftM,
        )
        val proposed = TrackedTerrainSampler.window(windowCenterFor(target), envelope, terrain)
        if (TrackedTerrainSampler.coversAssembly(proposed, pose.center, envelope)) proposed else {
            windowCenter = TrackedTerrainSampler.snap(pose.center)
            TrackedTerrainSampler.window(requireNotNull(windowCenter), envelope, terrain)
        }
    } catch (error: IllegalArgumentException) {
        missingReason = error.message
        null
    }

    companion object {
        private const val RETRY_BACKOFF_TICKS = 4L
        /** 速度档切换最小防抖冷却（4 ticks = 0.20 s），配合宽滞回带彻底杜绝临界车速频繁切档。 */
        private const val SPEED_BAND_COOLDOWN_TICKS = 4L
        /** Tolerance around genuine convex ridges where Bullet's edge normal stays untouched, metres. */
        private const val REAL_RIDGE_TOLERANCE_M = 0.045
        /** Cosine threshold above which a contact normal already matches its triangle face. */
        private const val FACE_ALIGNED_COS = 0.9999f

        /**
         * Snap a tilted ghost internal-edge normal back to the triangle's true outward
         * [faceNormal] when the contact lies away from every genuine convex ridge in [surface].
         *
         * Recomputes `distance1 = (pA - pB) · newNormalWorldOnB` just like Bullet's
         * `btAdjustInternalEdgeContacts`, eliminating high-speed phantom curbs on flat floors
         * and smooth planar ramps without affecting real steps, curbs, walls or ramp crests.
         */
        internal fun adjustInternalEdgeContact(
            faceNormal: Vector3f,
            surface: TrackedTerrainSurface,
            pointId: Long,
            terrainIsB: Boolean,
            outUnitNormalOnB: Vector3f? = null,
        ) {
            val rawNormalOnB = outUnitNormalOnB ?: Vector3f()
            ManifoldPoints.getNormalWorldOnB(pointId, rawNormalOnB)
            val rawLen = rawNormalOnB.length()
            if (rawLen < 1.0e-6f) {
                rawNormalOnB.zero()
                return
            }
            rawNormalOnB.divideLocal(rawLen)
            // Only adjust upward supporting faces (floors & generated ramps); walls stay untouched.
            if (faceNormal.y <= 0.1f) return
            val sign = if (terrainIsB) 1f else -1f
            val dot = (rawNormalOnB.x * faceNormal.x + rawNormalOnB.y * faceNormal.y + rawNormalOnB.z * faceNormal.z) * sign
            if (dot >= FACE_ALIGNED_COS || dot <= 0.0f) return

            val contactOnTerrain = Vector3f()
            if (terrainIsB) {
                ManifoldPoints.getPositionWorldOnB(pointId, contactOnTerrain)
            } else {
                ManifoldPoints.getPositionWorldOnA(pointId, contactOnTerrain)
            }
            // Shift from the lowered mesh triangle to the physical surface height before checking ridges.
            val checkX = contactOnTerrain.x.toDouble() + faceNormal.x.toDouble() * TrackedTerrainMeshProxyRuntime.MESH_MARGIN
            val checkY = contactOnTerrain.y.toDouble() + faceNormal.y.toDouble() * TrackedTerrainMeshProxyRuntime.MESH_MARGIN
            val checkZ = contactOnTerrain.z.toDouble() + faceNormal.z.toDouble() * TrackedTerrainMeshProxyRuntime.MESH_MARGIN
            if (surface.isNearConvexRidge(checkX, checkY, checkZ, REAL_RIDGE_TOLERANCE_M)) return

            val nx = faceNormal.x * sign
            val ny = faceNormal.y * sign
            val nz = faceNormal.z * sign
            val newNormalOnB = Vector3f(nx, ny, nz)
            val posA = Vector3f()
            val posB = Vector3f()
            ManifoldPoints.getPositionWorldOnA(pointId, posA)
            ManifoldPoints.getPositionWorldOnB(pointId, posB)
            // Move the terrain contact point from the curved side of the MESH_MARGIN sphere
            // onto the true face plane: p_face = p_raw + (faceNormal - rawOutward) * MESH_MARGIN.
            val shiftX = (faceNormal.x - rawNormalOnB.x * sign) * TrackedTerrainMeshProxyRuntime.MESH_MARGIN
            val shiftY = (faceNormal.y - rawNormalOnB.y * sign) * TrackedTerrainMeshProxyRuntime.MESH_MARGIN
            val shiftZ = (faceNormal.z - rawNormalOnB.z * sign) * TrackedTerrainMeshProxyRuntime.MESH_MARGIN
            if (terrainIsB) {
                posB.addLocal(shiftX, shiftY, shiftZ)
                ManifoldPoints.setPositionWorldOnB(pointId, posB)
            } else {
                posA.addLocal(shiftX, shiftY, shiftZ)
                ManifoldPoints.setPositionWorldOnA(pointId, posA)
            }
            val newDist = (posA.x - posB.x) * nx +
                (posA.y - posB.y) * ny +
                (posA.z - posB.z) * nz
            ManifoldPoints.setNormalWorldOnB(pointId, newNormalOnB)
            ManifoldPoints.setDistance1(pointId, newDist)
            rawNormalOnB.set(nx, ny, nz)
        }

        fun rampGateFor(
            window: AABB,
            forwardX: Double,
            forwardZ: Double,
            envelope: TerrainEnvelope,
            previousBucket: Int = Int.MIN_VALUE,
        ): RampGate {
            val lateral = maxOf(envelope.halfX, 1.0) + 1.0 + TrackedTerrainSampler.COVER_DISTANCE
            return RampGate.forVehicle(
                originX = (window.minX + window.maxX) * 0.5,
                originZ = (window.minZ + window.maxZ) * 0.5,
                forwardX = forwardX,
                forwardZ = forwardZ,
                lateralHalfWidthM = lateral,
                previousBucket = previousBucket.takeIf { it != Int.MIN_VALUE },
            )
        }

        fun rampGateForMotion(
            window: AABB,
            center: Vec3,
            forwardX: Double,
            forwardZ: Double,
            velX: Double,
            velZ: Double,
            envelope: TerrainEnvelope,
            previousBucket: Int = Int.MIN_VALUE,
            driveInput: Double = 0.0,
            up: Vec3 = Vec3.ZERO,
            installedRamps: List<TerrainRampPlan> = emptyList(),
            previousSpeedBand: Int = 0,
            pivotDirection: Int = 0,
        ): RampGate {
            val lateral = maxOf(envelope.halfX, 1.0) + 1.0
            return RampGate.forVehicleMotion(
                windowOriginX = (window.minX + window.maxX) * 0.5,
                windowOriginZ = (window.minZ + window.maxZ) * 0.5,
                centerX = center.x,
                centerZ = center.z,
                forwardX = forwardX,
                forwardZ = forwardZ,
                velX = velX,
                velZ = velZ,
                envelope = envelope,
                lateralHalfWidthM = lateral,
                previousBucket = previousBucket.takeIf { it != Int.MIN_VALUE },
                driveInput = driveInput,
                centerY = center.y,
                up = up,
                installedRamps = installedRamps,
                previousSpeedBand = previousSpeedBand,
                pivotDirection = pivotDirection,
            )
        }
    }
}
