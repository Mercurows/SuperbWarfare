package com.atsuishio.superbwarfare.physics.air

import org.joml.Vector3f
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 直升机 6-DOF 真实旋翼与空气动力学模型（服务 AH-6、Mi-28 等所有注册旋翼机型）。
 *
 * 模型组成：
 * 1. 发动机驱动主旋翼，熄火后按惯性减速至停转；
 * 2. 总距推力映射 + 地效（IGE）气垫增升 + 前飞过渡升力（ETL）+ 温和可改出涡环区（VRS）；
 * 3. 三轴二次/线性机身气动阻力、高速风标偏航安定性与尾桨反扭矩（`subEngineDamaged` 引发真实自旋）；
 * 4. 基于 [AirStepContext.inertiaLocal] 归一化的 SAS 电传增稳角速度环与悬停双闭环。
 */
internal class HelicopterDynamics(
    private val spec: AirPhysicsSpec,
) : AirFlightDynamics {

    private var rotorRpm = 0.0
    private var rotorPhaseRad = 0.0

    // 旋翼操纵响应时间常数（秒）。横滚较跟手，尾桨转向稍重。
    private val pitchResponse = RotorRateResponse(0.090 * spec.aero.rotorResponseScale)
    private val yawResponse = RotorRateResponse(0.110 * spec.aero.rotorResponseScale)
    private val rollResponse = RotorRateResponse(0.080 * spec.aero.rotorResponseScale)

    // 预分配每步零 GC 工作向量
    private val localForce = Vector3f()
    private val localTorque = Vector3f()
    private val bodyForward = Vector3f()
    private val bodyLeft = Vector3f()
    private val bodyUp = Vector3f()

    override fun restoreRotor(rpm: Float, phase: Float) {
        rotorRpm = rpm.toDouble()
        rotorPhaseRad = phase.toDouble()
    }

    override fun reset() {
        rotorRpm = 0.0
        rotorPhaseRad = 0.0
        resetManualRates()
    }

    private fun resetManualRates() {
        pitchResponse.reset()
        yawResponse.reset()
        rollResponse.reset()
    }

    override fun step(ctx: AirStepContext, out: AirWrenchOutput) {
        out.resetWrench()
        val dt = ctx.dtSeconds
        if (dt <= 0.0) return

        val aero = spec.aero
        val inp = ctx.input
        val weightN = ctx.massKg * ctx.gravity

        val vx = ctx.localVelocity.x.toDouble()
        val vy = ctx.localVelocity.y.toDouble()
        val vz = ctx.localVelocity.z.toDouble()
        val horizSpeed = hypot(ctx.worldVelocity.x.toDouble(), ctx.worldVelocity.z.toDouble())
        val totalSpeed = sqrt(vx * vx + vy * vy + vz * vz)

        // 1. 仅发动机驱动旋翼，拖行、下落和前飞气流都不能带转。
        val collectiveRaw = inp.powerNormalized.coerceIn(0.0, 1.0)
        val powered = inp.engineActive && !inp.wreckedOrCritical
        val engineTargetRpm = when {
            !powered -> 0.0
            inp.mainEngineDamaged -> 0.70 + 0.12 * collectiveRaw + (0.20 - 0.02 * collectiveRaw) * inp.engineOutput.lift
            else -> (0.90 + 0.10 * collectiveRaw).coerceIn(0.90, 1.0)
        }
        rotorRpm = if (powered) {
            val tau = if (engineTargetRpm >= rotorRpm) aero.rotorSpinUpTauSec else aero.rotorSpinUpTauSec * 3.2
            rotorRpm + (engineTargetRpm - rotorRpm) * (dt / max(tau, 0.08)).coerceIn(0.0, 1.0)
        } else {
            // 定减速确保有限时间内归零，接地后加快刹停。
            val stopSeconds = if (ctx.grounded) 3.0 else 6.0
            (rotorRpm - dt / stopSeconds).coerceAtLeast(0.0)
        }

        val visualOmega = MAX_ROTOR_RAD_PER_S * rotorRpm
        rotorPhaseRad = ((rotorPhaseRad + visualOmega * dt + PI) % (2.0 * PI) + 2.0 * PI) % (2.0 * PI) - PI

        // 2. 手动升降和松杆配平均由服务器统一更新，悬停只接管水平姿态。
        val effectiveCollective = if (powered) collectiveRaw else 0.0
        val emptyFlight = !inp.hasPilot && !inp.hasAnyPassenger && !ctx.grounded
        val hover = powered && !ctx.grounded && (inp.hoverEngaged || emptyFlight)

        // 将总距 [0, 1] 映射到推重倍数：0.0->0.06g（地面怠速贴实），0.5->1.0g（悬停平衡），1.0->1.95g
        val baseTwRatio = if (effectiveCollective <= 0.5) {
            0.06 + (1.0 - 0.06) * (effectiveCollective / 0.5)
        } else {
            1.0 + (1.95 - 1.0) * ((effectiveCollective - 0.5) / 0.5)
        }
        val damagedThrustScale = when {
            inp.wreckedOrCritical -> 0.25 * inp.engineOutput.lift
            else -> inp.engineOutput.lift
        }

        // 地效 IGE：距地低于一倍旋翼直径时，地面气垫至多放大 ~28% 升力
        val agl = ctx.radarAltitudeM.coerceAtLeast(0.0)
        val rotorDiam = (aero.rotorRadiusM * 2.0).coerceAtLeast(2.0)
        val igeFactor = 1.0 + 0.28 * exp(-1.8 * agl / rotorDiam)

        // 前飞过渡升力 ETL：前飞速度抬升桨盘净迎风流量，额外最高提升 ~22% 升力
        val etlFactor = 1.0 + 0.22 * (horizSpeed * horizSpeed) / (horizSpeed * horizSpeed + 11.0 * 11.0)

        // 温和可控涡环状态 VRS：低前飞且大垂向快速下沉时适度衰减部分推力，推杆加速前飞即自动脱离
        val sinkRate = (-ctx.worldVelocity.y.toDouble()).coerceAtLeast(0.0)
        val lowSpeedGate = (1.0 - (horizSpeed / 8.5)).coerceIn(0.0, 1.0)
        val highSinkGate = ((sinkRate - 6.5) / 8.0).coerceIn(0.0, 1.0)
        val vrsSeverity = lowSpeedGate * highSinkGate
        val vrsFactor = 1.0 - 0.22 * vrsSeverity

        // 自转下降阻塞阻力/伞效应：高速下沉穿过旋翼面即使发动机停机也有明显空气减速阻尼与自转推力（等效降落伞阻塞盘面效应）
        val autorotationLiftN = if (!ctx.grounded && rotorRpm > 0.20) {
            val upflow = (-vy).coerceAtLeast(0.0)
            0.5 * AIR_DENSITY * (PI * aero.rotorRadiusM * aero.rotorRadiusM) * 0.48 * upflow * upflow * rotorRpm
        } else 0.0

        val activeRotorThrustN = weightN * baseTwRatio * (rotorRpm * rotorRpm) * igeFactor * etlFactor * vrsFactor * damagedThrustScale
        val totalRotorLiftN = min(aero.rotorMaxThrustN * 1.35, activeRotorThrustN + autorotationLiftN)

        // 若前方撞近未加载的 MC Chunk，限制向下坠落加速度以防止直接跌入未加载虚空
        val safeUpwardFloorN = if (ctx.unloadedChunkAhead && ctx.worldVelocity.y < -3.0f) {
            weightN * 1.15 - ctx.worldVelocity.y.toDouble() * ctx.massKg * 2.0
        } else 0.0

        // 周期变距伴随微小水平倾斜前拉分量，同时保证地面姿态自然
        val pitchThrustTilt = (inp.pitchStick * 0.045 * aero.speedRate).coerceIn(-0.14, 0.14)
        val rollThrustTilt = (inp.rollStick * 0.045 * aero.speedRate).coerceIn(-0.14, 0.14)

        val rotorFx = -totalRotorLiftN * rollThrustTilt
        val rotorFy = max(totalRotorLiftN, safeUpwardFloorN)
        val rotorFz = totalRotorLiftN * pitchThrustTilt

        // 3. 机身各向异性空气阻力（标定最大前飞极速，并加微弱线性阻尼避免超低速漂浮）
        val drag = aero.fuselageDragCoeff
        val dragFx = -0.5 * AIR_DENSITY * (drag.x * 1.35) * vx * abs(vx) - ctx.massKg * 0.22 * vx
        val dragFy = -0.5 * AIR_DENSITY * (drag.y * 1.15) * vy * abs(vy) - ctx.massKg * 0.08 * vy
        val dragFz = -0.5 * AIR_DENSITY * drag.z * vz * abs(vz) - ctx.massKg * FORWARD_DAMPING_PER_S * vz

        localForce.set(
            (rotorFx + dragFx).toFloat(),
            (rotorFy + dragFy).toFloat(),
            (rotorFz + dragFz).toFloat(),
        )

        // 4. 姿态增稳 SAS / 自动悬停 / 尾桨受损与濒毁失效动力学
        ctx.worldRotation.transformPositiveZ(bodyForward)
        ctx.worldRotation.transformPositiveX(bodyLeft)
        val horizForwardLen = hypot(bodyForward.x.toDouble(), bodyForward.z.toDouble()).coerceAtLeast(1e-3)
        val currentPitchRad = atan2(-bodyForward.y.toDouble(), horizForwardLen)
        val currentRollRad = asin(bodyLeft.y.toDouble().coerceIn(-1.0, 1.0))

        val maxPitchRad = Math.toRadians(aero.fbwMaxPitchRateDegPerS)
        val maxYawRad = Math.toRadians(aero.fbwMaxYawRateDegPerS)
        val maxRollRad = Math.toRadians(aero.fbwMaxRollRateDegPerS)

        // 自动控制、接地和故障处理不沿用飞行员上一次的操纵指令。
        if (inp.wreckedOrCritical || !inp.hasPilot || ctx.grounded || inp.hoverEngaged) resetManualRates()
        val (targetWx, targetWy, targetWz) = when {
            inp.wreckedOrCritical -> {
                // 濒毁自旋坠落：强烈偏航翻滚螺旋
                val spinDir = 1.0
                val pErr = (Math.toRadians(-18.0) - currentPitchRad) * 1.4
                val rErr = (Math.toRadians(35.0) - currentRollRad) * 1.6
                Triple(pErr, -spinDir * 2.1 * max(0.35, rotorRpm), rErr)
            }
            !inp.hasPilot && !hover -> {
                // 空中无人驾驶缓慢回正至水平并维持阻尼
                val pErr = if (ctx.grounded) 0.0 else (-currentPitchRad * 1.4 * aero.pitchAutoLevel).coerceIn(-0.8, 0.8)
                val rErr = if (ctx.grounded) 0.0 else (-currentRollRad * 1.6 * aero.rollAutoLevel).coerceIn(-1.0, 1.0)
                Triple(pErr, 0.0, rErr)
            }
            ctx.grounded -> {
                // 在地上仅保留极微弱转向微调且不硬拉翘翻机身
                val yCmd = -inp.yawStick * 0.35 * maxYawRad * rotorRpm
                Triple(-currentPitchRad * 0.5, yCmd, -currentRollRad * 0.6)
            }
            hover -> {
                // 自动悬停：将世界水平速度精准投影到机头与右翼水平参考轴，压出反倾制动姿态
                val invHfLen = 1.0 / horizForwardLen
                val hfX = bodyForward.x * invHfLen
                val hfZ = bodyForward.z * invHfLen
                val hrX = -hfZ
                val hrZ = hfX
                val vFwd = ctx.worldVelocity.x * hfX + ctx.worldVelocity.z * hfZ
                val vRight = ctx.worldVelocity.x * hrX + ctx.worldVelocity.z * hrZ
                // 空机先消除水平漂移，近地时收平桨盘，独立于手动回正参数。
                val maxBrakeTiltRad = Math.toRadians(if (emptyFlight) min(10.0, agl * 2.0) else 24.0)
                val stickTiltPitch = (inp.pitchStick * Math.toRadians(14.0)).coerceIn(-maxBrakeTiltRad, maxBrakeTiltRad)
                val stickTiltRoll = (inp.rollStick * Math.toRadians(14.0)).coerceIn(-maxBrakeTiltRad, maxBrakeTiltRad)
                // 前滑 (+vFwd) 需抬头 (-pitch)，右滑 (+vRight) 需左倾 (-roll)
                val desiredPitch = (stickTiltPitch - (vFwd * 0.14)).coerceIn(-maxBrakeTiltRad, maxBrakeTiltRad)
                val desiredRoll = (stickTiltRoll - (vRight * 0.14)).coerceIn(-maxBrakeTiltRad, maxBrakeTiltRad)

                val pRate = ((desiredPitch - currentPitchRad) * 4.2).coerceIn(-0.8 * maxPitchRad, 0.8 * maxPitchRad)
                val roll = if (emptyFlight) {
                    ctx.worldRotation.transformPositiveY(bodyUp)
                    atan2(bodyLeft.y.toDouble(), bodyUp.y.toDouble())
                } else currentRollRad
                val rRate = ((desiredRoll - roll) * 4.5).coerceIn(-0.8 * maxRollRad, 0.8 * maxRollRad)
                val yRate = (-inp.yawStick * 0.55 * maxYawRad * max(0.35, rotorRpm))
                Triple(pRate, yRate, rRate)
            }
            else -> {
                // 常规直飞电传：按操纵杆速率直控，附带轻微姿态回中趋势与高仰角软保护
                val authority = (0.20 + 0.80 * rotorRpm).coerceIn(0.20, 1.0)
                var wX = inp.pitchStick * maxPitchRad * authority
                val forwardFraction = (vz / aero.maxSpeedMps).coerceIn(0.0, 1.0)
                val wY = -inp.yawStick * maxYawRad * authority * (1.0 - 0.45 * forwardFraction)
                var wZ = inp.rollStick * maxRollRad * authority

                // 各轴松杆后独立回正，倍率为零时仅保留角速度阻尼。
                if (abs(inp.pitchStick) < 0.02) {
                    wX += (-currentPitchRad * 0.18 * aero.pitchAutoLevel).coerceIn(-0.25, 0.25)
                }
                if (abs(inp.rollStick) < 0.02) {
                    wZ += (-currentRollRad * 0.25 * aero.rollAutoLevel).coerceIn(-0.35, 0.35)
                }
                // 仅平滑指令，保留角速度反馈、风标安定和外力扰动的即时响应。
                val rates = ctx.localAngularVelocity
                if (inp.engineOutput.tail <= 0.0) yawResponse.reset()
                Triple(
                    pitchResponse.step(wX, rates.x.toDouble(), dt),
                    if (inp.engineOutput.tail <= 0.0) 0.0 else yawResponse.step(wY, rates.y.toDouble(), dt),
                    rollResponse.step(wZ, rates.z.toDouble(), dt),
                )
            }
        }

        // 垂尾风标偏航安定性：高速前飞侧滑时自动顺滑对准风向
        val weathervaneRateY = if (!ctx.grounded && vz > 3.0) {
            val sideslipAngle = atan2(-vx, vz)
            (-sideslipAngle * aero.weathervaneYawGain * min(1.0, (vz - 3.0) / 14.0))
        } else 0.0

        // 旋翼有效控制扭矩随当前实际旋翼转速缩放；接地时关闭大部分抬头力矩免得原地倾翻
        val authorityFactor = if (ctx.grounded) 0.25 else (0.18 + 0.82 * rotorRpm).coerceIn(0.18, 1.0)
        val wx = ctx.localAngularVelocity.x.toDouble()
        val wy = ctx.localAngularVelocity.y.toDouble()
        val wz = ctx.localAngularVelocity.z.toDouble()

        val ix = ctx.inertiaLocal.x.toDouble()
        val iy = ctx.inertiaLocal.y.toDouble()
        val iz = ctx.inertiaLocal.z.toDouble()

        // 转动惯量归一化角速度闭环控制
        val torqueX = ix * (5.8 * authorityFactor * (targetWx - wx) - 0.6 * wx)
        val effectiveTargetWy = targetWy + weathervaneRateY
        val controlledYaw = iy * (4.6 * authorityFactor * (effectiveTargetWy - wy) - 0.5 * wy)
        val tail = inp.engineOutput.tail
        val torqueY = if (tail < 1.0 && !ctx.grounded) {
            // 尾桨失效：失去偏航 SAS 阻尼锁与尾桨平衡力，主旋翼物理反扭矩持续驱动偏航旋转
            val weathervaneMask = (1.0 - min(0.65, vz / 28.0)).coerceAtLeast(0.35)
            val antiTorqueAccel = -2.8 * max(0.35, rotorRpm) * weathervaneMask * max(0.45, totalRotorLiftN / max(1.0, weightN))
            controlledYaw * tail + (1.0 - tail) * iy * (antiTorqueAccel + weathervaneRateY * 1.6 - 0.40 * wy)
        } else {
            controlledYaw
        }
        val torqueZ = iz * (6.2 * authorityFactor * (targetWz - wz) - 0.7 * wz)

        // 涡环区轻微机头抖动提示
        val vrsShudder = if (vrsSeverity > 0.15) {
            sin(rotorPhaseRad * 2.0) * 0.35 * vrsSeverity * ix
        } else 0.0

        localTorque.set(
            (torqueX + vrsShudder).toFloat(),
            torqueY.toFloat(),
            torqueZ.toFloat(),
        )

        ctx.worldRotation.transform(localForce, out.forceWorld)
        if (powered && !ctx.grounded) {
            // 旧版每 tick 保留 95% 的垂直速度。按实际子步长施加阻尼，避免松杆配平反复振荡。
            val damping = (1.0 - 0.95.pow(20.0 * dt)) / dt
            out.forceWorld.y -= (ctx.massKg * ctx.worldVelocity.y * damping).toFloat()
        }
        ctx.worldRotation.transform(localTorque, out.torqueWorld)

        out.rotorPhaseRad = rotorPhaseRad.toFloat()
        out.rotorRpm = rotorRpm.toFloat()
        out.powerDisplay = effectiveCollective.toFloat() * HelicopterEngine.MAX_POWER
        out.airspeedMps = totalSpeed.toFloat()
        out.aoaDeg = if (totalSpeed > 1.5) Math.toDegrees(atan2(-vy, max(0.5, vz))).toFloat() else 0f
        out.stalling = vrsSeverity > 0.35
    }

    companion object {
        const val MAX_ROTOR_RAD_PER_S = 36.0
        private const val AIR_DENSITY = 1.225
        const val FORWARD_DAMPING_PER_S = 0.05
    }
}

/** 以 AH-6 的 1.2 吨为基准，先限制质量影响，再叠加机型微调。 */
internal fun helicopterResponseScale(massKg: Double, rotationInertia: Double): Double {
    val massScale = (massKg / 1200.0).pow(0.25).coerceIn(0.75, 2.0)
    val tuning = rotationInertia.takeIf { it.isFinite() && it > 0.0 } ?: 1.0
    return massScale * tuning.coerceIn(0.1, 4.0)
}

/** 按物理时间而非帧数平滑目标角速度。切回手动时从当前转速接管。 */
internal class RotorRateResponse(private val tauSeconds: Double) {
    private var command = Double.NaN

    fun reset() { command = Double.NaN }

    fun step(target: Double, measured: Double, dt: Double): Double {
        if (command.isNaN()) command = measured
        command += (target - command) * (1.0 - exp(-dt / tauSeconds))
        return command
    }
}
