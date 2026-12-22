package com.atsuishio.superbwarfare.physics

import cn.solarmoon.spark_core.physics.PhysicsHost
import cn.solarmoon.spark_core.physics.body.onPrePhysicsTick
import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import cn.solarmoon.spark_core.util.Subscription
import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelSide
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.physics.NativeBodyBuilder.fmt
import com.atsuishio.superbwarfare.physics.NativeBodyBuilder.rotateVector
import com.atsuishio.superbwarfare.physics.NativeBodyBuilder.toJmeVector
import com.atsuishio.superbwarfare.physics.NativeBodyBuilder.toJoml
import com.atsuishio.superbwarfare.physics.ground.GroundEngine
import com.atsuishio.superbwarfare.physics.ground.GroundTransmission
import com.atsuishio.superbwarfare.physics.ground.GroundTransmissionInput
import com.atsuishio.superbwarfare.physics.ground.GroundTransmissionOutput
import com.atsuishio.superbwarfare.physics.terrain.SmoothTerrainContact
import com.atsuishio.superbwarfare.physics.terrain.SmoothTerrainContactMath
import com.atsuishio.superbwarfare.physics.tracked.AnimatedBeltRenderData
import com.atsuishio.superbwarfare.physics.tracked.TrackedRenderState
import com.atsuishio.superbwarfare.physics.tracked.TrackedSideRenderState
import com.atsuishio.superbwarfare.physics.tracked.TrackedWheelRenderPose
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
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign

/**
 * 履带载具行走子系统模块：
 * 负责全部主动轮、负重轮与诱导轮刚体及原生 `New6Dof` 悬挂/滚动关节、
 * 左右独立差速与原地中心转向、自动变速箱、轮体与车体 `SmoothTerrainContact` 平滑地形接触，
 * 以及供客户端 [TrackedBeltRenderer] 消费的实时 [TrackedRenderState]。
 */
