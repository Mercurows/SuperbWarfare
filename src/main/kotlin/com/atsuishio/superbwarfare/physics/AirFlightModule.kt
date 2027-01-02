package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.init.ModTags

import cn.solarmoon.spark_core.physics.PhysicsHost
import cn.solarmoon.spark_core.physics.body.onPrePhysicsTick
import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import cn.solarmoon.spark_core.util.Subscription
import com.atsuishio.superbwarfare.compat.movingplatform.MovingPlatformCompat
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.entity.vehicle.utils.AircraftLoiterController
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleVecUtils
import com.atsuishio.superbwarfare.init.ModDamageTypes
import com.atsuishio.superbwarfare.network.message.send.AircraftAxes
import com.atsuishio.superbwarfare.network.message.send.VehicleMovementMessage
import com.atsuishio.superbwarfare.physics.air.*
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Quaternion
import com.jme3.math.Vector3f
import com.simsilica.mathd.Vec3d
import net.minecraft.core.BlockPos
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max

/**
 * 空中载具通用原生飞行模块（挂载在 [VehicleBody] 机身根刚体上）。
 *
 * 复用 SBW 既有纯数学 6-DOF 求解器（[AirshipDynamics]、[DroneDynamics]、[HelicopterDynamics]、
 * [FixedWingDynamics]），在 100 Hz 物理步内输出世界系合力与合力矩并驱动刚体，同时将旋翼/螺旋桨、
 * 舵面、悬停/微操模式与油门遥测回写至实体与客户端渲染态，并在载具挂载引爆载荷撞击时触发 `mounts.onImpact`。
 */
