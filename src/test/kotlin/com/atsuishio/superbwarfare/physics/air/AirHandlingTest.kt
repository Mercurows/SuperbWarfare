package com.atsuishio.superbwarfare.physics.air

import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AirHandlingTest {
    @Test
    fun tomCockpitFollowsTheLookTargetAndChaseCameraFliesTheStick() {
        val plane = AirLandingGearNativePhysicsTest.loadFromResources("tom_6")
        val ctx = AirStepContext().apply {
            worldVelocity.set(0f, 0f, 18f)
            localVelocity.set(worldVelocity)
        }
        val input = AirControlInput(hasPilot = true, engineActive = true, powerNormalized = 0.9,
            yawStick = -1.0, followTargetYawDeg = 35f)
        val out = AirWrenchOutput()
        val dynamics = FixedWingDynamics(plane.spec)
        for (cockpit in listOf(true, false, true)) {
            input.manualFlightLayout = !cockpit
            ctx.input.setFrom(input)
            dynamics.step(ctx, out)
            // +body Y turns left. The pilot looks right while pressing full left pedal.
            if (cockpit) assertTrue(out.torqueWorld.y < 0f) else assertTrue(out.torqueWorld.y > 0f)
        }
    }

    @Test
    fun rudderSteersTheRunwayWheelWithOppositeAileronInStandardLayout() {
        val input = AirControlInput(rollStick = -0.75, yawStick = 0.5)
        assertEquals(-0.75, input.wheelSteering())
        input.manualFlightLayout = true
        assertEquals(0.5, input.wheelSteering())
        input.yawStick = 0.0
        assertEquals(0.0, input.wheelSteering())
    }

    @Test
    fun a10FullStickPitchCycleStaysInTheGameHandlingRange() {
        val aircraft = AirLandingGearNativePhysicsTest.loadFromResources("a_10a")
        val input = AirControlInput(
            engineActive = true,
            hasPilot = true,
            powerNormalized = 1.0,
            pitchStick = -1.0,
            gearUpCommanded = true,
        )
        for (speed in listOf(60.0, 89.0, 105.0)) {
            AirLandingGearNativePhysicsTest.NativeAirTestRig(
                aircraft, FixedWingDynamics(aircraft.spec), spawnOriginY = 1000.0,
                initialVelocity = Vec3(0.0, 0.0, speed),
            ).use { rig ->
                // Integrate measured body-axis rate; pitch Euler angles wrap at the vertical.
                var angle = 0.0
                var steps = 0
                while (angle < 2 * Math.PI && steps < 600) {
                    rig.step(input)
                    angle -= rig.ctx.localAngularVelocity.x * rig.dt
                    steps++
                }
                val seconds = steps * rig.dt
                assertTrue(seconds in 6.5..8.25, "A-10A pitch cycle from $speed m/s took $seconds s")
            }
        }
    }

    @Test
    fun fullPitchOnTheJetAndFullPedalOnTheHelicopterEaseAtHighSpeed() {
        for (id in listOf("a_10a", "mi_28")) {
            val spec = AirLandingGearNativePhysicsTest.loadFromResources(id).spec
            val heli = spec.kind == AirCraftKind.HELICOPTER
            val dynamics = if (heli) HelicopterDynamics(spec) else FixedWingDynamics(spec)
            val ctx = AirStepContext().apply {
                input.hasPilot = true
                input.engineActive = true
                input.powerNormalized = 1.0
                if (heli) input.yawStick = 1.0 else input.pitchStick = 1.0
            }
            val out = AirWrenchOutput()
            fun initialAngularAcceleration(speed: Double): Double {
                ctx.worldVelocity.set(0f, 0f, speed.toFloat())
                ctx.localVelocity.set(ctx.worldVelocity)
                repeat(900) { dynamics.step(ctx, out) }
                return if (heli) -out.torqueWorld.y / ctx.inertiaLocal.y.toDouble()
                else out.torqueWorld.x / ctx.inertiaLocal.x.toDouble()
            }
            val slow = initialAngularAcceleration(if (heli) 0.0 else spec.aero.maneuverSpeedMps)
            val fast = initialAngularAcceleration(spec.aero.maxSpeedMps)
            assertTrue(fast > 0 && fast < slow, "$id angular acceleration $slow to $fast")
        }
    }

    @Test
    fun levelFlightAcceleratesBelowDesignSpeedAndDeceleratesAboveIt() {
        for (id in listOf("a_10a", "ac_130h", "ju_87", "kv_16", "tom_6", "ah_6", "mi_28")) {
            val aircraft = AirLandingGearNativePhysicsTest.loadFromResources(id)
            val spec = aircraft.spec
            val helicopter = spec.kind == AirCraftKind.HELICOPTER
            val dynamics = if (helicopter) HelicopterDynamics(spec) else FixedWingDynamics(spec)
            val ctx = AirStepContext().apply {
                massKg = aircraft.massPlan.totalMassKg.toDouble()
                input.hasPilot = true
                input.engineActive = true
                gearDeploy = 0.0
                radarAltitudeM = 1000.0
            }
            val out = AirWrenchOutput()
            val weight = ctx.massKg * ctx.gravity
            for (speedRatio in listOf(0.95, 1.05)) {
                ctx.worldVelocity.set(0f, 0f, (spec.aero.maxSpeedMps * speedRatio).toFloat())
                // Find 1 g vertical support independently. Vary collective at fixed tilt on
                // helicopters and pitch at full dry throttle on fixed wings. No speed governor.
                var low = if (helicopter) 0.0 else -15.0
                var high = if (helicopter) 1.0 else 15.0
                repeat(18) {
                    val mid = (low + high) * 0.5
                    ctx.input.powerNormalized = if (helicopter) mid else 1.0
                    val tiltDeg = if (helicopter) 32.0 else mid
                    ctx.worldRotation.rotationX(Math.toRadians(tiltDeg).toFloat())
                    ctx.worldRotation.transformInverse(ctx.worldVelocity, ctx.localVelocity)
                    repeat(600) { dynamics.step(ctx, out) }
                    val aboveWeight = out.forceWorld.y > weight
                    if (aboveWeight == helicopter) high = mid else low = mid
                }
                assertEquals(1.0, out.forceWorld.y / weight, 0.002, "$id level trim at $speedRatio")
                assertTrue((1.0 - speedRatio) * out.forceWorld.z > 0, "$id axial force at $speedRatio")
            }
        }
    }
}
