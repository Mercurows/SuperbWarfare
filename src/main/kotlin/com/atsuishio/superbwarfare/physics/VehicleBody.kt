package com.atsuishio.superbwarfare.physics

import cn.solarmoon.spark_core.api.isChunkTerrainReady
import cn.solarmoon.spark_core.api.physicsLevelOrNull
import cn.solarmoon.spark_core.api.scheduleChunkLoad
import cn.solarmoon.spark_core.physics.body.CollisionGroups
import cn.solarmoon.spark_core.physics.body.onPostPhysicsTick
import cn.solarmoon.spark_core.physics.body.stateOf
import cn.solarmoon.spark_core.util.PPhase
import cn.solarmoon.spark_core.util.Subscription
import com.atsuishio.superbwarfare.Mod
import com.jme3.bullet.collision.shapes.BoxCollisionShape
import com.jme3.bullet.collision.shapes.CompoundCollisionShape
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Matrix3f
import com.jme3.math.Quaternion
import com.jme3.math.Vector3f
import com.simsilica.mathd.Quatd
import com.simsilica.mathd.Vec3d
import net.minecraft.core.SectionPos
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import kotlin.math.floor

/**
 * 物理运行时、实体代码与客户端呈现路径之间交换的不可变位姿样本。
 * 该 DTO 在迁移期间保持稳定。
 */
data class RigidState(
    val frame: Long,
    val sequence: Long,
    val position: Vec3,
    val rotation: Quaternionf,
    val velocity: Vec3,
    val angularVelocity: Vec3,
    val grounded: Boolean,
)

/** 供后续原生物理诊断界面使用的诊断快照结构。 */
data class VehiclePhysicsDiagnostic(
    val frame: Long,
    val waitingForTerrain: Boolean,
    val position: Vec3,
    val velocity: Vec3,
    val rotation: Quaternionf? = null,
    val angularVelocity: Vec3 = Vec3.ZERO,
    val ready: Boolean = false,
    val active: Boolean = false,
    val grounded: Boolean = false,
    val boxes: Int = 0,
    val massKg: Float = 0f,
    val status: String = "",
)

/** 供后续稳定性观察使用的诊断结构。 */
data class VehicleStabilityObservation(
    val samples: Int,
    val maxDisplacement: Double,
    val maxHorizontalSpeed: Double,
    val minSupportContacts: Int,
    val terrainLost: Boolean,
    val maxAngularSpeed: Double = 0.0,
    val maxAngularDelta: Double = 0.0,
    val angularJitterSteps: Int = 0,
)

/**
 * 一次已完成的原生物理采样回读，位于 Minecraft 根坐标系/载具坐标系中。
 * 位置采用 [VehicleEntity] 期望的建模脚点/原点坐标系，而非 Bullet 的质心原点。
 */
internal data class NativeRootSample(
    val position: Vec3,
    val rotation: Quaternionf,
    val linearVelocity: Vec3,
    val angularVelocity: Vec3,
    val grounded: Boolean,
    val active: Boolean,
    val frame: Long,
)

/**
 * 单个服务端专属原生 Spark 根刚体的持有者。
 *
 * 生命周期：
 * 1. 游戏线程规划建模的 `obb_body` 盒体，并等待 Spark 覆盖其足印的地形就绪
 *    （地形按需异步构建）；
 * 2. 在挂接前构造动态 `PhysicsRigidBody`，随后通过物理线程上的 `ALL` 任务调用
 *    `PhysicsWorld.attachBody` 发布；
 * 3. 每个子步的回读在物理线程拷贝到不可变的 volatile 样本中；服务端 tick
 *    只读取该样本；
 * 4. 摘除与释放均通过物理线程任务完成，并且是幂等的。
 *
 * 本类的任何客户端实例都不持有 Bullet 对象。[CLIENT_VIEW] 仅是一个非空哨兵，
 * 用于让准入通过的实体正常 tick 与渲染。
 */
