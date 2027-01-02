package com.atsuishio.superbwarfare.physics

import cn.solarmoon.spark_core.physics.PhysicsHost
import cn.solarmoon.spark_core.physics.body.CollisionGroups
import cn.solarmoon.spark_core.physics.body.onPrePhysicsTick
import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import cn.solarmoon.spark_core.util.Subscription
import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.config.server.VehicleConfig
import com.atsuishio.superbwarfare.data.vehicle.subdata.StabilizerType
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.physics.NativeBodyBuilder.fmt
import com.atsuishio.superbwarfare.physics.NativeBodyBuilder.rotateVector
import com.atsuishio.superbwarfare.physics.NativeBodyBuilder.rotationAboutXRad
import com.atsuishio.superbwarfare.physics.NativeBodyBuilder.rotationAboutYRad
import com.atsuishio.superbwarfare.physics.NativeBodyBuilder.toJmeVector
import com.atsuishio.superbwarfare.physics.NativeBodyBuilder.toJoml
import com.atsuishio.superbwarfare.physics.turret.TurretStabilizerMath
import com.atsuishio.superbwarfare.physics.turret.TurretMotorFeedforward
import com.jme3.bullet.RotationOrder
import com.jme3.bullet.joints.New6Dof
import com.jme3.bullet.joints.SliderJoint
import com.jme3.bullet.joints.motors.MotorParam
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Matrix3f
import com.jme3.math.Quaternion
import com.jme3.math.Vector3f
import com.simsilica.mathd.Quatd
import com.simsilica.mathd.Vec3d
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import org.joml.Vector3d
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor

/**
 * 可组合的原生炮塔子系统模块：负责在车体或父炮塔刚体上挂载
 * `parent → turret → [trunnion →] barrel` 刚体串链、偏航/俯仰 `New6Dof` 旋转伺服、
 * 可选独立 `SliderJoint` 后坐滑台与实测关节角/行程回读。
 *
 * 支持单炮塔、多独立炮塔（通过 [turretId] 区分刚体命名）以及炮塔叠炮塔/遥控武器站
 * （通过 [parentModule] 将偏航关节直接挂在父炮塔刚体上，父先子后构造与挂接、子先父后摘除）。
 */
