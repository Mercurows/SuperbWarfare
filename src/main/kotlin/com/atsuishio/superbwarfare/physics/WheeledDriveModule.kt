package com.atsuishio.superbwarfare.physics

import cn.solarmoon.spark_core.physics.PhysicsHost
import cn.solarmoon.spark_core.physics.body.onPrePhysicsTick
import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import cn.solarmoon.spark_core.util.Subscription
import com.atsuishio.superbwarfare.compat.movingplatform.MovingPlatformCompat
import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineType
import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelSide
import com.atsuishio.superbwarfare.entity.vehicle.VehicleAssemblingTableVehicleEntity
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.physics.NativeBodyBuilder.fmt
import com.atsuishio.superbwarfare.physics.NativeBodyBuilder.rotateVector
import com.atsuishio.superbwarfare.physics.NativeBodyBuilder.rotationAboutSteeredXRad
import com.atsuishio.superbwarfare.physics.NativeBodyBuilder.rotationAboutYRad
import com.atsuishio.superbwarfare.physics.NativeBodyBuilder.toJoml
import com.atsuishio.superbwarfare.physics.ground.*
import com.atsuishio.superbwarfare.physics.terrain.SmoothTerrainContact
import com.atsuishio.superbwarfare.physics.terrain.SmoothTerrainContactMath
import com.atsuishio.superbwarfare.physics.wheeled.*
import com.jme3.bullet.RotationOrder
import com.jme3.bullet.collision.AfMode
import com.jme3.bullet.joints.New6Dof
import com.jme3.bullet.joints.motors.MotorParam
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Matrix3f
import com.jme3.math.Vector3f
import com.simsilica.mathd.Quatd
import com.simsilica.mathd.Vec3d
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.phys.Vec3
import org.joml.Quaterniond
import org.joml.Quaternionf
import org.joml.Vector3d
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.min

/**
 * 可组合的轮式行走子系统模块：负责在车体刚体上挂载 N 个独立圆柱车轮、
 * `RotationOrder.XZY` 原生 `New6Dof`（隐式弹簧避震 / 前轮阿克曼转向伺服 / 滚动马达）、
 * 逐轮 [SmoothTerrainContact] 双段爬坡接触改写、防倾杆力矩与 [GroundDriveController]/[GroundEngine] 动力链。
 */