internal class VehicleBody private constructor(
    val entity: com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity?,
    private val serverLevel: ServerLevel?,
    internal var plan: NativeHullPlan?,
    val profile: StaticTurretPhysicsProfile?,
    initialPosition: Vec3,
    initialRotation: Quaternionf,
) {
    @Volatile
    var ready: Boolean = false
        private set

    @Volatile
    var failed: Boolean = false
        private set

    @Volatile
    var closed: Boolean = false
        private set

    @Volatile
    private var sample: NativeRootSample = NativeRootSample(
        position = initialPosition,
        rotation = Quaternionf(initialRotation).normalize(),
        linearVelocity = Vec3.ZERO,
        angularVelocity = Vec3.ZERO,
        grounded = false,
        active = false,
        frame = 0L,
    )

    @Volatile
    private var nativeBody: PhysicsRigidBody? = null

    @Volatile
    private var attached: Boolean = false

    @Volatile
    private var attachQueued: Boolean = false

    @Volatile
    private var status: String = "planning"

    @Volatile
    private var registeredChunks: List<ReadyProbe> = emptyList()

    private var lastTerrainScheduleTick: Long = Long.MIN_VALUE
    @Volatile
    private var disposalSubscription: Subscription? = null

    /** 串行化游戏线程的关闭操作与工作线程的挂接发布。 */
    private val lifecycleLock = Any()

    val attachedNative: Boolean get() = attached
    val currentStatus: String get() = status
    val currentSample: NativeRootSample get() = sample
    val ownedLevel: ServerLevel? get() = serverLevel

    private data class ReadyProbe(val chunk: ChunkPos, val yMin: Double, val yMax: Double)

    private val initialRootPosition: Vec3 = initialPosition
    private val initialRootRotation: Quaternionf = Quaternionf(initialRotation).normalize()

    /** 实体保持准入期间，每个服务端 tick 调用一次。 */
    fun poll(level: ServerLevel) {
        if (closed || ready || failed || attachQueued) return
        val physics = level.physicsLevelOrNull
        if (physics == null || physics.isTaskOfficeClosed) {
            status = "waiting-for-spark-physics-level"
            return
        }
        val hull = plan
        if (hull == null) {
            status = "waiting-for-obb_body"
            return
        }
        val probes = registeredChunks
        if (probes.isEmpty()) {
            val built = buildTerrainProbes(level, hull)
            registeredChunks = built
            lastTerrainScheduleTick = Long.MIN_VALUE
            if (built.isEmpty()) {
                failed = true
                status = "invalid-terrain-footprint"
                return
            }
        }
        val activeProbes = registeredChunks
        val now = level.gameTime
        if (lastTerrainScheduleTick == Long.MIN_VALUE || now - lastTerrainScheduleTick >= TERRAIN_RESCHEDULE_TICKS) {
            for (probe in activeProbes) {
                level.scheduleChunkLoad(
                    probe.chunk,
                    probe.yMin,
                    probe.yMax,
                    delayTicks = 0,
                    holdTicks = TERRAIN_HOLD_PHYSICS_STEPS,
                )
            }
            lastTerrainScheduleTick = now
        }
        if (!activeProbes.all { level.isChunkTerrainReady(it.chunk, it.yMin, it.yMax) }) {
            status = "waiting-for-terrain"
            return
        }

        // 在所属服务端线程上于世界外构造，再到 Spark 工作线程发布。stateOf(body)
        // 在这里（服务端线程）初始化，确保线程受限的位姿缓存绝不会首次由工作线程
        // 创建。
        val native = try {
            buildNativeBody(hull, profile ?: return).also(::stateOf)
        } catch (t: Throwable) {
            Mod.LOGGER.error("[SBW physics] failed to construct Mk42 native root", t)
            failed = true
            status = "construction-failed"
            return
        }
        nativeBody = native
        attachQueued = true
        status = "attaching"
        physics.submitImmediateTask(PPhase.ALL) {
            var added = false
            var published = false
            var subscription: Subscription? = null
            try {
                val cancel = synchronized(lifecycleLock) {
                    closed || entity?.isRemoved == true || entity?.level() !== level
                }
                if (cancel) {
                    synchronized(lifecycleLock) {
                        if (!closed) status = "attach-cancelled"
                    }
                    return@submitImmediateTask
                }
                val world = physics.world
                world.attachBody(native)
                added = true
                // 成功加入世界后再订阅；此时位于物理线程，且每次 world.update()
                // 都会在求解器步进后触发 post-tick。
                subscription = native.onPostPhysicsTick {
                    capture(native, physics.tickCount.toLong())
                }
                val attachSample = sampleAtAttach(native, hull)
                synchronized(lifecycleLock) {
                    if (!closed) {
                        attached = true
                        disposalSubscription = subscription
                        sample = attachSample
                        status = "running"
                        ready = true
                        published = true
                    }
                }
                if (!published) {
                    // 本次挂接在途时 close() 到达。关闭路径可能已经排入摘除任务；
                    // 这里的回滚使在途场景保持确定性，即使那个任务尚未运行。
                    disposeNativeBody(native, physics, subscription, attempt = 0, announce = false)
                    return@submitImmediateTask
                }
                Mod.LOGGER.info(
                    "[SBW physics] attached Mk42 root body: entityId={}, massKg={}, hullBoxes={}, comLocal=({}, {}, {}), collisionGroup=PHYSICS_BODY, collideWith=TERRAIN|PHYSICS_BODY, terrainChunks={}",
                    entity?.id,
                    hull.massKg,
                    hull.boxes.size,
                    "%.4f".format(LocaleHolder.ROOT, hull.massCenter.x),
                    "%.4f".format(LocaleHolder.ROOT, hull.massCenter.y),
                    "%.4f".format(LocaleHolder.ROOT, hull.massCenter.z),
                    registeredChunks.size,
                )
            } catch (t: Throwable) {
                if (!published) {
                    subscription?.dispose()
                    if (added) {
                        disposeNativeBody(native, physics, subscription, attempt = 0, announce = false)
                    }
                    synchronized(lifecycleLock) {
                        disposalSubscription = null
                        nativeBody = null
                        attached = false
                        ready = false
                        status = if (closed) "closed" else "attach-failed"
                        if (!closed) failed = true
                    }
                }
                Mod.LOGGER.error("[SBW physics] failed to attach Mk42 native root", t)
            }
        }
    }

    /**
     * 释放原生所有权。可重复调用，且同时覆盖 [VehicleEntity.remove] 与
     * `EntityLeaveLevelEvent`。
     */
    fun close() {
        val native: PhysicsRigidBody
        val physics: cn.solarmoon.spark_core.physics.level.PhysicsLevel?
        synchronized(lifecycleLock) {
            if (closed) return
            closed = true
            ready = false
            status = "closed"
            native = nativeBody ?: return
            nativeBody = null
            physics = serverLevel?.physicsLevelOrNull
        }
        if (physics == null || physics.isTaskOfficeClosed) {
            disposalSubscription = null
            attached = false
            return
        }
        val subscription = disposalSubscription
        physics.submitImmediateTask(PPhase.ALL) {
            disposeNativeBody(native, physics, subscription, attempt = 0, announce = true)
        }
    }

    /**
     * 物理线程上的摘除/回滚。失败会在下一个物理步重试（有次数上限），而不是
     * 丢弃对已挂接刚体的唯一引用。对同一个原生体可安全重复调用。
     */
    private fun disposeNativeBody(
        native: PhysicsRigidBody,
        physics: cn.solarmoon.spark_core.physics.level.PhysicsLevel,
        subscription: Subscription?,
        attempt: Int,
        announce: Boolean,
    ) {
        try {
            subscription?.dispose()
        } catch (_: Throwable) {
            // 订阅可能已被重叠的 close 释放。
        }
        if (disposalSubscription === subscription) disposalSubscription = null
        try {
            val wasInWorld = native.isInWorld
            if (wasInWorld) physics.world.detachBody(native)
            attached = false
            if (wasInWorld && announce) {
                Mod.LOGGER.info("[SBW physics] detached Mk42 root body: entityId={}", entity?.id)
            }
        } catch (t: Throwable) {
            Mod.LOGGER.error(
                "[SBW physics] failed to detach Mk42 native root (attempt {})",
                attempt + 1,
                t,
            )
            if (attempt < MAX_DETACH_RETRIES && !physics.isTaskOfficeClosed) {
                physics.submitDelayedTask(
                    "sbw_b1_detach_${System.identityHashCode(native)}_${attempt + 1}",
                    PPhase.ALL,
                    1,
                ) {
                    disposeNativeBody(native, physics, subscription, attempt + 1, announce)
                }
            }
        }
    }

    /** 服务端线程上的施力请求入口。所有原生状态变更都会转交 Spark 执行。 */
    fun submitPhysics(description: String, action: (PhysicsRigidBody, NativeRootSample) -> Unit) {
        if (closed) return
        val native = nativeBody ?: return
        if (!ready) return
        val physics = serverLevel?.physicsLevelOrNull ?: return
        if (physics.isTaskOfficeClosed) return
        physics.submitImmediateTask(PPhase.ALL) {
            if (closed && !attached) return@submitImmediateTask
            try {
                action(native, sample)
            } catch (t: Throwable) {
                Mod.LOGGER.error("[SBW physics] native request '{}' failed", description, t)
            }
        }
    }

    private fun buildTerrainProbes(level: ServerLevel, hull: NativeHullPlan): List<ReadyProbe> {
        val rot = initialRootRotation
        var minX = Double.POSITIVE_INFINITY
        var maxX = Double.NEGATIVE_INFINITY
        var minY = Double.POSITIVE_INFINITY
        var maxY = Double.NEGATIVE_INFINITY
        var minZ = Double.POSITIVE_INFINITY
        var maxZ = Double.NEGATIVE_INFINITY
        for (box in hull.boxes) {
            val world = rot.rotate(Vec3(box.center.x, box.center.y, box.center.z))
            val cx = initialRootPosition.x + world.x
            val cy = initialRootPosition.y + world.y
            val cz = initialRootPosition.z + world.z
            val r = box.halfExtents.length()
            if (!cx.isFinite() || !cy.isFinite() || !cz.isFinite() || !r.isFinite()) return emptyList()
            minX = minOf(minX, cx - r); maxX = maxOf(maxX, cx + r)
            minY = minOf(minY, cy - r); maxY = maxOf(maxY, cy + r)
            minZ = minOf(minZ, cz - r); maxZ = maxOf(maxZ, cz + r)
        }
        if (!minX.isFinite() || !maxX.isFinite() || !minY.isFinite() || !maxY.isFinite() ||
            !minZ.isFinite() || !maxZ.isFinite() || maxX - minX > 16.0 || maxZ - minZ > 16.0
        ) return emptyList()

        val yMin = floor(minY - 1.0)
        val yMax = floor(maxY + 1.0)
        val minChunkX = SectionPos.blockToSectionCoord(floor(minX - 0.5).toInt())
        val maxChunkX = SectionPos.blockToSectionCoord(floor(maxX + 0.5).toInt())
        val minChunkZ = SectionPos.blockToSectionCoord(floor(minZ - 0.5).toInt())
        val maxChunkZ = SectionPos.blockToSectionCoord(floor(maxZ + 0.5).toInt())
        val result = ArrayList<ReadyProbe>()
        for (cx in minChunkX..maxChunkX) {
            for (cz in minChunkZ..maxChunkZ) {
                result += ReadyProbe(ChunkPos(cx, cz), yMin, yMax)
            }
        }
        return result
    }

    private fun buildNativeBody(hull: NativeHullPlan, profile: StaticTurretPhysicsProfile): PhysicsRigidBody {
        val com = hull.massCenter
        val compound = CompoundCollisionShape(hull.boxes.size)
        for (box in hull.boxes) {
            val half = box.halfExtents
            val center = box.center
            val child = BoxCollisionShape(
                half.x.toFloat(),
                half.y.toFloat(),
                half.z.toFloat(),
            )
            val rotation = Quaternion(
                box.rotation.x.toFloat(),
                box.rotation.y.toFloat(),
                box.rotation.z.toFloat(),
                box.rotation.w.toFloat(),
            )
            val qLen = rotation.x * rotation.x + rotation.y * rotation.y + rotation.z * rotation.z + rotation.w * rotation.w
            if (!rotation.x.isFinite() || !rotation.y.isFinite() || !rotation.z.isFinite() || !rotation.w.isFinite() ||
                qLen < 1.0e-8f
            ) rotation.set(0f, 0f, 0f, 1f)
            rotation.normalizeLocal()
            val matrix = Matrix3f()
            rotation.toRotationMatrix(matrix)
            val offset = Vector3f(
                (center.x - com.x).toFloat(),
                (center.y - com.y).toFloat(),
                (center.z - com.z).toFloat(),
            )
            compound.addChildShape(child, offset, matrix)
        }

        val native = PhysicsRigidBody(compound, profile.massKg)
        native.name = "sbw_b1_mk42_root"
        native.collisionGroup = CollisionGroups.PHYSICS_BODY
        native.collideWithGroups = CollisionGroups.TERRAIN or CollisionGroups.PHYSICS_BODY
        native.friction = profile.friction
        native.restitution = profile.restitution
        native.setDamping(profile.linearDamping, profile.angularDamping)
        native.setSleepingThresholds(profile.linearSleepingThreshold, profile.angularSleepingThreshold)
        native.setEnableSleep(true)
        if (profile.ccdMotionThreshold > 0f) {
            native.ccdMotionThreshold = profile.ccdMotionThreshold
            native.ccdSweptSphereRadius = profile.ccdSweptSphereRadius
        }
        // 刚体原点位于壳体体积加权质心。实体根原点相对刚体原点沿其局部坐标系
        // 反向偏移 massCenter，读回样本时用 location - q * massCenter 还原。
        val bodyPos = initialRootPosition.add(initialRootRotation.rotate(Vec3(com.x, com.y, com.z)))
        native.setPhysicsLocationDp(Vec3d(bodyPos.x, bodyPos.y, bodyPos.z))
        native.setPhysicsRotation(
            Quaternion(
                initialRootRotation.x,
                initialRootRotation.y,
                initialRootRotation.z,
                initialRootRotation.w,
            )
        )
        return native
    }

    private fun sampleAtAttach(native: PhysicsRigidBody, hull: NativeHullPlan): NativeRootSample {
        val loc = native.getPhysicsLocationDp(Vec3d())
        val rot = native.getPhysicsRotationDp(Quatd())
        return sampleFrom(native, loc, rot, hull, frame = 0L)
    }

    /** 在 Spark 物理线程上、一次完整的 world.update() 之后运行。 */
    private fun capture(native: PhysicsRigidBody, frame: Long) {
        if (closed) return
        val hull = plan ?: return
        val loc = native.getPhysicsLocationDp(Vec3d())
        val rot = native.getPhysicsRotationDp(Quatd())
        sample = sampleFrom(native, loc, rot, hull, frame)
    }

    private fun sampleFrom(
        native: PhysicsRigidBody,
        location: Vec3d,
        rotation: Quatd,
        hull: NativeHullPlan,
        frame: Long,
    ): NativeRootSample {
        val q = Quaternionf(rotation.x.toFloat(), rotation.y.toFloat(), rotation.z.toFloat(), rotation.w.toFloat())
        if (!q.isFinite || q.lengthSquared() < 1.0e-8f) q.identity()
        q.normalize()
        val localCom = hull.massCenter
        val rotatedCom = q.rotate(Vec3(localCom.x, localCom.y, localCom.z))
        val root = Vec3(
            location.x - rotatedCom.x.toDouble(),
            location.y - rotatedCom.y.toDouble(),
            location.z - rotatedCom.z.toDouble(),
        )
        val lin = native.getLinearVelocityDp(Vec3d())
        val ang = native.getAngularVelocityDp(Vec3d())
        val finite = root.x.isFinite() && root.y.isFinite() && root.z.isFinite() &&
            lin.x.isFinite() && lin.y.isFinite() && lin.z.isFinite() &&
            ang.x.isFinite() && ang.y.isFinite() && ang.z.isFinite()
        if (!finite) return sample.copy(frame = frame)
        // Spark 在每个物理 tick 开始时清除 `isColliding`，仅当窄相位接触被处理后
        // 才重新置位。已稳定的休眠刚体不会收到新的接触流形，因此在原生根回读的
        // 地面标志中把“休眠”视为有支撑：受重力载荷的刚体在自由落体时不可能
        // 进入 Bullet 的休眠岛。
        val supported = native.isColliding || !native.isActive
        return NativeRootSample(
            position = root,
            rotation = q,
            linearVelocity = Vec3(lin.x, lin.y, lin.z),
            angularVelocity = Vec3(ang.x, ang.y, ang.z),
            grounded = supported,
            active = native.isActive,
            frame = frame,
        )
    }

    private object LocaleHolder {
        val ROOT: java.util.Locale = java.util.Locale.ROOT
    }

    companion object {
        private const val TERRAIN_HOLD_PHYSICS_STEPS = 1200
        private const val TERRAIN_RESCHEDULE_TICKS = 40L
        private const val MAX_DETACH_RETRIES = 3

        /** 非空的 tick/渲染准入哨兵，不持有任何原生状态。 */
        val CLIENT_VIEW: VehicleBody = VehicleBody(
            entity = null,
            serverLevel = null,
            plan = null,
            profile = null,
            initialPosition = Vec3.ZERO,
            initialRotation = Quaternionf(),
        )

        fun createServer(
            entity: com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity,
            level: ServerLevel,
            plan: NativeHullPlan,
            profile: StaticTurretPhysicsProfile,
            position: Vec3,
            rotation: Quaternionf,
        ): VehicleBody = VehicleBody(entity, level, plan, profile, position, rotation)
    }
}
