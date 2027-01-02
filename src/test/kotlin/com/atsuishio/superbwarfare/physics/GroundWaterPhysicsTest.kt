package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.physics.ground.GroundDriveConfig
import com.atsuishio.superbwarfare.physics.ground.GroundDriveController
import com.atsuishio.superbwarfare.physics.ground.GroundDriveInput
import com.atsuishio.superbwarfare.physics.ground.GroundWaterState
import com.atsuishio.superbwarfare.physics.water.FluidSampleBuffer
import com.atsuishio.superbwarfare.physics.water.GroundWaterPhysics
import org.joml.Quaternionf
import org.joml.Vector3d
import org.joml.Vector3f
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GroundWaterPhysicsTest {
    private val config = GroundDriveConfig(massKg = 10000.0, buoyancy = 2.0, maxWaterSpeed = 4.0, wadingDepth = -1.0)
    private val points = listOf(Vector3d(), Vector3d(1.0, 0.0, 2.0), Vector3d(-1.0, 0.0, 2.0),
        Vector3d(1.0, 0.0, -2.0), Vector3d(-1.0, 0.0, -2.0))
    private val plan = NativeAmphibiousPlan("test", config, points, Vector3d(1.0, 1.0, 2.0), 2.0, 1.0)
    private val wet = FluidSampleBuffer(5).apply { fluidIds.fill(1); densityScale.fill(1f) }
    private val dt = 1.0 / 60.0

    private fun GroundWaterPhysics.sample(depth: Float, speed: Float = 0f, wreck: Boolean = false): GroundWaterState {
        val orientation = Quaternionf()
        locateSamples(wet, 0.0, 0.0, 0.0, orientation)
        wet.surfaceY.fill(depth)
        return solve(wet, orientation, Vector3f(0f, 0f, speed), Vector3f(), Vector3f(), null, false, wreck,
            engineRecovery = 1.0, dt = dt)
    }

    @Test fun `waterline is distinct from full immersion and lift saturates at the roof`() {
        val water = GroundWaterPhysics(plan)
        val afloat = water.sample(1f)
        assertEquals(0.5, afloat.immersion, 1e-6)
        assertEquals(1.0, afloat.floatSupport, 1e-6)
        assertEquals(98100f, water.force.y, 0.1f)
        assertEquals(1.0, water.sample(2f).immersion, 1e-6)
        val submergedLift = water.force.y
        assertEquals(196200f, submergedLift, 0.1f)
        assertEquals(20.0, water.sample(20f).depthM, 1e-6)
        assertEquals(submergedLift, water.force.y, 0.1f)
        assertEquals(0.0, water.sample(20f, wreck = true).propulsionScale)
        assertTrue(water.force.y < 98100f)
    }

    @Test fun `a hull without buoyancy still samples flooding depth and drag against the current`() {
        val water = GroundWaterPhysics(plan.copy(driveConfig = config.copy(buoyancy = 0.0, maxWaterSpeed = 0.0)))
        val state = water.sample(1.5f, 1f)
        assertEquals(1.5, state.depthM, 1e-6)
        assertEquals(0f, water.force.y)
        assertTrue(state.dragN > 0.0)
        assertEquals(-state.dragN, water.force.z.toDouble(), 1e-3)
        water.sample(1.5f, -2f)
        assertEquals(4 * state.dragN, water.force.z.toDouble(), 1e-3)
        wet.fluidIds.fill(-1)
        assertEquals(GroundWaterState(), water.sample(1.5f, 1f))
        assertEquals(0f, water.force.lengthSquared())
    }

    @Test fun `drive and fluid solver reach the authored speed under drag and glide when released`() {
        val water = GroundWaterPhysics(plan)
        val drive = GroundDriveController(config)
        val orientation = Quaternionf()
        var speed = 0.0
        var state = water.sample(1f)
        fun step(throttle: Double) {
            val output = drive.step(GroundDriveInput(throttle, 0.0, false, true, speed, 0.0, 0.0, dt, state))
            state = water.solve(wet, orientation, Vector3f(0f, 0f, speed.toFloat()), Vector3f(), Vector3f(), output,
                false, false, engineRecovery = 1.0, dt = dt)
            speed += water.force.z / config.massKg * dt
        }
        repeat(600) { step(1.0) }
        assertEquals(config.maxWaterSpeed, speed, 0.1)
        val cruising = speed
        repeat(90) { step(0.0) }
        assertTrue(speed in 0.1..(cruising - 0.1))
    }
}
