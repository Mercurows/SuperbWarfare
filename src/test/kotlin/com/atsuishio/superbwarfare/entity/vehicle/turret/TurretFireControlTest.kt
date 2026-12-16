package com.atsuishio.superbwarfare.entity.vehicle.turret

import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineType
import com.atsuishio.superbwarfare.data.vehicle.subdata.OBBInfo
import com.atsuishio.superbwarfare.data.vehicle.subdata.StabilizerType
import com.atsuishio.superbwarfare.data.vehicle.subdata.TurretInfo
import com.atsuishio.superbwarfare.physics.ArticulationResolver
import com.atsuishio.superbwarfare.physics.ArticulationSource
import net.minecraft.world.phys.Vec2
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4d
import org.joml.Vector3d
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class TurretFireControlTest {

    @Test
    fun `resolveStabilizerType follows vanilla SBW stabilized flag and honors JSON override`() {
        val defaultTurret = TurretInfo()
        assertEquals(
            StabilizerType.TWO_PLANE,
            TurretFireControl.resolveStabilizerType("superbwarfare:ztz_99a", EngineType.TRACK, defaultTurret),
        )
        assertEquals(
            StabilizerType.TWO_PLANE,
            TurretFireControl.resolveStabilizerType("superbwarfare:lav_150", EngineType.WHEEL, defaultTurret),
        )
        assertEquals(
            StabilizerType.TWO_PLANE,
            TurretFireControl.resolveStabilizerType("superbwarfare:tow", EngineType.FIXED, defaultTurret),
        )
        assertEquals(
            StabilizerType.TWO_PLANE,
            TurretFireControl.resolveStabilizerType("superbwarfare:speedboat", EngineType.SHIP, defaultTurret),
        )

        val unstabilizedLegacy = TurretInfo().apply { stabilized = false }
        assertEquals(
            StabilizerType.NONE,
            TurretFireControl.resolveStabilizerType("superbwarfare:ztz_99a", EngineType.TRACK, unstabilizedLegacy),
        )

        val explicitOverride = TurretInfo().apply {
            stabilized = false
            stabilizerType = StabilizerType.VERTICAL
        }
        assertEquals(
            StabilizerType.VERTICAL,
            TurretFireControl.resolveStabilizerType("superbwarfare:tow", EngineType.FIXED, explicitOverride),
        )
    }

    @Test
    fun `isContinuousYaw and safeYawDelta never cross finite stops`() {
        assertTrue(TurretFireControl.isContinuousYaw(-Float.MAX_VALUE, Float.MAX_VALUE))
        assertTrue(TurretFireControl.isContinuousYaw(-360f, 360f))
        assertFalse(TurretFireControl.isContinuousYaw(-225f, 225f), "fh_77bw [-225, 225] 有机械限位不能判为连续")
        assertFalse(TurretFireControl.isContinuousYaw(-110f, 110f))
        assertFalse(TurretFireControl.isContinuousYaw(75f, 105f))

        // 连续炮塔跨 ±180° 走最短弧
        assertEquals(20f, TurretFireControl.safeYawDelta(170f, -170f, -Float.MAX_VALUE, Float.MAX_VALUE), 1e-3f)
        assertEquals(-20f, TurretFireControl.safeYawDelta(-170f, 170f, -Float.MAX_VALUE, Float.MAX_VALUE), 1e-3f)

        // mi_28 [-110, 110]：停在 +105° 想要瞄准 -105° 时，必须沿区间内部退回 -210°，不能往 +150° 撞死止挡
        val mi28Delta = TurretFireControl.safeYawDelta(105f, -105f, -110f, 110f)
        assertEquals(-210f, mi28Delta, 1e-3f)

        // fh_77bw [-225, 225]：停在 +210° 想要瞄准 -160°（等效 +200°），优先选择区间内更近的 +200°（仅 -10°），不穿墙
        val fhDelta = TurretFireControl.safeYawDelta(210f, -160f, -225f, 225f)
        assertEquals(-10f, fhDelta, 1e-3f)

        // ac_130h [75, 105]：目标在禁区 120°，贴近较近止挡 105°
        val acDelta = TurretFireControl.safeYawDelta(80f, 120f, 75f, 105f)
        assertEquals(25f, acDelta, 1e-3f)
    }

    @Test
    fun `worldDirectionToLocalAngles remains exact on steep roll and inverted hulls`() {
        for (rollDeg in listOf(0.0, 45.0, 90.0, 150.0, 180.0)) {
            val mount = Matrix4d()
                .rotateY(Math.toRadians(35.0))
                .rotateX(Math.toRadians(-18.0))
                .rotateZ(Math.toRadians(rollDeg))
            val expectedLocalYaw = 28.0
            val expectedLocalPitch = -12.0
            val localDir = Vector3d(
                kotlin.math.sin(Math.toRadians(expectedLocalYaw)) * kotlin.math.cos(Math.toRadians(expectedLocalPitch)),
                -kotlin.math.sin(Math.toRadians(expectedLocalPitch)),
                kotlin.math.cos(Math.toRadians(expectedLocalYaw)) * kotlin.math.cos(Math.toRadians(expectedLocalPitch)),
            )
            val worldDir = mount.transformDirection(Vector3d(localDir))
            val invMount = Matrix4d(mount).invert()
            val (yaw, pitch) = TurretFireControl.worldDirectionToLocalAngles(worldDir, invMount, 0f)
            assertEquals(expectedLocalYaw.toFloat(), yaw, 1e-3f, "roll=$rollDeg yaw 逆解必须精确无正反馈")
            assertEquals(expectedLocalPitch.toFloat(), pitch, 1e-3f, "roll=$rollDeg pitch 逆解必须精确无正反馈")
        }
    }

    @Test
    fun `stepSmoothAxis converges smoothly without overshoot or micro-aim deadzone`() {
        // 慢速重炮塔大甩 90°，松手后持续追随直至归零，不能蒸发也不能过冲
        var remaining = 90f
        var vel = 0f
        var ticks = 0
        while (abs(remaining) > 1e-3f && ticks < 200) {
            val (step, nextVel) = TurretFireControl.stepSmoothAxis(
                remainingDeg = remaining,
                currentVelPerTick = vel,
                maxRatePerTick = 1.5f,
                maxAccelPerTick = 0.3f,
            )
            assertTrue(step >= 0f && step <= remaining + 1e-4f, "不能产生反向或过冲 step=$step rem=$remaining")
            remaining -= step
            vel = nextVel
            ticks++
        }
        assertEquals(0f, remaining, 1e-3f)
        assertEquals(0f, vel, 1e-3f)
        assertTrue(ticks in 55..75, "90° @ 1.5°/tick 应平稳收敛，实际 ticks=$ticks")

        // 0.1° 细微调整零死区，一步准确落点
        val (microStep, microVel) = TurretFireControl.stepSmoothAxis(0.1f, 0f, 1.5f, 0.3f)
        assertEquals(0.1f, microStep, 1e-4f)
        assertEquals(0f, microVel, 1e-4f)
    }

    @Test
    fun `autoScaleMaxTorqueNm prevents light turrets from receiving MBT 350000 Nm`() {
        val lightTowTorque = TurretFireControl.autoScaleMaxTorqueNm(
            effectiveInertiaKgM2 = 1.2,
            maxAccelRadPerS2 = 6.0,
            capTorqueNm = 350_000.0,
        )
        assertTrue(lightTowTorque in 50.0..200.0, "轻型 TOW 扭矩应按惯量标定，实际=$lightTowTorque")

        val pickupHmgTorque = TurretFireControl.autoScaleMaxTorqueNm(
            effectiveInertiaKgM2 = 12.0,
            maxAccelRadPerS2 = 10.0,
            capTorqueNm = 350_000.0,
        )
        assertTrue(pickupHmgTorque in 400.0..1_200.0, "皮卡机枪扭矩应远低于主战坦克上限，实际=$pickupHmgTorque")

        val heavyCap = TurretFireControl.autoScaleMaxTorqueNm(
            effectiveInertiaKgM2 = 80_000.0,
            maxAccelRadPerS2 = 5.0,
            capTorqueNm = 350_000.0,
        )
        assertEquals(350_000.0, heavyCap, 1e-6)
    }

    @Test
    fun `adaptiveSlipHoldBandRad accommodates high-speed light turrets without false slip`() {
        val baseBand = Math.toRadians(2.0)
        // speedboat 500°/s -> spin-up 0.2s -> accel ~43.6 rad/s², ω_n = 2π * 5 = 31.4 rad/s
        val speedboatAccel = Math.toRadians(500.0) / 0.2
        val band = TurretFireControl.adaptiveSlipHoldBandRad(baseBand, speedboatAccel, bandwidthHz = 5.0)
        val expectedFeedforward = speedboatAccel / ((2.0 * Math.PI * 5.0) * (2.0 * Math.PI * 5.0))
        assertTrue(band > expectedFeedforward * 1.5, "滑移带应大于正常加速前馈 lag，band=$band ff=$expectedFeedforward")

        // 慢速主战炮塔保持原有 2° 紧致门限
        val mbtBand = TurretFireControl.adaptiveSlipHoldBandRad(baseBand, maxAccelRadPerS2 = 1.5, bandwidthHz = 5.0)
        assertEquals(baseBand, mbtBand, 1e-6)
    }

    @Test
    fun `clampBlockedCommandAngle limits windup along blocked direction only`() {
        // 正向撞墙，命令超前 45° 被压回 10°
        val clamped = TurretFireControl.clampBlockedCommandAngle(
            commandDeg = 60f,
            solvedDeg = 15f,
            blockedDirection = +1,
            continuous = true,
            maxAdvanceDeg = 10f,
        )
        assertEquals(25f, clamped, 1e-3f)

        // 反向脱离墙面不限制
        val backingOff = TurretFireControl.clampBlockedCommandAngle(
            commandDeg = -20f,
            solvedDeg = 15f,
            blockedDirection = +1,
            continuous = true,
            maxAdvanceDeg = 10f,
        )
        assertEquals(-20f, backingOff, 1e-3f)
    }

    @Test
    fun `ArticulationResolver honors initialYawDeg and finite multi-turn yaw range`() {
        val turretBox = OBBInfo().apply {
            size = Vec3(0.8, 0.5, 0.8)
            position = Vec3(0.0, 1.5, 0.0)
            transform = "Turret"
        }
        // ac_130h: DefaultBarrelDirection.y = 90°, TurretYawRange = [-15, 15] => [75°, 105°]
        val (acTurret, _) = ArticulationResolver.resolve(
            ArticulationSource(
                turretPos = Vec3(0.0, 1.5, 0.0),
                barrelPos = Vec3.ZERO,
                obb = listOf(turretBox),
                yawRangeDeg = Vec2(-15f, 15f),
                pitchRangeDeg = Vec2(-30f, 10f),
                initialYawDeg = 90f,
            ),
            chassisCenter = Vec3.ZERO,
        )
        assertFalse(acTurret!!.continuous)
        assertEquals(75.0, Math.toDegrees(acTurret.lowerLimit), 1e-3)
        assertEquals(105.0, Math.toDegrees(acTurret.upperLimit), 1e-3)

        // fh_77bw: [-225, 225] 必须保持有限位，不判连续
        val (fhTurret, _) = ArticulationResolver.resolve(
            ArticulationSource(
                turretPos = Vec3(0.0, 1.5, 0.0),
                barrelPos = Vec3.ZERO,
                obb = listOf(turretBox),
                yawRangeDeg = Vec2(-225f, 225f),
                pitchRangeDeg = Vec2(-10f, 70f),
            ),
            chassisCenter = Vec3.ZERO,
        )
        assertFalse(fhTurret!!.continuous)
        assertEquals(-225.0, Math.toDegrees(fhTurret.lowerLimit), 1e-3)
        assertEquals(225.0, Math.toDegrees(fhTurret.upperLimit), 1e-3)
    }
}
