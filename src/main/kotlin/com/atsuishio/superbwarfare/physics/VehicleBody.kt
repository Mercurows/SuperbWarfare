package com.atsuishio.superbwarfare.physics

import cn.solarmoon.spark_core.api.isChunkTerrainReady
import cn.solarmoon.spark_core.api.physicsLevelOrNull
import cn.solarmoon.spark_core.api.scheduleChunkLoad
import cn.solarmoon.spark_core.physics.PhysicsHost
import cn.solarmoon.spark_core.physics.body.CollisionGroups
import cn.solarmoon.spark_core.physics.body.onPostPhysicsTick
import cn.solarmoon.spark_core.physics.body.owner
import cn.solarmoon.spark_core.physics.body.stateOf
import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import cn.solarmoon.spark_core.util.PPhase
import cn.solarmoon.spark_core.util.Subscription
import com.atsuishio.superbwarfare.Mod
import com.jme3.bullet.collision.shapes.BoxCollisionShape
import com.jme3.bullet.collision.shapes.CompoundCollisionShape
import com.jme3.bullet.joints.New6Dof
import com.jme3.bullet.joints.motors.MotorParam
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
import org.joml.Quaterniond
import org.joml.Quaternionf
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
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

/** 供原生物理诊断界面使用的诊断快照结构。 */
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
    val bodies: Int = 0,
    val joints: Int = 0,
    val turretYawRad: Float = Float.NaN,
    val barrelPitchRad: Float = Float.NaN,
    val pitchNativeXRad: Float = Float.NaN,
    val yawNativeYRad: Float = Float.NaN,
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

/** 从原生父子刚体变换读出的关节角，弧度；正俯仰使炮口下压。 */
internal data class NativeMountSample(
    val frame: Long,
    val turretYawRad: Float,
    val barrelPitchRad: Float,
    /** `New6Dof.getAngles` 的 X（俯仰）原始值，仅用于标定方向。 */
    val pitchNativeXRad: Float = 0f,
    /** `New6Dof.getAngles` 的 Y（偏航）原始值，仅用于标定方向。 */
    val yawNativeYRad: Float = 0f,
)

/**
 * 单个服务端专属原生 Spark 炮台装配。
 *
 * 生命周期：
 * 1. 游戏线程按静态计划等待覆盖全部碰撞盒的地形就绪；
 * 2. 地形就绪后构造车体、偏航炮塔、俯仰架三个动态刚体及两个 `New6Dof`；
 * 3. 物理线程发布刚体与关节，直接配置原生旋转伺服的力矩/角速度上限和目标；
 * 4. 每个子步结束时回读根位姿以及从真实父子变换提取的 yaw/pitch；
 * 5. 关闭时先移除两个关节，再摘除子刚体与根体，全程幂等。
 *
 * 客户端实例不持有任何 Bullet 对象；[CLIENT_VIEW] 仅作为 tick/渲染准入哨兵。
 */
