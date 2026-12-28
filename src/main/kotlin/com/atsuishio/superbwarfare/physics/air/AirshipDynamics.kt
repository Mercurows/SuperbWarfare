package com.atsuishio.superbwarfare.physics.air

import org.joml.Vector3f
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.exp

/**
 * 60 Hz 浮空飞艇动力学求解器（覆盖 `kirov` 基洛夫飞艇、`happiest_ghast`、`air_sheep`）。
 *
 * 核心物理特性：
 * - **中性浮力与气囊钟摆扶正**：健康状态下浮力精确平衡重力，气囊中心高于重心产生平滑的俯仰/滚转扶正力矩，
 *   碰撞或爆炸后沉稳回正，绝不翻覆；残骸/血量耗尽时丧失浮力缓缓坠毁；
 * - **无人悬高保持 (`FloatHeight`)**：空艇时根据主线程采样的离地高度维持上游 `FloatHeight` 悬浮高度；
 * - **推进与差动转向**：`W/S` 前后推进（`Ctrl` 触发 `SprintMultiply` 过载冲刺）、`A/D` 差动偏航转向、
 *   `Space/Shift` 垂直升降，所有极速、转向率、悬浮高度直接来自上游 `EngineInfo`。
 */
internal class AirshipDynamics(
    private val spec: AirPhysicsSpec,
) : AirFlightDynamics {
    private val aero = spec.aero
    private var throttleSmoothed = 0.0
    private var liftCmdSmoothed = 0.0
    private var yawCmdSmoothed = 0.0
    private var rotorPhaseRad = 0.0

    private val forwardWorld = Vector3f()
    private val rightWorld = Vector3f()
    private val upWorld = Vector3f()
    private val forceLocal = Vector3f()
    private val torqueLocal = Vector3f()
    private val tmpWorld = Vector3f()

    override fun reset() {
        throttleSmoothed = 0.0
        liftCmdSmoothed = 0.0
        yawCmdSmoothed = 0.0
        rotorPhaseRad = 0.0
    }

    override fun step(ctx: AirStepContext, out: AirWrenchOutput) {
        out.resetWrench()
        val dt = ctx.dtSeconds.coerceIn(1.0e-4, 0.05)
        val mass = ctx.massKg
        val weightN = mass * ctx.gravity
        val inp = ctx.input

        val q = ctx.worldRotation
        forwardWorld.set(0f, 0f, 1f).rotate(q).normalize()
        rightWorld.set(-1f, 0f, 0f).rotate(q).normalize()
        upWorld.set(0f, 1f, 0f).rotate(q).normalize()

        // 1. 操纵命令平滑响应（兼顾 400 吨基洛夫的吨位惯性与小气球羊的轻巧手感）
        val powered = !inp.wreckedOrCritical
        val driving = powered && inp.hasPilot && inp.engineActive
        val targetThrottle = if (driving) inp.moveForwardInput.coerceIn(-1.0, 1.0) else 0.0
        val targetLift = if (driving) inp.verticalInput.coerceIn(-1.0, 1.0) else 0.0
        val targetYaw = if (driving) inp.moveStrafeInput.coerceIn(-1.0, 1.0) else 0.0

        // 原版每 tick 为 0.05 倍，换算成每秒响应率。反向操作先快速收油，松键每 tick 保留 96%。
        val engine = spec.airshipPropulsion
        val throttleRate = when {
            targetThrottle > 0.0 -> engine.increment * (if (throttleSmoothed < 0.0) 2.0 else 1.0)
            targetThrottle < 0.0 -> engine.decrement * (if (throttleSmoothed > 0.0) 4.0 else 1.0)
            else -> -20.0 * kotlin.math.ln(0.96)
        }
        if (!driving) throttleSmoothed = 0.0
        throttleSmoothed += (targetThrottle - throttleSmoothed) * (1.0 - exp(-throttleRate * dt))
        if (targetThrottle == 0.0 && abs(throttleSmoothed) < 0.001) throttleSmoothed = 0.0
        liftCmdSmoothed += (targetLift - liftCmdSmoothed) * (1.0 - exp(-4.0 * dt))
        yawCmdSmoothed += (targetYaw - yawCmdSmoothed) * (1.0 - exp(-4.5 * dt))

        // 2. 静浮力（健康状态精确平衡重力；残骸/血量耗尽丧失 75% 浮力缓缓下坠）
        val buoyancyRatio = if (powered) 1.0 else 0.25
        // Buoyancy 只影响浸入液体的部分，原单位为方块/tick²。
        val waterAccel = (engine.buoyancy * inp.airshipSubmergedM * 400.0).coerceIn(0.0, 2.0 * ctx.gravity)
        val buoyancyForceY = weightN * buoyancyRatio + mass * waterAccel

        // 3. 垂直通道：有人时按 Space/Shift 控制目标升降速度；完全空艇时自动保持 FloatHeight 悬停高度
        val vy = ctx.worldVelocity.y.toDouble()
        val targetVy: Double = when {
            !powered -> -6.0
            abs(liftCmdSmoothed) > 0.02 -> {
                if (liftCmdSmoothed >= 0.0) liftCmdSmoothed * spec.airshipMaxUpMps
                else liftCmdSmoothed * spec.airshipMaxDownMps
            }
            !inp.hasAnyPassenger && inp.airshipGroundClearanceM.isFinite() -> {
                val err = spec.airshipFloatHeightM - inp.airshipGroundClearanceM
                // 上游逻辑：高于 FloatHeight 缓缓下降、低于则温和抬升至 FloatHeight
                (err * 0.85).coerceIn(-spec.airshipMaxDownMps * 0.5, spec.airshipMaxUpMps * 0.5)
            }
            else -> 0.0
        }
        val verticalAccel = ((targetVy - vy) * (if (powered) 2.6 else 0.5)).coerceIn(-12.0, 12.0)
        val totalForceWorldY = buoyancyForceY + mass * verticalAccel

        // 4. 水平推进与空气阻力（体轴 +Z 为前进，+X 为左，与其余空中动力学统一）
        val sprintMul = if (inp.sprintInput && throttleSmoothed > 0.0) inp.sprintMultiplier.coerceAtLeast(1.0) else 1.0
        val maxFwd = aero.maxSpeedMps * sprintMul
        val maxBack = spec.airshipMaxBackwardMps
        val targetFwdSpeed = if (throttleSmoothed >= 0.0) throttleSmoothed * maxFwd else throttleSmoothed * maxBack

        val vxLocal = ctx.localVelocity.x.toDouble()
        val vzLocal = ctx.localVelocity.z.toDouble()
        val horizGain = if (powered) 1.35 else 0.35
        val maxHorizAccel = if (powered) (maxFwd * 0.85).coerceIn(3.0, 20.0) else 2.0
        val fwdAccel = ((targetFwdSpeed - vzLocal) * horizGain).coerceIn(-maxHorizAccel, maxHorizAccel)
        // 强侧向抗漂移阻力，让飞艇像有尾翼的硬式飞艇一样沿航向平稳巡航
        val latAccel = (-vxLocal * 1.9).coerceIn(-maxHorizAccel, maxHorizAccel)

        forceLocal.set(
            (mass * latAccel).toFloat(),
            0f,
            (mass * fwdAccel).toFloat(),
        )
        tmpWorld.set(forceLocal).rotate(q)
        out.forceWorld.set(
            tmpWorld.x,
            (tmpWorld.y + totalForceWorldY).toFloat(),
            tmpWorld.z,
        )

        // 5. 气囊钟摆扶正力矩 + 差动偏航转向
        // 右手系（+Z 前, +Y 上, -X 右）下绕 +Z 正角速度使机头视角向右侧倾（rightWorld.y < 0 → rollRad > 0）。
        val pitchRad = atan2(forwardWorld.y.toDouble(), sqrt((forwardWorld.x * forwardWorld.x + forwardWorld.z * forwardWorld.z).toDouble()))
        val rollRad = atan2(-rightWorld.y.toDouble(), upWorld.y.toDouble())

        // 加速时轻微抬头、减速时轻微低头（最多 ±3°），转向时极微弱内倾（最多 ±3.5°）
        val desiredPitchRad = if (powered) (throttleSmoothed * Math.toRadians(2.5)) else Math.toRadians(-12.0)
        val desiredRollRad = if (powered) (yawCmdSmoothed * Math.toRadians(3.5)) else 0.0

        val maxYawRateRad = Math.toRadians(aero.fbwMaxYawRateDegPerS)
        val targetWy = if (powered) -yawCmdSmoothed * maxYawRateRad * (if (inp.airshipSubmergedM > 0.0) 0.5 else 1.0) else 0.0

        val wx = ctx.localAngularVelocity.x.toDouble()
        val wy = ctx.localAngularVelocity.y.toDouble()
        val wz = ctx.localAngularVelocity.z.toDouble()

        val pitchError = desiredPitchRad - pitchRad
        val rollError = desiredRollRad - rollRad
        val kpAtt = if (powered) 5.5 else 1.2
        val kdAtt = if (powered) 4.2 else 1.6

        val alphaX = (-pitchError * kpAtt - wx * kdAtt).coerceIn(-4.0, 4.0)
        val alphaZ = (rollError * kpAtt - wz * kdAtt).coerceIn(-4.0, 4.0)
        val alphaY = ((targetWy - wy) * 3.8).coerceIn(-4.0, 4.0)

        torqueLocal.set(
            (ctx.inertiaLocal.x * alphaX).toFloat(),
            (ctx.inertiaLocal.y * alphaY).toFloat(),
            (ctx.inertiaLocal.z * alphaZ).toFloat(),
        )
        out.torqueWorld.set(torqueLocal).rotate(q)

        // 6. 螺旋桨与舵面遥测同步（直接驱动 Kirov 4 组螺旋桨与方向舵渲染）
        val rpm = if (powered) (0.25 + 0.75 * abs(throttleSmoothed)).coerceIn(0.2, 1.25) else 0.0
        rotorPhaseRad = (rotorPhaseRad + rpm * 18.0 * dt) % (2.0 * PI)
        out.rotorPhaseRad = rotorPhaseRad.toFloat()
        out.rotorRpm = rpm.toFloat()
        out.powerDisplay = (throttleSmoothed * sprintMul).toFloat()
        out.flapRudder = (-yawCmdSmoothed * 28.0).toFloat()
        out.airspeedMps = ctx.worldVelocity.length()
        out.aoaDeg = Math.toDegrees(pitchRad).toFloat()
        out.stalling = false
    }
}
