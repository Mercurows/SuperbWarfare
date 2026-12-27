package com.atsuishio.superbwarfare.physics.ground

import kotlin.math.abs
import kotlin.math.sin
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GroundDriveControllerTest {
    @Test fun movingCarsSteerFasterWithoutBoostingStationaryOrFloatingSteering() {
        val car = tank.copy(tracked = false, steeringResponseSeconds = .2)
        fun response(input: GroundDriveInput) = GroundDriveController(car).step(input.copy(steer = 1.0)).steering
        val idle = response(forward)
        assertEquals(idle, response(floating.copy(forwardSpeedMps = 10.0)), 1e-9)
        for (speed in listOf(10.0, -6.0)) {
            assertTrue(response(forward.copy(forwardSpeedMps = speed)) > idle * 1.4)
        }
    }

    private val tank = GroundDriveConfig(massKg = 70000.0, tracked = true, acceleration = 3.2,
        maxForwardSpeedMps = 20.5, maxReverseSpeedMps = 8.0, wadingDepth = 1.5)
    private val amphibian = tank.copy(buoyancy = 2.1, maxWaterSpeed = 4.0, waterAcceleration = 1.2, wadingDepth = -1.0)
    private val forward = GroundDriveInput(1.0, 0.0, false, true, 0.0, 0.0, dt = 0.01)
    private val floating = forward.copy(groundedFraction = 0.0, groundSupport = 0.0,
        water = GroundWaterState(immersion = 0.5, floatSupport = 1.0, depthM = 1.0))

    private fun settle(input: GroundDriveInput, spec: GroundDriveConfig = tank): GroundDriveOutput {
        val controller = GroundDriveController(spec)
        repeat(500) { controller.step(input) }
        return controller.step(input)
    }

    @Test fun `uphill reserve holds cruise and permits a standing start on stair grades`() {
        for (spec in listOf(tank, tank.copy(massKg = 2500.0, tracked = false, traction = .85))) {
            val weight = spec.massKg * spec.gravity
            for (degrees in listOf(10.0, 20.0, 30.0, 45.0)) {
                val grade = sin(Math.toRadians(degrees))
                val resistance = weight * (grade + if (spec.tracked) .02 else .012)
                for (initial in listOf(0.0, 20.0)) {
                    val controller = GroundDriveController(spec)
                    var speed = initial
                    if (initial > 0) repeat(300) { controller.step(forward.copy(forwardSpeedMps = speed)) }
                    repeat(1800) {
                        val out = controller.step(forward.copy(forwardSpeedMps = speed, forwardSlopeSin = grade,
                            gripLimitN = weight * 1.2))
                        assertTrue(out.driveForceN <= weight * 1.2)
                        assertTrue(out.targetSpeedMps <= spec.maxForwardSpeedMps)
                        // Model the motor's speed limit and the work needed against grade and rolling drag.
                        val acceleration = (out.driveForceN - resistance) / spec.massKg
                        speed = (speed + acceleration * forward.dt).coerceAtMost(out.targetSpeedMps)
                        if (initial > 0) assertTrue(speed > initial * .95)
                    }
                    assertTrue(speed >= spec.maxForwardSpeedMps * .95)
                }
            }
        }
    }

    @Test fun `stair contact boosts only supported powered motion in the requested direction`() {
        val step = forward.copy(stepContact = 1.0)
        assertTrue(settle(step).driveForceN > settle(forward).driveForceN * 1.7)
        val braking = settle(step.copy(brake = true))
        assertEquals(1.0, braking.brakeStrength, 1e-9)
        assertTrue(braking.driveForceN > 0.0)
        assertEquals(0.0, settle(step.copy(powered = false)).driveForceN)
        assertEquals(0.0, settle(step.copy(groundSupport = 0.0)).climb)
        val reverse = forward.copy(throttle = -1.0, forwardSpeedMps = -7.0, forwardSlopeSin = -.707)
        assertTrue(settle(reverse).driveForceN > tank.massKg * tank.gravity * .72)
        assertEquals(0.0, settle(reverse.copy(forwardSlopeSin = .707)).climb)
    }

    @Test fun tiltedTracksRetainLaunchTorqueUntilMovingDownhill() {
        for (direction in listOf(-1.0, 1.0)) {
            val flat = forward.copy(throttle = direction, groundSupport = .5, groundedFraction = .5)
            val tilted = flat.copy(forwardSlopeSin = -.707 * direction)
            assertEquals(settle(flat).driveForceN, settle(tilted).driveForceN, 1e-5)
            assertEquals(0.0, settle(tilted.copy(forwardSpeedMps = direction * 3.0)).driveForceN)
            val braking = settle(tilted.copy(brake = true))
            assertEquals(1.0, braking.brakeStrength, 1e-9)
            assertEquals(settle(flat).driveForceN, braking.driveForceN, 1e-5)
            assertEquals(0.0, settle(tilted.copy(gripLimitN = 0.0)).driveForceN)
        }
    }

    @Test fun `flat road remains power limited`() {
        for (speed in 1..20) {
            assertTrue(settle(forward.copy(forwardSpeedMps = speed.toDouble())).driveForceN *
                speed <= tank.ratedPowerW + 1e-6)
        }
        val launch = settle(forward)
        assertEquals(3.2, launch.driveForceN / tank.massKg - 0.02 * tank.gravity, 1e-5)
        assertTrue(settle(forward.copy(forwardSpeedMps = 20.5)).driveForceN < launch.driveForceN * 0.1)
    }

    @Test fun releasingThrottleRetardsBothDirectionsAndResistsDownhillRoll() {
        for (tracked in listOf(true, false)) {
            val spec = tank.copy(tracked = tracked)
            val coast = forward.copy(throttle = 0.0, forwardSpeedMps = 8.0)
            val flat = settle(coast, spec).engineBrakeForceN
            assertTrue(flat >= spec.massKg * 1.8)
            assertEquals(flat, settle(coast.copy(forwardSpeedMps = -8.0), spec).engineBrakeForceN)
            assertTrue(settle(coast.copy(forwardSlopeSin = -0.3), spec).engineBrakeForceN > flat)
        }
    }

    @Test fun `descent limits overspeed through the brakes rather than clipping velocity`() {
        val descent = forward.copy(forwardSpeedMps = 21.0, forwardSlopeSin = -0.4)
        val out = settle(descent)
        assertEquals(0.0, out.driveForceN)
        assertTrue(out.engineBrakeForceN > tank.massKg * tank.gravity * 0.4)
        assertTrue(out.engineBrakeForceN <= tank.massKg * tank.brakePower)
        assertEquals(0.0, settle(descent.copy(forwardSpeedMps = 17.0)).engineBrakeForceN)
        assertEquals(0.0, settle(descent.copy(powered = false)).engineBrakeForceN)
    }

    @Test fun `direction change brakes until nearly stopped and uses reverse slope and speed`() {
        val drive = GroundDriveController(tank)
        repeat(200) { drive.step(forward) }
        val reverse = forward.copy(throttle = -1.0, forwardSpeedMps = 8.0)
        val braking = drive.step(reverse)
        assertTrue(braking.reversingBrake)
        assertEquals(0.0, braking.driveForceN)
        assertFalse(drive.step(reverse.copy(forwardSpeedMps = 0.1)).reversingBrake)
        val climbing = settle(reverse.copy(forwardSpeedMps = -1.0, forwardSlopeSin = -0.3))
        assertEquals(-8.0, climbing.targetSpeedMps, 1e-5)
        assertTrue(climbing.driveForceN > settle(forward).driveForceN)
    }

    @Test fun wheelDirectionChangesRampBrakingAndKeepTyresRollingUntilNearlyStopped() {
        val car = GroundDriveConfig(massKg = 2200.0, brakePower = 9.0)
        for (direction in listOf(-1.0, 1.0)) for (hz in listOf(30, 60, 100)) {
            val controller = GroundDriveController(car)
            val initial = forward.copy(throttle = direction, forwardSpeedMps = 8.0 * direction, dt = 1.0 / hz)
            repeat(hz) { controller.step(initial) }
            var speed = initial.forwardSpeedMps
            var steps = 0
            while (abs(speed) > .15 && steps < hz * 4) {
                val out = controller.step(initial.copy(throttle = -direction, forwardSpeedMps = speed))
                assertTrue(out.reversingBrake)
                assertEquals(0.0, out.driveForceN)
                assertTrue(out.brakeDecelMps2 in 0.0..4.2)
                if (steps == 0) assertTrue(out.brakeDecelMps2 < 1.2)
                if (abs(speed) > 1.0) {
                    val tread = GroundRolling.motorTarget(speed, 0.0, initial.dt, out.brakeDecelMps2)
                    assertTrue(tread * direction in abs(speed) * .65..abs(speed))
                }
                speed -= direction * out.brakeDecelMps2 * initial.dt
                steps++
            }
            assertTrue(abs(speed) <= .15)
            val shifted = controller.step(initial.copy(throttle = -direction, forwardSpeedMps = speed))
            assertFalse(shifted.reversingBrake)
            assertTrue(shifted.targetSpeedMps * direction < 0.0)
            assertTrue(shifted.driveForceN > 0.0)
        }
    }

    @Test fun lowSpeedLaunchNeverExceedsNeutralPivotDifferential() {
        for (direction in listOf(-1.0, 1.0)) {
            val turn = forward.copy(throttle = 0.0, steer = direction)
            val spec = tank.copy(pivotSpeedMps = 3.5, acceleration = 8.7)
            val controller = GroundDriveController(spec)
            val coasting = GroundDriveController(spec)
            repeat(300) { controller.step(turn) }
            val pivot = controller.step(turn).pivotSpeedMps
            assertEquals(.70 * spec.pivotSpeedMps, pivot, 1e-8)
            for (i in 0..120) {
                val speed = i * direction / 36.0
                val moving = turn.copy(throttle = direction, forwardSpeedMps = speed)
                val out = controller.step(moving)
                assertTrue(abs(out.steering * out.pivotSpeedMps) <= pivot)
                assertEquals(out.pivotSpeedMps, coasting.step(moving.copy(throttle = 0.0)).pivotSpeedMps)
            }
            assertEquals(.82 * spec.pivotSpeedMps, settle(turn.copy(forwardSpeedMps = 15 * direction), spec).pivotSpeedMps, 1e-8)
            val afloat = floating.copy(throttle = 0.0, steer = direction)
            assertEquals(.70 * direction, settle(afloat, amphibian).waterSteer, 1e-8)
        }
    }

    @Test fun releasingSteeringQuicklyRemovesDifferentialAndOpposesResidualYaw() {
        for (direction in listOf(-1.0, 1.0)) for (throttle in listOf(0.0, 1.0)) {
            val controller = GroundDriveController(tank)
            val input = forward.copy(throttle = throttle)
            repeat(100) { controller.step(input.copy(steer = direction)) }
            repeat(10) { controller.step(input) }
            assertTrue(abs(controller.step(input).steering) < .05)
            repeat(20) { controller.step(input) }
            assertEquals(0.0, controller.step(input).steering)
            val brake = GroundRolling.trackTurnAcceleration(0.0, direction, tank.gravity)
            assertTrue(brake * direction < -6.0)
            assertTrue(GroundRolling.trackTurnAcceleration(direction, 1.2 * direction, tank.gravity) * direction < 0.0)
        }
    }

    @Test fun wheeledWaterSteeringRequiresActualLongitudinalMotion() {
        val car = amphibian.copy(tracked = false)
        val turn = floating.copy(steer = 1.0, throttle = 0.0)
        assertEquals(0.0, settle(turn, car).waterSteer)
        assertEquals(0.0, settle(turn.copy(water = turn.water.copy(forwardSpeedMps = 2.0)), car).waterSteer)
        assertEquals(settle(floating, car).waterForceN, settle(floating.copy(steer = 1.0), car).waterForceN)
        for (direction in listOf(-1.0, 1.0)) {
            assertEquals(0.0, settle(turn.copy(throttle = direction), car).waterSteer)
            assertTrue(settle(turn.copy(forwardSpeedMps = direction * .5), car).waterSteer in .01.. .99)
            assertEquals(1.0, settle(turn.copy(forwardSpeedMps = direction * 2.0), car).waterSteer, 1e-8)
        }
    }

    @Test fun movingTracksBrakeAndTurnTogetherAboveTenKmh() {
        for (direction in listOf(-1.0, 1.0)) {
            val controller = GroundDriveController(tank)
            val input = forward.copy(throttle = 0.0, steer = direction, forwardSpeedMps = 12.5)
            repeat(14) { controller.step(input) }
            val out = controller.step(input)
            val diff = out.steering * out.pivotSpeedMps
            assertTrue(diff * direction > tank.pivotSpeedMps * 0.6)
            assertTrue(GroundRolling.trackTurnAcceleration(diff, 0.0, tank.gravity) * direction > 3.0)
            assertEquals(0.0, GroundRolling.trackTurnAcceleration(diff, diff, tank.gravity))
            for (speed in listOf(12.5, -6.0)) {
                val brake = GroundRolling.trackTransitionAcceleration(tank, out, speed, 0.0, direction)
                assertTrue(brake * speed < 0.0 && abs(brake) > 4.0)
                assertEquals(0.0, abs(GroundRolling.trackTransitionAcceleration(tank, out, speed, 0.0, 0.0)))
            }
        }
    }

    @Test fun pivotLaunchesInEitherGearWithSteeringHeldOrReleased() {
        for (gear in listOf(-1.0, 1.0)) for (steer in listOf(0.0, 1.0)) {
            val controller = GroundDriveController(tank)
            repeat(100) { controller.step(forward.copy(throttle = 0.0, steer = 1.0)) }
            val input = forward.copy(throttle = gear, steer = steer)
            repeat(9) { controller.step(input) }
            val out = controller.step(input)
            val push = GroundRolling.trackTransitionAcceleration(tank, out, 0.0, tank.pivotSpeedMps, steer)
            assertTrue(push * gear > tank.acceleration * 0.6)
            assertEquals(0.0, GroundRolling.trackTransitionAcceleration(tank, out, 0.0, 0.0, steer))
            val braking = controller.step(input.copy(brake = true))
            assertEquals(0.0, GroundRolling.trackTransitionAcceleration(tank, braking, 0.0, tank.pivotSpeedMps, steer))
        }
    }

    @Test fun `pivot draws power but cannot exceed tire grip or operate without power`() {
        val pivot = forward.copy(throttle = 0.0, steer = -1.0, gripLimitN = 12000.0)
        val out = settle(pivot)
        assertEquals(12000.0, out.driveForceN)
        assertTrue(out.pivotSpeedMps > 0.0 && out.engineLoad > 0.0)
        assertEquals(0.0, settle(pivot.copy(powered = false)).driveForceN)
        assertEquals(0.0, settle(pivot.copy(brake = true)).driveForceN)
        assertEquals(0.0, settle(pivot, tank.copy(tracked = false)).driveForceN)
    }

    @Test fun `power budget is shared in shallows and propeller never brakes a climbing vehicle`() {
        val power = amphibian.massKg * amphibian.maxForwardSpeedMps * amphibian.acceleration * 0.4
        val wet = floating.water.copy(forwardSpeedMps = 3.0, dragN = 2e6)
        for (i in 0..10) {
            val support = i / 10.0
            val out = settle(floating.copy(groundSupport = support, groundedFraction = support,
                forwardSpeedMps = 12.0, water = wet), amphibian)
            assertTrue(12.0 * out.driveForceN + 3.0 * out.waterForceN <= power + 1e-5)
            assertTrue(out.engineLoad in 0.0..1.0 && out.engineRev in 0.0..1.0)
            if (i == 0) assertEquals(0.0, out.driveForceN)
            if (i == 10) assertEquals(0.0, out.waterForceN)
        }
        val climbing = settle(forward.copy(groundSupport = 0.6, forwardSpeedMps = 6.0,
            forwardSlopeSin = 0.3, water = wet.copy(forwardSpeedMps = 6.0)), amphibian)
        assertTrue(climbing.driveForceN > 0.0)
        assertEquals(0.0, climbing.waterForceN)
    }

    @Test fun `water propulsion needs power and immersion and is independent from buoyancy`() {
        assertEquals(0.0, settle(forward, amphibian).waterForceN)
        assertEquals(0.0, settle(floating, tank).waterForceN)
        assertEquals(0.0, settle(floating.copy(powered = false), amphibian).waterForceN)
        assertEquals(0.0, settle(floating.copy(throttle = 0.0), amphibian).waterForceN)
        assertTrue(settle(floating.copy(steer = 1.0), amphibian).waterSteer > 0.0)
        assertTrue(settle(floating, amphibian).waterForceN > 0.0)
        assertTrue(settle(floating.copy(throttle = -1.0), amphibian).waterForceN < 0.0)
        val overturned = floating.copy(water = floating.water.copy(propulsionScale = 0.0), steer = 1.0)
        assertEquals(0.0, settle(overturned, amphibian).waterForceN)
        assertEquals(0.0, settle(overturned, amphibian).waterSteer)
    }

    @Test fun `brief splash is tolerated and a drowned engine must drain before restart`() {
        val deep = forward.copy(water = GroundWaterState(1.0, 0.25, 4.0))
        val drive = GroundDriveController(tank)
        repeat(20) { assertFalse(drive.step(deep).flooded) }
        repeat(100) { drive.step(deep) }
        assertTrue(drive.step(deep).flooded)
        assertEquals(0.0, drive.step(deep).driveForceN)
        repeat(70) { assertTrue(drive.step(forward.copy(powered = false)).flooded) }
        repeat(150) { drive.step(forward.copy(powered = false)) }
        assertTrue(drive.step(forward).driveForceN > 0.0)
        assertEquals(0.0, settle(deep, tank.copy(wadingDepth = -1.0)).flooding)
    }

    @Test fun `input smoothing uses elapsed seconds rather than number of steps`() {
        fun sample(rate: Int): Double {
            val drive = GroundDriveController(tank)
            val input = forward.copy(dt = 1.0 / rate)
            repeat(rate / 2 - 1) { drive.step(input) }
            return drive.step(input).effectiveThrottle
        }
        assertTrue(abs(sample(20) - sample(120)) < 1e-8)
    }

    @Test fun `space brake ramps linearly to lock without losing throttle`() {
        val car = GroundDriveConfig(massKg = 2200.0, maxForwardSpeedMps = 30.0, acceleration = 4.0, tracked = false)
        val dt = BRAKE_RAMP_SECONDS / 100.0
        val driving = GroundDriveInput(1.0, 0.0, brake = false, powered = true,
            forwardSpeedMps = 8.0, forwardSlopeSin = 0.0, dt = dt)
        val controller = GroundDriveController(car)
        repeat(400) { controller.step(driving) }
        val before = controller.step(driving)
        assertEquals(0.0, before.brakeStrength)

        val pressed = driving.copy(brake = true)
        val first = controller.step(pressed)
        assertEquals(dt / BRAKE_RAMP_SECONDS, first.brakeStrength, 1e-9)
        // 同一时刻不按制动的对照组：油门与驱动力必须完全一致。
        val twin = GroundDriveController(car)
        repeat(401) { twin.step(driving) }
        val withoutBrake = twin.step(driving)
        assertEquals(withoutBrake.effectiveThrottle, first.effectiveThrottle, 1e-9)
        assertEquals(withoutBrake.driveForceN, first.driveForceN, 1e-6)
        assertFalse(first.brakeLocked)

        repeat(48) { controller.step(pressed) }
        val half = controller.step(pressed)
        assertEquals(0.5, half.brakeStrength, 1e-9)
        assertFalse(half.brakeLocked)

        repeat(49) { controller.step(pressed) }
        val full = controller.step(pressed)
        assertEquals(1.0, full.brakeStrength, 1e-9)
        assertTrue(full.brakeLocked)
        assertTrue(full.effectiveThrottle > 0.99)
        assertTrue(full.driveForceN > 0.0)

        val released = controller.step(driving)
        assertEquals(0.0, released.brakeStrength)
        assertFalse(released.brakeLocked)

        val parked = controller.step(driving.copy(parkingBrake = true))
        assertEquals(0.0, parked.brakeStrength)
        assertFalse(parked.brakeLocked)
    }
}
