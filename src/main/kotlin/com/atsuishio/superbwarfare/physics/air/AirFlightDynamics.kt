package com.atsuishio.superbwarfare.physics.air

import com.atsuishio.superbwarfare.physics.AirRenderState
import org.joml.Quaternionf
import org.joml.Vector3f
import kotlin.math.abs

/**
 * 飞控每步输入命令快照（纯值对象复用实例，不引用实体或 Minecraft 对象）。
 */
internal data class AirControlInput(
    var engineActive: Boolean = false,
    var hasPilot: Boolean = false,
    var hasAnyPassenger: Boolean = false,
    var airshipGroundClearanceM: Double = Double.NaN,
    var powerNormalized: Double = 0.0,
    var throttleDeltaCommand: Double = 0.0,
    var collectiveInput: Double = 0.0,
    var pitchStick: Double = 0.0,
    var yawStick: Double = 0.0,
    var rollStick: Double = 0.0,
    var moveForwardInput: Double = 0.0,
    var moveStrafeInput: Double = 0.0,
    var verticalInput: Double = 0.0,
    var sprintMultiplier: Double = 1.0,
    var brakeInput: Boolean = false,
    var airbrakeInput: Boolean = false,
    var sprintInput: Boolean = false,
    var hoverEngaged: Boolean = false,
    var gearUpCommanded: Boolean = false,
    var manualFlightLayout: Boolean = false,
    var followTargetYawDeg: Float = 0f,
    var followTargetPitchDeg: Float = 0f,
    var mainEngineDamaged: Boolean = false,
    var subEngineDamaged: Boolean = false,
    var wreckedOrCritical: Boolean = false,
    var loiterActive: Boolean = false,
    var loiterRollTargetDeg: Double = 0.0,
    var loiterPitchTargetDeg: Double = 0.0,
    var loiterYawRateRadPerS: Double = 0.0,
    var loiterSpeedRatio: Double = 1.0,
) {
    fun wheelSteering(): Double = if (manualFlightLayout || abs(rollStick) <= 0.001) yawStick else rollStick

    fun setFrom(src: AirControlInput) {
        engineActive = src.engineActive
        hasPilot = src.hasPilot
        hasAnyPassenger = src.hasAnyPassenger
        airshipGroundClearanceM = src.airshipGroundClearanceM
        powerNormalized = src.powerNormalized
        throttleDeltaCommand = src.throttleDeltaCommand
        collectiveInput = src.collectiveInput
        pitchStick = src.pitchStick
        yawStick = src.yawStick
        rollStick = src.rollStick
        moveForwardInput = src.moveForwardInput
        moveStrafeInput = src.moveStrafeInput
        verticalInput = src.verticalInput
        sprintMultiplier = src.sprintMultiplier
        brakeInput = src.brakeInput
        airbrakeInput = src.airbrakeInput
        sprintInput = src.sprintInput
        hoverEngaged = src.hoverEngaged
        gearUpCommanded = src.gearUpCommanded
        manualFlightLayout = src.manualFlightLayout
        followTargetYawDeg = src.followTargetYawDeg
        followTargetPitchDeg = src.followTargetPitchDeg
        mainEngineDamaged = src.mainEngineDamaged
        subEngineDamaged = src.subEngineDamaged
        wreckedOrCritical = src.wreckedOrCritical
        loiterActive = src.loiterActive
        loiterRollTargetDeg = src.loiterRollTargetDeg
        loiterPitchTargetDeg = src.loiterPitchTargetDeg
        loiterYawRateRadPerS = src.loiterYawRateRadPerS
        loiterSpeedRatio = src.loiterSpeedRatio
    }

    fun clear() {
        engineActive = false
        hasPilot = false
        hasAnyPassenger = false
        airshipGroundClearanceM = Double.NaN
        powerNormalized = 0.0
        throttleDeltaCommand = 0.0
        collectiveInput = 0.0
        pitchStick = 0.0
        yawStick = 0.0
        rollStick = 0.0
        moveForwardInput = 0.0
        moveStrafeInput = 0.0
        verticalInput = 0.0
        sprintMultiplier = 1.0
        brakeInput = false
        airbrakeInput = false
        sprintInput = false
        hoverEngaged = false
        gearUpCommanded = false
        manualFlightLayout = false
        followTargetYawDeg = 0f
        followTargetPitchDeg = 0f
        mainEngineDamaged = false
        subEngineDamaged = false
        wreckedOrCritical = false
        loiterActive = false
        loiterRollTargetDeg = 0.0
        loiterPitchTargetDeg = 0.0
        loiterYawRateRadPerS = 0.0
        loiterSpeedRatio = 1.0
    }
}

/**
 * 传入气动与旋翼求解器的预分配步进上下文（物理线程 60 Hz 复用，0 堆分配）。
 */
