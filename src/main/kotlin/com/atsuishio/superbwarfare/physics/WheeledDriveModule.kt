package com.atsuishio.superbwarfare.physics

import cn.solarmoon.spark_core.physics.PhysicsHost
import cn.solarmoon.spark_core.physics.body.onPrePhysicsTick
import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import cn.solarmoon.spark_core.util.Subscription
import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelSide
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.physics.NativeBodyBuilder.fmt
import com.atsuishio.superbwarfare.physics.NativeBodyBuilder.rotateVector
import com.atsuishio.superbwarfare.physics.NativeBodyBuilder.rotationAboutSteeredXRad
import com.atsuishio.superbwarfare.physics.NativeBodyBuilder.rotationAboutYRad
import com.atsuishio.superbwarfare.physics.NativeBodyBuilder.toJoml
import com.atsuishio.superbwarfare.physics.ground.GroundEngine
import com.atsuishio.superbwarfare.physics.ground.GroundTransmission
import com.atsuishio.superbwarfare.physics.ground.GroundTransmissionInput
import com.atsuishio.superbwarfare.physics.ground.GroundTransmissionOutput
import com.atsuishio.superbwarfare.physics.terrain.SmoothTerrainContact
import com.atsuishio.superbwarfare.physics.wheeled.WheelPlanPoint
import com.atsuishio.superbwarfare.physics.wheeled.corneringSteerLimit
import com.atsuishio.superbwarfare.physics.wheeled.slewSurfaceSpeed
import com.atsuishio.superbwarfare.physics.wheeled.steeringAuthority
import com.jme3.bullet.RotationOrder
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
import kotlin.math.sign

/**
 * 可组合的轮式行走子系统模块：负责在车体刚体上挂载 N 个独立圆柱车轮、
 * `RotationOrder.XZY` 原生 `New6Dof`（隐式弹簧避震 / 前轮阿克曼转向伺服 / 滚动马达）、
 * 逐轮 [SmoothTerrainContact] 双段爬坡接触改写、防倾杆力矩与 [GroundTransmission]/[GroundEngine] 动力链。
 */
