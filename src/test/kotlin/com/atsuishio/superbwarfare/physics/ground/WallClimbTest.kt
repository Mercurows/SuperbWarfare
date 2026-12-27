package com.atsuishio.superbwarfare.physics.ground

import com.atsuishio.superbwarfare.physics.water.AmphibiousWaterController
import com.atsuishio.superbwarfare.physics.water.AmphibiousWaterInput
import com.atsuishio.superbwarfare.physics.water.AmphibiousWaterSpec
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WallClimbTest {
    private val nose = Vec3(0.0, 0.0, 1.0)
    private val dt = 1.0 / 60.0
    private val drive = GroundTransmission(GroundTransmissionResolver.resolve(null, 10000.0, 0.35, true,
        defaultMaxForwardSpeedMps = 18.0, defaultMaxReverseSpeedMps = 8.0))
    private val tx = drive.step(GroundTransmissionInput(1.0, 0.0, false, true, 0.0, 0.0, 1.0, dt))
        .copy(gear = 1, effectiveThrottle = 1.0, maxDriveForceN = 40000.0)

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

    @Test fun shoreGripRelaxesPitchAndAddsLiftOnlyWhileBuoyant() {
        val points = listOf(Vec3.ZERO, Vec3(1.0, 0.0, 2.0), Vec3(-1.0, 0.0, 2.0),
            Vec3(1.0, 0.0, -2.0), Vec3(-1.0, 0.0, -2.0))
        val input = AmphibiousWaterInput().apply { waterSurfaceY.fill(1.0); refreshHasWater() }
        for (tracked in listOf(false, true)) {
            val spec = AmphibiousWaterSpec("test", points, 1.0, 4.0, 2.0, 1.0, tracked)
            fun water(lift: Double, y: Double = 0.0, vy: Double = 0.0) = AmphibiousWaterController(spec).step(
                input, 0.0, y, 0.0, Quaternionf().rotateX(-0.1f), 0.0, vy, 0.0, 0.0, 0.0, 0.0,
                10000.0, 9.81, 30000.0, 30000.0, 30000.0, 1.0, 0.0, true, false, false, dt, lift)
            val free = water(0.0)
            val bank = water(20000.0)
            assertTrue(bank.floating)
            assertEquals(20000f, bank.forceWorld.y - free.forceWorld.y, 0.02f)
            assertTrue(bank.torqueWorld.x < free.torqueWorld.x)
            assertEquals(water(0.0, vy = 2.0).forceWorld.y, water(20000.0, vy = 2.0).forceWorld.y)
            assertEquals(water(0.0, y = 1.0).forceWorld.y, water(20000.0, y = 1.0).forceWorld.y)
        }
    }

    private fun torque(dir: Double = 1.0, spin: Double = dir * 2, normal: Vec3 = nose.scale(-dir),
                       arm: Double = dir * 3, count: Int = 1, load: Double = 1000.0, pitchRate: Double = 0.0,
                       supported: Boolean = true, pedal: Double = dir, power: Double = 40000.0, speed: Double = 0.0,
                       brake: Boolean = false): Double {
        val climb = WallClimb()
        val out = tx.copy(gear = dir.toInt(), effectiveThrottle = dir, maxDriveForceN = power, reversingBrake = brake)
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
