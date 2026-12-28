package com.atsuishio.superbwarfare.physics.air

import org.joml.Vector3f
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 四旋翼无人机与 FPV 穿越机 60 Hz 多体动力学求解器。
 *
 * 同一套零堆分配 6-DOF 旋翼力/力矩模型同时支持两类构型：
 * - [AirCraftKind.DRONE]（普通侦察/挂弹四旋翼）：高度自稳、松手即悬停刹停、`W/S/A/D` 姿态倾转水平机动、`Space/Shift` 升降、`Ctrl` 冲刺；
 * - [AirCraftKind.FPV_DRONE]（穿越机/自杀 FPV）：默认纯 6-DOF 速率特技穿越模式（高推重比矢量总距推力、支持全向翻滚与高速俯冲），按跳跃键切换 `hoverEngaged` 进入自稳微操悬停模式。
 */
internal class DroneDynamics(
    private val spec: AirPhysicsSpec,
) : AirFlightDynamics {

    private var rotorRpm = 0.0
    private var rotorPhaseRad = 0.0
    private var altVelIntegral = 0.0

    // 预分配每步零 GC 工作向量
    private val localForce = Vector3f()
    private val localTorque = Vector3f()
    private val bodyForward = Vector3f()
    private val bodyUp = Vector3f()
    private val bodyLeft = Vector3f()

    override fun reset() {
        rotorRpm = 0.0
        rotorPhaseRad = 0.0
        altVelIntegral = 0.0
    }

    override fun step(ctx: AirStepContext, out: AirWrenchOutput) {
        out.resetWrench()
        val dt = ctx.dtSeconds
        if (dt <= 0.0) return

        if (spec.kind == AirCraftKind.FPV_DRONE) {
            stepFpvDrone(ctx, out, dt)
        } else {
            stepStabilizedDrone(ctx, out, dt)
        }
    }

    /**
     * 自稳四旋翼（`superbwarfare:drone`）：
     * 高度与水平速度自动闭环阻尼，W/S/A/D 产生平滑倾转并带动水平加速，Space/Shift 直接升降。
     */
    private fun stepStabilizedDrone(ctx: AirStepContext, out: AirWrenchOutput, dt: Double) {
        val aero = spec.aero
        val inp = ctx.input
        val weightN = ctx.massKg * ctx.gravity

        val vx = ctx.localVelocity.x.toDouble()
        val vy = ctx.localVelocity.y.toDouble()
        val vz = ctx.localVelocity.z.toDouble()
        val totalSpeed = sqrt(vx * vx + vy * vy + vz * vz)

        // 地面静止且未请求起飞时停桨贴地；离地或按上升键时保持满额响应转速，确保悬停瞬间精准 1g 定高
        val climbing = inp.verticalInput > 0.05
        val poweredFlight = inp.engineActive && !inp.wreckedOrCritical && (!ctx.grounded || climbing)
        val targetRpm = if (poweredFlight) 1.0 else 0.0
        val tau = if (targetRpm >= rotorRpm) 0.09 else 0.32
        rotorRpm = (rotorRpm + (targetRpm - rotorRpm) * (dt / tau).coerceIn(0.0, 1.0)).coerceIn(0.0, 1.05)

        val visualOmega = 68.0 * rotorRpm
        rotorPhaseRad = ((rotorPhaseRad + visualOmega * dt + PI) % (2.0 * PI) + 2.0 * PI) % (2.0 * PI) - PI

        ctx.worldRotation.transformPositiveY(bodyUp)
        ctx.worldRotation.transformPositiveZ(bodyForward)
        ctx.worldRotation.transformPositiveX(bodyLeft)
        val uprightCos = bodyUp.y.toDouble().coerceIn(0.35, 1.0)
        val horizForwardLen = hypot(bodyForward.x.toDouble(), bodyForward.z.toDouble()).coerceAtLeast(1e-3)
        val currentPitchRad = atan2(-bodyForward.y.toDouble(), horizForwardLen)
        val currentRollRad = asin(bodyLeft.y.toDouble().coerceIn(-1.0, 1.0))

        // 水平参考系（以机体当前机头航向投影到水平面为前向）
        val invHfLen = 1.0 / horizForwardLen
        val hfX = bodyForward.x.toDouble() * invHfLen
        val hfZ = bodyForward.z.toDouble() * invHfLen
        val hrX = -hfZ
        val hrZ = hfX
        val vFwd = ctx.worldVelocity.x.toDouble() * hfX + ctx.worldVelocity.z.toDouble() * hfZ
        val vRight = ctx.worldVelocity.x.toDouble() * hrX + ctx.worldVelocity.z.toDouble() * hrZ

        val sprintMul = inp.sprintMultiplier.coerceIn(1.0, 3.0)
        val targetMaxHorizSpeed = (aero.maxSpeedMps * sprintMul).coerceIn(8.0, 36.0)
        val targetMaxVertSpeed = (9.0 * aero.liftSpeedMul * (0.85 + 0.15 * sprintMul)).coerceIn(4.0, 18.0)

        // 1. 垂向推力控制：Space/Shift 指定升降速度，松手自动定高悬停
        val totalLiftN: Double
        if (poweredFlight) {
            val desiredVy = inp.verticalInput.coerceIn(-1.0, 1.0) * targetMaxVertSpeed
            val vyErr = desiredVy - ctx.worldVelocity.y.toDouble()
            if (abs(inp.verticalInput) < 0.05 && !ctx.grounded) {
                altVelIntegral = (altVelIntegral + vyErr * dt).coerceIn(-2.0, 2.0)
            } else {
                altVelIntegral *= exp(-4.0 * dt)
            }
            val vertAccel = (vyErr * 5.2 * inp.droneVerticalResponse + altVelIntegral * 1.4)
                .coerceIn(-ctx.gravity * 0.85, ctx.gravity * 1.45)
            val worldUpForce = (weightN + ctx.massKg * vertAccel).coerceAtLeast(0.0)
            val rawThrust = (worldUpForce / uprightCos) * (rotorRpm * rotorRpm)
            totalLiftN = rawThrust.coerceIn(0.0, aero.rotorMaxThrustN)
        } else {
            altVelIntegral = 0.0
            totalLiftN = 0.0
        }

        // 2. 目标姿态与水平机动推力：W/S 前后倾，A/D 左右倾，同时叠加机身水平速度追踪阻尼
        val maxPitchRad = Math.toRadians(if (aero.clampPitchDeg > 1.0) aero.clampPitchDeg else 30.0)
        val maxRollRad = Math.toRadians(if (aero.clampRollDeg > 1.0) aero.clampRollDeg else 30.0)
        val cmdFwd = if (poweredFlight && !ctx.grounded) inp.moveForwardInput.coerceIn(-1.0, 1.0) else 0.0
        val cmdRight = if (poweredFlight && !ctx.grounded) inp.moveStrafeInput.coerceIn(-1.0, 1.0) else 0.0

        val desiredVFwd = cmdFwd * targetMaxHorizSpeed
        val desiredVRight = cmdRight * targetMaxHorizSpeed
        val fwdErr = desiredVFwd - vFwd
        val rightErr = desiredVRight - vRight

        // 期望前倾 (+pitch) 产生向前加速，期望右倾 (+roll) 产生向右加速；松手时反向倾角自动刹停
        val desiredPitch = if (poweredFlight && !ctx.grounded) {
            (cmdFwd * maxPitchRad * 0.65 + fwdErr * 0.045).coerceIn(-maxPitchRad, maxPitchRad)
        } else 0.0
        val desiredRoll = if (poweredFlight && !ctx.grounded) {
            (cmdRight * maxRollRad * 0.65 + rightErr * 0.045).coerceIn(-maxRollRad, maxRollRad)
        } else 0.0

        // 附加适量水平敏捷校正力（补足四旋翼矢量推力的直接响应，同时保留真实倾转视觉）
        val horizAssistFx = if (poweredFlight && !ctx.grounded) {
            (-rightErr * ctx.massKg * 2.4).coerceIn(-weightN * 1.35, weightN * 1.35)
        } else 0.0
        val horizAssistFz = if (poweredFlight && !ctx.grounded) {
            (fwdErr * ctx.massKg * 2.4).coerceIn(-weightN * 1.35, weightN * 1.35)
        } else 0.0

        val drag = aero.fuselageDragCoeff
        val dragFx = -0.5 * AIR_DENSITY * drag.x * vx * abs(vx) - ctx.massKg * 0.55 * vx
        val dragFy = -0.5 * AIR_DENSITY * drag.y * vy * abs(vy) - ctx.massKg * 0.35 * vy
        val dragFz = -0.5 * AIR_DENSITY * drag.z * vz * abs(vz) - ctx.massKg * 0.55 * vz

        localForce.set(
            (horizAssistFx + dragFx).toFloat(),
            (totalLiftN + dragFy).toFloat(),
            (horizAssistFz + dragFz).toFloat(),
        )

        // 3. 姿态闭环扭矩：自稳俯仰/滚转 + 偏航速率
        val maxPitchRate = Math.toRadians(aero.fbwMaxPitchRateDegPerS)
        val maxRollRate = Math.toRadians(aero.fbwMaxRollRateDegPerS)
        val maxYawRate = Math.toRadians(aero.fbwMaxYawRateDegPerS)

        val targetWx = ((desiredPitch - currentPitchRad) * 6.5).coerceIn(-maxPitchRate, maxPitchRate)
        val targetWz = ((desiredRoll - currentRollRad) * 6.5).coerceIn(-maxRollRate, maxRollRate)
        val targetWy = if (poweredFlight) {
            (-inp.yawStick * maxYawRate * max(0.35, rotorRpm))
        } else 0.0

        applyRateTorque(ctx, targetWx, targetWy, targetWz, authority = if (ctx.grounded) 0.35 else 1.0, kp = 9.5, kd = 1.1)

        ctx.worldRotation.transform(localForce, out.forceWorld)
        ctx.worldRotation.transform(localTorque, out.torqueWorld)

        out.rotorPhaseRad = rotorPhaseRad.toFloat()
        out.rotorRpm = rotorRpm.toFloat()
        out.powerDisplay = (rotorRpm * 0.2).toFloat()
        out.airspeedMps = totalSpeed.toFloat()
        out.aoaDeg = 0f
        out.stalling = false
    }

    /**
     * FPV 穿越机（`superbwarfare:fpv_drone`）：
     * - 特技穿越模式（`!hoverEngaged`）：高推重比 6-DOF 矢量推力 + 全自由角速率电传飞控，支持高速俯冲撞击与特技翻滚；
     * - 微操悬停模式（`hoverEngaged`）：自动回平姿态、柔化灵敏度并锁定垂向悬停，便于精细穿越门洞或挂弹对准。
     */
    private fun stepFpvDrone(ctx: AirStepContext, out: AirWrenchOutput, dt: Double) {
        val aero = spec.aero
        val inp = ctx.input
        val weightN = ctx.massKg * ctx.gravity

        val vx = ctx.localVelocity.x.toDouble()
        val vy = ctx.localVelocity.y.toDouble()
        val vz = ctx.localVelocity.z.toDouble()
        val totalSpeed = sqrt(vx * vx + vy * vy + vz * vz)

        val throttleNorm = inp.powerNormalized.coerceIn(0.0, 1.0)
        val powered = inp.engineActive && !inp.wreckedOrCritical

        ctx.worldRotation.transformPositiveY(bodyUp)
        ctx.worldRotation.transformPositiveZ(bodyForward)
        ctx.worldRotation.transformPositiveX(bodyLeft)
        val uprightCos = bodyUp.y.toDouble().coerceIn(0.25, 1.0)
        val horizForwardLen = hypot(bodyForward.x.toDouble(), bodyForward.z.toDouble()).coerceAtLeast(1e-3)
        val currentPitchRad = atan2(-bodyForward.y.toDouble(), horizForwardLen)
        val currentRollRad = asin(bodyLeft.y.toDouble().coerceIn(-1.0, 1.0))

        // 1. 矢量总距推力：沿机体 +Y 轴输出超高推重比（满油门最高 ~3.4G，悬停基准 0.36 -> 1.0G）
        val effectiveThrottle: Double = when {
            !powered -> {
                altVelIntegral = 0.0
                0.0
            }
            !inp.hasPilot && !ctx.grounded -> {
                // 离座悬停保护：有电时在空中自动悬停防坠毁
                val vyErr = -ctx.worldVelocity.y.toDouble()
                altVelIntegral = (altVelIntegral + vyErr * dt).coerceIn(-1.5, 1.5)
                val baseHover = (0.36 / uprightCos).coerceIn(0.30, 0.85)
                (baseHover + vyErr * 0.085 + altVelIntegral * 0.035).coerceIn(0.08, 0.95)
            }
            inp.hoverEngaged && !ctx.grounded -> {
                val vyErr = -ctx.worldVelocity.y.toDouble()
                altVelIntegral = (altVelIntegral + vyErr * dt).coerceIn(-1.5, 1.5)
                val baseHover = (0.36 / uprightCos).coerceIn(0.30, 0.85)
                // 微操模式下玩家仍可用油门微调高度，油门位于悬停点附近自动锁定垂向速度
                val pilotBias = (throttleNorm - 0.36) * 0.65
                (baseHover + pilotBias + vyErr * 0.085 + altVelIntegral * 0.035).coerceIn(0.08, 0.95)
            }
            else -> {
                altVelIntegral *= exp(-4.0 * dt)
                throttleNorm
            }
        }

        // 电机起转包络（rotorRpm 表示上电起转程度 [0, 1]，避免把已含油门曲线的推重比再二次平方削弱）
        val targetSpool = if (powered) 1.0 else 0.0
        val tau = if (targetSpool >= rotorRpm) 0.08 else 0.25
        rotorRpm = (rotorRpm + (targetSpool - rotorRpm) * (dt / tau).coerceIn(0.0, 1.0)).coerceIn(0.0, 1.05)

        val visualRpm = (rotorRpm * (0.35 + 0.65 * effectiveThrottle)).coerceIn(0.0, 1.05)
        val visualOmega = 84.0 * visualRpm
        rotorPhaseRad = ((rotorPhaseRad + visualOmega * dt + PI) % (2.0 * PI) + 2.0 * PI) % (2.0 * PI) - PI

        // 将油门 [0, 1] 映射到推重比：0->0.05G（接地怠速），0.36->1.0G，1.0->3.4G
        val twRatio = if (effectiveThrottle <= 0.36) {
            0.05 + (1.0 - 0.05) * (effectiveThrottle / 0.36)
        } else {
            1.0 + (3.4 - 1.0) * ((effectiveThrottle - 0.36) / 0.64)
        }
        val thrustN = if (powered) {
            (weightN * twRatio * (rotorRpm * rotorRpm)).coerceIn(0.0, aero.rotorMaxThrustN)
        } else 0.0

        // 气动阻力：FPV 穿越模式阻力极小便于冲刺，微操悬停或离座模式增大线性制动阻尼
        val drag = aero.fuselageDragCoeff
        val linearBrake = when {
            !inp.hasPilot && powered -> 1.4
            inp.hoverEngaged && powered -> 1.25
            else -> 0.16
        }
        val dragFx = -0.5 * AIR_DENSITY * drag.x * vx * abs(vx) - ctx.massKg * linearBrake * vx
        val dragFy = -0.5 * AIR_DENSITY * drag.y * vy * abs(vy) - ctx.massKg * (linearBrake * 0.55) * vy
        val dragFz = -0.5 * AIR_DENSITY * drag.z * vz * abs(vz) - ctx.massKg * linearBrake * vz

        localForce.set(
            dragFx.toFloat(),
            (thrustN + dragFy).toFloat(),
            dragFz.toFloat(),
        )

        // 2. 三轴电传飞控：特技直驱 vs 微操自稳
        val maxPitchRate = Math.toRadians(aero.fbwMaxPitchRateDegPerS)
        val maxYawRate = Math.toRadians(aero.fbwMaxYawRateDegPerS)
        val maxRollRate = Math.toRadians(aero.fbwMaxRollRateDegPerS)

        val (targetWx, targetWy, targetWz) = when {
            inp.wreckedOrCritical -> Triple(0.6, 2.2, 1.4)
            !inp.hasPilot -> {
                if (ctx.grounded) Triple(0.0, 0.0, 0.0)
                else Triple((-currentPitchRad * 3.5).coerceIn(-1.5, 1.5), 0.0, (-currentRollRad * 3.5).coerceIn(-1.5, 1.5))
            }
            ctx.grounded -> {
                val yCmd = -inp.yawStick * 0.25 * maxYawRate * rotorRpm
                Triple(-currentPitchRad * 2.0, yCmd, -currentRollRad * 2.0)
            }
            inp.hoverEngaged -> {
                // 微操模式：弱化杆量 + 自稳回平
                val invHfLen = 1.0 / horizForwardLen
                val hfX = bodyForward.x.toDouble() * invHfLen
                val hfZ = bodyForward.z.toDouble() * invHfLen
                val hrX = -hfZ
                val hrZ = hfX
                val vFwd = ctx.worldVelocity.x.toDouble() * hfX + ctx.worldVelocity.z.toDouble() * hfZ
                val vRight = ctx.worldVelocity.x.toDouble() * hrX + ctx.worldVelocity.z.toDouble() * hrZ
                val maxTilt = Math.toRadians(22.0)
                val desiredPitch = (inp.pitchStick * Math.toRadians(16.0) - vFwd * 0.08).coerceIn(-maxTilt, maxTilt)
                val desiredRoll = (inp.rollStick * Math.toRadians(16.0) - vRight * 0.08).coerceIn(-maxTilt, maxTilt)
                val wx = ((desiredPitch - currentPitchRad) * 5.0).coerceIn(-0.45 * maxPitchRate, 0.45 * maxPitchRate)
                val wz = ((desiredRoll - currentRollRad) * 5.0).coerceIn(-0.45 * maxRollRate, 0.45 * maxRollRate)
                val wy = -inp.yawStick * 0.50 * maxYawRate
                Triple(wx, wy, wz)
            }
            else -> {
                // 纯 6-DOF FPV 穿越 Acro 模式：无自动回中束缚，松杆即保持当前倾角/倒飞姿态！
                val authority = (0.35 + 0.65 * rotorRpm).coerceIn(0.35, 1.0)
                Triple(
                    inp.pitchStick * maxPitchRate * authority,
                    -inp.yawStick * maxYawRate * authority,
                    inp.rollStick * maxRollRate * authority,
                )
            }
        }

        val authority = if (ctx.grounded) 0.35 else (0.30 + 0.70 * rotorRpm).coerceIn(0.30, 1.0)
        applyRateTorque(ctx, targetWx, targetWy, targetWz, authority = authority, kp = 11.0, kd = 1.0)

        ctx.worldRotation.transform(localForce, out.forceWorld)
        ctx.worldRotation.transform(localTorque, out.torqueWorld)

        out.rotorPhaseRad = rotorPhaseRad.toFloat()
        out.rotorRpm = visualRpm.toFloat()
        out.powerDisplay = (effectiveThrottle * 0.18).toFloat()
        out.airspeedMps = totalSpeed.toFloat()
        out.aoaDeg = if (totalSpeed > 1.0) Math.toDegrees(atan2(-vy, max(0.3, vz))).toFloat() else 0f
        out.stalling = false
    }

    private fun applyRateTorque(
        ctx: AirStepContext,
        targetWx: Double,
        targetWy: Double,
        targetWz: Double,
        authority: Double,
        kp: Double,
        kd: Double,
    ) {
        val wx = ctx.localAngularVelocity.x.toDouble()
        val wy = ctx.localAngularVelocity.y.toDouble()
        val wz = ctx.localAngularVelocity.z.toDouble()

        val ix = ctx.inertiaLocal.x.toDouble()
        val iy = ctx.inertiaLocal.y.toDouble()
        val iz = ctx.inertiaLocal.z.toDouble()

        localTorque.set(
            (ix * (kp * authority * (targetWx - wx) - kd * wx)).toFloat(),
            (iy * (kp * 0.85 * authority * (targetWy - wy) - kd * 0.9 * wy)).toFloat(),
            (iz * (kp * authority * (targetWz - wz) - kd * wz)).toFloat(),
        )
    }

    companion object {
        private const val AIR_DENSITY = 1.225
    }
}