internal class TurretMountModule(
    val plan: NativeTurretMountPlan,
    private val tuning: RigidBodyTuning,
    val turretId: String = DEFAULT_TURRET_ID,
    val parentModule: TurretMountModule? = null,
) : NativeAssemblyModule {

    private data class RecoilSlideKinematics(
        val travelM: Double,
        val velocityMps: Double,
        val axisForwardX: Double,
        val axisForwardY: Double,
        val axisForwardZ: Double,
        val shiftWorldX: Double,
        val shiftWorldY: Double,
        val shiftWorldZ: Double,
        val lateralErrorM: Double,
    )

    private data class TurretRig(
        val turret: PhysicsRigidBody,
        val trunnion: PhysicsRigidBody?,
        val barrel: PhysicsRigidBody,
        val yawJoint: New6Dof,
        val pitchJoint: New6Dof,
        val slideJoint: SliderJoint?,
    ) {
        val pitchBody: PhysicsRigidBody get() = trunnion ?: barrel

        var barrelCollisionEnabled = true
            private set

        fun applyBarrelCollision(enabled: Boolean) {
            // 保留刚体质量、伺服关节和后坐运动，仅切换碰撞过滤与接触响应。
            val mask = if (enabled) CollisionGroups.TERRAIN or CollisionGroups.PHYSICS_BODY else CollisionGroups.NONE
            barrel.collideWithGroups = mask
            barrel.setContactResponse(enabled)
            barrelCollisionEnabled = enabled
        }
    }

    @Volatile
    private var requestedBarrelCollision = true

    private fun resolveBarrelCollision(entity: VehicleEntity): Boolean {
        val turret = if (turretId == DEFAULT_TURRET_ID) entity.mainTurretRuntime() else entity.turretRuntime(turretId)
        return turret?.def?.physicalCollision ?: VehicleConfig.TURRET_PHYSICAL_COLLISION.get()
    }

    override fun onServerTick(entity: VehicleEntity, level: ServerLevel) {
        requestedBarrelCollision = resolveBarrelCollision(entity)
    }

    @Volatile
    private var rig: TurretRig? = null

    // 子炮塔随父炮塔偏航，但不随父炮管俯仰。每座炮塔独立决定自身电机是否产生反作用。
    private val children = mutableListOf<TurretMountModule>()

    init {
        parentModule?.children?.add(this)
    }

    private fun pitchParts(): List<Pair<PhysicsRigidBody, NativeHullPlan>> = buildList {
        val mounted = requireNotNull(rig)
        mounted.trunnion?.let { add(it to plan.pitchBody) }
        add(mounted.barrel to plan.barrel)
    }

    private fun yawParts(): List<Pair<PhysicsRigidBody, NativeHullPlan>> = buildList {
        add(requireNotNull(rig).turret to plan.turret)
        addAll(pitchParts())
        for (child in children) addAll(child.yawParts())
    }

    @Volatile
    var currentSample: NativeMountSample = NativeMountSample(
        frame = 0L,
        turretYawRad = plan.initialYawRad,
        barrelPitchRad = plan.initialPitchRad,
    )
        private set

    @Volatile
    private var requestedYawRad: Float = plan.initialYawRad

    @Volatile
    private var requestedPitchRad: Float = plan.initialPitchRad

    @Volatile
    private var servoCommandInitialized: Boolean = false

    @Volatile
    private var servoEngaged: Boolean = plan.unmannedLock

    @Volatile
    private var activelyDriven: Boolean = false

    @Volatile
    internal var debugTargetOverride: Boolean = false
        private set

    // 100 Hz 物理稳像仪共享标量命令（服务端写、物理线程每子步无锁零分配读）
    @Volatile
    private var stabilizerMode: StabilizerType = StabilizerType.NONE

    @Volatile
    private var hasWorldAim: Boolean = false

    @Volatile
    private var worldAimX: Double = 0.0

    @Volatile
    private var worldAimY: Double = 0.0

    @Volatile
    private var worldAimZ: Double = 1.0

    @Volatile
    private var currentYawTorqueNm: Float = plan.yawMaxTorqueNm

    @Volatile
    private var currentPitchTorqueNm: Float = plan.pitchMaxTorqueNm

    @Volatile
    private var currentYawRateRadPerS: Float = plan.yawMaxRateRadPerS

    @Volatile
    private var currentPitchRateRadPerS: Float = plan.pitchMaxRateRadPerS

    // 物理线程独占临时对象（热路径零分配）
    private val tmpParentQuatDp = Quatd()
    private val tmpTurretQuatDp = Quatd()
    private val tmpPitchQuatDp = Quatd()
    private val tmpParentOmegaDp = Vec3d()
    private val tmpParentOmegaJoml = Vector3d()

    val isServoEngaged: Boolean get() = servoEngaged

    @Volatile
    private var traverseScale = 1f
    val yawMaxRateRadPerS: Float get() = currentYawRateRadPerS * traverseScale
    val pitchMaxRateRadPerS: Float get() = currentPitchRateRadPerS * traverseScale

    // A stationary aim target may never trigger another servo command after damage or repair.
    fun updateTraverseScale(session: VehicleBody, scale: Float) {
        if (scale == traverseScale) return
        traverseScale = scale
        submitServoLimits(session)
    }

    val recoilBone: String get() = plan.recoilBone
    val hasRecoilSlide: Boolean get() = plan.hasRecoilSlide
    internal val turretBody: PhysicsRigidBody? get() = rig?.turret
    internal var initialTurretPose: InitialPartPose? = null
        private set

    /**
     * 有限单圈偏航限位的关节参考零点（rad）：当偏航范围跨过 ±180°（如侧装武器站 `[-30°, 210°]`）时，
     * 将父侧关节帧绕 Y 预旋至限位中点，使 Bullet 铰链限位与伺服目标对称落在 `(-π, +π)` 内，避免欧拉角折返跳变。
     */
    internal val yawFrameOffsetRad: Float = run {
        val lo = plan.yawLowerRad
        val hi = plan.yawUpperRad
        if (lo != null && hi != null && (hi - lo) < (2.0 * PI - 1.0e-3).toFloat()) {
            0.5f * (lo + hi)
        } else {
            0f
        }
    }

    private fun partSuffix(part: String): String =
        if (turretId == DEFAULT_TURRET_ID) part else "${turretId}_$part"

    var chassis: ChassisJointModule? = null
    var chassisId = "Hull"

    private fun resolveParent(hull: PhysicsRigidBody, hullPlan: NativeHullPlan): Pair<PhysicsRigidBody, NativeHullPlan> {
        val parent = parentModule ?: return chassis?.let { it.body(chassisId) to it.plan(chassisId, hullPlan) } ?: (hull to hullPlan)
        val parentBody = requireNotNull(parent.turretBody) {
            "parent turret '${parent.turretId}' must be constructed before child turret '$turretId'"
        }
        return parentBody to parent.plan.turret
    }

    override val extraBodyCount: Int get() = plan.bodyCount - 1
    override val extraJointCount: Int get() = plan.jointCount

    override fun extraTerrainBoxes(): List<NativeHullBox> = buildList {
        addAll(plan.turret.boxes)
        plan.recoil?.trunnion?.boxes?.let(::addAll)
        addAll(plan.barrel.boxes)
    }

    override fun constructOnServerThread(
        tag: String,
        host: PhysicsHost,
        hull: PhysicsRigidBody,
        hullPlan: NativeHullPlan,
        initialRootPosition: Vec3,
        initialRootRotation: Quaternionf,
    ): ModuleParts {
        val (parentBody, parentPlan) = resolveParent(hull, hullPlan)
        val poses = computeInitialTurretMountPoses(
            mount = plan,
            parentBindCenter = parentModule?.plan?.turret?.massCenter,
            parentInitialPose = parentModule?.initialTurretPose,
        )
        initialTurretPose = poses.turret
        val turret = NativeBodyBuilder.buildCompoundBoxBody(
            name = "sbw_${tag}_${partSuffix("turret")}",
            part = plan.turret,
            host = host,
            tuning = tuning,
            initialRootPosition = initialRootPosition,
            initialRootRotation = initialRootRotation,
            poseCenterLocal = poses.turret.centerLocal,
            poseRotationLocal = poses.turret.rotationLocal,
        )
        val trunnion = plan.recoil?.trunnion?.let { trunnionPlan ->
            NativeBodyBuilder.buildCompoundBoxBody(
                name = "sbw_${tag}_${partSuffix("trunnion")}",
                part = trunnionPlan,
                host = host,
                tuning = tuning,
                initialRootPosition = initialRootPosition,
                initialRootRotation = initialRootRotation,
                poseCenterLocal = poses.trunnion!!.centerLocal,
                poseRotationLocal = poses.trunnion.rotationLocal,
            )
        }
        val barrel = NativeBodyBuilder.buildCompoundBoxBody(
            name = "sbw_${tag}_${partSuffix("barrel")}",
            part = plan.barrel,
            host = host,
            tuning = tuning,
            initialRootPosition = initialRootPosition,
            initialRootRotation = initialRootRotation,
            poseCenterLocal = poses.barrel.centerLocal,
            poseRotationLocal = poses.barrel.rotationLocal,
        )

        val yawFrameInA = Matrix3f()
        if (yawFrameOffsetRad != 0f) {
            Quaternion().fromAngleNormalAxis(yawFrameOffsetRad, Vector3f(0f, 1f, 0f))
                .toRotationMatrix(yawFrameInA)
        }
        // 偏航轴 Y 放在复合旋转顺序首位，避免纯 Y 旋转到 90° 附近触发欧拉万向锁。
        val yawJoint = New6Dof(
            parentBody,
            turret,
            toJmeVector(Vector3d(plan.yawPivot).sub(parentPlan.massCenter)),
            toJmeVector(Vector3d(plan.yawPivot).sub(plan.turret.massCenter)),
            yawFrameInA,
            Matrix3f(),
            RotationOrder.YXZ,
        )
        val relYawLower = plan.yawLowerRad?.let { it - yawFrameOffsetRad }
        val relYawUpper = plan.yawUpperRad?.let { it - yawFrameOffsetRad }
        configureHinge(yawJoint, axis = 1, relYawLower, relYawUpper)

        val pitchTargetBody = trunnion ?: barrel
        val pitchTargetPlan = plan.pitchBody
        val pitchJoint = New6Dof(
            turret,
            pitchTargetBody,
            toJmeVector(Vector3d(plan.pitchPivot).sub(plan.turret.massCenter)),
            toJmeVector(Vector3d(plan.pitchPivot).sub(pitchTargetPlan.massCenter)),
            Matrix3f(),
            Matrix3f(),
            RotationOrder.XYZ,
        )
        configureHinge(pitchJoint, axis = 0, plan.pitchLowerRad, plan.pitchUpperRad)
        pitchJoint.overrideIterations(TURRET_PITCH_SOLVER_ITERATIONS)

        val recoilPlan = plan.recoil
        val slideJoint = if (trunnion != null && recoilPlan != null) {
            val sliderRotation = Matrix3f()
            Quaternion().fromAngleNormalAxis((-PI / 2.0).toFloat(), Vector3f(0f, 1f, 0f))
                .toRotationMatrix(sliderRotation)
            SliderJoint(
                trunnion,
                barrel,
                toJmeVector(Vector3d(plan.pitchPivot).sub(recoilPlan.trunnion.massCenter)),
                toJmeVector(Vector3d(plan.pitchPivot).sub(plan.barrel.massCenter)),
                sliderRotation,
                sliderRotation,
                true,
            ).also { configureSlide(it, recoilPlan.maxStrokeM) }
        } else null

        val builtRig = TurretRig(turret, trunnion, barrel, yawJoint, pitchJoint, slideJoint)
        if (host is VehicleEntity) requestedBarrelCollision = resolveBarrelCollision(host)
        if (!requestedBarrelCollision) builtRig.applyBarrelCollision(false)
        rig = builtRig

        val bodies = buildList(3) {
            add(turret)
            if (trunnion != null) add(trunnion)
            add(barrel)
        }
        val joints = buildList(3) {
            add(yawJoint)
            add(pitchJoint)
            if (slideJoint != null) add(slideJoint)
        }
        return ModuleParts(bodies, joints)
    }

    override fun onAttachedOnPhysicsThread(
        physics: PhysicsLevel,
        hull: PhysicsRigidBody,
        hullPlan: NativeHullPlan,
        stepSecondsProvider: () -> Float,
        wakeAll: () -> Unit,
    ): List<Subscription> {
        val activeRig = rig ?: return emptyList()
        // 预先写入伺服力矩/角速度与自由态关节粘性阻尼参数；再按 unmannedLock 决定初始处于锁定还是自由态。
        prepareServoParams(
            activeRig.yawJoint,
            motorIndex = 1,
            targetRad = TurretStabilizerMath.nativeYawTargetRad(plan.initialYawRad, yawFrameOffsetRad),
            maxTorqueNm = plan.yawMaxTorqueNm,
            maxRateRadPerS = plan.yawMaxRateRadPerS,
        )
        prepareServoParams(
            activeRig.pitchJoint,
            motorIndex = 0,
            targetRad = -plan.initialPitchRad,
            maxTorqueNm = plan.pitchMaxTorqueNm,
            maxRateRadPerS = plan.pitchMaxRateRadPerS,
        )
        if (plan.unmannedLock) {
            engageServoOnPhysicsThread(activeRig, plan.initialYawRad, plan.initialPitchRad)
            servoEngaged = true
        } else {
            releaseServoToJointDampingOnPhysicsThread(activeRig)
            servoEngaged = false
        }
        val (parentBody, _) = resolveParent(hull, hullPlan)
        currentSample = readMountSample(parentBody, activeRig, frame = 0L)

        val yawDrive: TurretMotorFeedforward?
        val pitchDrive: TurretMotorFeedforward?
        if (plan.rotationReaction) {
            yawDrive = null
            pitchDrive = null
        } else {
            val yawParts = yawParts()
            val pitchParts = pitchParts()
            fun localPivot(pivot: Vector3d): Vec3d {
                val center = plan.turret.massCenter
                return Vec3d(pivot.x - center.x, pivot.y - center.y, pivot.z - center.z)
            }
            yawDrive = TurretMotorFeedforward(
                activeRig.yawJoint.getRotationMotor(1), Vec3d(0.0, 1.0, 0.0), localPivot(plan.yawPivot),
                yawParts.sumOf { it.second.massBoxes.inertiaAt(plan.yawPivot).m11() }, yawParts.map { it.first },
            )
            pitchDrive = TurretMotorFeedforward(
                activeRig.pitchJoint.getRotationMotor(0), Vec3d(1.0, 0.0, 0.0), localPivot(plan.pitchPivot),
                pitchParts.sumOf { it.second.massBoxes.inertiaAt(plan.pitchPivot).m00() }, pitchParts.map { it.first },
            )
        }
        val center = Vec3d()
        val subs = ArrayList<Subscription>(2)
        subs += activeRig.turret.onPrePhysicsTick {
            val collision = requestedBarrelCollision
            if (activeRig.barrelCollisionEnabled != collision) {
                activeRig.applyBarrelCollision(collision)
                wakeAll()
            }
            val dt = stepSecondsProvider().toDouble()
            if (dt.isFinite() && dt > 0.0) {
                stepStabilizerOnPhysicsThread(physics, parentBody, activeRig, dt, wakeAll)
                if (yawDrive != null && pitchDrive != null) {
                    if (servoEngaged && activeRig.turret.isActive) {
                        activeRig.turret.getPhysicsLocationDp(center)
                        activeRig.turret.getPhysicsRotationDp(tmpTurretQuatDp)
                        val erp = physics.world.solverInfo.jointErp()
                        val sample = currentSample
                        yawDrive.step(yawFrameOffsetRad - sample.turretYawRad, currentYawTorqueNm, erp, dt,
                            center, tmpTurretQuatDp, tuning.linearDamping, tuning.angularDamping)
                        pitchDrive.step(-sample.barrelPitchRad, currentPitchTorqueNm, erp, dt,
                            center, tmpTurretQuatDp, tuning.linearDamping, tuning.angularDamping)
                    } else {
                        yawDrive.reset()
                        pitchDrive.reset()
                    }
                }
            }
        }
        if (activeRig.trunnion != null && plan.recoil != null) {
            subs += activeRig.barrel.onPrePhysicsTick {
                applyRecoilSpring(activeRig, wakeAll)
            }
        }
        return subs
    }

    override fun onPostPhysicsStep(
        hull: PhysicsRigidBody,
        hullPlan: NativeHullPlan,
        frame: Long,
        wakeAll: () -> Unit,
    ) {
        val activeRig = rig ?: return
        val parentBody = parentModule?.turretBody ?: chassis?.body(chassisId) ?: hull
        currentSample = readMountSample(parentBody, activeRig, frame)
    }

    override fun onDetachedOnPhysicsThread() {
        rig = null
    }

    /**
     * 将逻辑瞄准角（弧度）及可选世界稳像目标写给原生偏航/俯仰伺服，必要时从自由阻尼态切回伺服锁定态。
     *
     * 当 [stabilizerMode] 非 [StabilizerType.NONE] 且 [worldAimDir] 有效时，物理线程每子步（Spark Core 2.0
     * 服务端 100 Hz）实时执行世界→炮座逆解与父刚体角速度反旋前馈；否则走原生位置伺服。
     */
    fun setServoTarget(
        session: VehicleBody,
        yawRad: Float,
        pitchRad: Float,
        fromDebug: Boolean = false,
        stabilizerMode: StabilizerType = StabilizerType.NONE,
        worldAimDir: Vec3? = null,
    ) {
        if (!yawRad.isFinite() || !pitchRad.isFinite()) return
        val targetPitch = pitchRad.coerceIn(plan.pitchLowerRad, plan.pitchUpperRad)
        val targetYaw = if (plan.yawLowerRad == null || plan.yawUpperRad == null) {
            yawRad
        } else {
            yawRad.coerceIn(plan.yawLowerRad, plan.yawUpperRad)
        }
        if (fromDebug) {
            debugTargetOverride = true
        } else {
            debugTargetOverride = false
            activelyDriven = true
        }

        val validWorldAim = if (stabilizerMode != StabilizerType.NONE && worldAimDir != null) {
            val lenSq = worldAimDir.lengthSqr()
            if (lenSq.isFinite() && lenSq > 1.0e-10) {
                val invLen = 1.0 / kotlin.math.sqrt(lenSq)
                Vec3(worldAimDir.x * invLen, worldAimDir.y * invLen, worldAimDir.z * invLen)
            } else null
        } else null
        val effectiveMode = if (validWorldAim != null) stabilizerMode else StabilizerType.NONE

        val prevMode = this.stabilizerMode
        val modeChanged = prevMode != effectiveMode
        val worldAimChanged = if (validWorldAim != null) {
            !hasWorldAim ||
                (validWorldAim.x * worldAimX + validWorldAim.y * worldAimY + validWorldAim.z * worldAimZ) < 0.999999
        } else {
            hasWorldAim
        }
        val localAngleChanged = !servoCommandInitialized ||
            abs(targetYaw - requestedYawRad) >= TARGET_EPSILON_RAD ||
            abs(targetPitch - requestedPitchRad) >= TARGET_EPSILON_RAD
        val needsEngage = !servoEngaged

        if (!needsEngage && !modeChanged && !worldAimChanged && !localAngleChanged) return

        requestedYawRad = targetYaw
        requestedPitchRad = targetPitch
        if (validWorldAim != null) {
            worldAimX = validWorldAim.x
            worldAimY = validWorldAim.y
            worldAimZ = validWorldAim.z
            hasWorldAim = true
            this.stabilizerMode = effectiveMode
        } else {
            hasWorldAim = false
            this.stabilizerMode = StabilizerType.NONE
        }
        servoCommandInitialized = true
        servoEngaged = true

        if (effectiveMode != StabilizerType.NONE) {
            if (needsEngage || modeChanged || worldAimChanged || (effectiveMode == StabilizerType.VERTICAL && localAngleChanged)) {
                session.submitPhysics("turret stabilizer wake") { _, _ ->
                    session.wakeAllBodiesOnPhysicsThread()
                }
            }
            return
        }

        session.submitPhysics("turret servo") { _, _ ->
            val activeRig = rig ?: return@submitPhysics
            session.wakeAllBodiesOnPhysicsThread()
            engageServoOnPhysicsThread(activeRig, targetYaw, targetPitch)
        }
    }

    /** 炮手刚入座尚未产生新瞄准角时，按当前实测角接通伺服，避免自由态枪架在握持状态下晃动。 */
    fun engageHoldCurrent(session: VehicleBody) {
        debugTargetOverride = false
        activelyDriven = true
        val wasStabilized = stabilizerMode != StabilizerType.NONE
        stabilizerMode = StabilizerType.NONE
        hasWorldAim = false
        if (servoEngaged && !wasStabilized) return
        val m = currentSample
        val holdYaw = if (m.turretYawRad.isFinite()) m.turretYawRad else plan.initialYawRad
        val holdPitch = (if (m.barrelPitchRad.isFinite()) m.barrelPitchRad else plan.initialPitchRad)
            .coerceIn(plan.pitchLowerRad, plan.pitchUpperRad)
        val clampedYaw = if (plan.yawLowerRad != null && plan.yawUpperRad != null) {
            holdYaw.coerceIn(plan.yawLowerRad, plan.yawUpperRad)
        } else holdYaw
        requestedYawRad = clampedYaw
        requestedPitchRad = holdPitch
        servoCommandInitialized = true
        servoEngaged = true
        session.submitPhysics("turret servo hold") { _, _ ->
            val activeRig = rig ?: return@submitPhysics
            session.wakeAllBodiesOnPhysicsThread()
            engageServoOnPhysicsThread(activeRig, clampedYaw, holdPitch)
        }
    }

    /**
     * 无人控制且无主动瞄准目标时的状态收口：
     * - 无自锁炮塔（`unmannedLock = false`）：关闭旋转电机，切回关节自带粘性阻尼约束，允许随惯性与外力双轴自由摆动；
     * - 自锁炮塔（`unmannedLock = true`）：保持伺服锁定，但在乘员刚离开的下降沿将目标贴合到当前实测角，防止无人后继续追完残留目标。
     */
    fun onUnmannedIdle(session: VehicleBody) {
        if (debugTargetOverride) return
        val wasStabilized = stabilizerMode != StabilizerType.NONE
        stabilizerMode = StabilizerType.NONE
        hasWorldAim = false
        if (!plan.unmannedLock) {
            if (!servoEngaged && !wasStabilized) return
            servoEngaged = false
            activelyDriven = false
            servoCommandInitialized = false
            session.submitPhysics("turret release to joint damping") { _, _ ->
                val activeRig = rig ?: return@submitPhysics
                releaseServoToJointDampingOnPhysicsThread(activeRig)
                session.wakeAllBodiesOnPhysicsThread()
            }
            return
        }
        if (!activelyDriven && !wasStabilized) return
        activelyDriven = false
        val m = currentSample
        val holdYaw = if (m.turretYawRad.isFinite()) m.turretYawRad else requestedYawRad
        val holdPitch = (if (m.barrelPitchRad.isFinite()) m.barrelPitchRad else requestedPitchRad)
            .coerceIn(plan.pitchLowerRad, plan.pitchUpperRad)
        val clampedYaw = if (plan.yawLowerRad != null && plan.yawUpperRad != null) {
            holdYaw.coerceIn(plan.yawLowerRad, plan.yawUpperRad)
        } else holdYaw
        requestedYawRad = clampedYaw
        requestedPitchRad = holdPitch
        servoCommandInitialized = true
        session.submitPhysics("turret lock current angle") { _, _ ->
            val activeRig = rig ?: return@submitPhysics
            engageServoOnPhysicsThread(activeRig, clampedYaw, holdPitch)
        }
    }

    /** 诊断用：解除 OP 瞄准指令覆盖，使无自锁炮塔回到关电机+关节阻尼自由态。 */
    fun releaseDebugOverride(session: VehicleBody) {
        debugTargetOverride = false
        onUnmannedIdle(session)
    }

    /** 诊断用：运行中修改原生伺服的力矩与速度上限。 */
    fun tuneServo(
        session: VehicleBody,
        yawTorqueNm: Float,
        pitchTorqueNm: Float,
        yawRateRadPerS: Float,
        pitchRateRadPerS: Float,
    ) {
        if (!yawTorqueNm.isFinite() || !pitchTorqueNm.isFinite() ||
            !yawRateRadPerS.isFinite() || !pitchRateRadPerS.isFinite() ||
            yawTorqueNm <= 0f || pitchTorqueNm <= 0f || yawRateRadPerS <= 0f || pitchRateRadPerS <= 0f
        ) return
        currentYawTorqueNm = yawTorqueNm
        currentPitchTorqueNm = pitchTorqueNm
        currentYawRateRadPerS = yawRateRadPerS
        currentPitchRateRadPerS = pitchRateRadPerS
        submitServoLimits(session)
    }

    private fun submitServoLimits(session: VehicleBody) {
        session.submitPhysics("turret servo tuning") { _, _ ->
            val activeRig = rig ?: return@submitPhysics
            val yawMotor = activeRig.yawJoint.getRotationMotor(1)
            val pitchMotor = activeRig.pitchJoint.getRotationMotor(0)
            yawMotor.set(MotorParam.MaxMotorForce, currentYawTorqueNm)
            pitchMotor.set(MotorParam.MaxMotorForce, currentPitchTorqueNm)
            yawMotor.set(MotorParam.TargetVelocity, yawMaxRateRadPerS)
            pitchMotor.set(MotorParam.TargetVelocity, pitchMaxRateRadPerS)
            session.wakeAllBodiesOnPhysicsThread()
        }
    }

    /** 把世界空间后坐冲量直接施加到独立后坐炮管刚体的实时炮口位置。 */
    fun submitRecoilImpulse(session: VehicleBody, impulse: Vec3, position: Vec3): Boolean {
        val ix = impulse.x.toFloat()
        val iy = impulse.y.toFloat()
        val iz = impulse.z.toFloat()
        if (!ix.isFinite() || !iy.isFinite() || !iz.isFinite() ||
            !position.x.isFinite() || !position.y.isFinite() || !position.z.isFinite()
        ) return false
        return session.submitPhysicsChecked("native recoil impulse") { _, _ ->
            val activeRig = rig ?: return@submitPhysicsChecked
            try {
                if (activeRig.barrel.isInWorld) {
                    session.wakeAllBodiesOnPhysicsThread()
                    val center = activeRig.barrel.getPhysicsLocationDp(Vec3d())
                    val offset = Vector3f(
                        (position.x - center.x).toFloat(),
                        (position.y - center.y).toFloat(),
                        (position.z - center.z).toFloat(),
                    )
                    if (offset.x.isFinite() && offset.y.isFinite() && offset.z.isFinite()) {
                        activeRig.barrel.applyImpulse(Vector3f(ix, iy, iz), offset)
                    }
                }
            } catch (t: Throwable) {
                Mod.LOGGER.error("[SBW physics] native recoil impulse failed", t)
            }
        }
    }

    override fun enrichDiagnostic(base: VehiclePhysicsDiagnostic): VehiclePhysicsDiagnostic {
        // 仅主炮塔写入标量诊断字段；副炮塔/武器站不覆盖主炮塔读数。
        if (parentModule != null || (turretId != DEFAULT_TURRET_ID && base.turretYawRad.isFinite())) return base
        val m = currentSample
        return base.copy(
            turretYawRad = m.turretYawRad,
            barrelPitchRad = m.barrelPitchRad,
            pitchNativeXRad = m.pitchNativeXRad,
            yawNativeYRad = m.yawNativeYRad,
            barrelRecoilM = m.barrelRecoilM,
            barrelRecoilVelMps = m.barrelRecoilVelMps,
            barrelLagRad = m.barrelLagRad,
            recoilLateralErrorM = m.recoilLateralErrorM,
            recoilAxis = m.recoilAxis,
            recoilShiftWorld = m.recoilShiftWorld,
        )
    }

    override fun diagnosticStatusSuffix(): String {
        val stabTag = when (stabilizerMode) {
            StabilizerType.TWO_PLANE -> ":stab2P"
            StabilizerType.VERTICAL -> ":stabV"
            StabilizerType.NONE -> ""
        }
        if (parentModule == null && turretId == DEFAULT_TURRET_ID) {
            return if (servoEngaged) "(turret=servo$stabTag)" else "(turret=free)"
        }
        val m = currentSample
        val yawDeg = Math.toDegrees(m.turretYawRad.toDouble()).toFloat()
        val pitchDeg = Math.toDegrees(m.barrelPitchRad.toDouble()).toFloat()
        val mode = if (servoEngaged) "servo$stabTag" else "free"
        return "($turretId=$mode:y=${fmt(yawDeg)},p=${fmt(pitchDeg)})"
    }

    override fun describeAttachLog(): String {
        val recoil = plan.recoil
        val yawLimit = plan.yawLowerRad?.let {
            "${fmt(Math.toDegrees(it.toDouble()).toFloat())}..${fmt(Math.toDegrees(plan.yawUpperRad!!.toDouble()).toFloat())}"
        } ?: "continuous"
        val idleDesc = if (plan.unmannedLock) {
            "unmanned=lock"
        } else {
            "unmanned=free(damp=(${fmt(plan.freeYawDampingNmsPerRad)},${fmt(plan.freePitchDampingNmsPerRad)}))"
        }
        val parentName = parentModule?.turretId ?: chassisId
        return "turret[$turretId->$parentName](massesKg=(${fmt(plan.hull.massKg)}, ${fmt(plan.turret.massKg)}, ${fmt(recoil?.trunnion?.massKg ?: 0f)}, ${fmt(plan.barrel.massKg)}), " +
            "boxes=(${plan.hull.boxes.size}, ${plan.turret.boxes.size}, ${recoil?.trunnion?.boxes?.size ?: 0}, ${plan.barrel.boxes.size}), " +
            "yawLimitDeg=$yawLimit, pitchLimitDeg=(${fmt(Math.toDegrees(plan.pitchLowerRad.toDouble()).toFloat())}, ${fmt(Math.toDegrees(plan.pitchUpperRad.toDouble()).toFloat())}), " +
            "recoilSlide=${recoil?.let { "${it.recoilBone}:${fmt(it.maxStrokeM)}m" } ?: "none"}, $idleDesc)"
    }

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
                // 连续旋转或跨度超过整圈的多圈限位（如 FH-77BW 的 [-225°, 225°]）：
                // Bullet 铰链保持无机械折返限位，由伺服目标限幅与多圈角展开维持逻辑止挡。
                lower == null || upper == null || (upper - lower) >= (2.0 * PI - 1.0e-3).toFloat() -> {
                    joint.set(MotorParam.LowerLimit, dof, 1f)
                    joint.set(MotorParam.UpperLimit, dof, -1f)
                }
                else -> {
                    joint.set(MotorParam.LowerLimit, dof, -upper)
                    joint.set(MotorParam.UpperLimit, dof, -lower)
                }
            }
        }
    }

    private fun configureSlide(joint: SliderJoint, strokeM: Float) {
        joint.setLowerLinLimit(-strokeM)
        joint.setUpperLinLimit(0f)
        joint.setLowerAngLimit(0f)
        joint.setUpperAngLimit(0f)
        joint.setRestitutionOrthoAng(0f)
        joint.setRestitutionOrthoLin(0f)
        joint.setRestitutionDirAng(0f)
        joint.setRestitutionDirLin(0f)
        joint.setRestitutionLimAng(0f)
        joint.setRestitutionLimLin(0f)
        joint.overrideIterations(SLIDE_SOLVER_ITERATIONS)
    }

    private fun prepareServoParams(
        joint: New6Dof,
        motorIndex: Int,
        targetRad: Float,
        maxTorqueNm: Float,
        maxRateRadPerS: Float,
    ) {
        val motor = joint.getRotationMotor(motorIndex)
        motor.set(MotorParam.MaxMotorForce, maxTorqueNm)
        motor.set(MotorParam.TargetVelocity, maxRateRadPerS)
        motor.set(MotorParam.ServoTarget, targetRad)
    }

    /** 仅物理线程调用：每子步（服务端 100 Hz）执行陀螺稳像逆解与原生 Spring2 伺服 ERP 超前前馈。 */
    private fun stepStabilizerOnPhysicsThread(
        physics: PhysicsLevel,
        parentBody: PhysicsRigidBody,
        activeRig: TurretRig,
        dt: Double,
        wakeAll: () -> Unit,
    ) {
        val mode = stabilizerMode
        if (!servoEngaged || mode == StabilizerType.NONE || !hasWorldAim) return

        parentBody.getPhysicsRotationDp(tmpParentQuatDp)
        activeRig.turret.getPhysicsRotationDp(tmpTurretQuatDp)
        activeRig.pitchBody.getPhysicsRotationDp(tmpPitchQuatDp)
        parentBody.getAngularVelocityDp(tmpParentOmegaDp)
        tmpParentOmegaJoml.set(tmpParentOmegaDp.x, tmpParentOmegaDp.y, tmpParentOmegaDp.z)

        val measuredYaw = unwrapYawNearReference(
            rotationAboutYRad(tmpParentQuatDp, tmpTurretQuatDp),
            currentSample.turretYawRad,
        )
        val measuredPitch = rotationAboutXRad(tmpTurretQuatDp, tmpPitchQuatDp)
        val jointErp = physics.world.solverInfo.jointErp()

        val step = TurretStabilizerMath.solveStep(
            mode = mode,
            worldAimDirX = worldAimX,
            worldAimDirY = worldAimY,
            worldAimDirZ = worldAimZ,
            parentQuat = tmpParentQuatDp.toJoml(),
            parentOmegaWorld = tmpParentOmegaJoml,
            measuredYawRad = measuredYaw.toDouble(),
            measuredPitchRad = measuredPitch.toDouble(),
            fallbackYawRad = requestedYawRad.toDouble(),
            fallbackPitchRad = requestedPitchRad.toDouble(),
            yawLowerRad = plan.yawLowerRad,
            yawUpperRad = plan.yawUpperRad,
            pitchLowerRad = plan.pitchLowerRad,
            pitchUpperRad = plan.pitchUpperRad,
            yawMaxRateRadPerS = yawMaxRateRadPerS,
            pitchMaxRateRadPerS = pitchMaxRateRadPerS,
            dtSeconds = dt,
            jointErp = jointErp,
        )

        val islandSleeping = !parentBody.isActive && !activeRig.turret.isActive && !activeRig.pitchBody.isActive
        if (islandSleeping && !step.activeCorrection) return
        if (islandSleeping && step.activeCorrection) {
            wakeAll()
        }

        val targetYaw = if (mode == StabilizerType.TWO_PLANE) step.servoTargetYawRad else requestedYawRad
        engageServoOnPhysicsThread(activeRig, targetYaw, step.servoTargetPitchRad)
    }

    /** 仅物理线程调用：关闭关节被动阻尼行，接通偏航/俯仰原生伺服电机并写入目标角。 */
    private fun engageServoOnPhysicsThread(activeRig: TurretRig, targetYawRad: Float, targetPitchRad: Float) {
        activeRig.yawJoint.enableSpring(YAW_DOF_INDEX, false)
        activeRig.pitchJoint.enableSpring(PITCH_DOF_INDEX, false)
        val yawMotor = activeRig.yawJoint.getRotationMotor(1)
        val pitchMotor = activeRig.pitchJoint.getRotationMotor(0)
        yawMotor.set(MotorParam.MaxMotorForce, currentYawTorqueNm)
        yawMotor.set(MotorParam.TargetVelocity, yawMaxRateRadPerS)
        pitchMotor.set(MotorParam.MaxMotorForce, currentPitchTorqueNm)
        pitchMotor.set(MotorParam.TargetVelocity, pitchMaxRateRadPerS)
        // Bullet 旋转伺服目标与刚体右手转角相反；扣除有限偏航关节的参考帧偏置后与初始装配保持同一取负约定。
        yawMotor.set(MotorParam.ServoTarget, TurretStabilizerMath.nativeYawTargetRad(targetYawRad, yawFrameOffsetRad))
        pitchMotor.set(MotorParam.ServoTarget, -targetPitchRad)
        yawMotor.setMotorEnabled(true)
        yawMotor.setServoEnabled(true)
        pitchMotor.setMotorEnabled(true)
        pitchMotor.setServoEnabled(true)
    }

    /**
     * 仅物理线程调用：彻底关闭偏航/俯仰旋转电机，改由 New6Dof 关节自身的粘性阻尼约束
     * （刚度为 0，仅启用限幅后的阻尼行）抑制自由摆动，绝不用电机冒充阻尼。
     */
    private fun releaseServoToJointDampingOnPhysicsThread(activeRig: TurretRig) {
        val yawMotor = activeRig.yawJoint.getRotationMotor(1)
        val pitchMotor = activeRig.pitchJoint.getRotationMotor(0)
        yawMotor.setServoEnabled(false)
        yawMotor.setMotorEnabled(false)
        pitchMotor.setServoEnabled(false)
        pitchMotor.setMotorEnabled(false)

        activeRig.yawJoint.setStiffness(YAW_DOF_INDEX, 0f, true)
        activeRig.yawJoint.setDamping(YAW_DOF_INDEX, plan.freeYawDampingNmsPerRad, true)
        activeRig.yawJoint.enableSpring(YAW_DOF_INDEX, plan.freeYawDampingNmsPerRad > 0f)

        activeRig.pitchJoint.setStiffness(PITCH_DOF_INDEX, 0f, true)
        activeRig.pitchJoint.setDamping(PITCH_DOF_INDEX, plan.freePitchDampingNmsPerRad, true)
        activeRig.pitchJoint.enableSpring(PITCH_DOF_INDEX, plan.freePitchDampingNmsPerRad > 0f)
    }

    private fun measureRecoil(
        trunnion: PhysicsRigidBody,
        barrel: PhysicsRigidBody,
        trunnionPlan: NativeHullPlan,
        barrelPlan: NativeHullPlan,
    ): RecoilSlideKinematics {
        val trunnionRot = trunnion.getPhysicsRotationDp(Quatd()).toJoml()
        val trunnionPos = trunnion.getPhysicsLocationDp(Vec3d())
        val barrelPos = barrel.getPhysicsLocationDp(Vec3d())
        val trunnionVel = trunnion.getLinearVelocityDp(Vec3d())
        val barrelVel = barrel.getLinearVelocityDp(Vec3d())
        val trunnionAngVel = trunnion.getAngularVelocityDp(Vec3d())
        val axis = rotateVector(trunnionRot, 0.0, 0.0, 1.0)
        val bindOffset = barrelPlan.massCenter.sub(trunnionPlan.massCenter, Vector3d())
        val expectedOffset = rotateVector(trunnionRot, bindOffset.x, bindOffset.y, bindOffset.z)
        val delta = Vector3d(
            barrelPos.x - trunnionPos.x - expectedOffset.x,
            barrelPos.y - trunnionPos.y - expectedOffset.y,
            barrelPos.z - trunnionPos.z - expectedOffset.z,
        )
        val omega = Vector3d(trunnionAngVel.x, trunnionAngVel.y, trunnionAngVel.z)
        val rigidOffsetVelocity = omega.cross(expectedOffset, Vector3d())
        val slideVelocity = Vector3d(
            barrelVel.x - trunnionVel.x - rigidOffsetVelocity.x,
            barrelVel.y - trunnionVel.y - rigidOffsetVelocity.y,
            barrelVel.z - trunnionVel.z - rigidOffsetVelocity.z,
        )
        val travel = -delta.dot(axis)
        val lateralError = Vector3d(axis).mul(travel).add(delta).length()
        return RecoilSlideKinematics(
            travelM = travel,
            velocityMps = -slideVelocity.dot(axis),
            axisForwardX = axis.x,
            axisForwardY = axis.y,
            axisForwardZ = axis.z,
            shiftWorldX = delta.x,
            shiftWorldY = delta.y,
            shiftWorldZ = delta.z,
            lateralErrorM = lateralError,
        )
    }

    private fun applyRecoilSpring(activeRig: TurretRig, wakeAll: () -> Unit) {
        val trunnion = activeRig.trunnion ?: return
        val recoilPlan = plan.recoil ?: return
        val kinematics = measureRecoil(trunnion, activeRig.barrel, recoilPlan.trunnion, plan.barrel)
        if (!kinematics.travelM.isFinite() || !kinematics.velocityMps.isFinite() ||
            !kinematics.axisForwardX.isFinite() || !kinematics.axisForwardY.isFinite() ||
            !kinematics.axisForwardZ.isFinite()
        ) return
        if (abs(kinematics.travelM) < RECOIL_SLEEP_TRAVEL_EPSILON_M &&
            abs(kinematics.velocityMps) < RECOIL_SLEEP_VELOCITY_EPSILON_MPS
        ) return
        val force = recoilSpringForceN(
            recoilPlan.stiffnessNPerM,
            recoilPlan.dampingNsPerM,
            kinematics.travelM,
            kinematics.velocityMps,
        )
        if (!force.isFinite() || force == 0.0) return
        val fx = (force * kinematics.axisForwardX).toFloat()
        val fy = (force * kinematics.axisForwardY).toFloat()
        val fz = (force * kinematics.axisForwardZ).toFloat()
        if (!fx.isFinite() || !fy.isFinite() || !fz.isFinite()) return
        if (!activeRig.barrel.isActive || !trunnion.isActive) wakeAll()
        activeRig.barrel.applyCentralForce(Vector3f(fx, fy, fz))
        trunnion.applyCentralForce(Vector3f(-fx, -fy, -fz))
    }

    private fun readMountSample(hull: PhysicsRigidBody, activeRig: TurretRig, frame: Long): NativeMountSample {
        val hullRot = hull.getPhysicsRotationDp(Quatd())
        val turretRot = activeRig.turret.getPhysicsRotationDp(Quatd())
        val pitchBodyRot = activeRig.pitchBody.getPhysicsRotationDp(Quatd())
        val rawYaw = rotationAboutYRad(hullRot, turretRot)
        val rawPitch = rotationAboutXRad(turretRot, pitchBodyRot)
        val nativePitchAngles = activeRig.pitchJoint.getAngles(Vector3f())
        val nativeYawAngles = activeRig.yawJoint.getAngles(Vector3f())
        val previous = currentSample
        val yaw = unwrapYawNearReference(rawYaw, previous.turretYawRad)
        val pitch = if (rawPitch.isFinite()) rawPitch else previous.barrelPitchRad

        val trunnion = activeRig.trunnion
        val recoilPlan = plan.recoil
        if (trunnion == null || recoilPlan == null) {
            return NativeMountSample(
                frame = frame,
                turretYawRad = yaw,
                barrelPitchRad = pitch,
                pitchNativeXRad = nativePitchAngles.x,
                yawNativeYRad = nativeYawAngles.y,
            )
        }
        val kinematics = measureRecoil(trunnion, activeRig.barrel, recoilPlan.trunnion, plan.barrel)
        val barrelLag = rotationAboutXRad(pitchBodyRot, activeRig.barrel.getPhysicsRotationDp(Quatd()))
        val recoilM = if (kinematics.travelM.isFinite() && kinematics.velocityMps.isFinite()) {
            kinematics.travelM.toFloat()
        } else previous.barrelRecoilM
        val recoilVel = if (kinematics.travelM.isFinite() && kinematics.velocityMps.isFinite()) {
            kinematics.velocityMps.toFloat()
        } else previous.barrelRecoilVelMps
        val axis = if (kinematics.axisForwardX.isFinite() && kinematics.axisForwardY.isFinite() &&
            kinematics.axisForwardZ.isFinite()
        ) Vec3(kinematics.axisForwardX, kinematics.axisForwardY, kinematics.axisForwardZ) else previous.recoilAxis
        val shift = if (kinematics.shiftWorldX.isFinite() && kinematics.shiftWorldY.isFinite() &&
            kinematics.shiftWorldZ.isFinite()
        ) Vec3(kinematics.shiftWorldX, kinematics.shiftWorldY, kinematics.shiftWorldZ) else previous.recoilShiftWorld
        return NativeMountSample(
            frame = frame,
            turretYawRad = yaw,
            barrelPitchRad = pitch,
            pitchNativeXRad = nativePitchAngles.x,
            yawNativeYRad = nativeYawAngles.y,
            barrelRecoilM = recoilM,
            barrelRecoilVelMps = recoilVel,
            barrelLagRad = if (barrelLag.isFinite()) barrelLag else previous.barrelLagRad,
            recoilLateralErrorM = kinematics.lateralErrorM.toFloat(),
            recoilAxis = axis,
            recoilShiftWorld = shift,
        )
    }

    private fun unwrapYawNearReference(rawYaw: Float, referenceYaw: Float): Float {
        if (!referenceYaw.isFinite() || !rawYaw.isFinite()) return rawYaw
        var delta = rawYaw - referenceYaw
        delta -= (2.0 * PI).toFloat() * floor((delta + PI.toFloat()) / (2.0 * PI).toFloat())
        return referenceYaw + delta
    }

    companion object {
        const val DEFAULT_TURRET_ID: String = "main"
        private const val PITCH_DOF_INDEX = 3
        private const val YAW_DOF_INDEX = 4
        private const val TARGET_EPSILON_RAD = 1.0e-5f
        private const val RECOIL_SLEEP_TRAVEL_EPSILON_M = 5.0e-4
        private const val RECOIL_SLEEP_VELOCITY_EPSILON_MPS = 5.0e-3
        private const val SLIDE_SOLVER_ITERATIONS = 100
        private const val TURRET_PITCH_SOLVER_ITERATIONS = 100
    }
}
