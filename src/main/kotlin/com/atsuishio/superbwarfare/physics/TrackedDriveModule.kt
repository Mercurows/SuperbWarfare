package com.atsuishio.superbwarfare.physics

import cn.solarmoon.spark_core.physics.PhysicsHost
import cn.solarmoon.spark_core.physics.body.onPrePhysicsTick
import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import cn.solarmoon.spark_core.util.Subscription
import com.atsuishio.superbwarfare.compat.movingplatform.MovingPlatformCompat
import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelSide
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.physics.NativeBodyBuilder.fmt
import com.atsuishio.superbwarfare.physics.NativeBodyBuilder.rotateVector
import com.atsuishio.superbwarfare.physics.NativeBodyBuilder.toJmeVector
import com.atsuishio.superbwarfare.physics.NativeBodyBuilder.toJoml
import com.atsuishio.superbwarfare.physics.ground.*
import com.atsuishio.superbwarfare.physics.terrain.SmoothTerrainContact
import com.atsuishio.superbwarfare.physics.terrain.SmoothTerrainContactMath
import com.atsuishio.superbwarfare.physics.tracked.*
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
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 履带载具行走子系统模块：
 * 负责全部主动轮、负重轮与诱导轮刚体及原生 `New6Dof` 悬挂/滚动关节、
 * 左右独立差速与原地中心转向、共享牵引力预算、轮体与车体 `SmoothTerrainContact` 平滑地形接触，
 * 以及供客户端 [TrackedBeltRenderer] 消费的实时 [TrackedRenderState]。
 */