internal class WheeledDriveModule(
    val plan: NativeWheeledPlan,
    val stepHeightM: Float,
    private val totalVehicleMassKg: Float,
) : NativeAssemblyModule {

    private data class WheelRig(
        val plan: NativeWheelPlan,
        val body: PhysicsRigidBody,
        val joint: New6Dof,
        val terrainContact: SmoothTerrainContact,
    )

    @Volatile
    private var rigs: List<WheelRig> = emptyList()

    @Volatile
    private var hullTerrainContact: SmoothTerrainContact? = null

    @Volatile
    var latestRenderState: VehiclePhysicsRenderState = VehiclePhysicsRenderState(
        physicsFrame = 0L,
        wheels = plan.wheels.map {
            WheelRenderState(index = it.index, side = it.side, steerable = it.steerable)
        },
        grounded = false,
    )
        private set

    @Volatile
    private var latestTxOutput: GroundTransmissionOutput? = null

    // 驾驶员与诊断输入（游戏线程写、物理线程读；全标量 volatile，无锁交换）
    @Volatile
    private var requestedThrottle: Double = 0.0

    @Volatile
    private var requestedSteer: Double = 0.0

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
    private val transmission = GroundTransmission(plan.transmissionSpec)
    private var smoothedSteerInput: Double = 0.0
    private val prevRawSpinRad = FloatArray(plan.wheels.size)
    private val accumulatedSpinRad = FloatArray(plan.wheels.size)
    private val spinInitialized = BooleanArray(plan.wheels.size)
    private val lastWheelTravelM = FloatArray(plan.wheels.size)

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
            friction = plan.wheelFriction,
            restitution = BODY_RESTITUTION,
            linearDamping = WHEEL_LINEAR_DAMPING,
            angularDamping = WHEEL_ANGULAR_DAMPING,
            linearSleepingThreshold = LINEAR_SLEEPING_THRESHOLD,
            angularSleepingThreshold = ANGULAR_SLEEPING_THRESHOLD,
            ccdMotionThreshold = CCD_MOTION_THRESHOLD,
            ccdSweptSphereRadius = CCD_SWEPT_SPHERE_RADIUS,
        )
        val builtRigs = plan.wheels.map { wheelPlan ->
            val wheelBody = NativeBodyBuilder.buildCylinderWheelBody(
                name = "sbw_${tag}_${wheelPlan.name}",
                wheelPlan = wheelPlan,
                host = host,
                tuning = wheelTuning,
                initialRootPosition = initialRootPosition,
                initialRootRotation = initialRootRotation,
            )
            val joint = buildWheelJoint(hull, hullPlan, wheelBody, wheelPlan)
            val terrainContact = SmoothTerrainContact.forWheel(
                radiusM = wheelPlan.radiusM,
                stepHeightM = stepHeightM,
            )
            WheelRig(wheelPlan, wheelBody, joint, terrainContact)
        }
        rigs = builtRigs
        // 车体同步挂载 Machine-Max `GROUND` 模式地形接触：
        // 以车体最低点与当前最低车轮底部的较小值作为统一基准底高，保证车体与车轮共享同一可爬高度上限
        // （1 格台阶保险杠不提前卡死，2 格高墙依然由车体实体阻挡）。
        val hullHalfXZ = hullPlan.boxes.maxOfOrNull { box ->
            val dx = abs(box.center.x - hullPlan.massCenter.x) + box.halfExtents.length()
            val dz = abs(box.center.z - hullPlan.massCenter.z) + box.halfExtents.length()
            maxOf(dx, dz)
        }?.toFloat() ?: hullPlan.boundingRadius.toFloat()
        hullTerrainContact = SmoothTerrainContact.forHull(
            stepHeightM = stepHeightM,
            horizontalHalfExtentM = hullHalfXZ,
        ) { hullBody, fallbackY ->
            computeVehicleClimbBottomY(hullBody, hullPlan, builtRigs, fallbackY)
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
        val subs = ArrayList<Subscription>(activeRigs.size * 3 + 4)
        hullTerrainContact?.let { subs += it.attach(physics, hull, stepSecondsProvider) }
        for (wheel in activeRigs) {
            subs += wheel.terrainContact.attach(physics, wheel.body, stepSecondsProvider)
        }
        subs += hull.onPrePhysicsTick {
            stepVehicleControls(hull, activeRigs, stepSecondsProvider(), wakeAll)
        }
        return subs
    }

    override fun onServerTick(entity: VehicleEntity, level: ServerLevel) {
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
        val hasDriver = entity.getActiveDriver() != null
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
        engine.tick(entity, latestTxOutput, chair = null)
        enginePowered = engine.running
    }

    override fun onCloseOnServerThread(entity: VehicleEntity?) {
        entity?.groundEngine?.stop()
    }

    override fun onDetachedOnPhysicsThread() {
        rigs = emptyList()
        hullTerrainContact = null
    }

    /** 接收驾驶员按键状态（服务端线程调用）。 */
    fun setDriverInput(session: VehicleBody, throttle: Double, steer: Double, brake: Boolean) {
        debugDriveActive = false
        requestedThrottle = if (throttle.isFinite()) throttle.coerceIn(-1.0, 1.0) else 0.0
        requestedSteer = if (steer.isFinite()) steer.coerceIn(-1.0, 1.0) else 0.0
        requestedBrake = brake
        driverSeated = true
        wakeIfCommanded(session)
    }

    /** OP 诊断用：注入临时驾驶指令（持续 [durationTicks] 个游戏 tick）。 */
    fun debugDrive(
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
    ): Boolean {
        val activeRigs = rigs
        if (activeRigs.isEmpty()) return false
        val hullLoc = hull.getPhysicsLocationDp(Vec3d())
        val hullRotDp = hull.getPhysicsRotationDp(Quatd())
        val hullRot = hullRotDp.toJoml()
        val hullUp = rotateVector(hullRot, 0.0, 1.0, 0.0)
        val hullCom = hullPlan.massCenter

        val wheelStates = ArrayList<WheelRenderState>(activeRigs.size)
        var anyWheelGrounded = false
        for (i in activeRigs.indices) {
            val rig = activeRigs[i]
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

            val rawSpin = rotationAboutSteeredXRad(hullRotDp, wheelRotDp, steerRad)
            val spinRad = if (rawSpin.isFinite()) {
                if (!spinInitialized[i]) {
                    prevRawSpinRad[i] = rawSpin
                    accumulatedSpinRad[i] = rawSpin
                    spinInitialized[i] = true
                } else {
                    var delta = rawSpin - prevRawSpinRad[i]
                    delta -= (2.0 * PI).toFloat() * floor((delta + PI.toFloat()) / (2.0 * PI).toFloat())
                    prevRawSpinRad[i] = rawSpin
                    accumulatedSpinRad[i] += delta
                }
                accumulatedSpinRad[i]
            } else {
                accumulatedSpinRad[i]
            }

            val wheelGrounded = rig.terrainContact.grounded || rig.body.isColliding || !rig.body.isActive
            if (wheelGrounded) anyWheelGrounded = true
            wheelStates += WheelRenderState(
                index = rig.plan.index,
                side = rig.plan.side,
                suspensionTravel = travelM,
                steeringAngle = steerRad,
                spin = spinRad,
                grounded = wheelGrounded,
                steerable = rig.plan.steerable,
            )
        }

        val grounded = anyWheelGrounded || hull.isColliding || !hull.isActive
        val tx = latestTxOutput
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
            gear = tx?.gear ?: 0,
            engineRpm = (tx?.engineRpm ?: 0.0).toFloat(),
        )
        return anyWheelGrounded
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
        return "(gear=${r.gear},rpm=${r.engineRpm.toInt()},gWheels=$groundedWheels/${r.wheels.size},hf=$hf,pad=$pad,wall=$wall$hullStat)"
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

        joint.set(MotorParam.LowerLimit, 1, -susp.limitDownM.toFloat())
        joint.set(MotorParam.UpperLimit, 1, susp.limitUpM.toFloat())
        joint.set(MotorParam.Bounce, 1, 0f)
        joint.enableSpring(1, true)
        joint.setStiffness(1, susp.stiffnessNPerM.toFloat(), false)
        joint.setDamping(1, susp.baseDampingNsPerM.toFloat(), false)
        joint.setEquilibriumPoint(1, susp.restPositionM.toFloat())

        joint.set(MotorParam.LowerLimit, 5, 0f)
        joint.set(MotorParam.UpperLimit, 5, 0f)

        if (wheelPlan.steerable) {
            val maxSteer = plan.maxSteerRad
            val steerTorqueNm = (totalVehicleMassKg * STEER_SERVO_TORQUE_PER_KG).coerceAtLeast(MIN_STEER_SERVO_TORQUE_NM)
            val steerRateRadPerS = (maxSteer / plan.transmissionSpec.steeringResponseSeconds.coerceAtLeast(0.08).toFloat())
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
        val hullLinVel = hull.getLinearVelocityDp(Vec3d())
        val forward = rotateVector(hullRot, 0.0, 0.0, 1.0)
        val forwardSpeedMps = hullLinVel.x * forward.x + hullLinVel.y * forward.y + hullLinVel.z * forward.z
        val forwardSlopeSin = forward.y.coerceIn(-0.85, 0.85)

        val drivenWheels = activeRigs.filter { it.plan.driven }
        val groundedDrivenCount = drivenWheels.count { it.terrainContact.grounded || it.body.isColliding }
        val groundedFraction = if (drivenWheels.isNotEmpty()) {
            groundedDrivenCount.toDouble() / drivenWheels.size
        } else 0.0

        val throttle = if (enginePowered) requestedThrottle else 0.0
        val steerCmd = if (driverSeated || debugDriveActive) requestedSteer else 0.0
        val brakeCmd = requestedBrake
        val parked = !driverSeated && !debugDriveActive && abs(forwardSpeedMps) < PARK_ENGAGE_SPEED_MPS

        val tx = transmission.step(
            GroundTransmissionInput(
                throttle = throttle,
                steer = -steerCmd,
                brake = brakeCmd || parked,
                powered = enginePowered,
                forwardSpeedMps = forwardSpeedMps,
                forwardSlopeSin = forwardSlopeSin,
                groundedFraction = groundedFraction,
                dt = dtD,
            )
        )
        latestTxOutput = tx

        val steerTau = plan.transmissionSpec.steeringResponseSeconds.coerceAtLeast(0.05)
        val steerAlpha = (dtD / steerTau).coerceIn(0.0, 1.0)
        smoothedSteerInput += (steerCmd - smoothedSteerInput) * steerAlpha
        if (abs(steerCmd) < 1.0e-3 && abs(smoothedSteerInput) < 1.0e-3) smoothedSteerInput = 0.0

        val speedAuthority = steeringAuthority(abs(forwardSpeedMps))
        val geom = plan.steeringGeometry
        val maxSteerRad = plan.maxSteerRad.toDouble()
        val latLimit = if (geom != null && abs(forwardSpeedMps) > 2.5) {
            corneringSteerLimit(abs(forwardSpeedMps), geom.baseM, LATERAL_ACCEL_LIMIT_MPS2)
        } else maxSteerRad
        val maxAllowedLead = min(maxSteerRad * speedAuthority, latLimit)
        val leadSteerRad = (smoothedSteerInput * maxAllowedLead).coerceIn(-maxSteerRad, maxSteerRad)

        val activeDrive = abs(tx.effectiveThrottle) > 0.02 && tx.gear != 0 && !tx.reversingBrake && !brakeCmd && !parked
        val activeBrake = brakeCmd || tx.reversingBrake
        val drivenCount = drivenWheels.size.coerceAtLeast(1)

        if (activeDrive || activeBrake || abs(leadSteerRad) > 0.01) {
            if (!hull.isActive) wakeAll()
        }

        val desiredSpeedMps = if (activeDrive) {
            val dir = tx.effectiveThrottle.sign
            val targetCap = dir * tx.directionalMaxSpeedMps * abs(tx.effectiveThrottle)
            val slewed = slewSurfaceSpeed(
                measuredMps = forwardSpeedMps,
                demandMps = targetCap,
                accelMps2 = tx.availableAccelMps2.coerceAtLeast(1.5),
                brakeMps2 = tx.brakeDecelMps2,
                dt = dtD,
            )
            val lead = dir * DRIVE_SLIP_LEAD_MPS * abs(tx.effectiveThrottle)
            (slewed + lead).coerceIn(-plan.transmissionSpec.maxReverseSpeedMps, plan.transmissionSpec.maxForwardSpeedMps)
        } else 0.0

        for (wheel in activeRigs) {
            val wPlan = wheel.plan
            if (wPlan.steerable) {
                val wheelSteer = if (geom != null && abs(leadSteerRad) > 1.0e-5) {
                    geom.wheelAngle(WheelPlanPoint(wPlan.hubLocal.x, wPlan.hubLocal.z), leadSteerRad)
                        .coerceIn(-maxSteerRad, maxSteerRad)
                } else leadSteerRad
                wheel.joint.getRotationMotor(1).set(MotorParam.ServoTarget, (-wheelSteer).toFloat())
            }

            val spinMotor = wheel.joint.getRotationMotor(0)
            when {
                parked -> {
                    spinMotor.set(MotorParam.TargetVelocity, 0f)
                    spinMotor.set(MotorParam.MaxMotorForce, (wPlan.staticLoadN * 0.65 * wPlan.radiusM).toFloat())
                }
                activeBrake -> {
                    val brakeForce = (wPlan.staticLoadN / plan.gravity) * tx.brakeDecelMps2 * 1.15
                    spinMotor.set(MotorParam.TargetVelocity, 0f)
                    spinMotor.set(MotorParam.MaxMotorForce, (brakeForce * wPlan.radiusM).toFloat())
                }
                activeDrive && wPlan.driven -> {
                    val diffScale = if (geom != null && abs(leadSteerRad) > 1.0e-4) {
                        geom.speedFactor(WheelPlanPoint(wPlan.hubLocal.x, wPlan.hubLocal.z), leadSteerRad)
                            .coerceIn(0.65, 1.35)
                    } else 1.0
                    val wheelOmegaRadPerS = (desiredSpeedMps * diffScale) / wPlan.radiusM
                    val torqueBudget = (tx.maxWheelTorqueNm / drivenCount) * abs(tx.effectiveThrottle).coerceAtLeast(0.45)
                    val safeTorque = torqueBudget.coerceIn(150.0, wPlan.staticLoadN * plan.wheelFriction * wPlan.radiusM * 2.2)
                    spinMotor.set(MotorParam.TargetVelocity, (-wheelOmegaRadPerS).toFloat())
                    spinMotor.set(MotorParam.MaxMotorForce, safeTorque.toFloat())
                }
                else -> {
                    val dragForce = if (wPlan.driven) {
                        (tx.engineBrakeForceN / drivenCount) + wPlan.staticLoadN * 0.02
                    } else {
                        wPlan.staticLoadN * 0.015
                    }
                    spinMotor.set(MotorParam.TargetVelocity, 0f)
                    spinMotor.set(MotorParam.MaxMotorForce, (dragForce * wPlan.radiusM).toFloat())
                }
            }
        }

        applyAntiRollTorque(hull, activeRigs, hullRot)
    }

    private fun applyAntiRollTorque(hull: PhysicsRigidBody, activeRigs: List<WheelRig>, hullRot: Quaterniond) {
        if (!hull.isActive) return
        val wheelsByIndex = activeRigs.indices.groupBy { activeRigs[it].plan.index }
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
        val clamped = totalRollTorqueLocalZ.coerceIn(-MAX_ANTI_ROLL_TORQUE_NM, MAX_ANTI_ROLL_TORQUE_NM)
        val forwardAxis = rotateVector(hullRot, 0.0, 0.0, 1.0)
        hull.applyTorque(
            Vector3f(
                (forwardAxis.x * clamped).toFloat(),
                (forwardAxis.y * clamped).toFloat(),
                (forwardAxis.z * clamped).toFloat(),
            )
        )
    }

    /**
     * 计算整车 `GROUND` 模式基准底高：取车体全部 OBB 在当前姿态下的最低世界 Y
     * 与全部车轮底部世界 Y 的最小值，确保高离地间隙车型不会把 2 格高墙误判为可爬台阶。
     */
    private fun computeVehicleClimbBottomY(
        hull: PhysicsRigidBody,
        hullPlan: NativeHullPlan,
        activeRigs: List<WheelRig>,
        fallbackY: Float,
    ): Float {
        val loc = hull.getPhysicsLocationDp(Vec3d())
        val rot = hull.getPhysicsRotationDp(Quatd()).toJoml()
        var minY = Double.POSITIVE_INFINITY
        val com = hullPlan.massCenter
        for (box in hullPlan.boxes) {
            val offset = rotateVector(rot, box.center.x - com.x, box.center.y - com.y, box.center.z - com.z)
            val worldBoxRot = Quaterniond(rot).mul(box.rotation)
            val ax = rotateVector(worldBoxRot, 1.0, 0.0, 0.0)
            val ay = rotateVector(worldBoxRot, 0.0, 1.0, 0.0)
            val az = rotateVector(worldBoxRot, 0.0, 0.0, 1.0)
            val halfProjY = abs(ax.y) * box.halfExtents.x + abs(ay.y) * box.halfExtents.y + abs(az.y) * box.halfExtents.z
            val boxBottomY = loc.y + offset.y - halfProjY
            if (boxBottomY.isFinite() && boxBottomY < minY) minY = boxBottomY
        }
        for (wheel in activeRigs) {
            val wLoc = wheel.body.getPhysicsLocationDp(Vec3d())
            val wheelBottomY = wLoc.y - wheel.plan.radiusM
            if (wheelBottomY.isFinite() && wheelBottomY < minY) minY = wheelBottomY
        }
        return if (minY.isFinite()) minY.toFloat() else fallbackY
    }

    companion object {
        private const val WHEEL_JOINT_SOLVER_ITERATIONS = 48
        private const val PARK_ENGAGE_SPEED_MPS = 0.35
        private const val LATERAL_ACCEL_LIMIT_MPS2 = 7.0
        private const val DRIVE_SLIP_LEAD_MPS = 1.6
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
        private const val MIN_STEER_SERVO_TORQUE_NM = 1_500f
        private const val MIN_STEER_RATE_RAD_PER_S = 1.5f
        private const val MAX_STEER_RATE_RAD_PER_S = 8.0f
    }
}