internal class AirFlightModule(
    val plan: NativeAirPlan,
    private val landingGear: LandingGearModule? = null,
    private val dynamics: AirFlightDynamics = createDynamics(plan),
    val initialFlight: SavedFlight? = null,
) : NativeAssemblyModule {

    // 服务端线程写、物理线程读的挥发控制输入快照（零锁交换）
    @Volatile
    private var requestedForward: Double = 0.0

    @Volatile
    private var requestedStrafeRight: Double = 0.0

    @Volatile
    private var requestedVertical: Double = 0.0

    @Volatile
    private var requestedSprint: Boolean = false

    @Volatile
    private var requestedBrake: Boolean = false

    @Volatile
    private var requestedPitchStick: Double = 0.0

    @Volatile
    private var requestedYawStick: Double = 0.0

    @Volatile
    private var requestedRollStick: Double = 0.0

    @Volatile
    private var requestedPowerNorm: Double = 0.0

    @Volatile
    private var hoverEngaged: Boolean = false

    @Volatile
    private var gearUpCommanded: Boolean = false

    @Volatile
    private var manualFlightLayout: Boolean = false

    @Volatile
    private var followTargetYawDeg: Float = 0f

    @Volatile
    private var followTargetPitchDeg: Float = 0f

    @Volatile
    private var loiterCommand: AircraftLoiterController.Command? = null
    private var loiterController: FixedWingLoiter? = null
    private var passengerHoldY: Double? = null

    @Volatile
    private var driverSeated: Boolean = false

    @Volatile
    private var anyPassenger: Boolean = false

    @Volatile
    private var engineActive: Boolean = false

    @Volatile
    private var mainEngineDamaged: Boolean = false

    @Volatile
    private var subEngineDamaged: Boolean = false

    @Volatile
    private var engineOutput = EngineOutput()

    @Volatile
    private var wreckedOrCritical: Boolean = false

    @Volatile
    private var sampledGroundClearanceM: Double = Double.NaN

    @Volatile
    private var airshipSubmergedM = 0.0

    @Volatile
    private var debugDriveActive: Boolean = false

    @Volatile
    private var debugDriveUntilTick: Long = Long.MIN_VALUE

    // 仅主线程读写的油门累积与按键边沿状态
    private var fpvThrottleUpHeld: Boolean = false
    private var fpvThrottleDownHeld: Boolean = false
    private var fpvThrottleTravel: Double = 1.0
    private var fpvHoverKeyPrev: Boolean = false
    private var fixedWingGearKeyPrev: Boolean = false
    private var aircraftEngine: AircraftEngine? = null
    private var droneEngine: DroneEngine? = null
    @Volatile
    private var droneVerticalResponse = 1.0
    private val airshipEngine = if (plan.airSpec.kind == AirCraftKind.AIRSHIP) AirshipEngine(plan.energyCostRate) else null
    private var pilotRestoreTicks = 0
    private var mouseStickTick: Long = Long.MIN_VALUE
    private var prevImpactPos: Vec3? = null
    private var prevImpactVelMps: Vec3 = Vec3.ZERO

    // 物理线程写、服务端线程读的遥测与碰撞标志
    @Volatile
    var latestRenderState: VehiclePhysicsRenderState = VehiclePhysicsRenderState()
        private set

    @Volatile
    private var latestAirspeedMps: Float = 0f

    @Volatile
    private var latestPowerDisplay: Float = 0f

    @Volatile
    private var latestRotorRpm: Float = 0f

    @Volatile
    private var latestFlapRudderDeg: Float = 0f

    @Volatile
    private var latestAirbrakeDeg: Float = 0f

    @Volatile
    private var latestLiftCmd: Float = 0f

    @Volatile
    private var lastGrounded: Boolean = false

    @Volatile
    private var collidedSinceLastTick: Boolean = false

    // 物理线程独占预分配工作对象（0 GC）
    private val stepContext = AirStepContext()
    private val wrenchOut = AirWrenchOutput()
    private val tmpPosDp = Vec3d()
    private val tmpQuatJme = Quaternion()
    private val tmpQuat = Quaternionf()
    private val tmpInvQuat = Quaternionf()
    private val tmpVel = Vector3f()
    private val tmpAngVel = Vector3f()
    private val tmpGearAngular = Vec3d()
    private val tmpGravity = Vector3f()
    private val tmpInvInertia = Vector3f()
    private val tmpJmeForce = Vector3f()
    private val tmpJmeTorque = Vector3f()

    override val extraBodyCount: Int get() = 0
    override val extraJointCount: Int get() = 0

    fun saveFlight(snapshot: VehicleSnapshot): SavedFlight? {
        val kind = plan.airSpec.kind
        if (kind != AirCraftKind.HELICOPTER && kind != AirCraftKind.FIXED_WING) return null
        val rigid = snapshot.rigid
        val air = snapshot.render.air ?: return null
        return SavedFlight(
            kind, rigid.velocity, rigid.angularVelocity, rigid.grounded,
            driverSeated && !debugDriveActive, engineActive && !debugDriveActive,
            requestedPowerNorm, air.rotorRpm, air.rotorPhaseRad, hoverEngaged, gearUpCommanded, air.gearDeploy,
        )
    }

    /** 在服务端创建会话时恢复控制状态，物理线程挂接前不读取任何按键。 */
    fun restoreFlight(entity: VehicleEntity, saved: SavedFlight) {
        val heli = saved.kind == AirCraftKind.HELICOPTER
        wreckedOrCritical = entity.isWreck || entity.health <= 0f
        mainEngineDamaged = entity.mainEngineDamaged
        subEngineDamaged = entity.subEngineDamaged
        engineOutput = entity.engineOutput()
        engineActive = saved.running && !wreckedOrCritical && (!entity.hasEnergyStorage() || entity.energy > 0) &&
            (!heli || entity.health > entity.getMaxHealth() * 0.1f)
        requestedPowerNorm = if (engineActive) saved.throttle else 0.0
        hoverEngaged = heli && engineActive && saved.hover && !saved.grounded
        gearUpCommanded = plan.airSpec.hasGear && saved.gearUp
        landingGear?.restoreGear(gearUpCommanded, saved.gearDeploy)
        lastGrounded = saved.grounded
        latestRotorRpm = saved.rpm
        latestAirspeedMps = saved.velocity.length().toFloat()
        latestPowerDisplay = requestedPowerNorm.toFloat() * if (heli) HelicopterEngine.MAX_POWER else 1f
        entity.power = latestPowerDisplay
        entity.synchedPropellerRot = saved.rpm
        entity.hoverMode = hoverEngaged
        entity.gearUp = gearUpCommanded
        entity.synchedGearRot = 1f - saved.gearDeploy
        if (heli && engineActive) {
            entity.helicopterEngine = HelicopterEngine(entity.computed().engineInfo).also {
                it.resume(requestedPowerNorm, hoverEngaged && saved.piloted)
            }
        } else if (!heli) {
            entity.engineStart = engineActive
            entity.engineStartOver = engineActive
            if (engineActive) {
                aircraftEngine = AircraftEngine(entity.computed().engineInfo).also { it.resume() }
            }
        }
        // 玩家可能晚于根载具挂载。仅给存档时有驾驶员的飞行器短暂保留操纵权。
        pilotRestoreTicks = if (saved.piloted && engineActive && !saved.grounded) 20 else 0
        driverSeated = entity.getActiveDriver() != null || pilotRestoreTicks > 0
        anyPassenger = driverSeated || entity.passengers.isNotEmpty()
        followTargetYawDeg = entity.yRot
        followTargetPitchDeg = entity.xRot
        latestRenderState = VehiclePhysicsRenderState(grounded = saved.grounded, air = AirRenderState(
            rotorRpm = saved.rpm, rotorPhaseRad = saved.phase, powerDisplay = latestPowerDisplay,
            hoverEngaged = hoverEngaged, gearUpCommanded = gearUpCommanded, gearDeploy = saved.gearDeploy,
        ))
    }

    override fun terrainPadXZ(): Double = if (isDroneKind()) 0.75 else 1.0
    override fun terrainPadY(): Double = if (isDroneKind()) 1.5 else 2.0

    override fun constructOnServerThread(
        tag: String,
        host: PhysicsHost,
        hull: PhysicsRigidBody,
        hullPlan: NativeHullPlan,
        initialRootPosition: Vec3,
        initialRootRotation: Quaternionf,
    ): ModuleParts = ModuleParts(emptyList(), emptyList())

    override fun onAttachedOnPhysicsThread(
        physics: PhysicsLevel,
        hull: PhysicsRigidBody,
        hullPlan: NativeHullPlan,
        stepSecondsProvider: () -> Float,
        wakeAll: () -> Unit,
    ): List<Subscription> {
        dynamics.reset()
        initialFlight?.let { dynamics.restoreRotor(it.rpm, it.phase) }
        val sub = hull.onPrePhysicsTick {
            val dt = stepSecondsProvider().toDouble()
            if (dt.isFinite() && dt > 0.0) {
                stepFlight(hull, dt, wakeAll)
            }
        }
        return listOf(sub)
    }

    override fun onServerTick(entity: VehicleEntity, level: ServerLevel) {
        val kind = plan.airSpec.kind
        if (entity.tickCount % 4 == 0 && !entity.isWreck && !debugDriveActive) {
            applyWaterImpact(entity)
        }
        val driverPresent = entity.getActiveDriver() != null
        if (driverPresent || lastGrounded) pilotRestoreTicks = 0
        val hasDriver = driverPresent || pilotRestoreTicks > 0
        if (pilotRestoreTicks > 0) pilotRestoreTicks--
        val hasAny = entity.passengers.isNotEmpty()
        val isWreck = entity.isWreck || entity.health <= 0f
        val hasEnergy = !entity.hasEnergyStorage() || entity.energy > 0

        if (debugDriveActive && level.gameTime >= debugDriveUntilTick) {
            debugDriveActive = false
            clearPilotControls(resetThrottle = kind != AirCraftKind.FPV_DRONE || lastGrounded)
        }

        // 每 tick 采样机身底面到下方地面/水面的净空高度：飞艇用于定高闭环，无人机用于区分落地停桨与空中撞墙。
        sampledGroundClearanceM = sampleGroundClearance(level, entity)
        // 首帧或停放时悬架短暂离地不能触发空机自动点火。
        val emptyFlight = !hasDriver && !hasAny && !debugDriveActive && !lastGrounded &&
            latestRenderState.air != null && (engineActive || sampledGroundClearanceM > 3.0 ||
                !sampledGroundClearanceM.isFinite() || latestAirspeedMps > 6f)

        driverSeated = hasDriver || debugDriveActive
        anyPassenger = hasAny || debugDriveActive
        wreckedOrCritical = isWreck
        mainEngineDamaged = entity.mainEngineDamaged
        subEngineDamaged = entity.subEngineDamaged
        engineOutput = entity.engineOutput()

        // 鼠标位移包未续发时归零，避免玩家松开鼠标或暂停后残留偏航/俯仰速率。
        if (!debugDriveActive && !manualFlightLayout && mouseStickTick != Long.MIN_VALUE &&
            level.gameTime - mouseStickTick >= 2L
        ) {
            requestedYawStick = 0.0
            requestedPitchStick = 0.0
        }

        val activeControl = debugDriveActive || (hasDriver && !isWreck)
        when (kind) {
            AirCraftKind.AIRSHIP -> {
                airshipSubmergedM = if (entity.isInFluidType) VehicleVecUtils.getSubmergedHeight(entity) else 0.0
                engineActive = checkNotNull(airshipEngine).tick(entity, activeControl, latestPowerDisplay, debugDriveActive)
                if (!activeControl) {
                    clearPilotControls(resetThrottle = true)
                }
            }
            AirCraftKind.DRONE, AirCraftKind.FPV_DRONE -> {
                if (debugDriveActive) {
                    droneEngine?.stop(entity)
                    droneVerticalResponse = 1.0
                    engineActive = !isWreck
                } else {
                    val engine = droneEngine ?: DroneEngine(entity.computed().engineInfo, kind).also { droneEngine = it }
                    val fpv = kind == AirCraftKind.FPV_DRONE
                    if (lastGrounded) hoverEngaged = false
                    if (!activeControl || !hasEnergy) {
                        clearPilotControls(resetThrottle = lastGrounded || !hasEnergy)
                    } else if (fpv) {
                        requestedPowerNorm = engine.fpvThrottle(requestedPowerNorm, lastGrounded,
                            fpvThrottleUpHeld, fpvThrottleDownHeld, fpvThrottleTravel)
                    }
                    droneVerticalResponse = engine.verticalResponse(requestedVertical)
                    // 离座保护仍由物理求解器定高，地面静止时不启动电机。
                    val takeoff = if (fpv) requestedPowerNorm > 0.01 else requestedVertical > 0.05
                    val airborne = !lastGrounded && latestRenderState.air != null
                    val requested = hasEnergy && !isWreck && (airborne || (activeControl && takeoff))
                    val load = if (fpv) latestPowerDisplay / 0.18f else latestRotorRpm
                    engineActive = engine.tick(entity, requested, latestRotorRpm, load)
                }
            }
            AirCraftKind.HELICOPTER -> {
                val heliEngine = entity.helicopterEngine
                    ?: HelicopterEngine(entity.computed().engineInfo).also { entity.helicopterEngine = it }
                if (!debugDriveActive) {
                    val verticalSpeed = VehiclePhysics.currentVelocity(entity)?.y ?: 0.0
                    engineActive = heliEngine.tick(entity, latestRenderState.air, hasDriver, hasAny, verticalSpeed,
                        lastGrounded, emptyFlight, sampledGroundClearanceM)
                    requestedPowerNorm = (entity.power / HelicopterEngine.MAX_POWER).toDouble().coerceIn(0.0, 1.0)
                    hoverEngaged = entity.hoverMode
                    if (!activeControl) {
                        requestedPitchStick = 0.0
                        requestedYawStick = 0.0
                        requestedRollStick = 0.0
                        requestedForward = 0.0
                        requestedStrafeRight = 0.0
                        requestedVertical = 0.0
                    }
                } else {
                    engineActive = !isWreck
                    entity.power = (requestedPowerNorm * HelicopterEngine.MAX_POWER).toFloat()
                    entity.hoverMode = hoverEngaged
                }
            }
            AirCraftKind.FIXED_WING -> {
                val grounded = landingGear?.anyWheelGrounded == true || lastGrounded

                val isTom6 = plan.airSpec.controlScheme == FlightControlScheme.FOLLOW_LOOK
                val driver = entity.getActiveDriver()
                if (isTom6 && driver != null) {
                    followTargetYawDeg = driver.yRot
                    followTargetPitchDeg = driver.xRot
                }

                val empty = !hasDriver && !hasAny && !debugDriveActive
                if (entity.loiterActive && (empty || !hasEnergy || isWreck || entity.health <= entity.getMaxHealth() * 0.1f ||
                        !entity.loiterParams.isFinite)) {
                    entity.loiterActive = false
                }
                val passengerFlight = !hasDriver && hasAny && !entity.loiterActive
                val automatic = !debugDriveActive && !grounded && !isWreck &&
                    (entity.loiterActive || passengerFlight || emptyFlight)
                if (!automatic || !passengerFlight) passengerHoldY = null
                if (automatic) {
                    clearPilotControls(resetThrottle = false)
                    if (passengerFlight && passengerHoldY == null) passengerHoldY = entity.y
                    if (empty && plan.airSpec.hasGear) gearUpCommanded = false
                    val controller = loiterController ?: FixedWingLoiter(plan).also { loiterController = it }
                    val command = controller.update(entity, requestedPowerNorm, latestRotorRpm,
                        landingGear?.gearDeploy ?: 0.0, passengerHoldY,
                        sampledGroundClearanceM.takeIf { it.isFinite() } ?: 100.0)
                    requestedPowerNorm = if (hasEnergy) command.power else 0.0
                    loiterCommand = command
                    engineActive = hasEnergy
                } else {
                    loiterCommand = null
                    if (!debugDriveActive) {
                        if (activeControl && hasEnergy) {
                            requestedPowerNorm = checkNotNull(plan.aircraftThrottle).update(
                                requestedPowerNorm, grounded, fpvThrottleUpHeld, fpvThrottleDownHeld,
                                requestedSprint, requestedBrake, fpvThrottleTravel,
                            )
                            engineActive = if (isTom6) abs(requestedPowerNorm) > 0.005 || !grounded
                            else requestedPowerNorm != 0.0 || (!grounded && entity.engineStart)
                        } else {
                            clearPilotControls(resetThrottle = grounded)
                            requestedPowerNorm = 0.0
                            engineActive = false
                            requestedBrake = empty && grounded && latestAirspeedMps > 0.3f
                        }
                    } else {
                        engineActive = !isWreck && (abs(requestedPowerNorm) > 0.005 || !grounded)
                    }
                }

                if (isTom6 && entity.isInFluidType && !debugDriveActive) {
                    engineActive = false
                    requestedPowerNorm = 0.0
                }
                if (debugDriveActive) {
                    aircraftEngine?.stop(entity)
                } else {
                    val engine = aircraftEngine ?: AircraftEngine(entity.computed().engineInfo).also { aircraftEngine = it }
                    engineActive = engine.tick(entity, engineActive, requestedPowerNorm, latestRotorRpm)
                    if (!engineActive) requestedPowerNorm = 0.0
                }

                if (plan.airSpec.hasGear) {
                    entity.gearUp = gearUpCommanded
                    val dep = landingGear?.gearDeploy ?: if (gearUpCommanded) 0.0 else 1.0
                    entity.synchedGearRot = (1.0 - dep).toFloat().coerceIn(0f, 1f)
                }
                entity.planeBreak = latestAirbrakeDeg
                landingGear?.setGroundControls(
                    gearUp = gearUpCommanded,
                    steerRight = if (manualFlightLayout) requestedYawStick else requestedStrafeRight + requestedYawStick * 0.5,
                    brake = requestedBrake,
                    parked = grounded && !engineActive,
                )
            }
            else -> {
                engineActive = activeControl && (debugDriveActive || hasEnergy)
                if (!activeControl) {
                    clearPilotControls(resetThrottle = true)
                }
            }
        }

        // 回写实体同步字段，驱动 HUD、引擎音效与螺旋桨/方向舵动画。
        if (kind != AirCraftKind.HELICOPTER) {
            val pwr = latestPowerDisplay
            entity.power = if (abs(pwr) < 1.0e-3f) 0f else pwr
        }
        entity.synchedPropellerRot = latestRotorRpm
        if (kind == AirCraftKind.FPV_DRONE) {
            entity.hoverMode = hoverEngaged
        }
        if (kind == AirCraftKind.AIRSHIP) {
            entity.rudderRot = Math.toRadians(latestFlapRudderDeg.toDouble()).toFloat()
            entity.deltaRot = latestFlapRudderDeg * (0.6f / 28f)
            entity.liftSpeed = latestLiftCmd
        }

        // 挂载引爆载荷（FPV 撞击自爆等）：原版 move() 在原生模式下被旁路，此处桥接至 VehicleMounts.onImpact。
        if (isDroneKind()) {
            val hadCollision = collidedSinceLastTick
            collidedSinceLastTick = false
            val curPos = entity.position()
            val curVel = VehiclePhysics.currentVelocity(entity) ?: Vec3.ZERO
            val prevPos = prevImpactPos
            val prevVel = prevImpactVelMps
            if (hadCollision && prevPos != null && !entity.entityData.get(VehicleEntity.MOUNT_STATE).isEmpty) {
                val motionPerTick = prevVel.scale(0.05)
                val horiz = motionPerTick.horizontalDistance()
                val vert = abs(motionPerTick.y)
                entity.horizontalCollision = horiz >= vert * 0.5
                entity.verticalCollision = vert >= horiz * 0.5
                entity.mounts.onImpact(prevPos, motionPerTick)
            }
            prevImpactPos = curPos
            prevImpactVelMps = curVel
        }
    }

    /** 小型飞行器沿用原触水伤害阈值，速度由刚体换算为方块/tick。 */
    private fun applyWaterImpact(entity: VehicleEntity) {
        val drone = isDroneKind()
        if (!drone && plan.airSpec.controlScheme != FlightControlScheme.FOLLOW_LOOK) return
        if (VehiclePhysics.handlesAirImpacts(entity)) return
        val wet = when (plan.airSpec.kind) {
            AirCraftKind.DRONE -> entity.isInWater
            AirCraftKind.FPV_DRONE -> entity.isInFluidType && VehicleVecUtils.getSubmergedHeight(entity) > 0.5 * entity.bbHeight
            else -> entity.isInFluidType
        }
        if (!wet) return
        val delta = VehiclePhysics.worldMotion(entity).length() - 0.4
        if (!drone && delta <= 0.0) return
        val damage = when (plan.airSpec.kind) {
            AirCraftKind.DRONE -> {
                entity.crash = true
                26.0 + 60.0 * delta * delta
            }
            AirCraftKind.FPV_DRONE -> 6.0 + 20.0 * delta * delta
            else -> 20.0 * delta * delta
        }
        val source = if (drone) entity.vehicle else entity
        entity.hurt(ModDamageTypes.causeVehicleStrikeDamage(entity.level().registryAccess(), source,
            entity.getActiveDriver() ?: source), damage.toFloat())
    }

    override fun onPostPhysicsStep(
        hull: PhysicsRigidBody,
        hullPlan: NativeHullPlan,
        frame: Long,
        wakeAll: () -> Unit,
    ) {
        val colliding = hull.isColliding
        if (colliding) collidedSinceLastTick = true
        val clr = sampledGroundClearanceM
        val nearGround = !clr.isFinite() || clr <= GROUND_CLEARANCE_THRESHOLD_M
        val gearGrounded = landingGear?.anyWheelGrounded == true
        lastGrounded = gearGrounded || MovingPlatformCompat.grounded(hull, !hull.isActive || (colliding && nearGround))

        latestAirspeedMps = wrenchOut.airspeedMps
        latestPowerDisplay = wrenchOut.powerDisplay
        latestRotorRpm = wrenchOut.rotorRpm
        latestFlapRudderDeg = wrenchOut.flapRudder
        latestAirbrakeDeg = wrenchOut.airbrakeDeg
        latestLiftCmd = requestedVertical.toFloat()

        val airRender = wrenchOut.writeToRender(
            gearUpCommanded = gearUpCommanded,
            gearDeploy = (landingGear?.gearDeploy ?: 1.0).toFloat(),
            hoverEngaged = hoverEngaged,
            gearCompressions = landingGear?.latestCompressions ?: emptyList(),
        )
        latestRenderState = VehiclePhysicsRenderState(
            physicsFrame = frame,
            grounded = lastGrounded,
            air = airRender,
        )
    }

    override fun onCloseOnServerThread(entity: VehicleEntity?) {
        clearPilotControls(resetThrottle = true)
        debugDriveActive = false
        prevImpactPos = null
        prevImpactVelMps = Vec3.ZERO
        aircraftEngine?.stop(entity)
        droneEngine?.stop(entity)
        if (entity != null) {
            airshipEngine?.stop(entity)
            entity.helicopterEngine?.stop(entity)
            entity.power = 0f
            entity.synchedPropellerRot = 0f
            entity.liftSpeed = 0f
            entity.deltaRot = 0f
            entity.hoverMode = false
        }
    }

    override fun onDetachedOnPhysicsThread() {
        dynamics.reset()
        lastGrounded = false
        collidedSinceLastTick = false
        latestRotorRpm = 0f
    }

    override fun diagnosticStatusSuffix(): String {
        val kindTag = plan.airSpec.kind.name.lowercase()
        val clr = if (sampledGroundClearanceM.isFinite()) "%.2f".format(sampledGroundClearanceM) else "nan"
        val hoverTag = when (plan.airSpec.kind) {
            AirCraftKind.FPV_DRONE, AirCraftKind.HELICOPTER -> ",hov=$hoverEngaged,thr=${"%.2f".format(requestedPowerNorm)}"
            AirCraftKind.FIXED_WING -> ",thr=${"%.2f".format(requestedPowerNorm)},gUp=$gearUpCommanded"
            else -> ""
        }
        return "(air:$kindTag,spd=${"%.2f".format(latestAirspeedMps)},rpm=${"%.2f".format(latestRotorRpm)},pwr=${"%.2f".format(latestPowerDisplay)},clr=$clr$hoverTag)"
    }

    override fun describeAttachLog(): String =
        "air(kind=${plan.airSpec.kind.name.lowercase()},hullMassKg=${"%.1f".format(plan.hullMassKg)}," +
            "maxSpd=${"%.1f".format(plan.airSpec.aero.maxSpeedMps)},floatH=${"%.2f".format(plan.airSpec.airshipFloatHeightM)})"

    /** 统一处理服务端收到的键盘与可选标准飞行轴包，按构型分发至对应 6-DOF 输入通道。 */
    fun setPilotInput(session: VehicleBody, keys: Short, aircraft: AircraftAxes?) {
        if (debugDriveActive) return
        val bits = keys.toInt()
        val left = (bits and 0b00000001) != 0
        val right = (bits and 0b00000010) != 0
        val forward = (bits and 0b00000100) != 0
        val back = (bits and 0b00001000) != 0
        val up = (bits and 0b00010000) != 0
        val down = (bits and 0b00100000) != 0
        val sprint = (bits and 256) != 0

        val forwardAxis = (if (forward) 1.0 else 0.0) - (if (back) 1.0 else 0.0)
        val strafeRightAxis = (if (right) 1.0 else 0.0) - (if (left) 1.0 else 0.0)
        val verticalAxis = (if (up) 1.0 else 0.0) - (if (down) 1.0 else 0.0)

        when (plan.airSpec.kind) {
            AirCraftKind.AIRSHIP -> {
                setAirInput(session, forwardAxis, strafeRightAxis, verticalAxis, sprint, brake = false)
            }
            AirCraftKind.DRONE -> {
                manualFlightLayout = false
                setAirInput(session, forwardAxis, strafeRightAxis, verticalAxis, sprint, brake = false)
            }
            AirCraftKind.FPV_DRONE -> {
                val hoverRising = up && !fpvHoverKeyPrev
                fpvHoverKeyPrev = up
                if (hoverRising && !lastGrounded) {
                    hoverEngaged = !hoverEngaged
                }
                fpvThrottleUpHeld = forward
                fpvThrottleDownHeld = back || down
                fpvThrottleTravel = if (down) 1.0 else (aircraft?.throttleTravel?.toDouble()?.coerceIn(0.1, 1.0) ?: 1.0)

                val rollMag = VehicleMovementMessage.rollMagnitude(keys)
                requestedRollStick = (strafeRightAxis * rollMag).coerceIn(-1.0, 1.0)
                if (aircraft != null) {
                    manualFlightLayout = true
                    requestedPitchStick = AircraftAxes.decode(aircraft.pitch).coerceIn(-1.0, 1.0)
                    requestedYawStick = AircraftAxes.decode(aircraft.yaw).coerceIn(-1.0, 1.0)
                } else {
                    manualFlightLayout = false
                }
                requestedForward = forwardAxis
                requestedStrafeRight = strafeRightAxis
                requestedVertical = verticalAxis
                requestedSprint = sprint
                if (fpvThrottleUpHeld || abs(requestedRollStick) > 1.0e-3 ||
                    abs(requestedPitchStick) > 1.0e-3 || abs(requestedYawStick) > 1.0e-3
                ) {
                    wakeAssembly(session)
                }
            }
            AirCraftKind.HELICOPTER -> {
                val rollMag = VehicleMovementMessage.rollMagnitude(keys)
                requestedRollStick = (strafeRightAxis * rollMag).coerceIn(-1.0, 1.0)
                if (aircraft != null) {
                    manualFlightLayout = true
                    requestedPitchStick = AircraftAxes.decode(aircraft.pitch).coerceIn(-1.0, 1.0)
                    requestedYawStick = AircraftAxes.decode(aircraft.yaw).coerceIn(-1.0, 1.0)
                } else {
                    manualFlightLayout = false
                }
                requestedForward = forwardAxis
                requestedStrafeRight = strafeRightAxis
                requestedVertical = verticalAxis
                requestedSprint = sprint
                if (forward || abs(requestedRollStick) > 1.0e-3 ||
                    abs(requestedPitchStick) > 1.0e-3 || abs(requestedYawStick) > 1.0e-3
                ) {
                    wakeAssembly(session)
                }
            }
            AirCraftKind.FIXED_WING -> {
                if (plan.airSpec.hasGear) {
                    val gearRising = up && !fixedWingGearKeyPrev
                    fixedWingGearKeyPrev = up
                    if (gearRising && !lastGrounded) {
                        gearUpCommanded = !gearUpCommanded
                    }
                }
                fpvThrottleUpHeld = forward
                fpvThrottleDownHeld = back
                fpvThrottleTravel = aircraft?.throttleTravel?.toDouble()?.coerceIn(0.1, 1.0) ?: 1.0
                requestedBrake = down
                requestedSprint = sprint

                val rollMag = VehicleMovementMessage.rollMagnitude(keys)
                requestedRollStick = (strafeRightAxis * rollMag).coerceIn(-1.0, 1.0)
                if (aircraft != null) {
                    manualFlightLayout = true
                    requestedPitchStick = AircraftAxes.decode(aircraft.pitch).coerceIn(-1.0, 1.0)
                    requestedYawStick = AircraftAxes.decode(aircraft.yaw).coerceIn(-1.0, 1.0)
                } else {
                    manualFlightLayout = false
                }
                requestedForward = forwardAxis
                requestedStrafeRight = strafeRightAxis
                requestedVertical = verticalAxis
                if (forward || back || down || sprint || abs(requestedRollStick) > 1.0e-3 ||
                    abs(requestedPitchStick) > 1.0e-3 || abs(requestedYawStick) > 1.0e-3
                ) {
                    wakeAssembly(session)
                }
            }
            else -> {
                setAirInput(session, forwardAxis, strafeRightAxis, verticalAxis, sprint, brake = false)
            }
        }
    }

    /** 接收客户端鼠标速率包：侦察无人机仅取水平偏航，FPV/直升机（非标准飞行轴布局时）同时取偏航与俯仰。 */
    fun setMouseStick(session: VehicleBody, level: ServerLevel, speedX: Double, speedY: Double) {
        if (debugDriveActive) return
        if (!speedX.isFinite() || !speedY.isFinite()) return
        when (plan.airSpec.kind) {
            AirCraftKind.DRONE -> {
                requestedYawStick = (speedX * DRONE_MOUSE_YAW_GAIN).coerceIn(-1.0, 1.0)
                requestedPitchStick = 0.0
                mouseStickTick = level.gameTime
                if (abs(requestedYawStick) > 1.0e-3 && !lastGrounded) {
                    wakeAssembly(session)
                }
            }
            AirCraftKind.FPV_DRONE, AirCraftKind.HELICOPTER, AirCraftKind.FIXED_WING -> {
                if (manualFlightLayout) return
                requestedYawStick = (speedX * FPV_MOUSE_STICK_GAIN).coerceIn(-1.0, 1.0)
                requestedPitchStick = (speedY * FPV_MOUSE_STICK_GAIN).coerceIn(-1.0, 1.0)
                mouseStickTick = level.gameTime
                if ((abs(requestedYawStick) > 1.0e-3 || abs(requestedPitchStick) > 1.0e-3) && !lastGrounded) {
                    wakeAssembly(session)
                }
            }
            else -> Unit
        }
    }

    /** 接收简单方向键盘输入（`strafeRight` 为右正左负，与 [AirshipDynamics]/[DroneDynamics] 约定一致）。 */
    fun setAirInput(
        session: VehicleBody,
        forward: Double,
        strafeRight: Double,
        vertical: Double,
        sprint: Boolean,
        brake: Boolean,
    ) {
        if (debugDriveActive) return
        val f = forward.coerceIn(-1.0, 1.0)
        val s = strafeRight.coerceIn(-1.0, 1.0)
        val v = vertical.coerceIn(-1.0, 1.0)
        val changed = abs(f - requestedForward) > 1.0e-3 ||
            abs(s - requestedStrafeRight) > 1.0e-3 ||
            abs(v - requestedVertical) > 1.0e-3 ||
            sprint != requestedSprint ||
            brake != requestedBrake
        requestedForward = f
        requestedStrafeRight = s
        requestedVertical = v
        requestedSprint = sprint
        requestedBrake = brake
        if (changed && (abs(f) > 1.0e-3 || abs(s) > 1.0e-3 || abs(v) > 1.0e-3)) {
            wakeAssembly(session)
        }
    }

    /** OP 诊断用：兼容统一 `sbwtest physics drive` 指令（飞艇/无人机通用；`steerLeft` 左正右负）。 */
    fun debugDrive(
        session: VehicleBody,
        level: ServerLevel,
        throttle: Double,
        steerLeft: Double,
        vertical: Double,
        sprint: Boolean,
        durationTicks: Int,
    ): Boolean {
        val clampedTicks = durationTicks.coerceIn(1, 20 * 60)
        requestedForward = throttle.coerceIn(-1.0, 1.0)
        requestedStrafeRight = (-steerLeft).coerceIn(-1.0, 1.0)
        requestedVertical = vertical.coerceIn(-1.0, 1.0)
        requestedYawStick = if (plan.airSpec.kind == AirCraftKind.DRONE) (-steerLeft).coerceIn(-1.0, 1.0) else 0.0
        requestedPitchStick = 0.0
        requestedRollStick = 0.0
        if (plan.airSpec.kind == AirCraftKind.FPV_DRONE) {
            requestedPowerNorm = throttle.coerceIn(0.0, 1.0)
        }
        requestedSprint = sprint
        requestedBrake = false
        debugDriveUntilTick = level.gameTime + clampedTicks
        debugDriveActive = true
        driverSeated = true
        anyPassenger = true
        engineActive = true
        wakeAssembly(session)
        return true
    }

    /** OP 诊断用：直接注入 6-DOF 空中三轴杆量、油门、垂向速度与悬停/起落架收起开关。 */
    fun debugAirFlight(
        session: VehicleBody,
        level: ServerLevel,
        throttle: Double,
        pitchStick: Double,
        yawStick: Double,
        rollStick: Double,
        vertical: Double,
        hover: Boolean,
        durationTicks: Int,
    ): Boolean {
        val clampedTicks = durationTicks.coerceIn(1, 20 * 60)
        requestedForward = throttle.coerceIn(-1.0, 1.0)
        requestedPowerNorm = if (plan.airSpec.kind == AirCraftKind.FIXED_WING) {
            throttle.coerceIn(-0.2, 3.0)
        } else {
            throttle.coerceIn(0.0, 1.0)
        }
        requestedPitchStick = pitchStick.coerceIn(-1.0, 1.0)
        requestedYawStick = yawStick.coerceIn(-1.0, 1.0)
        requestedRollStick = rollStick.coerceIn(-1.0, 1.0)
        requestedStrafeRight = rollStick.coerceIn(-1.0, 1.0)
        requestedVertical = vertical.coerceIn(-1.0, 1.0)
        if (plan.airSpec.kind == AirCraftKind.FIXED_WING) {
            gearUpCommanded = plan.airSpec.hasGear && hover
            hoverEngaged = false
            manualFlightLayout = true
        } else {
            hoverEngaged = hover
        }
        requestedSprint = false
        requestedBrake = false
        debugDriveUntilTick = level.gameTime + clampedTicks
        debugDriveActive = true
        driverSeated = true
        anyPassenger = true
        engineActive = true
        wakeAssembly(session)
        return true
    }

    private fun clearPilotControls(resetThrottle: Boolean) {
        requestedForward = 0.0
        requestedStrafeRight = 0.0
        requestedVertical = 0.0
        requestedSprint = false
        requestedBrake = false
        requestedPitchStick = 0.0
        requestedYawStick = 0.0
        requestedRollStick = 0.0
        fpvThrottleUpHeld = false
        fpvThrottleDownHeld = false
        fpvHoverKeyPrev = false
        if (resetThrottle) {
            requestedPowerNorm = 0.0
            hoverEngaged = false
        }
    }

    private fun isDroneKind(): Boolean =
        plan.airSpec.kind == AirCraftKind.DRONE || plan.airSpec.kind == AirCraftKind.FPV_DRONE

    private fun wakeAssembly(session: VehicleBody) {
        session.submitPhysics("wake air assembly") { _, _ ->
            session.wakeAllBodiesOnPhysicsThread()
        }
    }

    private fun stepFlight(hull: PhysicsRigidBody, dt: Double, wakeAll: () -> Unit) {
        val kind = plan.airSpec.kind
        val keepAwake = when (kind) {
            AirCraftKind.AIRSHIP -> !wreckedOrCritical
            AirCraftKind.DRONE -> !wreckedOrCritical && (
                (engineActive && (!lastGrounded || requestedVertical > 0.05)) ||
                    latestRotorRpm > 0.05f
                )
            AirCraftKind.FPV_DRONE -> !wreckedOrCritical && (
                (engineActive && (!lastGrounded || requestedPowerNorm > 0.02)) ||
                    latestRotorRpm > 0.05f
                )
            AirCraftKind.HELICOPTER -> !wreckedOrCritical && (
                engineActive || latestRotorRpm > 0f
                )
            AirCraftKind.FIXED_WING -> !wreckedOrCritical && (
                engineActive || loiterCommand != null || latestAirspeedMps > 0.5f || latestRotorRpm > 0f ||
                    requestedBrake || latestAirbrakeDeg > 0f
                )
            else -> !wreckedOrCritical && (engineActive && (
                !lastGrounded || abs(requestedForward) > 1.0e-3 ||
                    abs(requestedStrafeRight) > 1.0e-3 || abs(requestedVertical) > 1.0e-3 ||
                    requestedPowerNorm > 0.02
                ))
        }
        if (keepAwake && !hull.isActive) {
            wakeAll()
        }
        if (!hull.isActive && !keepAwake) return

        hull.getPhysicsLocationDp(tmpPosDp)
        hull.getPhysicsRotation(tmpQuatJme)
        hull.getLinearVelocity(tmpVel)
        hull.getAngularVelocity(tmpAngVel)
        hull.getGravity(tmpGravity)
        hull.getInverseInertiaLocal(tmpInvInertia)

        tmpQuat.set(tmpQuatJme.x, tmpQuatJme.y, tmpQuatJme.z, tmpQuatJme.w).normalize()
        tmpInvQuat.set(tmpQuat).conjugate()

        val mass = plan.totalMassKg.toDouble()
        val gravity = if (tmpGravity.y.isFinite() && abs(tmpGravity.y) > 0.1f) {
            abs(tmpGravity.y.toDouble())
        } else {
            AirPhysicsPolicy.DEFAULT_GRAVITY_MPS2
        }

        val ext = plan.hullHalfExtents
        val fallbackIx = (mass * (ext.y * ext.y + ext.z * ext.z) / 3.0).coerceAtLeast(0.05)
        val fallbackIy = (mass * (ext.x * ext.x + ext.z * ext.z) / 3.0).coerceAtLeast(0.05)
        val fallbackIz = (mass * (ext.x * ext.x + ext.y * ext.y) / 3.0).coerceAtLeast(0.05)
        val ix = if (tmpInvInertia.x > 1.0e-7f) 1.0 / tmpInvInertia.x.toDouble() else fallbackIx
        val iy = if (tmpInvInertia.y > 1.0e-7f) 1.0 / tmpInvInertia.y.toDouble() else fallbackIy
        val iz = if (tmpInvInertia.z > 1.0e-7f) 1.0 / tmpInvInertia.z.toDouble() else fallbackIz

        val clr = sampledGroundClearanceM
        val nearGround = !clr.isFinite() || clr <= GROUND_CLEARANCE_THRESHOLD_M
        val gearGrounded = landingGear?.anyWheelGrounded == true
        val groundedNow = gearGrounded || MovingPlatformCompat.grounded(hull, hull.isColliding && nearGround)

        stepContext.dtSeconds = dt
        stepContext.massKg = mass
        stepContext.gravity = gravity
        stepContext.inertiaLocal.set(ix.toFloat(), iy.toFloat(), iz.toFloat())
        stepContext.worldPosition.set(tmpPosDp.x.toFloat(), tmpPosDp.y.toFloat(), tmpPosDp.z.toFloat())
        stepContext.worldRotation.set(tmpQuat)
        stepContext.worldVelocity.set(tmpVel.x, tmpVel.y, tmpVel.z)
        stepContext.worldAngularVelocity.set(tmpAngVel.x, tmpAngVel.y, tmpAngVel.z)
        stepContext.localVelocity.set(tmpVel.x, tmpVel.y, tmpVel.z).rotate(tmpInvQuat)
        // Grounded rate control follows the supporting surface. Keep airspeed
        // and world angular velocity intact for aerodynamics and flight telemetry.
        if (groundedNow) {
            val rate = MovingPlatformCompat.relativeAngular(hull, tmpGearAngular)
            stepContext.localAngularVelocity.set(rate.x.toFloat(), rate.y.toFloat(), rate.z.toFloat())
        } else {
            stepContext.localAngularVelocity.set(tmpAngVel.x, tmpAngVel.y, tmpAngVel.z)
        }
        stepContext.localAngularVelocity.rotate(tmpInvQuat)
        stepContext.grounded = groundedNow
        stepContext.weightOnWheelsRatio = landingGear?.weightOnWheelsRatio ?: if (groundedNow) 1.0 else 0.0
        stepContext.gearDeploy = landingGear?.gearDeploy ?: 1.0
        stepContext.radarAltitudeM = if (clr.isFinite()) clr else 100.0
        stepContext.unloadedChunkAhead = false

        val inp: AirControlInput = stepContext.input
        inp.clear()
        inp.engineActive = engineActive
        inp.hasPilot = driverSeated
        inp.hasAnyPassenger = anyPassenger
        inp.airshipGroundClearanceM = clr
        inp.airshipSubmergedM = airshipSubmergedM
        inp.powerNormalized = requestedPowerNorm
        inp.pitchStick = requestedPitchStick
        inp.yawStick = requestedYawStick
        inp.rollStick = requestedRollStick
        inp.moveForwardInput = requestedForward
        inp.moveStrafeInput = requestedStrafeRight
        inp.verticalInput = requestedVertical
        inp.droneVerticalResponse = droneVerticalResponse
        inp.sprintInput = requestedSprint
        inp.sprintMultiplier = if (requestedSprint) plan.sprintMultiplier else 1.0
        inp.brakeInput = requestedBrake
        inp.airbrakeInput = requestedBrake
        inp.hoverEngaged = hoverEngaged
        inp.gearUpCommanded = gearUpCommanded
        inp.manualFlightLayout = manualFlightLayout
        inp.followTargetYawDeg = followTargetYawDeg
        inp.followTargetPitchDeg = followTargetPitchDeg
        inp.mainEngineDamaged = mainEngineDamaged
        inp.subEngineDamaged = subEngineDamaged
        inp.engineOutput = engineOutput
        inp.wreckedOrCritical = wreckedOrCritical
        inp.loiter = loiterCommand
        inp.loiter?.let {
            inp.powerNormalized = if (engineActive) it.power else 0.0
            inp.brakeInput = false
            inp.airbrakeInput = false
        }

        dynamics.step(stepContext, wrenchOut)

        val f = wrenchOut.forceWorld
        val t = wrenchOut.torqueWorld
        // 停机落地且无需主动飞控时不再施加微弱空气阻尼/力矩，避免单步接触闪烁刷新 Bullet 休眠计时器。
        val allowSleepSettle = (isDroneKind() || kind == AirCraftKind.HELICOPTER || kind == AirCraftKind.FIXED_WING) &&
            !keepAwake && (groundedNow || (nearGround && abs(tmpVel.y) < 0.15f))
        if (!allowSleepSettle) {
            if (f.lengthSquared() > 1.0e-6f && f.isFinite) {
                tmpJmeForce.set(f.x, f.y, f.z)
                hull.applyCentralForce(tmpJmeForce)
            }
            if (t.lengthSquared() > 1.0e-6f && t.isFinite) {
                tmpJmeTorque.set(t.x, t.y, t.z)
                hull.applyTorque(tmpJmeTorque)
            }
        }
    }

    /** 在主线程从机身最低点向下扫描实体支撑面或水面，返回净空高度（m）；扫描范围内无地面时返回 NaN。 */
    private fun sampleGroundClearance(level: ServerLevel, entity: VehicleEntity): Double {
        val bx = floor(entity.x).toInt()
        val bz = floor(entity.z).toInt()
        if (!level.hasChunk(bx shr 4, bz shr 4)) return Double.NaN
        // 取实体根脚点与 OBB 底面的较低者作为净空基准，确保最快乐恶魂的悬挂触手浮在 FloatHeight 上方不插地。
        val obbBottomY = entity.y + (plan.hull.massCenter.y + plan.hullBottomOffsetFromComM)
        val bottomY = minOf(entity.y, obbBottomY)
        val scanDepth = if (plan.airSpec.kind == AirCraftKind.AIRSHIP) {
            max(16.0, plan.airSpec.airshipFloatHeightM + 10.0)
        } else {
            32.0
        }
        val startY = minOf(level.maxBuildHeight - 1, floor(bottomY + 0.5).toInt())
        val minY = maxOf(level.minBuildHeight, floor(bottomY - scanDepth).toInt())
        val pos = BlockPos.MutableBlockPos()
        for (by in startY downTo minY) {
            pos.set(bx, by, bz)
            val fluid = level.getFluidState(pos)
            if (!fluid.isEmpty) {
                val topY = by.toDouble() + fluid.getHeight(level, pos).toDouble().coerceIn(0.05, 1.0)
                if (topY <= bottomY + 0.5) {
                    return (bottomY - topY).coerceAtLeast(0.0)
                }
            }
            val state = level.getBlockState(pos)
            if (!state.isAir && !state.`is`(ModTags.Blocks.VEHICLE_PASS_THROUGH)) {
                val shape = state.getCollisionShape(level, pos)
                if (!shape.isEmpty) {
                    val topY = by.toDouble() + shape.max(net.minecraft.core.Direction.Axis.Y)
                    if (topY <= bottomY + 0.5) {
                        return (bottomY - topY).coerceAtLeast(0.0)
                    }
                }
            }
        }
        // 已加载区域内未碰到地形表示仍高于扫描深度，空艇应继续下降至 FloatHeight。
        return if (plan.airSpec.kind == AirCraftKind.AIRSHIP) scanDepth else Double.NaN
    }

    companion object {
        private const val GROUND_CLEARANCE_THRESHOLD_M: Double = 0.22
        private const val DRONE_MOUSE_YAW_GAIN: Double = 1.0
        private const val FPV_MOUSE_STICK_GAIN: Double = 1.0

        private fun createDynamics(plan: NativeAirPlan): AirFlightDynamics = when (plan.airSpec.kind) {
            AirCraftKind.AIRSHIP -> AirshipDynamics(plan.airSpec)
            AirCraftKind.DRONE, AirCraftKind.FPV_DRONE -> DroneDynamics(plan.airSpec)
            AirCraftKind.HELICOPTER -> HelicopterDynamics(plan.airSpec)
            AirCraftKind.FIXED_WING -> FixedWingDynamics(plan.airSpec)
        }
    }
}