internal class WheeledDriveModule(
    val plan: NativeWheeledPlan,
    val stepHeightM: Float,
    private val totalVehicleMassKg: Float,
    private val chassis: ChassisJointModule? = null,
) : GroundDriveModule {
    @Volatile override var underTow = false

    private class WheelFrame(val owner: PhysicsRigidBody, val center: Vector3d) {
        val position = Vec3d()
        val rotation = Quatd()
        val orientation = Quaterniond()
        val forward = Vector3d()
        val left = Vector3d()
        val up = Vector3d()

        fun sample() {
            owner.getPhysicsLocationDp(position)
            owner.getPhysicsRotationDp(rotation)
            orientation.set(rotation.x, rotation.y, rotation.z, rotation.w).normalize()
            orientation.transform(forward.set(0.0, 0.0, 1.0))
            orientation.transform(left.set(1.0, 0.0, 0.0))
            orientation.transform(up.set(0.0, 1.0, 0.0))
        }
    }

    private val frames = mutableMapOf<String, WheelFrame>()

    private data class WheelRig(
        val frame: WheelFrame,
        val plan: NativeWheelPlan,
        val body: PhysicsRigidBody,
        val joint: New6Dof,
        val terrainContact: SmoothTerrainContact,
        val stepDamper: StepDamper = StepDamper(),
        var longitudinalScale: Float = 1f,
        var lateralScale: Float = 1.35f,
    )

    @Volatile
    private var rigs: List<WheelRig> = emptyList()

    @Volatile
    private var hullTerrainContact: SmoothTerrainContact? = null

    @Volatile
    override var latestRenderState: VehiclePhysicsRenderState = VehiclePhysicsRenderState(
        physicsFrame = 0L,
        wheels = plan.wheels.map {
            WheelRenderState(index = it.index, side = it.side, steerable = it.steerable)
        },
        grounded = false,
    )
        private set

    @Volatile
    override var driveOutput: GroundDriveOutput? = null
        private set
    override var waterState = GroundWaterState()
    override var contactMotion = GroundContactMotion.REST
        private set
    private var wheelsLocked = false

    // 驾驶员与诊断输入（游戏线程写、物理线程读；全标量 volatile，无锁交换）
    @Volatile
    private var requestedThrottle: Double = 0.0

    @Volatile
    private var requestedSteer: Double = 0.0

    @Volatile
    private var chairHeadYaw = Double.NaN

    private data class TableView(val yaw: Double, val pitch: Double)
    @Volatile private var tableView: TableView? = null

    @Volatile
    private var requestedBrake: Boolean = false

    @Volatile
    private var driverSeated: Boolean = false

    @Volatile
    private var enginePowered: Boolean = false

    @Volatile
    private var debugDriveActive: Boolean = false

    @Volatile
    private var debugDriveUntilTick: Long = Long.MIN_VALUE

    // 物理线程独占状态
    private val drive = GroundDriveController(plan.driveConfig)
    private val drift = HandbrakeDrift()
    private val relativeVelocity = Vec3d()
    private val relativeOmega = Vec3d()
    private val frictionAxes = Vector3f()
    private val halfContactLength = plan.wheels.maxOf { abs(it.hubLocal.z - plan.hull.massCenter.z) }.coerceAtLeast(0.1)
    private var rampProbe: GroundRampProbe? = null
    private val contacts = GroundContactBudget(plan.wheels.size, totalVehicleMassKg * plan.gravity, plan.wheelFriction)
    private val wheelChairControl: WheelChairControl? = if (plan.wheelChair) WheelChairControl() else null
    private val prevRawSpinRad = FloatArray(plan.wheels.size)
    private val accumulatedSpinRad = DoubleArray(plan.wheels.size)
    private val odometers = Array(plan.wheels.size) { HubOdometer() }
    private val rollingSpeedMps = DoubleArray(plan.wheels.size)
    private val skidGates = Array(plan.wheels.size) { TyreSkidGate() }
    private val driveSpins = Array(plan.wheels.size) { if (plan.wheels[it].driven) DriveSpin() else null }
    private var stepDt = 0.0
    private val spinInitialized = BooleanArray(plan.wheels.size)
    private val lastWheelTravelM = FloatArray(plan.wheels.size)

    override val isGroundSupported: Boolean get() = latestRenderState.grounded

    override val extraBodyCount: Int get() = plan.wheels.size
    override val extraJointCount: Int get() = plan.wheels.size
    override fun terrainPadXZ(): Double = 2.0
    override fun terrainPadY(): Double = 2.0

    override fun extraTerrainSpheres(): List<TerrainFootprintSphere> =
        plan.wheels.map { w ->
            TerrainFootprintSphere(
                centerLocal = w.hubLocal,
                radiusM = maxOf(w.radiusM, w.halfWidthM).toDouble() + 0.5,
            )
        }

    override fun constructOnServerThread(
        tag: String,
        host: PhysicsHost,
        hull: PhysicsRigidBody,
        hullPlan: NativeHullPlan,
        initialRootPosition: Vec3,
        initialRootRotation: Quaternionf,
    ): ModuleParts {
        val wheelTuning = RigidBodyTuning(
            friction = plan.wheelFriction * 1.45f,
            restitution = BODY_RESTITUTION,
            linearDamping = WHEEL_LINEAR_DAMPING,
            angularDamping = WHEEL_ANGULAR_DAMPING,
            linearSleepingThreshold = LINEAR_SLEEPING_THRESHOLD,
            angularSleepingThreshold = ANGULAR_SLEEPING_THRESHOLD,
            ccdMotionThreshold = CCD_MOTION_THRESHOLD,
            ccdSweptSphereRadius = CCD_SWEPT_SPHERE_RADIUS,
        )
        val builtRigs = plan.wheels.map { wheelPlan ->
            val start = chassis?.frame(wheelPlan.chassisId)
            val wheelBody = NativeBodyBuilder.buildCylinderWheelBody(
                name = "sbw_${tag}_${wheelPlan.name}",
                wheelPlan = wheelPlan,
                host = host,
                tuning = wheelTuning,
                initialRootPosition = start?.position ?: initialRootPosition,
                initialRootRotation = start?.rotation ?: initialRootRotation,
            )
            // Local X follows the steered axle; equal Y/Z components prevent grip oscillating as the tyre spins.
            wheelBody.setAnisotropicFriction(Vector3f(1.35f, 1f, 1f), AfMode.basic)
            val parent = chassis?.plan(wheelPlan.chassisId, hullPlan) ?: hullPlan
            val frame = frames.getOrPut(wheelPlan.chassisId) {
                WheelFrame(chassis?.body(wheelPlan.chassisId) ?: hull, parent.massCenter)
            }
            val joint = buildWheelJoint(frame.owner, parent, wheelBody, wheelPlan)
            val terrainContact = SmoothTerrainContact.forWheel(
                radiusM = wheelPlan.radiusM,
                stepHeightM = stepHeightM,
            )
            WheelRig(frame, wheelPlan, wheelBody, joint, terrainContact)
        }
        rigs = builtRigs
        // 车体同步挂载懒判定 `GROUND` 模式地形接触：
        // 仅在车体真实碰到地形时按方块格心查整车倾斜支撑面（前后轴轮底连续插值 + 抬头悬伸轻度外推），
        // 既允许 5 米长车在后轮仍处低地时车头顺利越过前方的下一级 1 格台阶，又保证平地 2 格实墙零穿模阻挡。
        val hullHalfXZ = hullPlan.boxes.maxOfOrNull { box ->
            val dx = abs(box.center.x - hullPlan.massCenter.x) + box.halfExtents.length()
            val dz = abs(box.center.z - hullPlan.massCenter.z) + box.halfExtents.length()
            maxOf(dx, dz)
        }?.toFloat() ?: hullPlan.boundingRadius.toFloat()
        val frontWheelIdx = builtRigs.indices.filter { idx ->
            builtRigs[idx].plan.hubLocal.z >= builtRigs.maxOf { it.plan.hubLocal.z } - 0.25
        }
        val rearWheelIdx = builtRigs.indices.filter { idx ->
            builtRigs[idx].plan.hubLocal.z <= builtRigs.minOf { it.plan.hubLocal.z } + 0.25
        }
        hullTerrainContact = SmoothTerrainContact.forHull(
            stepHeightM = stepHeightM,
            horizontalHalfExtentM = hullHalfXZ,
        ) { hullBody, worldX, worldZ ->
            computeTiltedSupportBottomY(hullBody, builtRigs, frontWheelIdx, rearWheelIdx, worldX, worldZ)
        }
        return ModuleParts(
            bodies = builtRigs.map { it.body },
            joints = builtRigs.map { it.joint },
        )
    }

    override fun onAttachedOnPhysicsThread(
        physics: PhysicsLevel,
        hull: PhysicsRigidBody,
        hullPlan: NativeHullPlan,
        stepSecondsProvider: () -> Float,
        wakeAll: () -> Unit,
    ): List<Subscription> {
        val activeRigs = rigs
        rampProbe = GroundRampProbe(physics, activeRigs.map {
            GroundRampProbe.Wheel(it.body, it.plan.side, it.plan.hubLocal.z, it.plan.radiusM)
        }, stepHeightM, hullPlan)
        val subs = ArrayList<Subscription>(activeRigs.size * 3 + 4)
        hullTerrainContact?.let { subs += it.attach(physics, hull, stepSecondsProvider) }
        for (wheel in activeRigs) {
            subs += wheel.terrainContact.attach(physics, wheel.body, stepSecondsProvider)
        }
        subs += hull.onPrePhysicsTick {
            val dt = stepSecondsProvider()
            stepDt = dt.toDouble()
            stepVehicleControls(hull, activeRigs, dt, wakeAll)
        }
        return subs
    }

    override fun onServerTick(entity: VehicleEntity, level: ServerLevel) {
        drive.updateRecovery(entity.leftWheelRecovery, entity.rightWheelRecovery, entity.mainEngineRecovery)
        if (wheelChairControl != null && entity.jumpCoolDown > 0) {
            entity.jumpCoolDown = wheelChairControl.tickJumpCooldown(entity.jumpCoolDown)
        }
        if (debugDriveActive) {
            if (level.gameTime > debugDriveUntilTick) {
                debugDriveActive = false
                requestedThrottle = 0.0
                requestedSteer = 0.0
                requestedBrake = false
                enginePowered = false
            } else {
                enginePowered = true
                return
            }
        }
        val driver = entity.getActiveDriver()
        val hasDriver = driver != null
        tableView = if (entity is VehicleAssemblingTableVehicleEntity && driver != null &&
            driver.yHeadRot.isFinite() && driver.xRot.isFinite())
            TableView(driver.yHeadRot.toDouble(), driver.xRot.toDouble()) else null
        chairHeadYaw = if (wheelChairControl != null && driver != null && entity.computed().engineType == EngineType.WHEELCHAIR)
            driver.yHeadRot.toDouble() else Double.NaN
        driverSeated = hasDriver
        if (!hasDriver) {
            requestedThrottle = 0.0
            requestedSteer = 0.0
            requestedBrake = false
            entity.groundEngine?.stop()
            enginePowered = false
            return
        }
        val engine = entity.groundEngine ?: GroundEngine().also { entity.groundEngine = it }
        engine.tick(entity, driveOutput, chair = wheelChairControl)
        enginePowered = engine.running
    }

    override fun onCloseOnServerThread(entity: VehicleEntity?) {
        entity?.groundEngine?.stop()
        wheelChairControl?.reset()
    }

    override fun onDetachedOnPhysicsThread() {
        rigs = emptyList()
        frames.clear()
        hullTerrainContact = null
        rampProbe = null
    }

    /** 接收驾驶员按键状态（服务端线程调用）。 */
    override fun setDriverInput(session: VehicleBody, throttle: Double, steer: Double, brake: Boolean, invertTrackedSteering: Boolean) {
        debugDriveActive = false
        requestedThrottle = if (throttle.isFinite()) throttle.coerceIn(-1.0, 1.0) else 0.0
        requestedSteer = if (steer.isFinite()) steer.coerceIn(-1.0, 1.0) else 0.0
        requestedBrake = brake
        driverSeated = session.entity?.getActiveDriver() != null
        wakeIfCommanded(session)
    }

    /** OP 诊断用：注入临时驾驶指令（持续 [durationTicks] 个游戏 tick）。 */
    override fun debugDrive(
        session: VehicleBody,
        level: ServerLevel,
        throttle: Double,
        steer: Double,
        brake: Boolean,
        durationTicks: Int,
    ): Boolean {
        requestedThrottle = if (throttle.isFinite()) throttle.coerceIn(-1.0, 1.0) else 0.0
        requestedSteer = if (steer.isFinite()) steer.coerceIn(-1.0, 1.0) else 0.0
        requestedBrake = brake
        debugDriveActive = durationTicks > 0
        debugDriveUntilTick = level.gameTime + durationTicks.coerceAtLeast(0)
        enginePowered = debugDriveActive
        wakeIfCommanded(session)
        return true
    }

    /** OP 诊断用：触发跳跃型轮式载具（轮椅 / 载具组装台）单次竖直起跳冲量。 */
    fun debugJump(session: VehicleBody, speedMps: Double): Boolean {
        val chair = wheelChairControl ?: return false
        if (!speedMps.isFinite() || speedMps <= 0.0) return false
        if (!chair.requestJump(speedMps)) return false
        session.submitPhysics("wake wheeled jump") { _, _ ->
            session.wakeAllBodiesOnPhysicsThread()
        }
        return true
    }

    private fun wakeIfCommanded(session: VehicleBody) {
        if (abs(requestedThrottle) > 0.01 || abs(requestedSteer) > 0.01 || requestedBrake) {
            session.submitPhysics("wake wheeled assembly") { _, _ ->
                session.wakeAllBodiesOnPhysicsThread()
            }
        }
    }

    override fun onPostPhysicsStep(
        hull: PhysicsRigidBody,
        hullPlan: NativeHullPlan,
        frame: Long,
        wakeAll: () -> Unit,
    ) {
        val activeRigs = rigs
        if (activeRigs.isEmpty()) return
        frames.values.forEach { it.sample() }
        val wheelStates = ArrayList<WheelRenderState>(activeRigs.size)
        var rolling = 0.0
        var groundSlip = 0f
        var contactCount = 0
        for (i in activeRigs.indices) {
            val rig = activeRigs[i]
            val hullLoc = rig.frame.position
            val hullRotDp = rig.frame.rotation
            val hullRot = rig.frame.orientation
            val hullUp = rig.frame.up
            val forward = rig.frame.forward
            val left = rig.frame.left
            val hullCom = rig.frame.center
            rig.terrainContact.flushStepObservation()
            val wheelLoc = rig.body.getPhysicsLocationDp(Vec3d())
            val wheelRotDp = rig.body.getPhysicsRotationDp(Quatd())

            val relHubLocal = Vector3d(
                rig.plan.hubLocal.x - hullCom.x,
                rig.plan.hubLocal.y - hullCom.y,
                rig.plan.hubLocal.z - hullCom.z,
            )
            val expectedHubOffset = rotateVector(hullRot, relHubLocal.x, relHubLocal.y, relHubLocal.z)
            val dx = wheelLoc.x - (hullLoc.x + expectedHubOffset.x)
            val dy = wheelLoc.y - (hullLoc.y + expectedHubOffset.y)
            val dz = wheelLoc.z - (hullLoc.z + expectedHubOffset.z)
            val travelM = (dx * hullUp.x + dy * hullUp.y + dz * hullUp.z).toFloat()
                .takeIf { it.isFinite() }
                ?.coerceIn(-rig.plan.suspension.limitDownM.toFloat() - 0.1f, rig.plan.suspension.limitUpM.toFloat() + 0.1f)
                ?: 0f
            lastWheelTravelM[i] = travelM

            val steerRad = if (rig.plan.steerable) {
                rotationAboutYRad(hullRotDp, wheelRotDp).takeIf { it.isFinite() } ?: 0f
            } else 0f

            val wheelGrounded = MovingPlatformCompat.grounded(rig.body, rig.terrainContact.grounded || rig.body.isColliding || !rig.body.isActive)
            val travel = odometers[i].advance(wheelLoc.x, wheelLoc.y, wheelLoc.z, forward, left, steerRad.toDouble(), MovingPlatformCompat.support(rig.body))
            rollingSpeedMps[i] = if (stepDt > 0.0) travel / stepDt else 0.0
            val rawSpin = rotationAboutSteeredXRad(hullRotDp, wheelRotDp, steerRad)
            val axleDelta = if (rawSpin.isFinite() && spinInitialized[i]) {
                var delta = rawSpin - prevRawSpinRad[i]
                delta -= (2.0 * PI).toFloat() * floor((delta + PI.toFloat()) / (2.0 * PI).toFloat())
                delta.toDouble()
            } else 0.0
            val radius = rig.plan.radiusM.toDouble()
            val spin = driveSpins[i]
            val rotation = when {
                spin != null && stepDt > 0.0 -> spin.advance(stepDt, wheelGrounded, travel,
                    axleDelta * radius / stepDt, driveOutput, locked = wheelsLocked) / radius
                wheelsLocked -> 0.0
                wheelGrounded -> travel / radius
                else -> axleDelta
            }
            accumulatedSpinRad[i] += rotation
            val suspension = rig.plan.suspension
            val normalLoad = if (suspension.rigid) {
                (MovingPlatformCompat.support(rig.body)?.takeIf { it.deckContact }?.sum?.impulseNs ?: rig.terrainContact.supportImpulseNs) / stepDt.coerceAtLeast(1e-6)
            } else (travelM - suspension.restPositionM) * suspension.stiffnessNPerM
            // Use physical tyre travel for rolling/braking, including passive wheels.
            // Powered wheelspin also includes the drivetrain slip visible to clients.
            val tread = when {
                wheelsLocked -> 0.0
                spin != null && spin.slipGain > 0f -> rotation * radius
                else -> axleDelta * radius
            }
            val skid = skidGates[i].update(stepDt, MovingPlatformCompat.grounded(rig.body, rig.terrainContact.grounded),
                normalLoad / rig.plan.staticLoadN, travel, tread, odometers[i].lateralDistance, wheelsLocked,
                reversing = driveOutput?.reversingBrake == true)
            groundSlip = maxOf(groundSlip, skid)
            spinInitialized[i] = rawSpin.isFinite()
            prevRawSpinRad[i] = rawSpin
            if (wheelGrounded) {
                rolling += abs(travel)
                contactCount++
            }
            wheelStates += WheelRenderState(
                index = rig.plan.index,
                side = rig.plan.side,
                suspensionTravel = travelM,
                steeringAngle = steerRad,
                spin = accumulatedSpinRad[i].toFloat(),
                grounded = wheelGrounded,
                steerable = rig.plan.steerable,
            )
        }

        val anyWheelGrounded = contactCount > 0
        val divisor = contactCount * stepDt
        contactMotion = if (divisor > 0.0) GroundContactMotion(
            rolling / divisor, 0.0, false, waterState.immersion, groundSlip,
        ) else GroundContactMotion(0.0, 0.0, false, waterState.immersion)
        val grounded = anyWheelGrounded || MovingPlatformCompat.grounded(hull, hull.isColliding || !hull.isActive)
        wheelChairControl?.afterSolve(anyWheelGrounded)
        val output = driveOutput
        val leftTravel = wheelStates.filter { it.side == WheelSide.LEFT }.map { it.suspensionTravel }.average()
            .takeIf { it.isFinite() }?.toFloat() ?: 0f
        val rightTravel = wheelStates.filter { it.side == WheelSide.RIGHT }.map { it.suspensionTravel }.average()
            .takeIf { it.isFinite() }?.toFloat() ?: 0f
        latestRenderState = VehiclePhysicsRenderState(
            physicsFrame = frame,
            leftTravel = leftTravel,
            rightTravel = rightTravel,
            wheels = wheelStates,
            grounded = grounded,
            engineLoad = output?.engineLoad?.toFloat() ?: 0f,
            engineRev = output?.engineRev?.toFloat() ?: 0f,
        )
    }

    override fun diagnosticStatusSuffix(): String {
        val r = latestRenderState
        val groundedWheels = r.wheels.count { it.grounded }
        val activeRigs = rigs
        val hf = activeRigs.sumOf { it.terrainContact.heightFieldContacts }
        val pad = activeRigs.sumOf { it.terrainContact.liftPadContacts }
        val wall = activeRigs.sumOf { it.terrainContact.wallContacts }
        val hc = hullTerrainContact
        val hullStat = if (hc != null) ",hHf=${hc.heightFieldContacts},hPad=${hc.liftPadContacts},hIg=${hc.ignoredContacts}" else ""
        return "(load=${r.engineLoad},rev=${r.engineRev},gWheels=$groundedWheels/${r.wheels.size},hf=$hf,pad=$pad,wall=$wall$hullStat)"
    }

    override fun describeAttachLog(): String =
        "wheeled(hullMassKg=${fmt(plan.hull.massKg)}, wheelMassKg=${fmt(plan.wheels.first().massKg)}, " +
            "stepHeightM=${fmt(stepHeightM)}, wheels=${plan.wheels.joinToString(",") { w ->
                "${w.name}(r=${fmt(w.radiusM)},steer=${w.steerable},drive=${w.driven})"
            }})"

    private fun buildWheelJoint(
        hull: PhysicsRigidBody,
        hullPlan: NativeHullPlan,
        wheel: PhysicsRigidBody,
        wheelPlan: NativeWheelPlan,
    ): New6Dof {
        val hullCom = hullPlan.massCenter
        val pivotInA = Vector3f(
            (wheelPlan.hubLocal.x - hullCom.x).toFloat(),
            (wheelPlan.hubLocal.y - hullCom.y).toFloat(),
            (wheelPlan.hubLocal.z - hullCom.z).toFloat(),
        )
        val joint = New6Dof(hull, wheel, pivotInA, Vector3f.ZERO, Matrix3f(), Matrix3f(), RotationOrder.XZY)

        val susp = wheelPlan.suspension
        joint.set(MotorParam.LowerLimit, 0, 0f)
        joint.set(MotorParam.UpperLimit, 0, 0f)
        joint.set(MotorParam.LowerLimit, 2, 0f)
        joint.set(MotorParam.UpperLimit, 2, 0f)

        if (susp.rigid) {
            // 硬性悬挂（如轮椅）：垂直自由度刚性锁死，避免超硬短程弹簧在轻型小轮上产生微颤阻碍休眠。
            joint.set(MotorParam.LowerLimit, 1, 0f)
            joint.set(MotorParam.UpperLimit, 1, 0f)
            joint.set(MotorParam.Bounce, 1, 0f)
            joint.enableSpring(1, false)
        } else {
            joint.set(MotorParam.LowerLimit, 1, -susp.limitDownM.toFloat())
            joint.set(MotorParam.UpperLimit, 1, susp.limitUpM.toFloat())
            joint.set(MotorParam.Bounce, 1, 0f)
            joint.enableSpring(1, true)
            joint.setStiffness(1, susp.stiffnessNPerM.toFloat(), false)
            joint.setDamping(1, susp.baseDampingNsPerM.toFloat(), false)
            joint.setEquilibriumPoint(1, susp.restPositionM.toFloat())
        }

        joint.set(MotorParam.LowerLimit, 5, 0f)
        joint.set(MotorParam.UpperLimit, 5, 0f)

        if (wheelPlan.steerable) {
            val maxSteer = plan.maxSteerRad
            // 转向伺服扭矩按整车质量等比缩放，轻型轮椅维持合理上限避免小脚轮求解震荡。
            val steerTorqueNm = (totalVehicleMassKg * STEER_SERVO_TORQUE_PER_KG).coerceAtLeast(MIN_LIGHT_STEER_SERVO_TORQUE_NM)
            val steerRateRadPerS = (maxSteer / plan.driveConfig.steeringResponseSeconds.coerceAtLeast(0.08).toFloat())
                .coerceIn(MIN_STEER_RATE_RAD_PER_S, MAX_STEER_RATE_RAD_PER_S)
            joint.set(MotorParam.LowerLimit, 4, -maxSteer)
            joint.set(MotorParam.UpperLimit, 4, maxSteer)
            val steerMotor = joint.getRotationMotor(1)
            steerMotor.setServoEnabled(true)
            steerMotor.setMotorEnabled(true)
            steerMotor.set(MotorParam.MaxMotorForce, steerTorqueNm)
            steerMotor.set(MotorParam.TargetVelocity, steerRateRadPerS)
            steerMotor.set(MotorParam.ServoTarget, 0f)
        } else {
            joint.set(MotorParam.LowerLimit, 4, 0f)
            joint.set(MotorParam.UpperLimit, 4, 0f)
        }

        joint.set(MotorParam.LowerLimit, 3, 1f)
        joint.set(MotorParam.UpperLimit, 3, -1f)
        val spinMotor = joint.getRotationMotor(0)
        spinMotor.setServoEnabled(false)
        spinMotor.setMotorEnabled(true)
        spinMotor.set(MotorParam.TargetVelocity, 0f)
        spinMotor.set(MotorParam.MaxMotorForce, 0f)

        joint.overrideIterations(WHEEL_JOINT_SOLVER_ITERATIONS)
        return joint
    }

    private fun stepVehicleControls(
        hull: PhysicsRigidBody,
        activeRigs: List<WheelRig>,
        dt: Float,
        wakeAll: () -> Unit,
    ) {
        val dtD = dt.toDouble().coerceIn(1.0 / 240.0, 1.0 / 15.0)
        val hullRot = hull.getPhysicsRotationDp(Quatd()).toJoml()
        val hullLinVel = MovingPlatformCompat.relativeLinear(hull, relativeVelocity)
        val forward = rotateVector(hullRot, 0.0, 0.0, 1.0)
        val forwardSpeedMps = hullLinVel.x * forward.x + hullLinVel.y * forward.y + hullLinVel.z * forward.z
        val axle = rotateVector(hullRot, 1.0, 0.0, 0.0)
        frames.values.forEach { it.sample() }
        contacts.clear()
        for ((i, rig) in activeRigs.withIndex()) {
            val w = rig.plan
            contacts.sample(i, rig.body, rig.terrainContact, w.driven, w.staticLoadN, w.suspension,
                lastWheelTravelM[i], w.radiusM, rig.frame.forward, rig.frame.left, waterState.floatSupport)
        }
        val headYaw = chairHeadYaw
        val brakeCmd = requestedBrake
        val gaze = wheelChairControl?.takeIf { driverSeated && !debugDriveActive && headYaw.isFinite() }
        val gazeTarget = if (!brakeCmd && waterState.floatSupport < .5 && forward.z * axle.x - forward.x * axle.z > .25)
            gaze?.gazeRate(headYaw, forward.x, forward.z) else null
        val steerCmd = if (gaze == null && (driverSeated || debugDriveActive))
            drive.damagedSteer(requestedSteer, requestedThrottle) else 0.0
        val unattended = GroundRolling.parkingBrake(driverSeated, debugDriveActive)
        val freeRoll = unattended && underTow
        val parked = unattended && !freeRoll
        val parkingGrip = if (parked) MovingPlatformCompat.parkingGrip(hull) else 0.0

        val ramp = if (hull.isActive && (requestedThrottle != 0.0 || abs(forward.y) > 0.12)) {
            val reverse = if (requestedThrottle == 0.0) forward.y < 0.0 else requestedThrottle < 0.0
            rampProbe?.sample(reverse, forwardSpeedMps)
        } else null
        contacts.prepareClimb(requestedThrottle, forward.y,
            hullTerrainContact?.riserAgainst(forward.x, forward.z) ?: 0.0, ramp)
        val onSteps = ramp != null || contacts.stepContact > 0.1
        for ((i, rig) in activeRigs.withIndex()) {
            rig.stepDamper.apply(rig.joint, rig.plan.suspension, lastWheelTravelM[i], dtD, onSteps)
        }
        val output = drive.step(
            GroundDriveInput(
                throttle = requestedThrottle,
                steer = steerCmd,
                brake = brakeCmd,
                parkingBrake = parked,
                powered = enginePowered && (driverSeated || debugDriveActive),
                forwardSpeedMps = forwardSpeedMps,
                forwardSlopeSin = contacts.driveSlope,
                stepContact = contacts.stepContact,
                groundedFraction = contacts.groundedFraction,
                groundSupport = contacts.support,
                gripLimitN = contacts.gripLimitN,
                water = waterState,
                dt = dtD,
            )
        )
        driveOutput = output
        MovingPlatformCompat.drive(hull, forward, output.effectiveThrottle, contacts.support > 0.0)
        val entryScale = if (ramp != null && output.effectiveThrottle != 0.0 &&
            (ramp.continuous || forwardSpeedMps * output.effectiveThrottle > 2.5)
        ) ramp.riseScale.toFloat() else 0f
        hullTerrainContact?.stairEntryScale = entryScale
        for (rig in activeRigs) rig.terrainContact.stairEntryScale = entryScale
        val brakeStrength = output.brakeStrength
        val fullBrake = output.brakeLocked && !parked
        // 实际轮速方向 + 墙体接触：给 GroundWallClimbAssist 用，和传动目标/油门键无关。
        var treadSum = 0.0
        var treadCount = 0
        for (rig in activeRigs) {
            if (!rig.plan.driven) continue
            val w = MovingPlatformCompat.relativeAngular(rig.body, relativeOmega)
            val axis = rig.frame.left
            val tread = (w.x * axis.x + w.y * axis.y + w.z * axis.z) * rig.plan.radiusM
            if (tread.isFinite()) {
                treadSum += tread
                treadCount++
            }
        }
        val wheelTreadMps = if (treadCount > 0) treadSum / treadCount else 0.0
        val wallFacing = maxOf(
            contacts.wallFacing,
            hullTerrainContact?.pushFaceAgainst(forward.x, forward.z) ?: 0.0,
        ).coerceIn(0.0, 1.0)
        contacts.applyTerrainAssist(hull, axle, forward, hullLinVel, halfContactLength, output,
            dtD, hullTerrainContact?.grounded == true, wakeAll, ramp, plan.gravity,
            wallFacing, wheelTreadMps)
        val speedAuthority = min(steeringAuthority(abs(forwardSpeedMps)), output.steerAgilityScale)
        val geom = plan.steeringGeometry
        val handbrake = brakeCmd && !parked && !plan.wheelChair && geom != null
        val upright = forward.z * axle.x - forward.x * axle.z
        val support = if (upright > 0.65) contacts.support else 0.0
        val tablePivot = if (tableView != null && driverSeated && !debugDriveActive && !underTow &&
            !brakeCmd && support > .05 && waterState.floatSupport < .5) {
            WheelChairControl.tablePivotRate(steerCmd, requestedThrottle, kotlin.math.hypot(hullLinVel.x, hullLinVel.z))
        } else 0.0
        val turnTarget = gazeTarget ?: tablePivot.takeIf { it != 0.0 }
        val turnRate = turnTarget ?: 0.0
        val steer = if (steerCmd == 0.0) 0.0 else output.steering
        drift.update(dtD, handbrake, forwardSpeedMps, steer, support)
        val longitudinal = when {
            parked -> 1.85f
            handbrake -> drift.brakingScale()
            else -> (1.0 + 0.85 * output.climb).toFloat()
        }
        val maxSteerRad = plan.maxSteerRad.toDouble()
        val latLimit = if (geom != null && abs(forwardSpeedMps) > 2.5) {
            corneringSteerLimit(abs(forwardSpeedMps), geom.baseM, LATERAL_ACCEL_LIMIT_MPS2)
        } else maxSteerRad
        val maxAllowedLead = min(maxSteerRad * speedAuthority, latLimit)
        val rollingSpeed = if (support > .05 && !parked && !underTow) forwardSpeedMps else 0.0
        val articulation = chassis?.steer(steerCmd, rollingSpeed, maxAllowedLead / maxSteerRad)
        val leadSteerRad = articulation ?: if (gaze != null && geom != null) {
            gaze.gazeSteer(turnRate, forwardSpeedMps, geom.baseM).coerceIn(-maxAllowedLead, maxAllowedLead)
        } else {
            val normalShare = 1.0 - abs(tablePivot) / (PI / 2)
            (output.steering * normalShare * maxAllowedLead).coerceIn(-maxSteerRad, maxSteerRad)
        }
        val longitudinalShare = if (geom != null) GroundRolling.corneringShare(
            forwardSpeedMps, leadSteerRad, geom.baseM, plan.gravity
        ) else 1.0

        val activeDrive = output.driveForceN > 0.0
        val activeBrake = brakeStrength > 0.0 || output.reversingBrake
        wheelsLocked = fullBrake
        val target = GroundRolling.motorTarget(forwardSpeedMps, output.targetSpeedMps, dtD, plan.driveConfig.acceleration)

        val steeringActive = if (articulation == null) abs(leadSteerRad) > 0.01
            else abs(steerCmd) > .01 && abs(forwardSpeedMps) > .10
        if (activeDrive || activeBrake || steeringActive || turnRate != 0.0) {
            if (!hull.isActive) wakeAll()
        }

        if (handbrake && support > 0.1 && abs(forwardSpeedMps) > 3.0) {
            val up = rotateVector(hullRot, 0.0, 1.0, 0.0)
            val omega = MovingPlatformCompat.relativeAngular(hull, relativeOmega)
            val yawRate = omega.x * up.x + omega.y * up.y + omega.z * up.z
            val lateral = hullLinVel.x * axle.x + hullLinVel.y * axle.y + hullLinVel.z * axle.z
            val acceleration = drift.yawAcceleration(forwardSpeedMps, lateral, steer, yawRate)
            val inverseInertia = hull.getInverseInertiaLocal(Vector3f()).y
            if (acceleration != 0.0 && inverseInertia > 0f) {
                val limit = totalVehicleMassKg * plan.gravity * halfContactLength * support * .45
                val torque = (acceleration / inverseInertia).coerceIn(-limit, limit)
                hull.applyTorque(Vector3f((up.x * torque).toFloat(), (up.y * torque).toFloat(),
                    (up.z * torque).toFloat()))
            }
        }

        for ((i, wheel) in activeRigs.withIndex()) {
            val wPlan = wheel.plan
            val lateral = when {
                parked -> 1.35f
                tablePivot != 0.0 -> (1.35 - 1.23 * abs(tablePivot) / (PI / 2)).toFloat()
                turnRate != 0.0 -> (.12 + 1.23 * (abs(forwardSpeedMps) / 3.0).coerceAtMost(1.0)).toFloat()
                else -> drift.lateralScale(wPlan.steerable)
            }
            if (wheel.longitudinalScale != longitudinal || wheel.lateralScale != lateral) {
                wheel.longitudinalScale = longitudinal
                wheel.lateralScale = lateral
                frictionAxes.set(lateral, longitudinal, longitudinal)
                wheel.body.setAnisotropicFriction(frictionAxes, AfMode.basic)
            }
            if (wPlan.steerable) {
                // The hub already inherits cab yaw. Only steer the tyre by its additional local angle.
                val localLead = chassis?.wheelCorrection(wPlan.chassisId)
                    ?: wPlan.localSteering(leadSteerRad, chassis?.rotations.orEmpty())
                val wheelSteer = (geom?.wheelAngle(WheelPlanPoint(wPlan.hubLocal.x, wPlan.hubLocal.z), localLead)
                    ?: localLead).coerceIn(-maxSteerRad, maxSteerRad)
                wheel.joint.getRotationMotor(1).set(MotorParam.ServoTarget, (-wheelSteer).toFloat())
            }

            val spinMotor = wheel.joint.getRotationMotor(0)
            if (freeRoll) {
                spinMotor.set(MotorParam.TargetVelocity, 0f)
                spinMotor.set(MotorParam.MaxMotorForce, (wPlan.staticLoadN * 0.012 * wPlan.radiusM).toFloat())
                continue
            }
            if (wheelsLocked) {
                spinMotor.lockWheel()
                continue
            }
            when {
                parked -> {
                    spinMotor.set(MotorParam.TargetVelocity, 0f)
                    spinMotor.set(MotorParam.MaxMotorForce, (wPlan.staticLoadN * parkingGrip * wPlan.radiusM).toFloat())
                }
                output.reversingBrake -> {
                    // Follow each wheel's own arc through a turn, leaving grip for steering.
                    val brakeForce = contacts.brakeN(i, totalVehicleMassKg * output.brakeDecelMps2 * longitudinalShare)
                    val rolling = GroundRolling.motorTarget(rollingSpeedMps[i], 0.0, dtD, output.brakeDecelMps2)
                    spinMotor.set(MotorParam.TargetVelocity, (-rolling / wPlan.radiusM).toFloat())
                    spinMotor.set(MotorParam.MaxMotorForce, (brakeForce * wPlan.radiusM).toFloat())
                }
                brakeStrength > 0.0 -> {
                    // 渐进刹车尚未抱死：刹车力矩与发动机驱动力在轮端取净值。
                    val brakeForce = contacts.brakeN(
                        i,
                        totalVehicleMassKg * output.brakeDecelMps2 * brakeStrength * longitudinalShare,
                    )
                    val driveForce = if (activeDrive && wPlan.driven) {
                        contacts.driveN(i, output.driveForceN * longitudinalShare)
                    } else 0.0
                    val netDriveForce = driveForce - brakeForce
                    if (netDriveForce > 0.0) {
                        val diffScale = if (geom != null && abs(leadSteerRad) > 1.0e-4) {
                            geom.speedFactor(WheelPlanPoint(wPlan.hubLocal.x, wPlan.hubLocal.z), leadSteerRad)
                                .coerceIn(0.65, 1.35)
                        } else 1.0
                        val wheelOmegaRadPerS = (target * diffScale + MovingPlatformCompat.rollingOffset(wheel.body, wheel.frame.forward)) / wPlan.radiusM
                        spinMotor.set(MotorParam.TargetVelocity, (-wheelOmegaRadPerS).toFloat())
                        spinMotor.set(MotorParam.MaxMotorForce, (netDriveForce * wPlan.radiusM).toFloat())
                    } else {
                        spinMotor.set(MotorParam.TargetVelocity, 0f)
                        spinMotor.set(MotorParam.MaxMotorForce, (-netDriveForce * wPlan.radiusM).toFloat())
                    }
                }
                activeDrive && wPlan.driven -> {
                    val diffScale = if (geom != null && abs(leadSteerRad) > 1.0e-4) {
                        geom.speedFactor(WheelPlanPoint(wPlan.hubLocal.x, wPlan.hubLocal.z), leadSteerRad)
                            .coerceIn(0.65, 1.35)
                    } else 1.0
                    val wheelOmegaRadPerS = (target * diffScale + MovingPlatformCompat.rollingOffset(wheel.body, wheel.frame.forward)) / wPlan.radiusM
                    val safeTorque = contacts.driveN(i, output.driveForceN * longitudinalShare) * wPlan.radiusM
                    spinMotor.set(MotorParam.TargetVelocity, (-wheelOmegaRadPerS).toFloat())
                    spinMotor.set(MotorParam.MaxMotorForce, safeTorque.toFloat())
                }
                else -> {
                    val dragForce = contacts.brakeN(i, output.engineBrakeForceN) + wPlan.staticLoadN * 0.012
                    // Let opposite wheels counter-rotate during a stationary turn.
                    val pivot = if (turnRate != 0.0 && wPlan.driven && abs(forwardSpeedMps) < 1.0)
                        turnRate * (wPlan.hubLocal.x - plan.hull.massCenter.x) / wPlan.radiusM else 0.0
                    spinMotor.set(MotorParam.TargetVelocity, pivot.toFloat())
                    spinMotor.set(MotorParam.MaxMotorForce, (dragForce * wPlan.radiusM).toFloat())
                }
            }
        }

        for (frame in frames.values) applyAntiRollTorque(frame, activeRigs)
        stepWheelChairExtras(hull, activeRigs, hullRot, contacts.groundedFraction > 0.0, wakeAll, turnTarget,
            forwardSpeedMps, dtD,
            if (gaze != null) requestedSteer else null)
    }

    /** 轮椅专属跳跃冲量与行驶/腾空姿态平衡力矩（静置直立时不施力，保证真休眠）。 */
    private fun stepWheelChairExtras(
        hull: PhysicsRigidBody,
        activeRigs: List<WheelRig>,
        hullRot: Quaterniond,
        anyGrounded: Boolean,
        wakeAll: () -> Unit,
        gazeRate: Double?,
        forwardSpeedMps: Double,
        dt: Double,
        rollInput: Double?,
    ) {
        val chair = wheelChairControl ?: return
        if (rollInput == null || !hull.isActive) chair.clearTurnLean()
        val jump = chair.takeJump()
        if (jump != null) {
            wakeAll()
            // Match the requested launch velocity relative to the support. Apply the
            // same delta to every body so the wheel joints do not absorb the jump.
            val v = MovingPlatformCompat.relativeLinear(hull, relativeVelocity)
            val directed = jump.horizontalDistanceSqr() > 0.0
            val dx = if (directed) jump.x - v.x else 0.0
            val dz = if (directed) jump.z - v.z else 0.0
            val dy = jump.y - v.y
            fun launch(body: PhysicsRigidBody) {
                val velocity = body.getLinearVelocity(Vector3f())
                velocity.addLocal(dx.toFloat(), dy.toFloat(), dz.toFloat())
                body.setLinearVelocity(velocity)
            }
            launch(hull)
            for (rig in activeRigs) launch(rig.body)
        }
        if (!hull.isActive) return
        val up = rotateVector(hullRot, 0.0, 1.0, 0.0)
        if (!driverSeated && !debugDriveActive && anyGrounded && up.y > 0.96) return
        val leftV = rotateVector(hullRot, 1.0, 0.0, 0.0)
        val fwdV = rotateVector(hullRot, 0.0, 0.0, 1.0)
        val omega = MovingPlatformCompat.relativeAngular(hull, relativeOmega)
        val invI = hull.getInverseInertiaLocal(Vector3f())
        val view = tableView?.takeIf { driverSeated && !debugDriveActive &&
            (jump != null || (!anyGrounded && hullTerrainContact?.grounded != true && waterState.floatSupport < .5)) }
        if (view != null && jump == null && !requestedBrake && !underTow) {
            val v = hull.getLinearVelocityDp(Vec3d())
            val correction = WheelChairControl.airCorrection(view.yaw, requestedThrottle.toInt(),
                requestedSteer.toInt(), v.x, v.z, dt)
            if (correction.horizontalDistanceSqr() > 1e-12) {
                val force = totalVehicleMassKg / dt
                hull.applyCentralForce(Vector3f((correction.x * force).toFloat(), 0f, (correction.z * force).toFloat()))
            }
        }
        val yawTarget = if (view != null) chair.gazeRate(view.yaw, fwdV.x, fwdV.z) else gazeRate
        val yaw = omega.x * up.x + omega.y * up.y + omega.z * up.z
        if (rollInput != null) chair.updateTurnLean(forwardSpeedMps, yaw, plan.gravity, dt)
        if (yawTarget != null && up.y > .25 && invI.y > 1e-5f) {
            val turn = ((yawTarget - yaw) * 24.0).coerceIn(-32.0, 32.0) / invI.y
            hull.applyTorque(Vector3f((up.x * turn).toFloat(), (up.y * turn).toFloat(), (up.z * turn).toFloat()))
        }
        val maxInertiaClamp = maxOf(500.0, totalVehicleMassKg.toDouble())
        val ix = if (invI.x > 1.0e-5f) (1.0 / invI.x).coerceIn(0.5, maxInertiaClamp) else totalVehicleMassKg * 0.12
        val iz = if (invI.z > 1.0e-5f) (1.0 / invI.z).coerceIn(0.5, maxInertiaClamp) else totalVehicleMassKg * 0.12
        val torque = chair.balanceTorque(
            rollInput = rollInput,
            left = Vec3(leftV.x, leftV.y, leftV.z),
            upY = up.y,
            forward = Vec3(fwdV.x, fwdV.y, fwdV.z),
            omega = Vec3(omega.x, omega.y, omega.z),
            inertiaX = ix,
            inertiaZ = iz,
            viewPitch = view?.pitch,
        )
        if (torque.x.isFinite() && torque.y.isFinite() && torque.z.isFinite()) {
            hull.applyTorque(torque)
        }
    }

    private fun applyAntiRollTorque(frame: WheelFrame, activeRigs: List<WheelRig>) {
        val hull = frame.owner
        if (!hull.isActive) return
        val wheelsByIndex = activeRigs.indices.filter { activeRigs[it].frame === frame }.groupBy { activeRigs[it].plan.index }
        var totalRollTorqueLocalZ = 0.0
        for ((_, pair) in wheelsByIndex) {
            if (pair.size != 2) continue
            val leftIdx = pair.firstOrNull { activeRigs[it].plan.side == WheelSide.LEFT } ?: continue
            val rightIdx = pair.firstOrNull { activeRigs[it].plan.side == WheelSide.RIGHT } ?: continue
            val leftPlan = activeRigs[leftIdx].plan
            val rightPlan = activeRigs[rightIdx].plan
            val diffM = (lastWheelTravelM[leftIdx] - lastWheelTravelM[rightIdx]).toDouble()
            if (abs(diffM) < 0.005) continue
            val trackHalf = (abs(leftPlan.hubLocal.x) + abs(rightPlan.hubLocal.x)) * 0.5
            val kArb = min(leftPlan.suspension.stiffnessNPerM, rightPlan.suspension.stiffnessNPerM) * ANTI_ROLL_STIFFNESS_SHARE
            totalRollTorqueLocalZ += diffM * kArb * trackHalf
        }
        if (abs(totalRollTorqueLocalZ) < 1.0) return
        val maxAntiRoll = maxOf(MAX_ANTI_ROLL_TORQUE_NM, totalVehicleMassKg.toDouble() * 6.0)
        val clamped = totalRollTorqueLocalZ.coerceIn(-maxAntiRoll, maxAntiRoll)
        val forwardAxis = frame.forward
        hull.applyTorque(
            Vector3f(
                (forwardAxis.x * clamped).toFloat(),
                (forwardAxis.y * clamped).toFloat(),
                (forwardAxis.z * clamped).toFloat(),
            )
        )
    }

    /**
     * 计算任意世界水平点 `(worldX, worldZ)` 处的整车连续支撑面底高（世界 Y，米）。
     * 翻车倒扣（`hullUp.y < 0.2`）时返回 `Float.NaN`，停用车体 `GROUND` 放行并退回原始碰撞。
     */
    private fun computeTiltedSupportBottomY(
        hull: PhysicsRigidBody,
        activeRigs: List<WheelRig>,
        frontIndices: List<Int>,
        rearIndices: List<Int>,
        worldX: Float,
        worldZ: Float,
    ): Float {
        if (activeRigs.isEmpty() || frontIndices.isEmpty() || rearIndices.isEmpty()) return Float.NaN
        val hullUp = rotateVector(hull.getPhysicsRotationDp(Quatd()).toJoml(), 0.0, 1.0, 0.0)
        if (!hullUp.y.isFinite() || hullUp.y < 0.2) return Float.NaN

        var frontX = 0.0
        var frontZ = 0.0
        var frontMinY = Float.POSITIVE_INFINITY
        for (i in frontIndices) {
            val w = activeRigs[i]
            val loc = w.body.getPhysicsLocationDp(Vec3d())
            frontX += loc.x
            frontZ += loc.z
            val bottom = (loc.y - w.plan.radiusM).toFloat()
            if (bottom.isFinite() && bottom < frontMinY) frontMinY = bottom
        }
        frontX /= frontIndices.size
        frontZ /= frontIndices.size

        var rearX = 0.0
        var rearZ = 0.0
        var rearMinY = Float.POSITIVE_INFINITY
        for (i in rearIndices) {
            val w = activeRigs[i]
            val loc = w.body.getPhysicsLocationDp(Vec3d())
            rearX += loc.x
            rearZ += loc.z
            val bottom = (loc.y - w.plan.radiusM).toFloat()
            if (bottom.isFinite() && bottom < rearMinY) rearMinY = bottom
        }
        rearX /= rearIndices.size
        rearZ /= rearIndices.size

        return SmoothTerrainContactMath.interpolateTiltedSupportY(
            rearX = rearX,
            rearZ = rearZ,
            rearBottomY = rearMinY,
            frontX = frontX,
            frontZ = frontZ,
            frontBottomY = frontMinY,
            queryWorldX = worldX,
            queryWorldZ = worldZ,
        )
    }

    companion object {
        private const val WHEEL_JOINT_SOLVER_ITERATIONS = 48
        private const val LATERAL_ACCEL_LIMIT_MPS2 = 9.2
        private const val ANTI_ROLL_STIFFNESS_SHARE = 0.20
        private const val MAX_ANTI_ROLL_TORQUE_NM = 18_000.0
        private const val BODY_RESTITUTION = 0.0f
        private const val WHEEL_LINEAR_DAMPING = 0.02f
        private const val WHEEL_ANGULAR_DAMPING = 0.05f
        private const val LINEAR_SLEEPING_THRESHOLD = 0.08f
        private const val ANGULAR_SLEEPING_THRESHOLD = 0.08f
        private const val CCD_MOTION_THRESHOLD = 0.25f
        private const val CCD_SWEPT_SPHERE_RADIUS = 0.10f
        private const val STEER_SERVO_TORQUE_PER_KG = 4.0f
        private const val MIN_LIGHT_STEER_SERVO_TORQUE_NM = 15f
        private const val MIN_STEER_RATE_RAD_PER_S = 1.5f
        private const val MAX_STEER_RATE_RAD_PER_S = 8.0f
    }
}
