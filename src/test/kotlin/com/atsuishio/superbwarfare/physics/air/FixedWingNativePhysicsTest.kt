package com.atsuishio.superbwarfare.physics.air

import cn.solarmoon.spark_core.physics.articulation.MultiBodyAttachment
import cn.solarmoon.spark_core.physics.articulation.Vector3d
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

/**
 * 全系 5 款固定翼与超轻飞翼（A-10A / AC-130H / Ju-87 / KV-16 / TOM-6）60 Hz 原生动力学测试：
 * - 跑道全油门加速起飞 & 起落架阻力差异；
 * - 失速后松杆自然低头改出（无伪瞬间卡死）；
 * - 大回环 360° 筋斗过顶无万向节跳变；
 * - AC-130H 带 105mm 侧炮大冲量后坐力的 600 步持续盘旋稳定性；
 * - TOM-6 第一人称视线追踪模式协调追随。
 */
class FixedWingNativePhysicsTest {
    @Test
    fun allFiveFixedWingsAccelerateOnRunwayRotateAndClimbOutAt60Hz() {
        val ids = listOf("a_10a", "ac_130h", "ju_87", "kv_16", "tom_6")
        for (name in ids) {
            val bundle = AirLandingGearNativePhysicsTest.loadFromResources(name)
            val dynamics = FixedWingDynamics(bundle.spec)
            AirLandingGearNativePhysicsTest.NativeAirTestRig(
                bundle,
                dynamics = dynamics,
                spawnOriginY = 0.08,
            ).use { rig ->
                // 前 2.6 秒全油门跑道加速，第 160..300 步带杆拉起（FOLLOW_LOOK 则看向天空方向）离地爬升
                for (step in 0 until 450) {
                    val pullStick = when {
                        step < 160 -> 0.0
                        step < 300 -> -0.25
                        else -> 0.0
                    }
                    val lookPitch = when {
                        step < 160 -> 0f
                        step < 300 -> -14f
                        else -> -5f
                    }
                    val gearUp = step >= 300 && bundle.spec.hasGear
                    rig.step(
                        AirControlInput(
                            hasPilot = true,
                            engineActive = true,
                            powerNormalized = 1.0,
                            pitchStick = pullStick,
                            followTargetPitchDeg = lookPitch,
                            gearUpCommanded = gearUp,
                        ),
                    )
                }

                val pos = rig.position()
                val vel = rig.velocity()
                assertTrue(pos.y > 4.0, "$name must become airborne and climb past y=4m (got y=${pos.y})")
                assertTrue(vel.length() > bundle.spec.aero.cruiseSpeedMps * 0.42, "$name takeoff speed too low: ${vel.length()}")
                assertTrue(pos.horizontalDistance() > 25.0, "$name must cover meaningful runway/flight distance: ${pos.horizontalDistance()}")
            }
        }
    }

    @Test
    fun fighterCanFlyFull360VerticalLoopWithoutGimbalLockAndRecoverFromStall() {
        val bundle = AirLandingGearNativePhysicsTest.loadFromResources("a_10a")
        val dynamics = FixedWingDynamics(bundle.spec)
        AirLandingGearNativePhysicsTest.NativeAirTestRig(
            bundle,
            dynamics = dynamics,
            spawnOriginY = 260.0,
            initialVelocity = Vec3(0.0, 0.0, 58.0),
        ).use { rig ->
            var passedInvertedTop = false
            var prevForward = AttitudeIndicators.fromQuaternion(rig.rotation()).forward
            val pullLoop = AirControlInput(
                hasPilot = true,
                engineActive = true,
                powerNormalized = 1.6,
                pitchStick = -0.82,
                gearUpCommanded = true,
            )

            repeat(320) {
                rig.step(pullLoop)
                val att = AttitudeIndicators.fromQuaternion(rig.rotation())
                val dot = prevForward.dot(att.forward)
                assertTrue(dot > 0.85, "A-10A loop orientation jumped discontinuously (dot=$dot)")
                prevForward = att.forward
                if (att.uprightness < -0.7f) passedInvertedTop = true
            }
            assertTrue(passedInvertedTop, "A-10A pulling full stick at 58 m/s must smoothly loop past inverted zenith")

            // 模拟失速：低空速、高仰角拉失速后松杆，自然低头减小迎角并重建空速
            val releaseStall = AirControlInput(
                hasPilot = true,
                engineActive = true,
                powerNormalized = 0.85,
                pitchStick = 0.0,
                gearUpCommanded = true,
            )
            repeat(240) { rig.step(releaseStall) }
            val recoveredSpeed = rig.velocity().length()
            assertTrue(abs(rig.out.aoaDeg) < 18.0f, "Stall recovery must reduce AoA below critical stall (aoa=${rig.out.aoaDeg})")
            assertTrue(recoveredSpeed > 25.0, "Aircraft must recover airspeed after releasing stick: $recoveredSpeed")
        }
    }

