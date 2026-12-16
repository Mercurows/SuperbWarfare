package com.atsuishio.superbwarfare.physics.wheeled

import com.atsuishio.superbwarfare.physics.tracked.CompiledTerrain
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.tan

/** Frame: +X left, +Z forward; a positive steering angle turns left. */
class WheeledKinematicsTest {
    private fun axles(vararg z: Double) = z.flatMap { listOf(WheelPlanPoint(1.0, it), WheelPlanPoint(-1.0, it)) }

    @Test
    fun steadyUphillDriveSuppliesTheSlipRequiredToHoldSpeed() {
        val dt = 1.0 / 60.0
        val tangentY = 1.0 / kotlin.math.sqrt(5.0)
        for (direction in listOf(-1.0, 1.0)) {
            val cruising = 10.0 * direction
            val target = drivenSurfaceSpeed(cruising, cruising, direction * tangentY, 9.81, 3.0, 6.0, dt)
            // Unit supported mass. Force equals viscous damping times target slip.
            val traction = (target - cruising) * WheeledTreeRuntime.DRIVE_SLIP_COMPLIANCE_GAIN / dt
            assertEquals(direction * 9.81 * tangentY, traction, 1e-8)
        }
    }

    @Test
    fun enteringASlopeWithUnchangedThrottleKeepsDrivingInEitherDirection() {
        val incline = 1.0 / kotlin.math.sqrt(5.0)
        for (sign in listOf(-1.0, 1.0)) {
            val speed = 9.0 * sign
            val target = drivenSurfaceSpeed(speed, sign * 10.0, sign * incline, 9.81, 3.0, 6.0, 1.0 / 60.0)
            assertTrue((target - speed) * sign > 0.0)
        }
    }

    @Test
    fun twoAxlesSteerTheFrontAndFourAxlesSteerTheFrontTwo() {
        val pickup = SteeringGeometry.of(axles(2.3, -1.8))!!
        val eightWheeler = SteeringGeometry.of(axles(-2.5, 0.6, 2.0, -1.1))!!

        assertEquals(setOf(0, 1), pickup.steered)
        assertEquals(-1.8, pickup.pivotZ, 1.0e-12)
        // Front-most axle (z = 2.0) and the second (z = 0.6), wherever they are listed.
        assertEquals(setOf(4, 5, 2, 3), eightWheeler.steered)
        assertEquals(-1.8, eightWheeler.pivotZ, 1.0e-12)
        assertNull(SteeringGeometry.of(axles(1.0)))
    }

    @Test
    fun steeredWheelsPointSquareToOneTurnCentre() {
        val wheels = axles(2.0, 0.6, -1.1, -2.5)
        val geometry = SteeringGeometry.of(wheels)!!
        for (lead in listOf(0.4, -0.4)) {
            val centres = geometry.steered.map {
                val angle = geometry.wheelAngle(wheels[it], lead)
                wheels[it].x + (wheels[it].z - geometry.pivotZ) / tan(angle)
            }
            val radius = (geometry.frontZ - geometry.pivotZ) / tan(lead)

            for (centre in centres) assertEquals(radius, centre, 1.0e-9)
        }
    }

    @Test
    fun straightAheadIsStraightAndAllWheelsRunAtOneSpeed() {
        val wheels = axles(2.3, -1.8)
        val geometry = SteeringGeometry.of(wheels)!!

        for (wheel in wheels) {
            assertEquals(0.0, geometry.wheelAngle(wheel, 0.0), 0.0)
            assertEquals(1.0, geometry.speedFactor(wheel, 0.0), 1.0e-12)
        }
    }

    @Test
    fun wheelSpeedsAreProportionalToTheirTurnRadius() {
        val wheels = axles(2.3, -1.8)
        val geometry = SteeringGeometry.of(wheels)!!
        val lead = 0.5
        val centreX = (geometry.frontZ - geometry.pivotZ) / tan(lead)

        for (wheel in wheels) {
            val radius = hypot(centreX - wheel.x, wheel.z - geometry.pivotZ)
            assertEquals(radius / abs(centreX), geometry.speedFactor(wheel, lead), 1.0e-9)
        }
    }

    @Test
    fun fullLockAtSpeedNeverAsksMoreThanTheAllowedCorneringAcceleration() {
        val base = 3.76
        val allowed = 6.7

        // Standing still the geometry does not limit the lock at all.
        assertEquals(Math.PI / 2.0, corneringSteerLimit(0.0, base, allowed), 1.0e-12)
        for (speed in listOf(2.0, 8.0, 19.0, 30.0)) {
            val radius = base / tan(corneringSteerLimit(speed, base, allowed))

            assertEquals(allowed, speed * speed / radius, 1.0e-9)
        }
    }

