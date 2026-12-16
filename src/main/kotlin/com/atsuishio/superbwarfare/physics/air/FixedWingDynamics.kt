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
 * 固定翼（含常规喷气、螺旋桨攻击机、重型炮艇机及超轻飞翼 `tom_6`）全包线 6-DOF 气动与电传模型。
 *
 * 物理特点：
 * - 基于真实局部体轴气流（$\alpha, \beta$）的垂直相对风平面分解：在全 $[-\pi, \pi]$ 迎角范围内连续可微，
 *   支持正/负迎角持续倒飞、失速后升力塌陷+阻力暴增及自然低头改出（无人工欧拉阈值跳变）；
 * - 纵横航向静稳定矩（攻角风标俯仰平衡 + 垂尾偏航对风）与按转动惯量归一化的动压调度电传增稳；
 * - 无缝衔接 `AirRenderState` 五组舵面与空气减速板角度、[LandingGearAssembly] 阻力、
 *   `FOLLOW_LOOK` 视线跟随模式（`tom_6`）及 [AirControlInput.loiterActive] 盘旋制导模式。
 */
internal class FixedWingDynamics(
    private val spec: AirPhysicsSpec,
) : AirFlightDynamics {

    private var propPhaseRad = 0.0
    private var propRpm = 0.0
    private var airbrakeState = 0.0
    private var smoothedAileronDeg = 0.0
    private var smoothedElevatorDeg = 0.0
    private var smoothedRudderDeg = 0.0
    private var stallTrimBias = 0.0

    // 预分配每步零 GC 工作向量
    private val localForce = Vector3f()
    private val localTorque = Vector3f()
    private val bodyForward = Vector3f()
    private val bodyLeft = Vector3f()
    private val bodyUp = Vector3f()
    private val desiredDirWorld = Vector3f()
    private val desiredDirLocal = Vector3f()

    override fun reset() {
        propPhaseRad = 0.0
        propRpm = 0.0
        airbrakeState = 0.0
        smoothedAileronDeg = 0.0
        smoothedElevatorDeg = 0.0
        smoothedRudderDeg = 0.0
        stallTrimBias = 0.0
    }

    override fun step(ctx: AirStepContext, out: AirWrenchOutput) {
        out.resetWrench()
        val dt = ctx.dtSeconds
        if (dt <= 0.0) return

        val aero = spec.aero
        val inp = ctx.input
        val weightN = ctx.massKg * ctx.gravity

        // 1. 推进系统 RPM、油门与空气减速板动态过渡
        val rawPower = inp.powerNormalized.coerceIn(-0.25, 3.0)
        val hasFuelAndPilot = inp.engineActive && !inp.wreckedOrCritical
        val targetRpm = when {
            !hasFuelAndPilot -> 0.0
            rawPower >= 0.0 -> (0.28 + 0.72 * min(1.0, rawPower)).coerceIn(0.28, 1.0)
            else -> 0.35
        }
        val rpmTau = if (targetRpm >= propRpm) 0.85 else 1.8
        propRpm += ((targetRpm - propRpm) / rpmTau * dt).coerceIn(-1.0, 1.0)
        propRpm = propRpm.coerceIn(0.0, 1.05)

        val propSpeed = 42.0 * max(0.05, abs(rawPower).coerceAtMost(1.8)) * propRpm
        propPhaseRad = ((propPhaseRad + propSpeed * dt + PI) % (2.0 * PI) + 2.0 * PI) % (2.0 * PI) - PI

        val brakeTarget = if (inp.airbrakeInput && !ctx.grounded) 1.0 else 0.0
        airbrakeState += ((brakeTarget - airbrakeState) * min(1.0, 6.5 * dt))

        // 引擎损坏对推力的阶梯衰减；单侧失效同时附加真实偏航推力力矩
        val (thrustScale, asymYawFactor) = when {
            inp.wreckedOrCritical -> 0.12 to 0.0
            inp.mainEngineDamaged && inp.subEngineDamaged -> 0.18 to 0.0
            inp.mainEngineDamaged -> 0.56 to -0.18
            inp.subEngineDamaged -> 0.56 to 0.18
            else -> 1.0 to 0.0
        }
        val throttleCmd = if (hasFuelAndPilot) rawPower else 0.0
        val forwardThrustN = if (throttleCmd >= 0.0) {
            // 加力段（power ∈ (1, 3]）再推高约 +45% 推力
            val effectiveRatio = if (throttleCmd <= 1.0) throttleCmd else 1.0 + (throttleCmd - 1.0) * 0.24
            aero.maxThrustN * effectiveRatio * propRpm * thrustScale
        } else {
            // 仅地面可开启轻度反推滑退
            if (ctx.grounded) aero.maxThrustN * throttleCmd * 0.35 else 0.0
        }

        // 2. 局部气流速度分解（+X左, +Y上, +Z前）
        val vx = ctx.localVelocity.x.toDouble()
        val vy = ctx.localVelocity.y.toDouble()
        val vz = ctx.localVelocity.z.toDouble()
        val totalSpeed = sqrt(vx * vx + vy * vy + vz * vz)
        val yzSpeed = hypot(vy, vz)
        val qDyn = 0.5 * AIR_DENSITY * totalSpeed * totalSpeed
        val qYz = 0.5 * AIR_DENSITY * yzSpeed * yzSpeed

        // 仅在有效迎风（机头方向明显前进或有显著速度）下计算完整机翼升力与迎角
        // 含 +3.8° 真实机翼正安装角，使平放四轮起落架机在滑跑达速时也能平稳积累离地升力与爬升趋势
        val bodyAlphaRad = if (yzSpeed > 0.6) atan2(-vy, max(0.35, vz)) else 0.0
        val wingIncidenceRad = if (vz >= 0.0) Math.toRadians(3.8) else 0.0
        val alphaRad = bodyAlphaRad + wingIncidenceRad * (vz / (abs(vz) + 2.0)).coerceIn(0.0, 1.0)
        val betaRad = if (totalSpeed > 0.6) atan2(vx, max(0.5, abs(vz))) else 0.0
        val stallRad = Math.toRadians(aero.stallAngleDeg)
        val absAlpha = abs(alphaRad)
        val stallBlend = smoothstep(absAlpha, stallRad, stallRad + Math.toRadians(11.0))
        val isStalling = !ctx.grounded && totalSpeed > 3.5 && absAlpha > stallRad

        // 连续可微全迎角极曲线：线性翼面 + 大迎角平板过渡
        val attachRatio = (yzSpeed / 3.5).coerceIn(0.0, 1.0)
        val clLinear = (aero.clZero * (1.0 - smoothstep(absAlpha, 0.9, 1.6)) +
            aero.liftSlopePerRad * sin(alphaRad) * cos(alphaRad))
            .coerceIn(-aero.clMax * 0.85, aero.clMax * 1.25)
        val clPostStall = aero.postStallClMax * sin(2.0 * alphaRad)
        val cl = (clLinear * (1.0 - stallBlend) + clPostStall * stallBlend) * attachRatio

        // 寄生阻力（校准标定最高平飞空速） + 起落架阻力 + 减速板阻力 + 诱导/失速大阻力
        val gearCd = if (spec.hasGear) 0.026 * ctx.gearDeploy else 0.0
        val airbrakeCd = 0.085 * airbrakeState * aero.resistanceMul
        val inducedCd = (1.0 - stallBlend) * aero.inducedDragFactor * cl * cl
        val postStallCd = stallBlend * aero.postStallCdMax * sin(alphaRad) * sin(alphaRad)
        val cd = aero.cd0 + gearCd + airbrakeCd + inducedCd + postStallCd

        val liftMag = qYz * aero.wingAreaM2 * cl
        val dragMag = qYz * aero.wingAreaM2 * cd

        // 在相对气流 YZ 平面严格正交分解，确保无永动机假向前分量：
        // 气流方向 dirFlow_yz = (vy, vz) / yzSpeed；阻力沿 (-vy, -vz)/yzSpeed，升力沿 (vz, -vy)/yzSpeed
        val liftFy: Double
        val liftFz: Double
        val dragFy: Double
        val dragFz: Double
        if (yzSpeed > 0.35) {
            val invYz = 1.0 / yzSpeed
            val cosFlow = vz * invYz
            val sinFlow = vy * invYz
            liftFy = liftMag * cosFlow
            liftFz = -liftMag * sinFlow
            dragFy = -dragMag * sinFlow
            dragFz = -dragMag * cosFlow
        } else {
            liftFy = 0.0
            liftFz = 0.0
            dragFy = 0.0
            dragFz = 0.0
        }

        // 机身侧滑产生侧向阻力与极温和的低速线性安定阻力，避免极慢停机后永久漂移
        val sideDragFx = -0.5 * AIR_DENSITY * aero.fuselageDragCoeff.x * vx * abs(vx) - ctx.massKg * 0.18 * vx
        val safeUpwardFloorN = if (ctx.unloadedChunkAhead && ctx.worldVelocity.y < -3.0f) {
            weightN * 1.1 - ctx.worldVelocity.y.toDouble() * ctx.massKg * 2.0
        } else 0.0

        localForce.set(
            sideDragFx.toFloat(),
            max(liftFy + dragFy, safeUpwardFloorN).toFloat(),
            (forwardThrustN + liftFz + dragFz).toFloat(),
        )

        // 3. 纵/横/航向静稳定力矩 + 电传操控律（手动杆 / 视线跟随 / 盘旋制导）
        ctx.worldRotation.transformPositiveZ(bodyForward)
        ctx.worldRotation.transformPositiveX(bodyLeft)
        ctx.worldRotation.transformPositiveY(bodyUp)
        val horizForwardLen = hypot(bodyForward.x.toDouble(), bodyForward.z.toDouble()).coerceAtLeast(1e-3)
        val currentPitchRad = atan2(-bodyForward.y.toDouble(), horizForwardLen)
        val currentRollRad = asin(bodyLeft.y.toDouble().coerceIn(-1.0, 1.0))

        // 动压舵效因子：地面低速推杆抬头起飞前先让速度达到滑跑门槛（约 0.35 * cruiseSpeed）
        val takeOffAuthoritySpeed = (aero.cruiseSpeedMps * 0.32).coerceIn(5.0, 18.0)
        val qControlAuth = ((totalSpeed * totalSpeed) / (totalSpeed * totalSpeed + takeOffAuthoritySpeed * takeOffAuthoritySpeed))
            .coerceIn(0.06, 1.0)
        val controlScale = if (ctx.grounded) {
            // 滑跑时允许中高速段拉杆抬前轮（提供充足升降舵抬鼻效率，保证四点式双翼小机也可抬起滑飞）
            val speedGain = (max(0.0, vz) / takeOffAuthoritySpeed).coerceIn(0.0, 1.5)
            speedGain * speedGain * 1.8
        } else {
            max(0.24, qControlAuth)
        }

        val maxPitchRad = Math.toRadians(aero.fbwMaxPitchRateDegPerS)
        val maxYawRad = Math.toRadians(aero.fbwMaxYawRateDegPerS)
        val maxRollRad = Math.toRadians(aero.fbwMaxRollRateDegPerS)

        var cmdWx: Double
        var cmdWy: Double
        var cmdWz: Double

        when {
            inp.wreckedOrCritical -> {
                // 战损坠落：失控剧烈滚转低头螺旋
                cmdWx = 0.55
                cmdWy = if (spec.vehicleId.endsWith("ac_130h")) -0.35 else -0.85
                cmdWz = if (spec.vehicleId.endsWith("ac_130h")) 0.42 else 1.45
            }
            inp.loiterActive && !ctx.grounded -> {
                // 自动盘旋制导目标（AC-130H 等）：稳定压坡度盘旋、保持指定巡航俯仰与协调偏航
                val targetRollRad = Math.toRadians(inp.loiterRollTargetDeg)
                val targetPitchRad = Math.toRadians(inp.loiterPitchTargetDeg)
                val rollErr = wrapRad(targetRollRad - currentRollRad)
                val pitchErr = (targetPitchRad - currentPitchRad).coerceIn(-0.6, 0.6)
                cmdWx = (pitchErr * 2.4).coerceIn(-0.45 * maxPitchRad, 0.45 * maxPitchRad)
                cmdWz = (rollErr * 2.8).coerceIn(-0.50 * maxRollRad, 0.50 * maxRollRad)
                cmdWy = inp.loiterYawRateRadPerS.coerceIn(-maxYawRad, maxYawRad)
            }
            spec.controlScheme == FlightControlScheme.FOLLOW_LOOK && inp.hasPilot && !inp.manualFlightLayout -> {
                // TOM-6 第一人称视线追踪模式（保留 A/D 滚转，否则自动顺滑协调坡度与对准视线方向）
                val yawTargetRad = Math.toRadians(-inp.followTargetYawDeg.toDouble())
                val pitchTargetRad = Math.toRadians(inp.followTargetPitchDeg.toDouble())
                val cosP = cos(pitchTargetRad)
                desiredDirWorld.set(
                    (sin(yawTargetRad) * cosP).toFloat(),
                    (-sin(pitchTargetRad)).toFloat(),
                    (cos(yawTargetRad) * cosP).toFloat(),
                ).normalize()
                ctx.worldRotation.transformInverse(desiredDirWorld, desiredDirLocal)

                val localPitchErr = atan2(-desiredDirLocal.y.toDouble(), max(0.2, desiredDirLocal.z.toDouble()))
                val localYawErr = atan2(desiredDirLocal.x.toDouble(), max(0.2, desiredDirLocal.z.toDouble()))
                // Note: desiredDirLocal.x > 0 means target is to LEFT (+X), needing +wy (left yaw)
                cmdWx = (localPitchErr * 3.8).coerceIn(-maxPitchRad, maxPitchRad)
                cmdWy = (-localYawErr * 3.2).let {
                    // 等待确认符号：+wy = 左偏航！当 desiredDirLocal.x > 0（目标在左）应取 +wy，所以应该是 +localYawErr * 3.2！
                    (localYawErr * 3.2).coerceIn(-maxYawRad, maxYawRad)
                }
                cmdWz = if (abs(inp.rollStick) > 0.02) {
                    inp.rollStick * maxRollRad
                } else {
                    // 跟随视线转弯同时温和协调压坡度，无按键时缓慢恢复水平
                    val bankedGoal = (-localYawErr * 0.85).coerceIn(-0.85, 0.85)
                    ((bankedGoal - currentRollRad) * 2.8).coerceIn(-maxRollRad * 0.7, maxRollRad * 0.7)
                }
            }
            !inp.hasPilot -> {
                // 无人驾驶：轻度姿态阻尼与自然低头下滑趋势
                cmdWx = if (ctx.grounded) 0.0 else 0.08
                cmdWy = 0.0
                cmdWz = if (ctx.grounded) 0.0 else (-currentRollRad * 0.85).coerceIn(-0.6, 0.6)
            }
            else -> {
                // 手动飞控使用机体坐标系的三轴指令。
                cmdWx = inp.pitchStick * maxPitchRad
                cmdWy = -inp.yawStick * maxYawRad
                cmdWz = inp.rollStick * maxRollRad

                // 地面高速滑跑只控偏航与轻微压抬前轮，禁止静止左右滚翻
                if (ctx.grounded) {
                    cmdWz = -currentRollRad * 0.6
                    cmdWx = min(cmdWx, 0.35) // 地上可抬头拉起但防狠压前轮翻车
                } else {
                    // Best stick authority near maneuver speed. Fast passes open the turn radius,
                    // while roll remains available to change the bank promptly.
                    val fast = smoothstep(totalSpeed, aero.maneuverSpeedMps, aero.maxSpeedMps)
                    cmdWx *= 1.0 - (1.0 - aero.highSpeedPitchFraction) * fast
                    cmdWy *= 0.59 - 0.27 * fast
                    // 协调转弯与轻柔和顺自动回中倾向（大倾角/倒飞大回环不干涉滚转自由，仅在低杆零输入时提供微弱自稳）
                    val noStickRoll = abs(inp.rollStick) < 0.02 && abs(inp.yawStick) < 0.05
                    if (noStickRoll && bodyUp.y > 0.35f && abs(currentRollRad) < Math.toRadians(65.0)) {
                        cmdWz += (-currentRollRad * 0.25).coerceIn(-0.35, 0.35)
                    }
                    // 方向舵协调横滚（小坡度向左右轻拨偏航带出自然倾侧体感）
                    if (abs(inp.rollStick) < 0.02 && abs(inp.yawStick) > 0.02 && abs(currentRollRad) < Math.toRadians(55.0)) {
                        cmdWz += (inp.yawStick * 0.35).coerceIn(-0.5, 0.5)
                    }
                }
            }
        }

        // ClampPitch / ClampRoll 包线软保护（如 AC-130H ClampPitch=40°, ClampRoll=45°）
        if (!inp.wreckedOrCritical && aero.clampPitchDeg > 0.0) {
            val limP = Math.toRadians(aero.clampPitchDeg)
            if (currentPitchRad > limP && cmdWx > 0.0) cmdWx = -(currentPitchRad - limP) * 3.0
            if (currentPitchRad < -limP && cmdWx < 0.0) cmdWx = -(currentPitchRad + limP) * 3.0
        }
        if (!inp.wreckedOrCritical && aero.clampRollDeg > 0.0) {
            val limR = Math.toRadians(aero.clampRollDeg)
            if (currentRollRad > limR && cmdWz > 0.0) cmdWz = -(currentRollRad - limR) * 3.2
            if (currentRollRad < -limR && cmdWz < 0.0) cmdWz = -(currentRollRad + limR) * 3.2
        }

        // 4. 物理空气动力安定矩 + 失速改出自然低头力矩 + 惯量归一化控制扭矩
        val stabilityDyn = min(2.2, qDyn / max(400.0, weightN / max(1.0, aero.wingAreaM2)))
        // 攻角超越临界失速角后，气动中心后移产生自然低头矩 (+wx)，迫使飞机压鼻重建速度
        val pitchTrimTargetRad = Math.toRadians(4.2)
        val stallRecoveryRate = if (isStalling) {
            val excess = (absAlpha - stallRad).coerceIn(0.0, 0.8)
            stallTrimBias = min(1.0, stallTrimBias + 2.5 * dt)
            0.85 * excess * stabilityDyn * (if (alphaRad >= 0.0) 1.0 else -1.0)
        } else {
            stallTrimBias *= exp(-3.5 * dt)
            0.0
        }
        val weathervanePitch = if (!ctx.grounded && vz > 4.0) {
            (alphaRad - pitchTrimTargetRad) * aero.staticStabilityPitch * 0.14 * stabilityDyn
        } else 0.0
        // 正 vx（左飘）使机头左转正迎气流 (+wy)
        val weathervaneYaw = if (!ctx.grounded && vz > 4.0) {
            betaRad * aero.staticStabilityYaw * 0.45 * stabilityDyn
        } else 0.0
        // 上反角稳定滚转：向左滑产生向右回复横滚
        val dihedralRoll = if (!ctx.grounded && vz > 4.0) {
            -betaRad * aero.dihedralRollEffect * 0.35 * stabilityDyn
        } else 0.0

        val wx = ctx.localAngularVelocity.x.toDouble()
        val wy = ctx.localAngularVelocity.y.toDouble()
        val wz = ctx.localAngularVelocity.z.toDouble()

        val ix = ctx.inertiaLocal.x.toDouble()
        val iy = ctx.inertiaLocal.y.toDouble()
        val iz = ctx.inertiaLocal.z.toDouble()

        val pitchStallDamp = 1.0 - 0.35 * stallBlend
        val torqueX = ix * (
            5.6 * controlScale * pitchStallDamp * (cmdWx - wx) +
                weathervanePitch + stallRecoveryRate - 0.65 * wx
            )
        val engineAsymYawAccel = asymYawFactor * throttleCmd * 1.4
        val torqueY = iy * (
            4.8 * controlScale * (cmdWy - wy) +
                weathervaneYaw + engineAsymYawAccel - 0.72 * wy
            )
        val torqueZ = iz * (
            6.5 * controlScale * pitchStallDamp * (cmdWz - wz) +
                dihedralRoll - 0.70 * wz
            )

        localTorque.set(torqueX.toFloat(), torqueY.toFloat(), torqueZ.toFloat())
        ctx.worldRotation.transform(localForce, out.forceWorld)
        ctx.worldRotation.transform(localTorque, out.torqueWorld)

        // 5. 舵面与遥测输出（平滑响应）
        val targetAileron = (inp.rollStick * 18.0).coerceIn(-20.0, 20.0)
        val targetElevator = (inp.pitchStick * 18.0).coerceIn(-20.0, 20.0)
        val targetRudder = (inp.yawStick * 22.0).coerceIn(-25.0, 25.0)
        val surfAlpha = min(1.0, 14.0 * dt)
        smoothedAileronDeg += (targetAileron - smoothedAileronDeg) * surfAlpha
        smoothedElevatorDeg += (targetElevator - smoothedElevatorDeg) * surfAlpha
        smoothedRudderDeg += (targetRudder - smoothedRudderDeg) * surfAlpha

        val airbrakeDegrees = (airbrakeState * 55.0).toFloat()
        out.rotorPhaseRad = propPhaseRad.toFloat()
        out.rotorRpm = propRpm.toFloat()
        out.powerDisplay = rawPower.toFloat()
        out.flapAileronL = (-smoothedElevatorDeg - smoothedAileronDeg).toFloat().coerceIn(-25f, 25f)
        out.flapAileronR = (-smoothedElevatorDeg + smoothedAileronDeg).toFloat().coerceIn(-25f, 25f)
        out.flapElevatorL = (smoothedElevatorDeg - smoothedAileronDeg * 0.45).toFloat().coerceIn(-25f, 25f)
        out.flapElevatorR = (smoothedElevatorDeg + smoothedAileronDeg * 0.45).toFloat().coerceIn(-25f, 25f)
        out.flapRudder = smoothedRudderDeg.toFloat()
        out.airbrakeDeg = airbrakeDegrees
        out.airspeedMps = totalSpeed.toFloat()
        out.aoaDeg = Math.toDegrees(alphaRad).toFloat()
        out.stalling = isStalling
    }

    private fun smoothstep(x: Double, edge0: Double, edge1: Double): Double {
        if (edge1 <= edge0) return if (x >= edge1) 1.0 else 0.0
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0.0, 1.0)
        return t * t * (3.0 - 2.0 * t)
    }

    private fun wrapRad(angle: Double): Double {
        val twoPi = 2.0 * PI
        return ((angle + PI) % twoPi + twoPi) % twoPi - PI
    }

    private companion object {
        const val AIR_DENSITY = 1.225
    }
}