internal class VehicleBody private constructor(
    val entity: com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity?,
    private val serverLevel: ServerLevel?,
    private val mountPlan: NativeTurretMountPlan?,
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

    internal val plan: NativeHullPlan? get() = mountPlan?.hull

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
    private var mountSample: NativeMountSample = NativeMountSample(
        frame = 0L,
        turretYawRad = mountPlan?.initialYawRad ?: 0f,
        barrelPitchRad = mountPlan?.initialPitchRad ?: 0f,
    )

    @Volatile
    private var nativeMount: NativeMountSet? = null

    @Volatile
    private var attached: Boolean = false

    @Volatile
    private var attachQueued: Boolean = false

    @Volatile
    private var status: String = "planning"

    @Volatile
    private var registeredChunks: List<ReadyProbe> = emptyList()

    @Volatile
    private var requestedYawRad: Float = mountPlan?.initialYawRad ?: 0f

    @Volatile
    private var requestedPitchRad: Float = mountPlan?.initialPitchRad ?: 0f

    @Volatile
    private var servoCommandInitialized: Boolean = false

    private var lastTerrainScheduleTick: Long = Long.MIN_VALUE
    @Volatile
    private var disposalSubscription: Subscription? = null

    /** 串行化游戏线程的关闭操作与工作线程的挂接发布。 */
    private val lifecycleLock = Any()

    val attachedNative: Boolean get() = attached
    val currentStatus: String get() = status
    val currentSample: NativeRootSample get() = sample
    val currentMountSample: NativeMountSample get() = mountSample
    val ownedLevel: ServerLevel? get() = serverLevel
    val yawMaxRateRadPerS: Float get() = mountPlan?.yawMaxRateRadPerS ?: 0f
    val pitchMaxRateRadPerS: Float get() = mountPlan?.pitchMaxRateRadPerS ?: 0f

    private data class ReadyProbe(val chunk: ChunkPos, val yMin: Double, val yMax: Double)

    private data class NativeMountSet(
        val host: AssemblyPhysicsHost,
        val hull: PhysicsRigidBody,
        val turret: PhysicsRigidBody,
        val cradle: PhysicsRigidBody,
        val yawJoint: New6Dof,
        val pitchJoint: New6Dof,
    )

    /** 同一炮台装配共用 owner；Spark 默认让相同 owner 的刚体互不碰撞。 */
    private class AssemblyPhysicsHost(override val physicsLevel: PhysicsLevel) : PhysicsHost {
        override val allPhysicsBodies: MutableMap<String, com.jme3.bullet.collision.PhysicsCollisionObject> =
            LinkedHashMap()
    }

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
        val mount = mountPlan
        if (mount == null) {
            failed = true
            status = "missing-mount-plan"
            return
        }
        val probes = registeredChunks
        if (probes.isEmpty()) {
            val built = buildTerrainProbes(mount)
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
        // 在这里（服务端线程）初始化，确保线程受限的位姿缓存绝不会首次由工作线程创建。
        val built = try {
            buildNativeMount(mount, AssemblyPhysicsHost(physics)).also {
                stateOf(it.hull)
                stateOf(it.turret)
                stateOf(it.cradle)
            }
        } catch (t: Throwable) {
            Mod.LOGGER.error("[SBW physics] failed to construct Mk42 native turret mount", t)
            failed = true
            status = "construction-failed"
            return
        }
        nativeMount = built
        attachQueued = true
        status = "attaching"
        physics.submitImmediateTask(PPhase.ALL) {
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
                world.attachBody(built.hull)
                world.attachBody(built.turret)
                world.attachBody(built.cradle)
                world.addJoint(built.yawJoint)
                world.addJoint(built.pitchJoint)
                configureServo(
                    built.yawJoint,
                    motorIndex = 1,
                    targetRad = mount.initialYawRad,
                    maxTorqueNm = mount.yawMaxTorqueNm,
                    maxRateRadPerS = mount.yawMaxRateRadPerS,
                )
                configureServo(
                    built.pitchJoint,
                    motorIndex = 0,
                    targetRad = mount.initialPitchRad,
                    maxTorqueNm = mount.pitchMaxTorqueNm,
                    maxRateRadPerS = mount.pitchMaxRateRadPerS,
                )
                // 成功加入世界后再订阅；每次 world.update() 在求解器步进后触发 post-tick。
                subscription = built.hull.onPostPhysicsTick {
                    capture(built, mount, physics.tickCount.toLong())
                }
                val attachRootSample = sampleAtAttach(built.hull, mount.hull)
                val attachMountSample = readMountSample(built, mount, frame = 0L)
                synchronized(lifecycleLock) {
                    if (!closed) {
                        attached = true
                        disposalSubscription = subscription
                        sample = attachRootSample
                        mountSample = attachMountSample
                        status = "running"
                        ready = true
                        published = true
                    }
                }
                if (!published) {
                    disposeNativeMount(built, physics, subscription, attempt = 0, announce = false)
                    return@submitImmediateTask
                }
                Mod.LOGGER.info(
                    "[SBW physics] attached Mk42 turret mount: entityId={}, bodies=3, joints=2, massesKg=({}, {}, {}), boxes=({}, {}, {}), yawPivot={}, pitchPivot={}, yawLimitDeg={}, pitchLimitDeg=({}, {}), yawRateRadPerS={}, pitchRateRadPerS={}, yawTorqueNm={}, pitchTorqueNm={}",
                    entity?.id,
                    fmt(mount.hull.massKg),
                    fmt(mount.turret.massKg),
                    fmt(mount.cradle.massKg),
                    mount.hull.boxes.size,
                    mount.turret.boxes.size,
                    mount.cradle.boxes.size,
                    mount.yawPivot,
                    mount.pitchPivot,
                    mount.yawLowerRad?.let { "${fmt(Math.toDegrees(it.toDouble()).toFloat())}..${fmt(Math.toDegrees(mount.yawUpperRad!!.toDouble()).toFloat())}" } ?: "continuous",
                    fmt(Math.toDegrees(mount.pitchLowerRad.toDouble()).toFloat()),
                    fmt(Math.toDegrees(mount.pitchUpperRad.toDouble()).toFloat()),
                    fmt(mount.yawMaxRateRadPerS),
                    fmt(mount.pitchMaxRateRadPerS),
                    fmt(mount.yawMaxTorqueNm),
                    fmt(mount.pitchMaxTorqueNm),
                )
            } catch (t: Throwable) {
                if (!published) {
                    subscription?.dispose()
                    disposeNativeMount(built, physics, subscription, attempt = 0, announce = false)
                    synchronized(lifecycleLock) {
                        disposalSubscription = null
                        nativeMount = null
                        attached = false
                        ready = false
                        status = if (closed) "closed" else "attach-failed"
                        if (!closed) failed = true
                    }
                }
                Mod.LOGGER.error("[SBW physics] failed to attach Mk42 turret mount", t)
            }
        }
    }

    /**
     * 释放原生所有权。可重复调用，且同时覆盖 [VehicleEntity.remove] 与
     * `EntityLeaveLevelEvent`。
     */
    fun close() {
        val mount: NativeMountSet
        val physics: cn.solarmoon.spark_core.physics.level.PhysicsLevel?
        synchronized(lifecycleLock) {
            if (closed) return
            closed = true
            ready = false
            status = "closed"
            mount = nativeMount ?: return
            nativeMount = null
            physics = serverLevel?.physicsLevelOrNull
        }
        if (physics == null || physics.isTaskOfficeClosed) {
            disposalSubscription = null
            attached = false
            return
        }
        val subscription = disposalSubscription
        physics.submitImmediateTask(PPhase.ALL) {
            disposeNativeMount(mount, physics, subscription, attempt = 0, announce = true)
        }
    }

    /**
     * 物理线程上的摘除/回滚。先移除关节再摘刚体；失败会在下一个物理步重试
     * （有次数上限），而不是丢弃对已挂接原资源的唯一引用。
     */
    private fun disposeNativeMount(
        mount: NativeMountSet,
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
            val world = physics.world
            if (world.contains(mount.yawJoint)) world.removeJoint(mount.yawJoint)
            if (world.contains(mount.pitchJoint)) world.removeJoint(mount.pitchJoint)
            for (body in listOf(mount.cradle, mount.turret, mount.hull)) {
                if (body.isInWorld) world.detachBody(body)
            }
            attached = false
            if (announce) {
                Mod.LOGGER.info("[SBW physics] detached Mk42 turret mount: entityId={}", entity?.id)
            }
        } catch (t: Throwable) {
            Mod.LOGGER.error(
                "[SBW physics] failed to detach Mk42 turret mount (attempt {})",
                attempt + 1,
                t,
            )
            if (attempt < MAX_DETACH_RETRIES && !physics.isTaskOfficeClosed) {
                physics.submitDelayedTask(
                    "sbw_mk42_mount_detach_${System.identityHashCode(mount)}_${attempt + 1}",
                    PPhase.ALL,
                    1,
                ) {
                    disposeNativeMount(mount, physics, subscription, attempt + 1, announce)
                }
            }
        }
    }

    /** 服务端线程上的根体施力入口。所有原生状态变更都会转交 Spark 执行。 */
    fun submitPhysics(description: String, action: (PhysicsRigidBody, NativeRootSample) -> Unit) {
        if (closed) return
        val mount = nativeMount ?: return
        if (!ready) return
        val physics = serverLevel?.physicsLevelOrNull ?: return
        if (physics.isTaskOfficeClosed) return
        physics.submitImmediateTask(PPhase.ALL) {
            if (closed && !attached) return@submitImmediateTask
            try {
                action(mount.hull, sample)
            } catch (t: Throwable) {
                Mod.LOGGER.error("[SBW physics] native request '{}' failed", description, t)
            }
        }
    }

    /**
     * 将逻辑瞄准角（弧度）直接写为两个原生旋转伺服的目标。力矩上限、最大角速度与齿轮比
     * 在挂接时一次性设置；这里仅在目标变化时更新 `ServoTarget` 并唤醒装配体。
     */
    fun setServoTarget(yawRad: Float, pitchRad: Float) {
        if (closed || !ready) return
        val plan = mountPlan ?: return
        if (!yawRad.isFinite() || !pitchRad.isFinite()) return
        val targetPitch = pitchRad.coerceIn(plan.pitchLowerRad, plan.pitchUpperRad)
        val targetYaw = if (plan.yawLowerRad == null || plan.yawUpperRad == null) {
            yawRad
        } else {
            yawRad.coerceIn(plan.yawLowerRad, plan.yawUpperRad)
        }
        if (servoCommandInitialized &&
            abs(targetYaw - requestedYawRad) < TARGET_EPSILON_RAD &&
            abs(targetPitch - requestedPitchRad) < TARGET_EPSILON_RAD
        ) return
        requestedYawRad = targetYaw
        requestedPitchRad = targetPitch
        servoCommandInitialized = true
        val mount = nativeMount ?: return
        submitPhysics("turret servo") { _, _ ->
            if (closed) return@submitPhysics
            mount.hull.activate(true)
            mount.turret.activate(true)
            mount.cradle.activate(true)
            // Bullet 这两个自由度的正目标角对应负的右手旋转；取负后物理转动方向与
            // 逻辑 yaw（正偏航）及 pitch（正俯仰压低炮口）同向。
            mount.yawJoint.getRotationMotor(1).set(MotorParam.ServoTarget, -targetYaw)
            mount.pitchJoint.getRotationMotor(0).set(MotorParam.ServoTarget, -targetPitch)
        }
    }

    /** 诊断用：在运行中修改原生伺服的力矩/速度上限，便于现场标定。 */
    fun tuneServo(yawTorqueNm: Float, pitchTorqueNm: Float, yawRateRadPerS: Float, pitchRateRadPerS: Float) {
        if (closed || !ready) return
        if (!yawTorqueNm.isFinite() || !pitchTorqueNm.isFinite() ||
            !yawRateRadPerS.isFinite() || !pitchRateRadPerS.isFinite() ||
            yawTorqueNm <= 0f || pitchTorqueNm <= 0f || yawRateRadPerS <= 0f || pitchRateRadPerS <= 0f
        ) return
        val mount = nativeMount ?: return
        submitPhysics("turret servo tuning") { _, _ ->
            if (closed) return@submitPhysics
            val yawMotor = mount.yawJoint.getRotationMotor(1)
            val pitchMotor = mount.pitchJoint.getRotationMotor(0)
            yawMotor.set(MotorParam.MaxMotorForce, yawTorqueNm)
            pitchMotor.set(MotorParam.MaxMotorForce, pitchTorqueNm)
            yawMotor.set(MotorParam.TargetVelocity, yawRateRadPerS)
            pitchMotor.set(MotorParam.TargetVelocity, pitchRateRadPerS)
            mount.hull.activate(true)
            mount.turret.activate(true)
            mount.cradle.activate(true)
        }
    }

    private fun buildNativeMount(mount: NativeTurretMountPlan, host: AssemblyPhysicsHost): NativeMountSet {
        val hull = buildRigidBody("sbw_mk42_hull", mount.hull, mount.hull.massCenter, host)
        val turret = buildRigidBody("sbw_mk42_turret", mount.turret, mount.turret.massCenter, host)
        val cradle = buildRigidBody("sbw_mk42_cradle", mount.cradle, mount.cradle.massCenter, host)

        // 两侧刚体在绑定姿态下局部轴均与车体对齐；枢轴换算为相对各自质心的局部偏移。
        val yawJoint = New6Dof(
            hull,
            turret,
            toJmeVector(org.joml.Vector3d(mount.yawPivot).sub(mount.hull.massCenter)),
            toJmeVector(org.joml.Vector3d(mount.yawPivot).sub(mount.turret.massCenter)),
            Matrix3f(),
            Matrix3f(),
            // 偏航轴 Y 放在复合旋转顺序首位，避免纯 Y 旋转到 90 度附近触发欧拉万向锁。
            com.jme3.bullet.RotationOrder.YXZ,
        )
        configureHinge(yawJoint, axis = 1, mount.yawLowerRad, mount.yawUpperRad)

        val pitchJoint = New6Dof(
            turret,
            cradle,
            toJmeVector(org.joml.Vector3d(mount.pitchPivot).sub(mount.turret.massCenter)),
            toJmeVector(org.joml.Vector3d(mount.pitchPivot).sub(mount.cradle.massCenter)),
            Matrix3f(),
            Matrix3f(),
            com.jme3.bullet.RotationOrder.XYZ,
        )
        configureHinge(pitchJoint, axis = 0, mount.pitchLowerRad, mount.pitchUpperRad)
        return NativeMountSet(host, hull, turret, cradle, yawJoint, pitchJoint)
    }

    /**
     * 只放开一个旋转轴；其余两轴与三个平移轴锁死。偏航的 [lower]/[upper] 为 null 时
     * 用 Newton 六自由度约束的 lower > upper 表示无机械端限位的自由转动。
     */
    private fun configureHinge(joint: New6Dof, axis: Int, lower: Float?, upper: Float?) {
        for (dof in 0..2) {
            joint.set(MotorParam.LowerLimit, dof, 0f)
            joint.set(MotorParam.UpperLimit, dof, 0f)
        }
        for (axisIndex in 0..2) {
            val dof = 3 + axisIndex
            when {
                axisIndex != axis -> {
                    joint.set(MotorParam.LowerLimit, dof, 0f)
                    joint.set(MotorParam.UpperLimit, dof, 0f)
                }
                lower == null || upper == null -> {
                    joint.set(MotorParam.LowerLimit, dof, 1f)
                    joint.set(MotorParam.UpperLimit, dof, -1f)
                }
                else -> {
                    // 该自由度的原生角（getAngles）与刚体右手物理转角相反，伺服目标已在
                    // setServoTarget 取负；限位同样按相反方向映射，逻辑范围保持不变。
                    joint.set(MotorParam.LowerLimit, dof, -upper)
                    joint.set(MotorParam.UpperLimit, dof, -lower)
                }
            }
        }
    }

    /**
     * 直接使用 Bullet 伺服：`TargetVelocity` 是伺服运动的速度幅值上限，`MaxMotorForce`
     * 是输出力矩上限，`ServoTarget` 是目标关节角。必须在同一自由度上同时启用 motor 与 servo。
     */
    private fun configureServo(
        joint: New6Dof,
        motorIndex: Int,
        targetRad: Float,
        maxTorqueNm: Float,
        maxRateRadPerS: Float,
    ) {
        val motor = joint.getRotationMotor(motorIndex)
        motor.setServoEnabled(true)
        motor.setMotorEnabled(true)
        motor.set(MotorParam.MaxMotorForce, maxTorqueNm)
        motor.set(MotorParam.TargetVelocity, maxRateRadPerS)
        motor.set(MotorParam.ServoTarget, targetRad)
    }

    private fun buildRigidBody(
        name: String,
        part: NativeHullPlan,
        centerLocal: org.joml.Vector3d,
        host: AssemblyPhysicsHost,
    ): PhysicsRigidBody {
        val compound = CompoundCollisionShape(part.boxes.size)
        for (box in part.boxes) {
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
            val qLen = rotation.x * rotation.x + rotation.y * rotation.y +
                rotation.z * rotation.z + rotation.w * rotation.w
            if (!rotation.x.isFinite() || !rotation.y.isFinite() || !rotation.z.isFinite() ||
                !rotation.w.isFinite() || qLen < 1.0e-8f
            ) rotation.set(0f, 0f, 0f, 1f)
            rotation.normalizeLocal()
            val matrix = Matrix3f()
            rotation.toRotationMatrix(matrix)
            val offset = Vector3f(
                (center.x - centerLocal.x).toFloat(),
                (center.y - centerLocal.y).toFloat(),
                (center.z - centerLocal.z).toFloat(),
            )
            compound.addChildShape(child, offset, matrix)
        }

        val native = PhysicsRigidBody(compound, part.massKg)
        val material = profile ?: error("native mount requires a physics profile")
        native.name = name
        native.owner = host
        host.allPhysicsBodies[name] = native
        native.collisionGroup = CollisionGroups.PHYSICS_BODY
        native.collideWithGroups = CollisionGroups.TERRAIN or CollisionGroups.PHYSICS_BODY
        native.friction = material.friction
        native.restitution = material.restitution
        native.setDamping(material.linearDamping, material.angularDamping)
        native.setSleepingThresholds(material.linearSleepingThreshold, material.angularSleepingThreshold)
        native.setEnableSleep(true)
        if (material.ccdMotionThreshold > 0f) {
            native.ccdMotionThreshold = material.ccdMotionThreshold
            native.ccdSweptSphereRadius = material.ccdSweptSphereRadius
        }
        // 每个刚体原点位于自身碰撞盒体积加权质心；计划的枢轴也是相对该质心表达。
        val rotated = initialRootRotation.rotate(Vec3(centerLocal.x, centerLocal.y, centerLocal.z))
        val worldCenter = initialRootPosition.add(rotated)
        native.setPhysicsLocationDp(Vec3d(worldCenter.x, worldCenter.y, worldCenter.z))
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

    private fun buildTerrainProbes(mount: NativeTurretMountPlan): List<ReadyProbe> {
        val rot = initialRootRotation
        var minX = Double.POSITIVE_INFINITY
        var maxX = Double.NEGATIVE_INFINITY
        var minY = Double.POSITIVE_INFINITY
        var maxY = Double.NEGATIVE_INFINITY
        var minZ = Double.POSITIVE_INFINITY
        var maxZ = Double.NEGATIVE_INFINITY
        for (box in mount.hull.boxes + mount.turret.boxes + mount.cradle.boxes) {
            val world = rot.rotate(Vec3(box.center.x, box.center.y, box.center.z))
            val cx = initialRootPosition.x + world.x
            val cy = initialRootPosition.y + world.y
            val cz = initialRootPosition.z + world.z
            val r = box.halfExtents.length()
            if (!cx.isFinite() || !cy.isFinite() || !cz.isFinite() || !r.isFinite()) continue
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

    private fun sampleAtAttach(native: PhysicsRigidBody, plan: NativeHullPlan): NativeRootSample {
        val loc = native.getPhysicsLocationDp(Vec3d())
        val rot = native.getPhysicsRotationDp(Quatd())
        return sampleFrom(native, loc, rot, plan, frame = 0L)
    }

    /** 在 Spark 物理线程上、一次完整的 world.update() 之后运行。 */
    private fun capture(mount: NativeMountSet, plan: NativeTurretMountPlan, frame: Long) {
        if (closed) return
        val loc = mount.hull.getPhysicsLocationDp(Vec3d())
        val rot = mount.hull.getPhysicsRotationDp(Quatd())
        sample = sampleFrom(mount.hull, loc, rot, plan.hull, frame)
        mountSample = readMountSample(mount, plan, frame)
    }

    /** 读取父子刚体的真实相对旋转并提取绕关节轴的标量角，不用欧拉三元组作为权威输出。 */
    private fun readMountSample(mount: NativeMountSet, plan: NativeTurretMountPlan, frame: Long): NativeMountSample {
        val hull = mount.hull.getPhysicsRotationDp(Quatd())
        val turret = mount.turret.getPhysicsRotationDp(Quatd())
        val cradle = mount.cradle.getPhysicsRotationDp(Quatd())
        val rawYaw = rotationAboutYRad(hull, turret)
        val rawPitch = rotationAboutXRad(turret, cradle)
        val nativePitchAngles = mount.pitchJoint.getAngles(Vector3f())
        val nativeYawAngles = mount.yawJoint.getAngles(Vector3f())
        val previousYaw = mountSample.turretYawRad
        val yaw = if (previousYaw.isFinite() && rawYaw.isFinite()) {
            // 连续偏航在 ±pi 处展开，避免渲染插值或逻辑状态看到人为跳圈。
            var delta = rawYaw - previousYaw
            delta -= (2.0 * PI).toFloat() * floor((delta + PI.toFloat()) / (2.0 * PI).toFloat())
            previousYaw + delta
        } else rawYaw
        val pitch = if (rawPitch.isFinite()) rawPitch else mountSample.barrelPitchRad
        return NativeMountSample(
            frame,
            yaw,
            pitch,
            pitchNativeXRad = nativePitchAngles.x,
            yawNativeYRad = nativeYawAngles.y,
        )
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
        // 已稳定的休眠刚体不会收到新的接触流形，因此在根回读中把“休眠”视为有支撑。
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

    companion object {
        private const val TERRAIN_HOLD_PHYSICS_STEPS = 1200
        private const val TERRAIN_RESCHEDULE_TICKS = 40L
        private const val MAX_DETACH_RETRIES = 3
        private const val TARGET_EPSILON_RAD = 1.0e-5f

        /** 非空的 tick/渲染准入哨兵，不持有任何原生状态。 */
        val CLIENT_VIEW: VehicleBody = VehicleBody(
            entity = null,
            serverLevel = null,
            mountPlan = null,
            profile = null,
            initialPosition = Vec3.ZERO,
            initialRotation = Quaternionf(),
        )

        fun createServer(
            entity: com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity,
            level: ServerLevel,
            mountPlan: NativeTurretMountPlan,
            profile: StaticTurretPhysicsProfile,
            position: Vec3,
            rotation: Quaternionf,
        ): VehicleBody = VehicleBody(entity, level, mountPlan, profile, position, rotation)

        private fun fmt(value: Float): String = String.format(Locale.ROOT, "%.3f", value)

        private fun toJmeVector(v: org.joml.Vector3d): Vector3f =
            Vector3f(v.x.toFloat(), v.y.toFloat(), v.z.toFloat())

        private fun Quatd.toJoml(): Quaterniond = Quaterniond(x, y, z, w).normalize()

        private fun rotationAboutXRad(parent: Quatd, child: Quatd): Float {
            val rel = parent.toJoml().conjugate().mul(child.toJoml())
            val x = rel.x
            val y = rel.y
            val z = rel.z
            val w = rel.w
            return atan2(2.0 * (w * x + y * z), 1.0 - 2.0 * (x * x + y * y)).toFloat()
        }

        private fun rotationAboutYRad(parent: Quatd, child: Quatd): Float {
            val rel = parent.toJoml().conjugate().mul(child.toJoml())
            val x = rel.x
            val y = rel.y
            val z = rel.z
            val w = rel.w
            return atan2(2.0 * (w * y + x * z), 1.0 - 2.0 * (y * y + x * x)).toFloat()
        }
    }
}
