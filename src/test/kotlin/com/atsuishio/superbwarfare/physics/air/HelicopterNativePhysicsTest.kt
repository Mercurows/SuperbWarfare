package com.atsuishio.superbwarfare.physics.air

import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

/**
 * 直升机 6-DOF 旋翼、地效 (IGE)、过渡升力 (ETL)、自动悬停与尾桨失效原生物理契约测试。
 */
class HelicopterNativePhysicsTest {
    @Test
    fun ah6AndMi28LiftOffWithFullCollectiveAndShowStrongerLiftInGroundEffect() {
        for (name in listOf("ah_6", "mi_28")) {
            val bundle = AirLandingGearNativePhysicsTest.loadFromResources(name)
            val dynamics = HelicopterDynamics(bundle.spec)
            AirLandingGearNativePhysicsTest.NativeAirTestRig(
                bundle,
                dynamics = dynamics,
                spawnOriginY = 0.2,
            ).use { rig ->
                val takeoff = AirControlInput(
                    hasPilot = true,
                    engineActive = true,
                    powerNormalized = 0.95,
                )
                repeat(240) { rig.step(takeoff) }
                val liftedY = rig.position().y
                val att = AttitudeIndicators.fromQuaternion(rig.rotation())
                assertTrue(liftedY > 5.0, "$name must climb above 5m with full collective (got y=$liftedY)")
                assertTrue(att.uprightness > 0.92f, "$name takeoff must remain upright: ${att.uprightness}")
            }
        }

        // 地效对比实验：同一中等悬停总距，低高度 0.8 m 受地效增升表现高于高空 24 m 处
        val bundle = AirLandingGearNativePhysicsTest.loadFromResources("ah_6")
        val lowInput = AirControlInput(hasPilot = true, engineActive = true, powerNormalized = 0.50)

        val lowVelY: Double
        val lowDyn = HelicopterDynamics(bundle.spec)
        AirLandingGearNativePhysicsTest.NativeAirTestRig(bundle, dynamics = lowDyn, spawnOriginY = 0.8).use { rig ->
            repeat(90) { rig.step(lowInput) }
            lowVelY = rig.velocity().y
        }

        val highVelY: Double
        val highDyn = HelicopterDynamics(bundle.spec)
        AirLandingGearNativePhysicsTest.NativeAirTestRig(bundle, dynamics = highDyn, spawnOriginY = 24.0).use { rig ->
            repeat(90) { rig.step(lowInput) }
            highVelY = rig.velocity().y
        }

        assertTrue(
            lowVelY > highVelY + 0.5,
            "IGE at 0.8m (vy=$lowVelY) must yield measurably stronger lift than OGE at 24m (vy=$highVelY)",
        )
    }

    @Test
    fun hoverModeDampsInitialDriftAndStabilizesBothHelicopters() {
        for (name in listOf("ah_6", "mi_28")) {
            val bundle = AirLandingGearNativePhysicsTest.loadFromResources(name)
            val dynamics = HelicopterDynamics(bundle.spec)
            AirLandingGearNativePhysicsTest.NativeAirTestRig(
                bundle,
                dynamics = dynamics,
                spawnOriginY = 40.0,
                initialVelocity = Vec3(8.0, -3.5, 10.0),
                initialPitchRad = Math.toRadians(10.0).toFloat(),
                initialRollRad = Math.toRadians(-12.0).toFloat(),
            ).use { rig ->
                val hoverCmd = AirControlInput(
                    hasPilot = true,
                    engineActive = true,
                    powerNormalized = 0.50,
                    hoverEngaged = true,
                )
                repeat(420) { rig.step(hoverCmd) }

                val vel = rig.velocity()
                val att = AttitudeIndicators.fromQuaternion(rig.rotation())
                assertTrue(vel.horizontalDistance() < 0.8, "$name hover horizontal drift too large: ${vel.horizontalDistance()}")
                assertTrue(abs(vel.y) < 0.4, "$name hover vertical drift too large: ${vel.y}")
                assertTrue(att.uprightness > 0.975f, "$name hover failed to level attitude: ${att.uprightness}")
            }
        }
    }

    @Test
    fun tailRotorDamageCausesRealisticAntiTorqueSpinWhileAutorotationSlowsDescent() {
        val bundle = AirLandingGearNativePhysicsTest.loadFromResources("ah_6")

        // 1. 尾桨受损在悬停中必定引起真实反扭矩旋转
        val tailDmgDyn = HelicopterDynamics(bundle.spec)
        AirLandingGearNativePhysicsTest.NativeAirTestRig(bundle, dynamics = tailDmgDyn, spawnOriginY = 45.0).use { rig ->
            val damagedHover = AirControlInput(
                hasPilot = true,
                engineActive = true,
                powerNormalized = 0.52,
                subEngineDamaged = true,
            )
            repeat(180) { rig.step(damagedHover) }
            val angY = rig.angularVelocity().y
            assertTrue(abs(angY) > 0.5, "Damaged tail rotor must induce strong anti-torque yaw spin (wy=$angY)")
        }

        // 2. 无动力高空自转下降末速应显著小于自由落体砸地
        val autoDyn = HelicopterDynamics(bundle.spec)
        AirLandingGearNativePhysicsTest.NativeAirTestRig(
            bundle,
            dynamics = autoDyn,
            spawnOriginY = 120.0,
            initialVelocity = Vec3(0.0, -2.0, 12.0),
        ).use { rig ->
            val powerOff = AirControlInput(hasPilot = true, engineActive = false, powerNormalized = 0.0)
            repeat(240) { rig.step(powerOff) }
            val sinkRate = -rig.velocity().y
            // 若无自转阻力，自由落体 4 秒将达 ~39 m/s；旋翼自转+阻力应明显约束下沉率
            assertTrue(sinkRate < 22.0, "Autorotation should cap terminal descent well below freefall (got $sinkRate m/s)")
        }
    }
}
