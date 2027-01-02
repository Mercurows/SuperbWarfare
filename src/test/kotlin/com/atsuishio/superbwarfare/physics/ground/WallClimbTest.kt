package com.atsuishio.superbwarfare.physics.ground

import com.atsuishio.superbwarfare.physics.NativeAmphibiousPlan
import com.atsuishio.superbwarfare.physics.water.FluidSampleBuffer
import com.atsuishio.superbwarfare.physics.water.GroundWaterPhysics
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import org.joml.Vector3d
import org.joml.Vector3f
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WallClimbTest {
    private val nose = Vec3(0.0, 0.0, 1.0)
    private val dt = 1.0 / 60.0
    private val drive = GroundDriveController(GroundDriveConfig(massKg = 10000.0, tracked = true))
    private val tx = drive.step(GroundDriveInput(1.0, 0.0, false, true, 0.0, 0.0, 1.0, dt))
        .copy(effectiveThrottle = 1.0, driveForceN = 40000.0)

    @Test fun floatingWithoutGroundCanGripOnlyWhilePressingTheBank() {
        val climb = WallClimb()
        fun step(floating: Boolean) = climb.step(Vec3.ZERO, nose, 0.0, 0.0, 1.0, tx, 98100.0, dt,
            supported = false, floating = floating)
        assertEquals(0.0, step(true))
        assertEquals(0.0, climb.shoreForceN)
        climb.record(nose.scale(3.0), nose.scale(-1.0), 1000.0, 2.0)
        assertEquals(-120000.0, step(true))
        assertEquals(40000.0, climb.shoreForceN)
        assertEquals(0.0, step(true))
        assertEquals(0.0, climb.shoreForceN)
        climb.record(nose.scale(3.0), nose.scale(-1.0), 1000.0, 2.0)
        assertEquals(0.0, step(false))
        assertEquals(0.0, climb.shoreForceN)
    }

    @Test fun shoreContactRelaxesPitchWithoutTurningThrustIntoVerticalLift() {
        val points = listOf(Vector3d(), Vector3d(1.0, 0.0, 2.0), Vector3d(-1.0, 0.0, 2.0),
            Vector3d(1.0, 0.0, -2.0), Vector3d(-1.0, 0.0, -2.0))
        val samples = FluidSampleBuffer(5).apply { fluidIds.fill(1); surfaceY.fill(1f); densityScale.fill(1f) }
        val config = GroundDriveConfig(massKg = 10000.0, buoyancy = 2.0, maxWaterSpeed = 4.0)
        val water = GroundWaterPhysics(NativeAmphibiousPlan("test", config, points, Vector3d(1.0, 1.0, 2.0), 2.0, 1.0))
        val pitch = Quaternionf().rotateX(-0.1f)
        water.locateSamples(samples, 0.0, 0.0, 0.0, pitch)
        fun solve(supported: Boolean, thrust: Double) = water.solve(samples, pitch, Vector3f(), Vector3f(),
            Vector3f(), tx.copy(waterForceN = thrust), supported, false, engineRecovery = 1.0, dt = dt)
        solve(false, 0.0)
        val freePitch = water.torque.x
        val freeLift = water.force.y
        solve(true, 20000.0)
        assertTrue(water.torque.x < freePitch)
        assertEquals(freeLift, water.force.y)
        assertEquals(20000f, water.force.z, 0.02f)
    }

    private fun torque(dir: Double = 1.0, spin: Double = dir * 2, normal: Vec3 = nose.scale(-dir),
                       arm: Double = dir * 3, count: Int = 1, load: Double = 1000.0, pitchRate: Double = 0.0,
                       supported: Boolean = true, pedal: Double = dir, power: Double = 40000.0, speed: Double = 0.0,
                       brake: Boolean = false): Double {
        val climb = WallClimb()
        val out = tx.copy(effectiveThrottle = dir, driveForceN = power, reversingBrake = brake)
        climb.step(Vec3.ZERO, nose, 0.0, 0.0, dir, out, 98100.0, dt, true)
        repeat(count) { climb.record(nose.scale(arm), normal, load / count, spin) }
        val result = climb.step(Vec3.ZERO, nose, pitchRate, speed, pedal, out, 98100.0, dt, supported)
        assertEquals(0.0, climb.step(Vec3.ZERO, nose, 0.0, 0.0, dir, out, 98100.0, dt, true), 1e-8)
        return result
    }

    @Test fun pitchLiftsOnlyTheDrivenEndAndSharesOneBudget() {
        assertEquals(-120000.0, torque())
        assertEquals(120000.0, torque(dir = -1.0))
        assertEquals(torque(), torque(count = 8))
        assertEquals(torque(), torque(count = 8, load = 100000.0))
        assertEquals(-30000.0, torque(power = 10000.0))
        assertTrue(torque(spin = 0.4) in -60000.0..-1.0)
        assertTrue(torque(load = 100.0) in -20000.0..-1.0)
    }

    @Test fun onlyOpposingWallsWithDrivenDownwardTreadCanHelp() {
        for (value in listOf(torque(count = 0), torque(spin = 0.0), torque(spin = -2.0), torque(arm = -2.0),
            torque(normal = nose), torque(normal = Vec3(1.0, 0.0, 0.0)), torque(normal = Vec3(0.0, 0.6, -0.8)),
            torque(supported = false), torque(pedal = 0.0), torque(brake = true), torque(power = 0.0),
            torque(pitchRate = -0.9), torque(speed = 4.0))) assertEquals(0.0, value, 1e-8)
    }
}
