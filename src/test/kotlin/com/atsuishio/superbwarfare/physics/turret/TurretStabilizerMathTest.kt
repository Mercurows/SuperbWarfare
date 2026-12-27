package com.atsuishio.superbwarfare.physics.turret

import com.atsuishio.superbwarfare.data.vehicle.subdata.StabilizerType
import org.joml.Quaterniond
import org.joml.Vector3d
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class TurretStabilizerMathTest {
    @Test
    fun `unmanned hold writes the same motor angle after multiple revolutions in either direction`() {
        for (turns in listOf(-10, -2, -1, 0, 1, 2, 10)) {
            for (heading in listOf(-179.9, -60.0, 0.0, 60.0, 179.9)) {
                val measured = Math.toRadians(heading + 360.0 * turns).toFloat()
                val motor = TurretStabilizerMath.nativeYawTargetRad(measured, 0f)
                assertTrue(abs(motor) <= PI.toFloat())
                assertEquals(Math.toRadians(-heading), motor.toDouble(), 5e-6)
            }
        }
    }

    @Test
    fun `offset yaw joint retains both limits across the 180 degree seam`() {
        val offset = Math.toRadians(90.0).toFloat()
        for (heading in listOf(-30.0, 90.0, 180.0, 210.0)) {
            val motor = TurretStabilizerMath.nativeYawTargetRad(Math.toRadians(heading).toFloat(), offset)
            assertEquals(Math.toRadians(90.0 - heading), motor.toDouble(), 1e-6)
        }
    }

    @Test
    fun `servo feedforward converts ERP to lead steps and clamps speed and finite limits`() {
        val lead = ServoFeedforward.leadSteps(0.2f)
        assertEquals(5.0f, lead, 1.0e-5f)
        assertEquals(0.0f, ServoFeedforward.leadSteps(0f), 1.0e-5f)
        assertEquals(0.0f, ServoFeedforward.leadSteps(-0.2f), 1.0e-5f)

        // 速度未饱和：0.1 + 0.01 * 5 = 0.15
        assertEquals(0.15f, ServoFeedforward.advance(0.1f, 0.01f, 0.02f, lead, -1f, 1f), 1.0e-5f)
        // 速度饱和：delta=0.05 被 maxStep=0.02 裁剪 -> 0.1 + 0.02 * 5 = 0.2
        assertEquals(0.20f, ServoFeedforward.advance(0.1f, 0.05f, 0.02f, lead, -1f, 1f), 1.0e-5f)
        // 触达有限行程上限：被 clamp 到 0.18
        assertEquals(0.18f, ServoFeedforward.advance(0.1f, 0.05f, 0.02f, lead, -1f, 0.18f), 1.0e-5f)
        // 连续轴（lower > upper）不裁剪行程
        assertEquals(1.1f, ServoFeedforward.advance(1.0f, 0.02f, 0.05f, lead, 1f, -1f), 1.0e-5f)

        // 离散采样前馈（扣除 1 步，lead-1 = 4）：0.2 + 0.01 * 4 = 0.24
        assertEquals(0.24f, ServoFeedforward.sampledTarget(0.19f, 0.20f, angular = true, 0.02f, lead, -1f, 1f), 1.0e-5f)
        // 跳变跨过整个减速区（|delta| > maxStep * lead）：不做外推，直接返回 current
        assertEquals(0.50f, ServoFeedforward.sampledTarget(0.0f, 0.50f, angular = true, 0.02f, lead, -1f, 1f), 1.0e-5f)
        // 首次采样 NaN：直接返回 current
        assertEquals(0.30f, ServoFeedforward.sampledTarget(Float.NaN, 0.30f, angular = true, 0.02f, lead, -1f, 1f), 1.0e-5f)
    }

    @Test
    fun `two-plane stabilizer predicts rotated hull IK and leads servo target by 1 over ERP at 100Hz`() {
        val hullQuat = Quaterniond().rotateY(Math.toRadians(35.0)).rotateX(Math.toRadians(-12.0))
        val dt = 0.01
        val erp = 0.2f // leadSteps = 5
        val out = TurretStabilizerMath.solveStep(
            mode = StabilizerType.TWO_PLANE,
            worldAimDirX = 0.0,
            worldAimDirY = 0.0,
            worldAimDirZ = 1.0,
            parentQuat = hullQuat,
            parentOmegaWorld = Vector3d(0.0, 0.9, 0.0),
            measuredYawRad = Math.toRadians(-35.0),
            measuredPitchRad = Math.toRadians(12.0),
            fallbackYawRad = 0.0,
            fallbackPitchRad = 0.0,
            yawLowerRad = null,
            yawUpperRad = null,
            pitchLowerRad = Math.toRadians(-45.0).toFloat(),
            pitchUpperRad = Math.toRadians(15.0).toFloat(),
            yawMaxRateRadPerS = 2.0f,
            pitchMaxRateRadPerS = 1.5f,
            dtSeconds = dt,
            jointErp = erp,
        )
        assertTrue(out.activeCorrection)
        // 世界前向在左转 35° 的车体局部系中位于右侧约 -35°
        assertEquals(Math.toRadians(-35.0), out.targetYawRad.toDouble(), Math.toRadians(1.5))
        // 车体绕世界 +Y 正转时，局部偏航目标应以约 -0.9 rad/s 反向变化
        assertTrue(out.yawFeedforwardRadPerS < -0.8f)
        // 原生伺服目标按 1/ERP = 5 步超前于步首几何目标
        val expectedLeadYaw = out.targetYawRad + out.yawFeedforwardRadPerS * dt.toFloat() * 5f
        assertEquals(expectedLeadYaw, out.servoTargetYawRad, 1.0e-4f)
    }

    @Test
    fun `two-plane stabilizer projects hull roll onto pitch servo lead when turret faces 90 deg left`() {
        val hullQuat = Quaterniond()
        val dt = 0.01
        val erp = 0.2f // leadSteps = 5
        // 炮塔向左转 90° 瞄向 +X；车体绕 +Z 横滚 ω_z = +0.6 rad/s 时，局部俯仰变化率为 +0.6 rad/s
        val out = TurretStabilizerMath.solveStep(
            mode = StabilizerType.TWO_PLANE,
            worldAimDirX = 1.0,
            worldAimDirY = 0.0,
            worldAimDirZ = 0.0,
            parentQuat = hullQuat,
            parentOmegaWorld = Vector3d(0.0, 0.0, 0.6),
            measuredYawRad = PI / 2.0,
            measuredPitchRad = 0.0,
            fallbackYawRad = PI / 2.0,
            fallbackPitchRad = 0.0,
            yawLowerRad = null,
            yawUpperRad = null,
            pitchLowerRad = Math.toRadians(-30.0).toFloat(),
            pitchUpperRad = Math.toRadians(15.0).toFloat(),
            yawMaxRateRadPerS = 2.0f,
            pitchMaxRateRadPerS = 1.5f,
            dtSeconds = dt,
            jointErp = erp,
        )
        assertEquals(0.0, out.yawFeedforwardRadPerS.toDouble(), 1.0e-4)
        assertEquals(0.6, out.pitchFeedforwardRadPerS.toDouble(), 1.0e-3)
        // 俯仰伺服目标提前 0.6 * 0.01 * 5 = +0.03 rad
        assertEquals(0.03f, out.servoTargetPitchRad, 1.0e-4f)
    }

    @Test
    fun `vertical stabilizer locks world elevation with ERP lead and zero yaw feedforward`() {
        val hullPitchRad = Math.toRadians(-15.0) // 车体抬头 15°（绕 +X 负转）
        val hullQuat = Quaterniond().rotateX(hullPitchRad)
        val aimElevRad = Math.toRadians(5.0) // 目标世界仰角 +5° -> aimY = +sin(5°)
        val dt = 0.01
        val erp = 0.2f
        val out = TurretStabilizerMath.solveStep(
            mode = StabilizerType.VERTICAL,
            worldAimDirX = 0.0,
            worldAimDirY = sin(aimElevRad),
            worldAimDirZ = cos(aimElevRad),
            parentQuat = hullQuat,
            parentOmegaWorld = Vector3d(-0.5, 1.2, 0.0),
            measuredYawRad = 0.0,
            measuredPitchRad = Math.toRadians(10.0),
            fallbackYawRad = 0.0,
            fallbackPitchRad = 0.0,
            yawLowerRad = null,
            yawUpperRad = null,
            pitchLowerRad = Math.toRadians(-30.0).toFloat(),
            pitchUpperRad = Math.toRadians(20.0).toFloat(),
            yawMaxRateRadPerS = 2.0f,
            pitchMaxRateRadPerS = 1.5f,
            dtSeconds = dt,
            jointErp = erp,
        )
        // 垂稳不抵消车体偏航
        assertEquals(0.0, out.yawFeedforwardRadPerS.toDouble(), 1.0e-5)
        // 车体抬头 15°、目标世界仰角 +5° -> 炮管相对车体需下压 +10°
        assertEquals(Math.toRadians(10.0), out.targetPitchRad.toDouble(), Math.toRadians(0.2))
        // 车体抬头角速度 -0.5 rad/s -> 炮管俯仰反旋前馈 +0.5 rad/s
        assertEquals(0.5, out.pitchFeedforwardRadPerS.toDouble(), 1.0e-3)
        // 俯仰伺服目标按 1/ERP = 5 步超前 +0.025 rad
        assertEquals(out.targetPitchRad + 0.025f, out.servoTargetPitchRad, 2.0e-4f)
    }

    @Test
    fun `limit guard clamps servo lead at mechanical stop and deadband preserves exact geometry target for sleep`() {
        val upperLimit = Math.toRadians(10.0).toFloat()
        val atStop = TurretStabilizerMath.solveStep(
            mode = StabilizerType.TWO_PLANE,
            worldAimDirX = 0.0,
            worldAimDirY = -0.35, // 目标在低头 20°（超过 +10° 俯角上限）
            worldAimDirZ = 0.9367,
            parentQuat = Quaterniond(),
            parentOmegaWorld = Vector3d(-0.8, 0.0, 0.0), // 前馈 +0.8 继续往 +10° 外侧推
            measuredYawRad = 0.0,
            measuredPitchRad = upperLimit.toDouble(),
            fallbackYawRad = 0.0,
            fallbackPitchRad = upperLimit.toDouble(),
            yawLowerRad = null,
            yawUpperRad = null,
            pitchLowerRad = Math.toRadians(-30.0).toFloat(),
            pitchUpperRad = upperLimit,
            yawMaxRateRadPerS = 2.0f,
            pitchMaxRateRadPerS = 1.5f,
            dtSeconds = 0.01,
            jointErp = 0.2f,
        )
        assertEquals(0.0, atStop.pitchFeedforwardRadPerS.toDouble(), 1.0e-5)
        assertEquals(upperLimit, atStop.servoTargetPitchRad, 1.0e-5f)

        // 静止且已对齐时处于死区，activeCorrection=false 且伺服目标等于几何目标（零超前抖动）
        val settled = TurretStabilizerMath.solveStep(
            mode = StabilizerType.TWO_PLANE,
            worldAimDirX = 0.0,
            worldAimDirY = 0.0,
            worldAimDirZ = 1.0,
            parentQuat = Quaterniond(),
            parentOmegaWorld = Vector3d(0.0, 0.0, 0.0),
            measuredYawRad = 0.0005,
            measuredPitchRad = -0.0004,
            fallbackYawRad = 0.0,
            fallbackPitchRad = 0.0,
            yawLowerRad = null,
            yawUpperRad = null,
            pitchLowerRad = Math.toRadians(-30.0).toFloat(),
            pitchUpperRad = upperLimit,
            yawMaxRateRadPerS = 2.0f,
            pitchMaxRateRadPerS = 1.5f,
            dtSeconds = 0.01,
            jointErp = 0.2f,
        )
        assertFalse(settled.activeCorrection)
        assertTrue(abs(settled.servoTargetYawRad - settled.targetYawRad) < 1.0e-6f)
        assertTrue(abs(settled.servoTargetPitchRad - settled.targetPitchRad) < 1.0e-6f)
    }
}