    @Test
    fun wheeledLocalTerrainBuildsRamps() {
        val policy = CompiledTerrain.compile(WheeledTerrain.DEFINITION)

        assertTrue(policy.rampsEnabled)
        assertEquals(1.0, policy.maxClimbM, 0.0)
        assertEquals(2.0, policy.stepM, 0.0)
        assertEquals(8, policy.verticalAboveBlocks)
        assertEquals(10, policy.verticalBelowBlocks)
    }

    @Test
    fun staticLoadsBalanceForceAndBothMoments() {
        // The FH-77BW's uneven axle spacing, with a centre of mass off the centroid.
        val wheels = listOf(4.72, -3.57, -5.64).flatMap {
            listOf(WheelPlanPoint(1.8, it), WheelPlanPoint(-1.8, it))
        }
        val weight = 255_000.0
        val loads = staticWheelLoads(wheels, weight, comX = 0.1, comZ = -0.3)

        assertEquals(weight, loads.sum(), 1.0e-6)
        assertEquals(0.1, wheels.indices.sumOf { loads[it] * wheels[it].x } / weight, 1.0e-9)
        assertEquals(-0.3, wheels.indices.sumOf { loads[it] * wheels[it].z } / weight, 1.0e-9)
        assertTrue(loads.all { it > 0.0 })
    }

    @Test
    fun aFarForwardCentreOfMassStillLeavesEveryWheelLoaded() {
        val wheels = axles(2.0, -2.0)
        val loads = staticWheelLoads(wheels, 40_000.0, comX = 0.0, comZ = 3.0)

        assertEquals(40_000.0, loads.sum(), 1.0e-6)
        assertTrue(loads.all { it > 0.0 })
    }

    @Test
    fun surfaceSpeedMovesByTheAccelerationLimitAndBrakesWhenSlowingOrReversing() {
        val dt = 1.0 / 60.0

        assertEquals(5.0 + 4.0 * dt, slewSurfaceSpeed(5.0, 19.0, 4.0, 7.0, dt), 1.0e-12)
        assertEquals(5.0 - 7.0 * dt, slewSurfaceSpeed(5.0, 0.0, 4.0, 7.0, dt), 1.0e-12)
        assertEquals(5.0 - 7.0 * dt, slewSurfaceSpeed(5.0, -10.0, 4.0, 7.0, dt), 1.0e-12)
        assertEquals(-5.0 - 4.0 * dt, slewSurfaceSpeed(-5.0, -10.0, 4.0, 7.0, dt), 1.0e-12)
        assertEquals(0.0, slewSurfaceSpeed(0.05, 0.0, 4.0, 7.0, dt), 1.0e-12)
    }

    @Test
    fun steeringAuthorityFallsWithSpeed() {
        assertEquals(1.0, steeringAuthority(0.0), 0.0)
        assertEquals(0.85, steeringAuthority(4.0), 1.0e-12)
        assertEquals(0.7, steeringAuthority(-8.0), 1.0e-12)
        assertEquals(0.2, steeringAuthority(60.0), 0.0)
    }

