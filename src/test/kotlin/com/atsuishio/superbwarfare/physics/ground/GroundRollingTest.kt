package com.atsuishio.superbwarfare.physics.ground

import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelSide
import com.atsuishio.superbwarfare.physics.VehiclePhysicsRenderState
import com.atsuishio.superbwarfare.physics.WheelRenderState
import org.joml.Vector3d
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class GroundRollingTest {
    private val forward = Vector3d(0.0, 0.0, 1.0)
    private val left = Vector3d(1.0, 0.0, 0.0)

    @Test fun `rolling distance ignores suspension and side slip at any step rate`() {
        for (rate in listOf(20, 60, 120)) for (speed in listOf(-10.0, 0.0, 15.0)) {
            val hub = HubOdometer()
            val travel = (0..rate).sumOf { index ->
                val t = index.toDouble() / rate
                hub.advance(200.0 + t * 3, 5.0 + 0.1 * sin(t * 10), -32.0 + t * speed, forward, left, 0.0)
            }
            assertEquals(speed, travel, 1e-9)
        }
    }

    @Test fun `front wheel measures along its steered tangent`() {
        val hub = HubOdometer()
        val steer = PI / 6
        hub.advance(0.0, 0.0, 0.0, forward, left, steer)
        assertEquals(1.0, hub.advance(sin(steer), 0.1, cos(steer), forward, left, steer), 1e-9)
    }

    @Test fun `pivot travels opposite signed distances on two tracks`() {
        for (x in listOf(-1.5, 1.5)) {
            val hub = HubOdometer()
            val distance = (0..120).sumOf { i ->
                val yaw = PI * i / 240
                val f = Vector3d(forward).rotateY(yaw)
                val l = Vector3d(left).rotateY(yaw)
                hub.advance(x * l.x, 0.0, x * l.z, f, l, 0.0)
            }
            assertEquals(-x * PI / 2, distance, 0.0001)
        }
    }

    @Test fun `motor lead is bounded and still accelerates in both directions`() {
        for (sign in listOf(-1, 1)) {
            val start = GroundRolling.motorTarget(0.0, sign * 33.0, 1.0 / 60, 6.5)
            assertTrue(start * sign in 0.1..0.3)
            val fast = GroundRolling.motorTarget(sign * 16.0, sign * 33.0, 1.0 / 60, 6.5)
            assertTrue(fast * sign in 16.01..17.0)
            assertEquals(33.0 * sign, GroundRolling.motorTarget(32.99 * sign, 33.0 * sign, 0.02, 6.5))
        }
    }

    @Test fun `moving skid steer preserves differential under power or coasting`() {
        for (road in listOf(-6.0, 8.0, 17.0)) for (demand in listOf(0.0, if (road < 0) -8.0 else 20.5)) {
            val turn = 1.5
            val center = GroundRolling.trackCenter(road, demand, turn, 0.02, 3.2)
            assertTrue(center - turn < road && center + turn > road)
            assertTrue(abs(center - road) < 1.0)
            assertEquals(center, GroundRolling.trackCenter(road, demand, -turn, 0.02, 3.2))
        }
        assertEquals(0.0, GroundRolling.trackCenter(0.0, 0.0, 2.7, 0.02, 3.2))
    }

    @Test fun `steering reserves tyre grip and only releases track end scrub during turns`() {
        assertEquals(1.0, GroundRolling.corneringShare(20.0, 0.0, 3.0, 9.81))
        assertTrue(GroundRolling.corneringShare(10.0, 0.2, 3.0, 9.81) in 0.6..0.8)
        assertEquals(1f, GroundRolling.trackLateralScale(1.0, 0.0))
        assertTrue(GroundRolling.trackLateralScale(0.0, 1.0) > 0.85f)
        assertTrue(GroundRolling.trackLateralScale(1.0, 1.0) in 0.01f..0.15f)
        assertEquals(GroundRolling.trackLateralScale(-0.8, -0.3), GroundRolling.trackLateralScale(0.8, 0.3))
    }

    @Test fun movingTracksResistSideSlipWithoutBlockingPivotTurns() {
        assertTrue(GroundRolling.trackLateralScale(1.0, 1.0, 9.0) > 0.5f)
        assertTrue(GroundRolling.trackLateralScale(0.0, 1.0, -9.0) > 1f)
        assertEquals(0.0, GroundRolling.lateralAcceleration(2.0, 0.0, 9.81), 1e-8)
        var slip = 3.0
        repeat(30) { slip += GroundRolling.lateralAcceleration(slip, 1.0, 9.81) / 60 }
        assertTrue(slip in 0.0..0.5)
    }

    @Test fun parkingNeedsNoSpeedThreshold() {
        assertTrue(GroundRolling.parkingBrake(false, false))
        assertTrue(!GroundRolling.parkingBrake(true, false))
        assertTrue(!GroundRolling.parkingBrake(false, true))
    }

    @Test fun `wheel interpolation preserves more than half a revolution`() {
        fun state(spin: Float) = VehiclePhysicsRenderState(wheels = listOf(WheelRenderState(0, WheelSide.LEFT, spin = spin)))
        assertEquals(2f, state(0f).interpolate(state(4f), 0.5f).wheels.single().spin)
    }
}