internal class TrackedDriveModule(
    val plan: NativeTrackedPlan,
    private val stepHeightM: Float,
    private val totalVehicleMassKg: Float,
) : GroundDriveModule {
    @Volatile override var underTow = false

    private data class TrackWheelRig(
        val plan: NativeTrackedWheelPlan,
        val body: PhysicsRigidBody,
        val joint: New6Dof,
        val terrainContact: SmoothTerrainContact,
        val stepDamper: StepDamper = StepDamper(),
        var longitudinalScale: Float = 1f,
        var lateralScale: Float = 1f,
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
    private var invertTrackedSteering = true

    @Volatile
    private var enginePowered: Boolean = false

    @Volatile
    private var driverSeated: Boolean = false

    @Volatile
    private var debugDriveActive: Boolean = false

    @Volatile
    private var debugDriveUntilTick: Long = Long.MIN_VALUE

    @Volatile
    override var driveOutput: GroundDriveOutput? = null
        private set
    override var waterState = GroundWaterState()
    override var contactMotion = GroundContactMotion.REST
        private set
    private val handbrake = TrackHandbrake()
    private var braking = false

    private val drive = GroundDriveController(plan.driveConfig)
    private var rampProbe: GroundRampProbe? = null
    private val contacts = GroundContactBudget(plan.allWheels.size, totalVehicleMassKg * plan.gravity,
        plan.trackFriction, trackRoadWheels = plan.allWheels.count { it.isSprung })
    private val odometers = Array(plan.allWheels.size) { HubOdometer() }
    private val leftSpin = DriveSpin()
    private val rightSpin = DriveSpin()
    private val relativeVelocity = Vec3d()
    private val relativeOmega = Vec3d()
    private val frictionAxes = Vector3f(1f, 1f, 1f)
    private val halfTrackWidth = (0.5 * abs(plan.leftWheels.first().hubLocal.x -
        plan.rightWheels.first().hubLocal.x)).coerceAtLeast(0.1)
    private val halfContactLength = plan.allWheels.filter { it.isSprung }
        .maxOf { abs(it.hubLocal.z - plan.hull.massCenter.z) }.coerceAtLeast(0.1)
    private var stepDt = 0.0
    private var elapsedSeconds = 0.0
    private val supportLoadN = totalVehicleMassKg * plan.gravity / plan.allWheels.count { it.isSprung }.coerceAtLeast(1)
    private val leftGrip = TrackGrip(totalVehicleMassKg * plan.gravity * 0.5, plan.leftWheels.count { it.isSprung })
    private val rightGrip = TrackGrip(totalVehicleMassKg * plan.gravity * 0.5, plan.rightWheels.count { it.isSprung })
    private val beltContacts = BooleanArray(plan.allWheels.size)
    private fun gripFor(side: WheelSide) = if (side == WheelSide.LEFT) leftGrip else rightGrip
    private var leftTravelM: Double = 0.0
    private var rightTravelM: Double = 0.0
    private var lastWheelTravelM: FloatArray = FloatArray(plan.allWheels.size)
    private var wheelGroundedCache: BooleanArray = BooleanArray(plan.allWheels.size)
    private val revisionId: Long = System.nanoTime()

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
            friction = plan.trackFriction * 1.55f,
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
        rampProbe = GroundRampProbe(physics, activeRigs.map {
            GroundRampProbe.Wheel(it.body, it.plan.side, it.plan.hubLocal.z, it.plan.contactRadiusM, it.plan.isSprung)
        }, stepHeightM, hullPlan)
        val subs = ArrayList<Subscription>(activeRigs.size * 3 + 4)
        hullTerrainContact?.let { subs += it.attach(physics, hull, stepSecondsProvider) }
        for (wheel in activeRigs) {
            subs += wheel.terrainContact.attach(physics, wheel.body, stepSecondsProvider)
        }
        subs += hull.onPrePhysicsTick {
            val dt = stepSecondsProvider()
            stepDt = dt.toDouble()
            stepTrackedControls(hull, activeRigs, dt, wakeAll)
        }
        return subs
    }

    override fun onServerTick(entity: VehicleEntity, level: ServerLevel) {
        drive.updateRecovery(entity.leftWheelRecovery, entity.rightWheelRecovery, entity.mainEngineRecovery)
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
        engine.tick(entity, driveOutput, chair = null)
        enginePowered = engine.running
    }

    override fun onCloseOnServerThread(entity: VehicleEntity?) {
        entity?.groundEngine?.stop()
    }

    override fun onDetachedOnPhysicsThread() {
        rigs = emptyList()
        hullTerrainContact = null
        rampProbe = null
    }

    override fun setDriverInput(session: VehicleBody, throttle: Double, steer: Double, brake: Boolean, invertTrackedSteering: Boolean) {
        this.invertTrackedSteering = invertTrackedSteering
        debugDriveActive = false
        requestedThrottle = if (throttle.isFinite()) throttle.coerceIn(-1.0, 1.0) else 0.0
        requestedSteer = if (steer.isFinite()) steer.coerceIn(-1.0, 1.0) else 0.0
        requestedBrake = brake
        driverSeated = session.entity?.getActiveDriver() != null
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
        invertTrackedSteering = true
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
    ) {
        val activeRigs = rigs
        if (activeRigs.isEmpty()) return
        val hullLoc = hull.getPhysicsLocationDp(Vec3d())
        val hullRotDp = hull.getPhysicsRotationDp(Quatd())
        val hullRot = hullRotDp.toJoml()
        val hullRight = rotateVector(hullRot, 1.0, 0.0, 0.0)
        val forward = rotateVector(hullRot, 0.0, 0.0, 1.0)
        val hullUp = rotateVector(hullRot, 0.0, 1.0, 0.0)
        val hullCom = hullPlan.massCenter
        val hullAngVel = hull.getAngularVelocityDp(Vec3d())
        val hullAngX = hullAngVel.x * hullRight.x + hullAngVel.y * hullRight.y + hullAngVel.z * hullRight.z

        var anyGrounded = false
        var leftDistance = 0.0
        var rightDistance = 0.0
        var freeLeftSpeed = 0.0
        var freeRightSpeed = 0.0
        var leftTravelSum = 0.0
        var leftTravelCount = 0
        var rightTravelSum = 0.0
        var rightTravelCount = 0

        val wheelStates = ArrayList<WheelRenderState>(activeRigs.size)
        leftGrip.clear()
        rightGrip.clear()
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

            // A sleeping wheel alone is not a contact. Ignore a bare wall face,
            // but keep support on a ledge even when the wheel also hits a riser.
            val touching = MovingPlatformCompat.grounded(rig.body, rig.terrainContact.grounded || (rig.body.isColliding &&
                abs(rig.terrainContact.riserAgainst(forward.x, forward.z)) < 0.55))
            beltContacts[i] = touching
            if (touching) gripFor(rig.plan.side).touch()
            val grounded = MovingPlatformCompat.grounded(rig.body, touching || (rig.plan.isSprung && !rig.body.isActive))
            wheelGroundedCache[i] = grounded
            if (grounded) anyGrounded = true

            val wAngVel = rig.body.getAngularVelocityDp(Vec3d())
            val wAngX = wAngVel.x * hullRight.x + wAngVel.y * hullRight.y + wAngVel.z * hullRight.z
            // 前进 +Z 滚动时车轮绕 +X 轴角速度为正（Bullet 电机目标为负），故取 +relOmega * R 得正向履带线速度。
            val relOmegaX = wAngX - hullAngX
            val linearMps = relOmegaX * rig.plan.contactRadiusM.toDouble()
            val travel = odometers[i].advance(wheelLoc.x, wheelLoc.y, wheelLoc.z, forward, hullRight, 0.0, MovingPlatformCompat.support(rig.body))
            if (touching) {
                if (rig.plan.side == WheelSide.LEFT) {
                    leftDistance += travel
                } else {
                    rightDistance += travel
                }
            }
            if (rig.plan.isSprung && linearMps.isFinite()) {
                if (rig.plan.side == WheelSide.LEFT) {
                    freeLeftSpeed += linearMps
                    leftTravelSum += travelM
                    leftTravelCount++
                } else {
                    freeRightSpeed += linearMps
                    rightTravelSum += travelM
                    rightTravelCount++
                }
            }
        }

        // Each belt shares a single phase with all of its wheels, including lifted ones.
        val output = driveOutput
        val differential = if (output != null) output.steering * output.pivotSpeedMps else 0.0
        val leftRoad = leftDistance / leftGrip.contacts.coerceAtLeast(1)
        val rightRoad = rightDistance / rightGrip.contacts.coerceAtLeast(1)
        val dl = leftSpin.advance(stepDt, leftGrip.contacts > 0, leftRoad,
            freeLeftSpeed / leftTravelCount.coerceAtLeast(1), output, -differential, handbrake.locked(WheelSide.LEFT))
        val dr = rightSpin.advance(stepDt, rightGrip.contacts > 0, rightRoad,
            freeRightSpeed / rightTravelCount.coerceAtLeast(1), output, differential, handbrake.locked(WheelSide.RIGHT))
        val velocity = MovingPlatformCompat.relativeLinear(hull, relativeVelocity)
        val lateral = abs(velocity.x * hullRight.x + velocity.y * hullRight.y + velocity.z * hullRight.z)
        val rolling = if (stepDt > 0.0) (abs(leftRoad) + abs(rightRoad)) * 0.5 / stepDt else 0.0
        contactMotion = GroundContactMotion(rolling, lateral, braking, waterState.immersion,
            maxOf(leftSpin.slipGain, rightSpin.slipGain))
        leftTravelM += dl
        rightTravelM += dr
        elapsedSeconds += stepDt

        val hullRootOffset = rotateVector(hullRot, -hullCom.x, -hullCom.y, -hullCom.z)
        val rootWorldX = hullLoc.x + hullRootOffset.x
        val rootWorldY = hullLoc.y + hullRootOffset.y
        val rootWorldZ = hullLoc.z + hullRootOffset.z

        val leftSideState = buildSideRenderState(
            activeRigs = activeRigs,
            side = WheelSide.LEFT,
            visual = plan.leftVisual,
            travelM = leftTravelM,
            beltSpeedMps = if (stepDt > 0.0) dl / stepDt else 0.0,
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
            beltSpeedMps = if (stepDt > 0.0) dr / stepDt else 0.0,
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
            simulationSeconds = elapsedSeconds,
            revision = revisionId,
        )
        latestRenderState = VehiclePhysicsRenderState(
            physicsFrame = frame,
            leftTravel = if (leftTravelCount > 0) (leftTravelSum / leftTravelCount).toFloat() else 0f,
            rightTravel = if (rightTravelCount > 0) (rightTravelSum / rightTravelCount).toFloat() else 0f,
            wheels = wheelStates,
            grounded = anyGrounded,
            tracked = trackedState,
            engineLoad = output?.engineLoad?.toFloat() ?: 0f,
            engineRev = output?.engineRev?.toFloat() ?: 0f,
        )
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
        return "(track=load:${r.engineLoad},rev:${r.engineRev},gRoad:$groundedSupport/$supportCount,hf=$hf,pad=$pad,wall=$wall$hullStat)"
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
                worldCrestXYZ = rampProbe?.crests(side).orEmpty(),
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
        val hullLinVel = MovingPlatformCompat.relativeLinear(hull, relativeVelocity)
        val forward = rotateVector(hullRot, 0.0, 0.0, 1.0)
        val forwardSpeedMps = hullLinVel.x * forward.x + hullLinVel.y * forward.y + hullLinVel.z * forward.z
        val axle = rotateVector(hullRot, 1.0, 0.0, 0.0)
        contacts.clear()
        for ((i, rig) in activeRigs.withIndex()) {
            contacts.sampleTrack(i, rig.terrainContact, forward, gripFor(rig.plan.side).loadAt(beltContacts[i]),
                MovingPlatformCompat.grounded(rig.body, rig.terrainContact.grounded))
        }
        val powered = enginePowered && (driverSeated || debugDriveActive)
        val steerCmd = if (powered) drive.damagedSteer(requestedSteer, requestedThrottle) else 0.0
        val brakeCmd = requestedBrake
        val unattended = GroundRolling.parkingBrake(driverSeated, debugDriveActive)
        val freeRoll = unattended && underTow
        val parked = unattended && !freeRoll
        val parkingGrip = if (parked) MovingPlatformCompat.parkingGrip(hull) else 0.0

        val ramp = if (hull.isActive) {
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
                invertTrackedSteering = invertTrackedSteering,
                brake = brakeCmd,
                parkingBrake = parked,
                powered = powered,
                forwardSpeedMps = forwardSpeedMps,
                forwardSlopeSin = contacts.driveSlope,
                stepContact = contacts.stepContact,
                groundedFraction = contacts.support,
                groundSupport = contacts.support,
                gripLimitN = if (contacts.support > 0.0) contacts.gripLimitN else 0.0,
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
        // 实际履带轮转速方向 + 墙体接触：给 GroundWallClimbAssist 用，和传动目标/油门键无关。
        var treadSum = 0.0
        var treadCount = 0
        for (rig in activeRigs) {
            if (!rig.plan.isSprung) continue
            val w = MovingPlatformCompat.relativeAngular(rig.body, relativeOmega)
            val tread = (w.x * axle.x + w.y * axle.y + w.z * axle.z) * rig.plan.contactRadiusM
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
        val longitudinal = if (parked) 1.85f else (1.0 + 0.85 * output.climb).toFloat()

        val brakeStrength = output.brakeStrength
        val fullBrake = output.brakeLocked && !parked
        val activeDrive = output.driveForceN > 0.0
        val activeBrake = brakeStrength > 0.0 || output.reversingBrake
        handbrake.update(dtD, brakeCmd, if (parked) 0.0 else requestedSteer, forwardSpeedMps, contacts.support > 0.0)
        val handbrakeTurn = brakeCmd && handbrake.steeringEngaged
        braking = activeBrake

        if (activeDrive || activeBrake) {
            if (!hull.isActive) wakeAll()
        }

        if (hull.isActive && contacts.support > 0.0) {
            val horizontal = kotlin.math.hypot(axle.x, axle.z)
            if (horizontal > 0.5) {
                val sideX = axle.x / horizontal
                val sideZ = axle.z / horizontal
                val slip = hullLinVel.x * sideX + hullLinVel.z * sideZ
                val force = totalVehicleMassKg * GroundRolling.lateralAcceleration(slip, contacts.support, plan.gravity) *
                    handbrake.lateralDamping()
                if (abs(slip) > 0.02) hull.applyCentralForce(Vector3f(
                    (sideX * force).toFloat(), 0f, (sideZ * force).toFloat()))
            }
        }

        val turnDiff = output.steering * output.pivotSpeedMps
        if (activeDrive && !activeBrake && !parked && contacts.support > 0.0 && output.pivotSpeedMps > 0.0) {
            val up = rotateVector(hullRot, 0.0, 1.0, 0.0)
            val omega = MovingPlatformCompat.relativeAngular(hull, relativeOmega)
            val yawSpeed = (omega.x * up.x + omega.y * up.y + omega.z * up.z) * halfTrackWidth
            val push = GroundRolling.trackTransitionAcceleration(plan.driveConfig, output, forwardSpeedMps,
                yawSpeed, steerCmd)
            // Only damp during the steering release tail. Driving straight must
            // not cancel yaw caused by a collision or by the terrain.
            val turn = when {
                output.steering == 0.0 -> 0.0
                steerCmd == 0.0 -> GroundRolling.trackTurnAcceleration(0.0, yawSpeed, plan.gravity)
                else -> GroundRolling.trackTurnAcceleration(turnDiff, yawSpeed, plan.gravity)
            }
            // Bound both assists together by available contact load. Never overwrite chassis velocities.
            val limit = min(contacts.gripLimitN, totalVehicleMassKg * plan.gravity * contacts.support * 0.8)
            val scale = min(totalVehicleMassKg.toDouble(), limit / max(0.001, abs(push) + abs(turn)))
            if (push != 0.0) {
                val force = scale * push
                hull.applyCentralForce(Vector3f((forward.x * force).toFloat(), (forward.y * force).toFloat(),
                    (forward.z * force).toFloat()))
            }
            if (turn != 0.0) {
                val torque = scale * turn * halfTrackWidth
                hull.applyTorque(Vector3f((up.x * torque).toFloat(), (up.y * torque).toFloat(),
                    (up.z * torque).toFloat()))
            }
        }
        val baseSpeed = GroundRolling.trackCenter(forwardSpeedMps, output.targetSpeedMps, turnDiff, dtD,
            plan.driveConfig.acceleration)
        // 右手系 +X 左、+Z 前：左转（steer > 0）需右履带更快(+)、左履带更慢/反转(-)。
        var leftTargetMps = baseSpeed - turnDiff
        var rightTargetMps = baseSpeed + turnDiff
        val peak = max(abs(leftTargetMps), abs(rightTargetMps))
        val cap = max(output.pivotSpeedMps, if (baseSpeed < 0.0) plan.driveConfig.maxReverseSpeedMps else plan.driveConfig.maxForwardSpeedMps)
        if (peak > cap && peak > 1e-6) {
            val s = cap / peak
            leftTargetMps *= s
            rightTargetMps *= s
        }

        for ((i, wheel) in activeRigs.withIndex()) {
            val wPlan = wheel.plan
            // Keep lateral scrub independent of the longitudinal boost at isolated contacts.
            val station = (wPlan.hubLocal.z - plan.hull.massCenter.z) / halfContactLength
            val scale = GroundRolling.trackLateralScale(station, if (activeDrive) output.steering else 0.0, forwardSpeedMps) *
                handbrake.lateralGrip(station)
            val grip = gripFor(wPlan.side)
            val along = if (beltContacts[i]) longitudinal * grip.longitudinalScale else longitudinal
            if (wheel.lateralScale != scale || wheel.longitudinalScale != along) {
                wheel.longitudinalScale = along
                frictionAxes.y = along
                frictionAxes.z = along
                wheel.lateralScale = scale
                frictionAxes.x = scale
                wheel.body.setAnisotropicFriction(frictionAxes, AfMode.basic)
            }
            val spinMotor = wheel.joint.getRotationMotor(0)
            if (freeRoll) {
                spinMotor.set(MotorParam.TargetVelocity, 0f)
                spinMotor.set(MotorParam.MaxMotorForce, (wPlan.staticLoadN * 0.02 * wPlan.contactRadiusM).toFloat())
                continue
            }
            if (fullBrake || handbrakeTurn) {
                if (handbrake.locked(wPlan.side)) {
                    spinMotor.lockWheel()
                } else {
                    // Clear the previous lock and let the outside belt coast.
                    spinMotor.set(MotorParam.MaxMotorForce, 0f)
                }
                continue
            }
            val effectiveLoadN = if (beltContacts[i]) grip.loadAt(true) else supportLoadN
            val sideTargetMps = (if (wPlan.side == WheelSide.LEFT) leftTargetMps else rightTargetMps) +
                MovingPlatformCompat.rollingOffset(wheel.body, forward)
            when {
                parked -> {
                    spinMotor.set(MotorParam.TargetVelocity, 0f)
                    spinMotor.set(MotorParam.MaxMotorForce, (effectiveLoadN * parkingGrip * wPlan.contactRadiusM).toFloat())
                }
                output.reversingBrake -> {
                    val brakeForce = contacts.brakeN(i, totalVehicleMassKg * output.brakeDecelMps2)
                    spinMotor.set(MotorParam.TargetVelocity, 0f)
                    spinMotor.set(MotorParam.MaxMotorForce, (brakeForce * wPlan.contactRadiusM).toFloat())
                }
                brakeStrength > 0.0 -> {
                    // 渐进刹车尚未抱死：刹车与履带牵引在轮端取净值，油门功率不因空格归零。
                    val brakeForce = contacts.brakeN(i, totalVehicleMassKg * output.brakeDecelMps2 * brakeStrength)
                    val driveForce = if (activeDrive) contacts.driveN(i, output.driveForceN) else 0.0
                    val netDriveForce = driveForce - brakeForce
                    if (netDriveForce > 0.0) {
                        val omega = sideTargetMps / wPlan.contactRadiusM.toDouble()
                        spinMotor.set(MotorParam.TargetVelocity, (-omega).toFloat())
                        spinMotor.set(MotorParam.MaxMotorForce, (netDriveForce * wPlan.contactRadiusM).toFloat())
                    } else {
                        spinMotor.set(MotorParam.TargetVelocity, 0f)
                        spinMotor.set(MotorParam.MaxMotorForce, (-netDriveForce * wPlan.contactRadiusM).toFloat())
                    }
                }
                activeDrive -> {
                    val omega = sideTargetMps / wPlan.contactRadiusM.toDouble()
                    val torque = contacts.driveN(i, output.driveForceN) * wPlan.contactRadiusM
                    spinMotor.set(MotorParam.TargetVelocity, (-omega).toFloat())
                    spinMotor.set(MotorParam.MaxMotorForce, torque.toFloat())
                }
                else -> {
                    val dragForce = contacts.brakeN(i, output.engineBrakeForceN) + wPlan.staticLoadN * 0.02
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

    companion object {
        private const val TRACK_WHEEL_LINEAR_DAMPING = 0.02f
        private const val TRACK_WHEEL_ANGULAR_DAMPING = 0.06f
        private const val TRACK_SLEEP_THRESHOLD = 0.08f
        private const val TRACK_CCD_MOTION_THRESHOLD = 0.25f
        private const val TRACK_CCD_SWEPT_SPHERE_RADIUS = 0.12f
        private const val TRACK_WHEEL_SOLVER_ITERATIONS = 40
        private const val ANTI_ROLL_STIFFNESS_SHARE = 0.15
    }
}