    @Test
    fun activeWheeledDrivePreventsPitchUpStallPitchDownSurgeAndWheelieFlip() {
        val dt = 1.0 / 60.0
        val slopeSin = 1.0 / kotlin.math.sqrt(5.0)
        val slopeCos = 2.0 / kotlin.math.sqrt(5.0)
        val cornerMass = 4000.0
        val sharedMass = cornerMass / slopeCos
        val staticImp = cornerMass * 9.81 * dt
        val boundNs = 1.18 * staticImp * 2.6
        val rollingNs = 0.015 * staticImp

        // 1. 进坡抬头导致轮底接触点比质心快 1.5 m/s：驱动目标必须高于 contactSpeed（杜绝抬头哑火输出负冲量）
        val pitchUp = computeActiveWheeledDriveRow(
            contactSpeed = 12.5,
            chassisSpeed = 11.0,
            baseForwardSpeed = 11.2,
            demand = 19.0,
            tangentY = slopeSin,
            hullForwardY = 0.25,
            normalY = slopeCos,
            gravity = 9.81,
            accel = 4.0,
            brake = 7.0,
            dt = dt,
            cornerMassKg = cornerMass,
            sharedMassKg = sharedMass,
            boundNs = boundNs,
            rollingBoundNs = rollingNs,
            staticImpulseNs = staticImp,
            onSlope = true,
            crestingUnload = false,
        )
        assertTrue(pitchUp.targetSpeedMps > 12.5, "pitch-up climb must keep target above contactSpeed, got ${pitchUp.targetSpeedMps}")
        assertTrue(pitchUp.upperBoundNs > sharedMass * (4.0 + 9.81 * slopeSin) * dt)

        // 2. 平地着陆低头（contactSpeed 比 chassisSpeed 慢 1.5 m/s）：单轮驱动冲量必须封顶在标定加速度附近，严禁飙满 1.18g
        val pitchDownFlat = computeActiveWheeledDriveRow(
            contactSpeed = 9.5,
            chassisSpeed = 11.0,
            baseForwardSpeed = 11.0,
            demand = 19.0,
            tangentY = 0.0,
            hullForwardY = -0.10,
            normalY = 1.0,
            gravity = 9.81,
            accel = 4.0,
            brake = 7.0,
            dt = dt,
            cornerMassKg = cornerMass,
            sharedMassKg = cornerMass,
            boundNs = boundNs,
            rollingBoundNs = rollingNs,
            staticImpulseNs = staticImp,
            onSlope = false,
            crestingUnload = false,
        )
        val equivAccel = pitchDownFlat.upperBoundNs / (cornerMass * dt)
        assertTrue(equivAccel in 4.0..4.6, "flat pitch-down landing must cap drive near 4 m/s^2, got $equivAccel")

        // 3. 连续斜坡匀速巡航（无俯仰差速）与原稳态抗重力滑移严格等价
        val steady = computeActiveWheeledDriveRow(
            contactSpeed = 8.0,
            chassisSpeed = 8.0,
            baseForwardSpeed = 8.0,
            demand = 8.0,
            tangentY = slopeSin,
            hullForwardY = slopeSin,
            normalY = slopeCos,
            gravity = 9.81,
            accel = 4.0,
            brake = 7.0,
            dt = dt,
            cornerMassKg = cornerMass,
            sharedMassKg = sharedMass,
            boundNs = boundNs,
            rollingBoundNs = rollingNs,
            staticImpulseNs = staticImp,
            onSlope = true,
            crestingUnload = false,
        )
        val expectedSlip = 9.81 * slopeSin * dt / (WheeledTreeRuntime.DRIVE_SLIP_COMPLIANCE_GAIN * slopeCos)
        assertEquals(8.0 + expectedSlip, steady.targetSpeedMps, 1e-9)

        // 4. 极端高仰角（>40°，sin = 0.65）触发防翘头保护：停止净加速叠加防止短轴距载具后空翻
        val highPitch = computeActiveWheeledDriveRow(
            contactSpeed = 4.0,
            chassisSpeed = 4.0,
            baseForwardSpeed = 4.0,
            demand = 16.0,
            tangentY = slopeSin,
            hullForwardY = 0.65,
            normalY = slopeCos,
            gravity = 9.81,
            accel = 4.0,
            brake = 7.0,
            dt = dt,
            cornerMassKg = cornerMass,
            sharedMassKg = sharedMass,
            boundNs = boundNs,
            rollingBoundNs = rollingNs,
            staticImpulseNs = staticImp,
            onSlope = true,
            crestingUnload = false,
        )
        assertTrue(highPitch.upperBoundNs < pitchUp.upperBoundNs * 0.55, "high pitch must attenuate wheelie thrust")

        // 5. 明显超速时恢复双边全额发动机制动
        val overspeed = computeActiveWheeledDriveRow(
            contactSpeed = 22.0,
            chassisSpeed = 22.0,
            baseForwardSpeed = 22.0,
            demand = 19.0,
            tangentY = 0.0,
            hullForwardY = 0.0,
            normalY = 1.0,
            gravity = 9.81,
            accel = 4.0,
            brake = 7.0,
            dt = dt,
            cornerMassKg = cornerMass,
            sharedMassKg = cornerMass,
            boundNs = boundNs,
            rollingBoundNs = rollingNs,
            staticImpulseNs = staticImp,
            onSlope = false,
            crestingUnload = false,
        )
        assertEquals(-boundNs, overspeed.lowerBoundNs, 1e-9)
        assertEquals(boundNs, overspeed.upperBoundNs, 1e-9)
        assertTrue(overspeed.targetSpeedMps < 22.0)
    }
}