internal class TrackedDriveModule(
    val plan: NativeTrackedPlan,
    private val stepHeightM: Float,
    private val totalVehicleMassKg: Float,
) : GroundDriveModule {

    private data class TrackWheelRig(
        val plan: NativeTrackedWheelPlan,
        val body: PhysicsRigidBody,
        val joint: New6Dof,
        val terrainContact: SmoothTerrainContact,
    )

    @Volatile
    private var rigs: List<TrackWheelRig> = emptyList()

    @Volatile
    private var hullTerrainContact: SmoothTerrainContact? = null

    @Volatile
    override var latestRenderState: VehiclePhysicsRenderState = VehiclePhysicsRenderState()
        private set

    @Volatile
    private var requestedThrottle: Double = 0.0

    @Volatile
    private var requestedSteer: Double = 0.0

    @Volatile
    private var requestedBrake: Boolean = false

    @Volatile
    private var enginePowered: Boolean = false

    @Volatile
    private var driverSeated: Boolean = false

    @Volatile
    private var debugDriveActive: Boolean = false

    @Volatile
    private var debugDriveUntilTick: Long = Long.MIN_VALUE

    @Volatile
    private var latestTxOutput: GroundTransmissionOutput? = null

    private val transmission = GroundTransmission(plan.transmissionSpec)
    private var smoothedSteerInput: Double = 0.0
    private var leftTravelM: Double = 0.0
    private var rightTravelM: Double = 0.0
    private var lastLeftBeltSpeedMps: Double = 0.0
    private var lastRightBeltSpeedMps: Double = 0.0
    private var lastWheelTravelM: FloatArray = FloatArray(plan.allWheels.size)
    private var wheelGroundedCache: BooleanArray = BooleanArray(plan.allWheels.size)
    private val revisionId: Long = System.nanoTime()

    override val currentThrottleInput: Double get() = requestedThrottle
    override val currentSteerInput: Double get() = requestedSteer
    override val isEnginePowered: Boolean get() = enginePowered && (driverSeated || debugDriveActive)
    override val isGroundSupported: Boolean get() = latestRenderState.grounded

    override val extraBodyCount: Int get() = plan.allWheels.size
    override val extraJointCount: Int get() = plan.allWheels.size

    override fun extraTerrainSpheres(): List<TerrainFootprintSphere> =
        plan.allWheels.map { w ->
            TerrainFootprintSphere(
                centerLocal = w.hubLocal,
                radiusM = maxOf(w.contactRadiusM.toDouble(), w.halfWidthM.toDouble()) + 0.3,
            )
        }

    override fun terrainPadXZ(): Double = 1.0
    override fun terrainPadY(): Double = 1.5

    override fun constructOnServerThread(
        tag: String,
        host: PhysicsHost,
        hull: PhysicsRigidBody,
        hullPlan: NativeHullPlan,
        initialRootPosition: Vec3,
        initialRootRotation: Quaternionf,
    ): ModuleParts {
        val wheelTuning = RigidBodyTuning(
            friction = plan.trackFriction,
            restitution = 0.0f,
            linearDamping = TRACK_WHEEL_LINEAR_DAMPING,
            angularDamping = TRACK_WHEEL_ANGULAR_DAMPING,
            linearSleepingThreshold = TRACK_SLEEP_THRESHOLD,
            angularSleepingThreshold = TRACK_SLEEP_THRESHOLD,
            ccdMotionThreshold = TRACK_CCD_MOTION_THRESHOLD,
            ccdSweptSphereRadius = TRACK_CCD_SWEPT_SPHERE_RADIUS,
        )
        val builtRigs = plan.allWheels.map { wPlan ->
            val wheelBody = NativeBodyBuilder.buildCylinderWheelBody(
                name = "sbw_${tag}_${wPlan.name}",
                hubLocal = wPlan.hubLocal,
                radiusM = wPlan.contactRadiusM,
                halfWidthM = wPlan.halfWidthM,
                massKg = wPlan.massKg,
                host = host,
                tuning = wheelTuning,
                initialRootPosition = initialRootPosition,
                initialRootRotation = initialRootRotation,
            )
            val joint = buildTrackWheelJoint(hull, hullPlan, wheelBody, wPlan)
            val terrainContact = SmoothTerrainContact.forWheel(
                radiusM = wPlan.contactRadiusM,
                stepHeightM = stepHeightM,
            )
            TrackWheelRig(wPlan, wheelBody, joint, terrainContact)
        }
        rigs = builtRigs

        val hullHalfXZ = hullPlan.boxes.maxOfOrNull { box ->
            val dx = abs(box.center.x - hullPlan.massCenter.x) + box.halfExtents.length()
            val dz = abs(box.center.z - hullPlan.massCenter.z) + box.halfExtents.length()
            maxOf(dx, dz)
        }?.toFloat() ?: hullPlan.boundingRadius.toFloat()

        val supportIndices = builtRigs.indices.filter { builtRigs[it].plan.isSprung }
        val maxSupportZ = supportIndices.maxOfOrNull { builtRigs[it].plan.hubLocal.z } ?: 0.0
        val minSupportZ = supportIndices.minOfOrNull { builtRigs[it].plan.hubLocal.z } ?: 0.0
        val frontIdx = supportIndices.filter { builtRigs[it].plan.hubLocal.z >= maxSupportZ - 0.35 }
        val rearIdx = supportIndices.filter { builtRigs[it].plan.hubLocal.z <= minSupportZ + 0.35 }

        hullTerrainContact = SmoothTerrainContact.forHull(
            stepHeightM = stepHeightM,
            horizontalHalfExtentM = hullHalfXZ,
        ) { hullBody, worldX, worldZ ->
            computeTiltedSupportBottomY(hullBody, builtRigs, frontIdx, rearIdx, worldX, worldZ)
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
            stepTrackedControls(hull, activeRigs, stepSecondsProvider(), wakeAll)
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

    override fun setDriverInput(session: VehicleBody, throttle: Double, steer: Double, brake: Boolean) {
        debugDriveActive = false
        requestedThrottle = if (throttle.isFinite()) throttle.coerceIn(-1.0, 1.0) else 0.0
        requestedSteer = if (steer.isFinite()) steer.coerceIn(-1.0, 1.0) else 0.0
        requestedBrake = brake
        driverSeated = true
        wakeIfCommanded(session)
    }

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

    private fun wakeIfCommanded(session: VehicleBody) {
        if (abs(requestedThrottle) > 0.01 || abs(requestedSteer) > 0.01 || requestedBrake) {
            session.submitPhysics("wake tracked assembly") { _, _ ->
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
        val hullRight = rotateVector(hullRot, 1.0, 0.0, 0.0)
        val hullUp = rotateVector(hullRot, 0.0, 1.0, 0.0)
        val hullCom = hullPlan.massCenter
        val hullAngVel = hull.getAngularVelocityDp(Vec3d())
        val hullAngX = hullAngVel.x * hullRight.x + hullAngVel.y * hullRight.y + hullAngVel.z * hullRight.z

        var anyGrounded = false
        var leftSpeedSum = 0.0
        var leftSpeedCount = 0
        var rightSpeedSum = 0.0
        var rightSpeedCount = 0
        var leftTravelSum = 0.0
        var leftTravelCount = 0
        var rightTravelSum = 0.0
        var rightTravelCount = 0

        val wheelStates = ArrayList<WheelRenderState>(activeRigs.size)
        for (i in activeRigs.indices) {
            val rig = activeRigs[i]
            rig.terrainContact.flushStepObservation()
            val wheelLoc = rig.body.getPhysicsLocationDp(Vec3d())
            val relHubLocal = Vector3d(
                rig.plan.hubLocal.x - hullCom.x,
                rig.plan.hubLocal.y - hullCom.y,
                rig.plan.hubLocal.z - hullCom.z,
            )
            val expectedHubOffset = rotateVector(hullRot, relHubLocal.x, relHubLocal.y, relHubLocal.z)
            val dx = wheelLoc.x - (hullLoc.x + expectedHubOffset.x)
            val dy = wheelLoc.y - (hullLoc.y + expectedHubOffset.y)
            val dz = wheelLoc.z - (hullLoc.z + expectedHubOffset.z)
            val susp = rig.plan.suspension
            val travelM = if (susp != null) {
                (dx * hullUp.x + dy * hullUp.y + dz * hullUp.z).toFloat()
                    .takeIf { it.isFinite() }
                    ?.coerceIn(-susp.limitDownM.toFloat() - 0.1f, susp.limitUpM.toFloat() + 0.1f) ?: 0f
            } else 0f
            lastWheelTravelM[i] = travelM

            val grounded = rig.terrainContact.grounded || rig.body.isColliding || (rig.plan.isSprung && !rig.body.isActive)
            wheelGroundedCache[i] = grounded
            if (grounded) anyGrounded = true

            val wAngVel = rig.body.getAngularVelocityDp(Vec3d())
            val wAngX = wAngVel.x * hullRight.x + wAngVel.y * hullRight.y + wAngVel.z * hullRight.z
            // 前进 +Z 滚动时车轮绕 +X 轴角速度为正（Bullet 电机目标为负），故取 +relOmega * R 得正向履带线速度。
            val relOmegaX = wAngX - hullAngX
            val linearMps = relOmegaX * rig.plan.contactRadiusM.toDouble()
            if (rig.plan.isSprung && linearMps.isFinite()) {
                if (rig.plan.side == WheelSide.LEFT) {
                    leftSpeedSum += linearMps
                    leftSpeedCount++
                    leftTravelSum += travelM
                    leftTravelCount++
                } else {
                    rightSpeedSum += linearMps
                    rightSpeedCount++
                    rightTravelSum += travelM
                    rightTravelCount++
                }
            }
        }

        val leftSpeed = if (leftSpeedCount > 0) leftSpeedSum / leftSpeedCount else 0.0
        val rightSpeed = if (rightSpeedCount > 0) rightSpeedSum / rightSpeedCount else 0.0
        lastLeftBeltSpeedMps = if (abs(leftSpeed) > 0.01) leftSpeed else 0.0
        lastRightBeltSpeedMps = if (abs(rightSpeed) > 0.01) rightSpeed else 0.0

        // 履带步长按物理步长（1/60s）或实测步长累计行程，驱动全部轮轴旋转与履带板相位滚动。
        val stepDt = NOMINAL_PHYSICS_DT_S
        leftTravelM += lastLeftBeltSpeedMps * stepDt
        rightTravelM += lastRightBeltSpeedMps * stepDt

        val hullRootOffset = rotateVector(hullRot, -hullCom.x, -hullCom.y, -hullCom.z)
        val rootWorldX = hullLoc.x + hullRootOffset.x
        val rootWorldY = hullLoc.y + hullRootOffset.y
        val rootWorldZ = hullLoc.z + hullRootOffset.z

        val leftSideState = buildSideRenderState(
            activeRigs = activeRigs,
            side = WheelSide.LEFT,
            visual = plan.leftVisual,
            travelM = leftTravelM,
            beltSpeedMps = lastLeftBeltSpeedMps,
            rootWorldX = rootWorldX,
            rootWorldY = rootWorldY,
            rootWorldZ = rootWorldZ,
            hullRot = hullRot,
        )
        val rightSideState = buildSideRenderState(
            activeRigs = activeRigs,
            side = WheelSide.RIGHT,
            visual = plan.rightVisual,
            travelM = rightTravelM,
            beltSpeedMps = lastRightBeltSpeedMps,
            rootWorldX = rootWorldX,
            rootWorldY = rootWorldY,
            rootWorldZ = rootWorldZ,
            hullRot = hullRot,
        )

        for (i in activeRigs.indices) {
            val w = activeRigs[i].plan
            val sideTravel = if (w.side == WheelSide.LEFT) leftTravelM else rightTravelM
            wheelStates += WheelRenderState(
                index = w.index,
                side = w.side,
                suspensionTravel = lastWheelTravelM[i],
                steeringAngle = 0f,
                spin = (sideTravel / w.visualRadiusM.toDouble()).toFloat(),
                grounded = wheelGroundedCache[i],
                steerable = false,
            )
        }

        val trackedState = TrackedRenderState(
            frame = frame,
            originX = 0.0,
            originY = 0.0,
            originZ = 0.0,
            renderScale = plan.renderScale,
            left = leftSideState,
            right = rightSideState,
            update = frame,
            simulationSeconds = frame * stepDt,
            revision = revisionId,
        )
        val tx = latestTxOutput
        latestRenderState = VehiclePhysicsRenderState(
            physicsFrame = frame,
            leftTravel = if (leftTravelCount > 0) (leftTravelSum / leftTravelCount).toFloat() else 0f,
            rightTravel = if (rightTravelCount > 0) (rightTravelSum / rightTravelCount).toFloat() else 0f,
            wheels = wheelStates,
            grounded = anyGrounded,
            tracked = trackedState,
            gear = tx?.gear ?: 0,
            engineRpm = tx?.engineRpm?.toFloat() ?: 0f,
        )
        return anyGrounded
    }

    override fun diagnosticStatusSuffix(): String {
        val r = latestRenderState
        val activeRigs = rigs
        val supportCount = activeRigs.count { it.plan.isSprung }
        val groundedSupport = activeRigs.indices.count { activeRigs[it].plan.isSprung && wheelGroundedCache.getOrElse(it) { false } }
        val hf = activeRigs.sumOf { it.terrainContact.heightFieldContacts }
        val pad = activeRigs.sumOf { it.terrainContact.liftPadContacts }
        val wall = activeRigs.sumOf { it.terrainContact.wallContacts }
        val hc = hullTerrainContact
        val hullStat = if (hc != null) ",hHf=${hc.heightFieldContacts},hPad=${hc.liftPadContacts},hIg=${hc.ignoredContacts}" else ""
        return "(track=gear:${r.gear},rpm:${r.engineRpm.toInt()},gRoad:$groundedSupport/$supportCount,hf=$hf,pad=$pad,wall=$wall$hullStat)"
    }

    override fun describeAttachLog(): String {
        val roadCount = plan.allWheels.count { it.isSprung }
        val guideCount = plan.allWheels.size - roadCount
        return "tracked(hullMassKg=${fmt(plan.hull.massKg)}, wheels=${plan.allWheels.size}(road=$roadCount,guide=$guideCount), " +
            "stepHeightM=${fmt(stepHeightM)}, links=(${plan.leftVisual.visibleCount},${plan.rightVisual.visibleCount}))"
    }

    private fun buildSideRenderState(
        activeRigs: List<TrackWheelRig>,
        side: WheelSide,
        visual: NativeTrackedBeltVisualPlan,
        travelM: Double,
        beltSpeedMps: Double,
        rootWorldX: Double,
        rootWorldY: Double,
        rootWorldZ: Double,
        hullRot: Quaterniond,
    ): TrackedSideRenderState {
        val wheelPoses = ArrayList<TrackedWheelRenderPose>(activeRigs.size / 2)
        for (i in activeRigs.indices) {
            val w = activeRigs[i].plan
            if (w.side != side) continue
            val susp = lastWheelTravelM[i].toDouble()
            val spin = if (w.visualRadiusM > 1e-4f) -travelM / w.visualRadiusM.toDouble() else 0.0
            wheelPoses += TrackedWheelRenderPose(
                index = w.index,
                bone = w.bone,
                x = w.hubLocal.x,
                y = w.hubLocal.y + susp,
                z = w.hubLocal.z,
                radius = w.visualRadiusM.toDouble(),
                outside = true,
                suspended = w.isSprung,
                suspension = susp,
                tension = 0.0,
                spin = spin,
                halfWidth = w.halfWidthM.toDouble(),
            )
        }
        val phase = if (visual.visibleCount > 0 && visual.restPitchM > 1e-6) {
            val raw = travelM / visual.restPitchM
            ((raw % visual.visibleCount) + visual.visibleCount) % visual.visibleCount
        } else 0.0
        val animated = if (visual.beltLengthM > 0.0 && visual.anchorOffsetY.size >= 2) {
            AnimatedBeltRenderData(
                beltLengthM = visual.beltLengthM,
                restSagM = visual.restSagM,
                maxSagM = visual.maxSagM,
                crestContactMarginM = visual.crestContactMarginM,
                anchorOffsetY = visual.anchorOffsetY,
                anchorOffsetZ = visual.anchorOffsetZ,
                supportYZ = visual.supportYZ,
                chassisWorldX = rootWorldX,
                chassisWorldY = rootWorldY,
                chassisWorldZ = rootWorldZ,
                chassisQx = hullRot.x,
                chassisQy = hullRot.y,
                chassisQz = hullRot.z,
                chassisQw = hullRot.w,
            )
        } else null

        return TrackedSideRenderState(
            phase = phase,
            beltSpeed = beltSpeedMps,
            planeX = visual.planeX,
            visibleCount = visual.visibleCount,
            restPitch = visual.restPitchM,
            templateBone = visual.templateBone,
            thickness = visual.thicknessM,
            seatAlong = visual.seatAlong,
            seatNormal = visual.seatNormal,
            seatAngle = visual.seatAngle,
            wheels = wheelPoses,
            hiddenBones = visual.hiddenBones,
            travelM = travelM,
            widthM = visual.widthM,
            animated = animated,
        )
    }

    private fun buildTrackWheelJoint(
        hull: PhysicsRigidBody,
        hullPlan: NativeHullPlan,
        wheelBody: PhysicsRigidBody,
        wheelPlan: NativeTrackedWheelPlan,
    ): New6Dof {
        val pivotInHull = toJmeVector(Vector3d(wheelPlan.hubLocal).sub(hullPlan.massCenter))
        // X 滚动轴置于欧拉顺序首位（XZY），彻底消除车轮滚过 ±90° 时的欧拉万向锁回弹。
        val joint = New6Dof(
            hull,
            wheelBody,
            pivotInHull,
            Vector3f.ZERO,
            Matrix3f(),
            Matrix3f(),
            RotationOrder.XZY,
        )
        joint.set(MotorParam.LowerLimit, 0, 0f)
        joint.set(MotorParam.UpperLimit, 0, 0f)
        joint.set(MotorParam.LowerLimit, 2, 0f)
        joint.set(MotorParam.UpperLimit, 2, 0f)

        val susp = wheelPlan.suspension
        if (susp != null && !susp.rigid) {
            joint.set(MotorParam.LowerLimit, 1, (-susp.limitDownM).toFloat())
            joint.set(MotorParam.UpperLimit, 1, susp.limitUpM.toFloat())
            joint.set(MotorParam.Bounce, 1, 0f)
            joint.setStiffness(1, susp.stiffnessNPerM.toFloat(), false)
            joint.setDamping(1, susp.baseDampingNsPerM.toFloat(), false)
            joint.setEquilibriumPoint(1, susp.restPositionM.toFloat())
            joint.enableSpring(1, true)
        } else {
            // 主动轮与诱导轮无弹性行程，竖直自由度刚性锁死在车体绑定位置。
            joint.set(MotorParam.LowerLimit, 1, 0f)
            joint.set(MotorParam.UpperLimit, 1, 0f)
            joint.enableSpring(1, false)
        }

        // 履带轮无转向与侧倾自由度；仅放开绕 X 轴自由滚动并由差速速度电机驱动。
        joint.set(MotorParam.LowerLimit, 4, 0f)
        joint.set(MotorParam.UpperLimit, 4, 0f)
        joint.set(MotorParam.LowerLimit, 5, 0f)
        joint.set(MotorParam.UpperLimit, 5, 0f)
        joint.set(MotorParam.LowerLimit, 3, 1f)
        joint.set(MotorParam.UpperLimit, 3, -1f)

        val spinMotor = joint.getRotationMotor(0)
        spinMotor.setServoEnabled(false)
        spinMotor.setMotorEnabled(true)
        spinMotor.set(MotorParam.TargetVelocity, 0f)
        spinMotor.set(MotorParam.MaxMotorForce, 0f)

        joint.overrideIterations(TRACK_WHEEL_SOLVER_ITERATIONS)
        return joint
    }

    private fun stepTrackedControls(
        hull: PhysicsRigidBody,
        activeRigs: List<TrackWheelRig>,
        dt: Float,
        wakeAll: () -> Unit,
    ) {
        val dtD = dt.toDouble().coerceIn(1.0 / 240.0, 1.0 / 15.0)
        val hullRot = hull.getPhysicsRotationDp(Quatd()).toJoml()
        val hullLinVel = hull.getLinearVelocityDp(Vec3d())
        val forward = rotateVector(hullRot, 0.0, 0.0, 1.0)
        val forwardSpeedMps = hullLinVel.x * forward.x + hullLinVel.y * forward.y + hullLinVel.z * forward.z
        val forwardSlopeSin = forward.y.coerceIn(-0.85, 0.85)

        val supportRigs = activeRigs.filter { it.plan.isSprung }
        val groundedSupportCount = supportRigs.count { it.terrainContact.grounded || it.body.isColliding }
        val groundedFraction = if (supportRigs.isNotEmpty()) {
            groundedSupportCount.toDouble() / supportRigs.size
        } else 0.0

        val throttle = if (enginePowered) requestedThrottle else 0.0
        val steerCmd = if (enginePowered) requestedSteer else 0.0
        val brakeCmd = requestedBrake
        val parked = !driverSeated && !debugDriveActive && abs(forwardSpeedMps) < PARK_ENGAGE_SPEED_MPS

        val steerTau = plan.transmissionSpec.steeringResponseSeconds.coerceAtLeast(0.08)
        val steerAlpha = (dtD / steerTau).coerceIn(0.0, 1.0)
        smoothedSteerInput += (steerCmd - smoothedSteerInput) * steerAlpha
        if (abs(steerCmd) < 1.0e-3 && abs(smoothedSteerInput) < 1.0e-3) smoothedSteerInput = 0.0

        val txThrottle = if (abs(throttle) > 0.02) throttle else abs(smoothedSteerInput) * 0.55
        val tx = transmission.step(
            GroundTransmissionInput(
                throttle = txThrottle,
                steer = -smoothedSteerInput,
                brake = brakeCmd || parked,
                powered = enginePowered,
                forwardSpeedMps = forwardSpeedMps,
                forwardSlopeSin = forwardSlopeSin,
                groundedFraction = groundedFraction,
                dt = dtD,
            )
        )
        latestTxOutput = tx

        val activePivotOrTurn = abs(smoothedSteerInput) > 0.02 && !brakeCmd && !parked && enginePowered
        val activeForwardDrive = abs(throttle) > 0.02 && tx.gear != 0 && !tx.reversingBrake && !brakeCmd && !parked
        val activeDrive = activeForwardDrive || activePivotOrTurn
        val activeBrake = brakeCmd || (activeForwardDrive && tx.reversingBrake)

        if (activeDrive || activeBrake) {
            if (!hull.isActive) wakeAll()
        }

        val maxFwd = plan.transmissionSpec.maxForwardSpeedMps
        val maxRev = plan.transmissionSpec.maxReverseSpeedMps
        val baseSpeed = if (activeForwardDrive) {
            val dir = throttle.sign
            val targetCap = dir * tx.directionalMaxSpeedMps * abs(throttle)
            val slewed = slewSpeed(
                measuredMps = forwardSpeedMps,
                demandMps = targetCap,
                accelMps2 = tx.availableAccelMps2.coerceAtLeast(2.2),
                brakeMps2 = tx.brakeDecelMps2,
                dt = dtD,
            )
            (slewed + dir * TRACK_DRIVE_SLIP_LEAD_MPS * abs(throttle)).coerceIn(-maxRev, maxFwd)
        } else 0.0

        // 速度敏感差速转向：低速/原地给足双流中心转向速率，高速平滑收敛防止甩尾。
        val speedNorm = ((abs(forwardSpeedMps) - 2.5) / 10.0).coerceIn(0.0, 1.0)
        val effectivePivot = plan.pivotSpeedMps * (1.0 - 0.45 * speedNorm)
        val turnDiff = smoothedSteerInput * effectivePivot
        // 右手系 +X 左、+Z 前：左转（steer > 0）需右履带更快(+)、左履带更慢/反转(-)。
        var leftTargetMps = baseSpeed - turnDiff
        var rightTargetMps = baseSpeed + turnDiff
        val peak = max(abs(leftTargetMps), abs(rightTargetMps))
        val cap = max(maxFwd, maxRev)
        if (peak > cap && peak > 1e-6) {
            val s = cap / peak
            leftTargetMps *= s
            rightTargetMps *= s
        }

        val avgSupportLoadN = (totalVehicleMassKg.toDouble() * plan.gravity) / supportRigs.size.coerceAtLeast(1)
        val perSideRoadCount = (supportRigs.size / 2).coerceAtLeast(1)
        val perWheelDrivetrainTorque = maxOf(
            tx.maxWheelTorqueNm / supportRigs.size.coerceAtLeast(1),
            avgSupportLoadN * plan.trackFriction * 0.45 * 1.4,
        )

        for (wheel in activeRigs) {
            val wPlan = wheel.plan
            val spinMotor = wheel.joint.getRotationMotor(0)
            val effectiveLoadN = if (wPlan.isSprung) wPlan.staticLoadN else avgSupportLoadN * 0.85
            val sideTargetMps = if (wPlan.side == WheelSide.LEFT) leftTargetMps else rightTargetMps
            when {
                parked -> {
                    spinMotor.set(MotorParam.TargetVelocity, 0f)
                    spinMotor.set(MotorParam.MaxMotorForce, (effectiveLoadN * 0.85 * wPlan.contactRadiusM).toFloat())
                }
                activeBrake -> {
                    val brakeForce = (effectiveLoadN / plan.gravity) * tx.brakeDecelMps2 * 1.35
                    spinMotor.set(MotorParam.TargetVelocity, 0f)
                    spinMotor.set(MotorParam.MaxMotorForce, (brakeForce * wPlan.contactRadiusM).toFloat())
                }
                activeDrive -> {
                    val omega = sideTargetMps / wPlan.contactRadiusM.toDouble()
                    val maxTractionTorque = effectiveLoadN * plan.trackFriction * wPlan.contactRadiusM * 2.5
                    val torque = if (wPlan.isSprung) {
                        min(perWheelDrivetrainTorque * (if (activePivotOrTurn) 1.4 else 1.0), maxTractionTorque)
                            .coerceAtLeast(maxTractionTorque * 0.45)
                    } else {
                        // 主动轮/诱导轮保持足够攀爬牵引力，在车头搭上台阶瞬间主动把车体拉上坎。
                        (maxTractionTorque * 0.70).coerceAtMost(perWheelDrivetrainTorque * 1.2)
                    }
                    spinMotor.set(MotorParam.TargetVelocity, (-omega).toFloat())
                    spinMotor.set(MotorParam.MaxMotorForce, torque.toFloat())
                }
                else -> {
                    val dragForce = (tx.engineBrakeForceN / (perSideRoadCount * 2)) + effectiveLoadN * 0.03
                    spinMotor.set(MotorParam.TargetVelocity, 0f)
                    spinMotor.set(MotorParam.MaxMotorForce, (dragForce * wPlan.contactRadiusM).toFloat())
                }
            }
        }

        applyAntiRollTorque(hull, activeRigs, hullRot)
    }

    private fun applyAntiRollTorque(hull: PhysicsRigidBody, activeRigs: List<TrackWheelRig>, hullRot: Quaterniond) {
        if (!hull.isActive) return
        val sprungByIndex = activeRigs.indices.filter { activeRigs[it].plan.isSprung }
            .groupBy { activeRigs[it].plan.index }
        var totalRollTorqueLocalZ = 0.0
        for ((_, pair) in sprungByIndex) {
            if (pair.size != 2) continue
            val leftIdx = pair.firstOrNull { activeRigs[it].plan.side == WheelSide.LEFT } ?: continue
            val rightIdx = pair.firstOrNull { activeRigs[it].plan.side == WheelSide.RIGHT } ?: continue
            val leftSusp = activeRigs[leftIdx].plan.suspension ?: continue
            val rightSusp = activeRigs[rightIdx].plan.suspension ?: continue
            val diffM = (lastWheelTravelM[leftIdx] - lastWheelTravelM[rightIdx]).toDouble()
            if (abs(diffM) < 0.005) continue
            val trackHalf = (abs(activeRigs[leftIdx].plan.hubLocal.x) + abs(activeRigs[rightIdx].plan.hubLocal.x)) * 0.5
            val kArb = min(leftSusp.stiffnessNPerM, rightSusp.stiffnessNPerM) * ANTI_ROLL_STIFFNESS_SHARE
            totalRollTorqueLocalZ += diffM * kArb * trackHalf
        }
        if (abs(totalRollTorqueLocalZ) < 1.0) return
        val maxAntiRollNm = maxOf(18_000.0, totalVehicleMassKg.toDouble() * 6.0)
        val clamped = totalRollTorqueLocalZ.coerceIn(-maxAntiRollNm, maxAntiRollNm)
        val forwardAxis = rotateVector(hullRot, 0.0, 0.0, 1.0)
        hull.applyTorque(
            Vector3f(
                (forwardAxis.x * clamped).toFloat(),
                (forwardAxis.y * clamped).toFloat(),
                (forwardAxis.z * clamped).toFloat(),
            )
        )
    }

    private fun computeTiltedSupportBottomY(
        hull: PhysicsRigidBody,
        activeRigs: List<TrackWheelRig>,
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
            val bottom = (loc.y - w.plan.contactRadiusM).toFloat()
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
            val bottom = (loc.y - w.plan.contactRadiusM).toFloat()
            if (bottom.isFinite() && bottom < rearMinY) rearMinY = bottom
        }
        rearX /= rearIndices.size
        rearZ /= rearIndices.size

        return SmoothTerrainContactMath.interpolateTiltedSupportY(
            frontX = frontX,
            frontZ = frontZ,
            frontBottomY = frontMinY,
            rearX = rearX,
            rearZ = rearZ,
            rearBottomY = rearMinY,
            queryWorldX = worldX,
            queryWorldZ = worldZ,
        )
    }

    private fun slewSpeed(
        measuredMps: Double,
        demandMps: Double,
        accelMps2: Double,
        brakeMps2: Double,
        dt: Double,
    ): Double {
        if (!measuredMps.isFinite() || !demandMps.isFinite()) return 0.0
        val sameDir = measuredMps * demandMps >= 0.0
        val accelerating = sameDir && abs(demandMps) > abs(measuredMps)
        val rate = if (accelerating) accelMps2 else brakeMps2
        val maxStep = rate * dt
        val delta = demandMps - measuredMps
        return if (abs(delta) <= maxStep) demandMps else measuredMps + delta.sign * maxStep
    }

    companion object {
        private const val TRACK_WHEEL_LINEAR_DAMPING = 0.02f
        private const val TRACK_WHEEL_ANGULAR_DAMPING = 0.06f
        private const val TRACK_SLEEP_THRESHOLD = 0.08f
        private const val TRACK_CCD_MOTION_THRESHOLD = 0.25f
        private const val TRACK_CCD_SWEPT_SPHERE_RADIUS = 0.12f
        private const val TRACK_WHEEL_SOLVER_ITERATIONS = 40
        private const val PARK_ENGAGE_SPEED_MPS = 0.25
        private const val TRACK_DRIVE_SLIP_LEAD_MPS = 0.65
        private const val ANTI_ROLL_STIFFNESS_SHARE = 0.15
        private const val NOMINAL_PHYSICS_DT_S = 1.0 / 60.0
    }
}