internal class AirStepContext {
    var dtSeconds: Double = 1.0 / 60.0
    var massKg: Double = 1000.0
    var gravity: Double = 9.81
    val inertiaLocal = Vector3f(1000f, 1000f, 1000f)

    val worldPosition = Vector3f()
    val worldRotation = Quaternionf()
    val worldVelocity = Vector3f()
    val worldAngularVelocity = Vector3f()

    /** 局部体轴系速度/角速度（+X左、+Y上、+Z前）。 */
    val localVelocity = Vector3f()
    val localAngularVelocity = Vector3f()

    var grounded: Boolean = false
    var weightOnWheelsRatio: Double = 0.0
    var gearDeploy: Double = 1.0
    var radarAltitudeM: Double = 100.0
    var unloadedChunkAhead: Boolean = false

    val input = AirControlInput()
}

/**
 * 气动求解器输出的 60 Hz 步合力、合力矩与渲染航电遥测状态（预分配实例复用）。
 */
internal class AirWrenchOutput {
    val forceWorld = Vector3f()
    val torqueWorld = Vector3f()

    var rotorPhaseRad: Float = 0f
    var rotorRpm: Float = 0f
    var powerDisplay: Float = 0f
    var flapAileronL: Float = 0f
    var flapAileronR: Float = 0f
    var flapElevatorL: Float = 0f
    var flapElevatorR: Float = 0f
    var flapRudder: Float = 0f
    var airbrakeDeg: Float = 0f
    var airspeedMps: Float = 0f
    var aoaDeg: Float = 0f
    var stalling: Boolean = false

    fun resetWrench() {
        forceWorld.set(0f, 0f, 0f)
        torqueWorld.set(0f, 0f, 0f)
    }

    fun writeToRender(
        gearUpCommanded: Boolean,
        gearDeploy: Float,
        hoverEngaged: Boolean,
        gearCompressions: List<Float>,
    ): AirRenderState = AirRenderState(
        rotorPhaseRad = rotorPhaseRad,
        rotorRpm = rotorRpm,
        powerDisplay = powerDisplay,
        gearUpCommanded = gearUpCommanded,
        gearDeploy = gearDeploy,
        hoverEngaged = hoverEngaged,
        flapAileronL = flapAileronL,
        flapAileronR = flapAileronR,
        flapElevatorL = flapElevatorL,
        flapElevatorR = flapElevatorR,
        flapRudder = flapRudder,
        airbrakeDeg = airbrakeDeg,
        airspeedMps = airspeedMps,
        aoaDeg = aoaDeg,
        stalling = stalling,
        gearCompressions = gearCompressions,
    )
}

/**
 * 空中载具动力学策略接口（由 [HelicopterDynamics] 与 [FixedWingDynamics] 各自实现）。
 */
internal interface AirFlightDynamics {
    fun reset()
    fun step(ctx: AirStepContext, out: AirWrenchOutput)
}

/**
 * 仅提供被动空气阻尼与速度/迎角遥测的基础空转模型，用于装配阶段的纯地面/落地验证。
 */
internal class PassiveAirFlightDynamics(
    private val spec: AirPhysicsSpec,
) : AirFlightDynamics {
    private val localForce = Vector3f()
    private val localTorque = Vector3f()

    override fun reset() {}

    override fun step(ctx: AirStepContext, out: AirWrenchOutput) {
        out.resetWrench()
        val vx = ctx.localVelocity.x.toDouble()
        val vy = ctx.localVelocity.y.toDouble()
        val vz = ctx.localVelocity.z.toDouble()
        val speed = Math.sqrt(vx * vx + vy * vy + vz * vz)
        val drag = spec.aero.fuselageDragCoeff
        localForce.set(
            (-0.5 * 1.225 * drag.x * vx * Math.abs(vx)).toFloat(),
            (-0.5 * 1.225 * drag.y * vy * Math.abs(vy)).toFloat(),
            (-0.5 * 1.225 * drag.z * vz * Math.abs(vz)).toFloat(),
        )
        localTorque.set(
            (-ctx.localAngularVelocity.x * ctx.inertiaLocal.x * 0.8f),
            (-ctx.localAngularVelocity.y * ctx.inertiaLocal.y * 0.8f),
            (-ctx.localAngularVelocity.z * ctx.inertiaLocal.z * 0.8f),
        )
        ctx.worldRotation.transform(localForce, out.forceWorld)
        ctx.worldRotation.transform(localTorque, out.torqueWorld)
        out.airspeedMps = speed.toFloat()
        out.aoaDeg = if (speed > 1.0) Math.toDegrees(Math.atan2(-vy, Math.max(0.2, vz))).toFloat() else 0f
    }
}