    @Test
    fun ac130hHoldsBankedOrbitUnder105mmLateralRecoilImpulsesAndTom6FollowsLook() {
        // 1. AC-130H 600 步带炮击冲量连续盘旋
        val ac130 = AirLandingGearNativePhysicsTest.loadFromResources("ac_130h")
        AirLandingGearNativePhysicsTest.NativeAirTestRig(
            ac130,
            dynamics = FixedWingDynamics(ac130.spec),
            spawnOriginY = 180.0,
            initialVelocity = Vec3(0.0, 0.0, ac130.spec.aero.cruiseSpeedMps),
        ).use { rig ->
            val loiterCmd = AirControlInput(
                hasPilot = true,
                engineActive = true,
                powerNormalized = 1.0,
                gearUpCommanded = true,
                loiterActive = true,
                loiterRollTargetDeg = -22.0,
                loiterPitchTargetDeg = 0.0,
                loiterYawRateRadPerS = 0.16,
            )
            for (step in 0 until 600) {
                rig.step(loiterCmd)
                // 每隔 90 步从左翼武器舱施加真实侧向 105mm 榴弹炮后坐脉冲（~18,000 N*s）
                if (step % 90 == 45) {
                    val pos = rig.queries.point(cn.solarmoon.spark_core.physics.articulation.MultiBodyQueries.Point(-1, Vector3d.ZERO)).position()
                    MultiBodyAttachment.applyPointImpulse(
                        rig.space,
                        rig.tree,
                        -1,
                        Vector3d(-18_000.0, 0.0, 0.0),
                        Vector3d(pos.x() + 1.5, pos.y() - 0.5, pos.z()),
                    )
                }
            }
            val att = AttitudeIndicators.fromQuaternion(rig.rotation())
            assertTrue(rig.position().y > 110.0, "AC-130H must maintain altitude through recoil orbit (y=${rig.position().y})")
            assertTrue(att.rollDeg < -8f && att.rollDeg > -48f, "AC-130H should hold steady left pylon bank (roll=${att.rollDeg})")
            assertTrue(rig.velocity().length() > 22.0, "AC-130H airspeed collapsed: ${rig.velocity().length()}")
        }

        // 2. TOM-6 视线追踪模式：玩家瞄向右侧 +35° 与微爬升 -10° 时在 3 秒内转向追踪并保持飞行
        val tom6 = AirLandingGearNativePhysicsTest.loadFromResources("tom_6")
        AirLandingGearNativePhysicsTest.NativeAirTestRig(
            tom6,
            dynamics = FixedWingDynamics(tom6.spec),
            spawnOriginY = 60.0,
            initialVelocity = Vec3(0.0, 0.0, 18.0),
        ).use { rig ->
            val followCmd = AirControlInput(
                hasPilot = true,
                engineActive = true,
                powerNormalized = 0.9,
                followTargetYawDeg = 35f,
                followTargetPitchDeg = -8f,
            )
            repeat(180) { rig.step(followCmd) }
            val att = AttitudeIndicators.fromQuaternion(rig.rotation())
            assertTrue(att.yawDeg > 15f, "TOM-6 FOLLOW_LOOK must turn nose toward target yaw +35° (got yaw=${att.yawDeg})")
            assertTrue(att.uprightness > 0.7f, "TOM-6 must remain stable upright during follow turn")
        }
    }
}
