package com.atsuishio.superbwarfare.physics.ground

import com.atsuishio.superbwarfare.data.vehicle.subdata.OBBInfo
import com.atsuishio.superbwarfare.physics.VehiclePhysicsSettings
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class RunningGearSpinTest {
    private val dt = 1.0 / 60

    @Test fun suspendedPickupOnlyDrivesRearAxle() {
        for (suffix in listOf("", "_hmg", "_rocket", "_tow")) {
            val path = "/data/superbwarfare/sbw/vehicles/sodayo_pick_up$suffix.json"
            val text = checkNotNull(javaClass.getResourceAsStream(path)).bufferedReader().use { it.readText() }
            val vehicle = Json.parseToJsonElement(text).jsonObject
            val physics = vehicle.getValue("Physics").jsonObject
            val layout = Json { ignoreUnknownKeys = true }.decodeFromJsonElement<VehiclePhysicsSettings>(physics).wheelDrive
            val boxes = Json.decodeFromJsonElement<List<OBBInfo>>(vehicle.getValue("OBB"))
            val config = Json.decodeFromJsonElement<GroundTransmissionConfig>(physics.getValue("Transmission"))
            val tx = GroundTransmission(GroundTransmissionResolver.resolve(config, 2000.0, 0.4, false,
                defaultMaxForwardSpeedMps = 30.0, defaultMaxReverseSpeedMps = 15.0))
            for (side in listOf("L", "R")) for (front in listOf(true, false)) {
                val bone = "obb_wheel$side" + if (front) "0Turn" else "1"
                val driven = layout.drives(front, boxes.single { it.bone == bone }.driven)
                val wheel = RunningGearSpin()
                repeat(60) {
                    val out = tx.step(GroundTransmissionInput(1.0, 0.0, false, true, 0.0, 0.0, 0.0, dt))
                    val shaft = if (driven) out.shaftSpeed(0.4) else 0.0
                    wheel.step(0.0, false, shaft, out.effectiveThrottle, false, dt)
                }
                if (front) assertEquals(0.0, wheel.speed) else assertTrue(wheel.speed > 1.0)
                assertEquals(0f, wheel.slipGain)
            }
        }
    }

    @Test fun blockedTrackSpinsInGearAndOnlyScrubsOnSupportedSide() {
        for (direction in listOf(-1.0, 1.0)) {
            val tx = GroundTransmission(GroundTransmissionResolver.resolve(null, 30000.0, 0.35, true,
                defaultMaxForwardSpeedMps = 18.0, defaultMaxReverseSpeedMps = 8.0))
            val belt = RunningGearSpin()
            repeat(60) {
                val out = tx.step(GroundTransmissionInput(direction, 0.0, false, true, 0.0, 0.0, 0.5, dt))
                belt.step(0.0, true, out.shaftSpeed(0.35), abs(out.effectiveThrottle), false, dt)
            }
            assertTrue(belt.speed * direction > 0.3)
            assertTrue(belt.slipGain > 0f)
            belt.step(0.0, false, direction, 1.0, false, dt)
            assertEquals(0f, belt.slipGain)
            assertEquals(0.0, belt.step(0.0, false, direction, 1.0, true, dt))
        }
    }

    @Test fun freeWheelCoastsInAirAndRecouplesToRelativeRoadSpeed() {
        val wheel = RunningGearSpin()
        wheel.step(8.0, true, 0.0, 0.0, false, dt)
        repeat(30) { wheel.step(0.0, false, 0.0, 0.0, false, dt) }
        assertTrue(wheel.speed in 3.0..4.0)
        assertEquals(-2.0, wheel.step(-2.0, true, 0.0, 0.0, false, dt))
        assertEquals(0f, wheel.slipGain)
    }

    @Test fun ordinaryLaunchAndCruiseDoNotSqueal() {
        val wheel = RunningGearSpin()
        repeat(120) {
            val road = minOf(4.0, it * dt * 4)
            assertEquals(road, wheel.step(road, true, 4.0, 1.0, false, dt))
            assertEquals(0f, wheel.slipGain)
        }
        repeat(60) {
            assertEquals(3.0, wheel.step(3.0, true, 4.0, 1.0, false, dt, differentialSpeed = 4.0))
            assertEquals(0f, wheel.slipGain)
        }
    }

    @Test fun engineRevsHigherOnlyAfterSustainedLossOfDriveContact() {
        val tx = GroundTransmission(GroundTransmissionResolver.resolve(null, 2000.0, 0.4, false,
            defaultMaxForwardSpeedMps = 30.0, defaultMaxReverseSpeedMps = 15.0))
        val stalled = GroundTransmissionInput(1.0, 0.0, false, true, 0.0, 0.0, 1.0, dt)
        repeat(60) { tx.step(stalled) }
        val loaded = tx.engineRpm
        val air = stalled.copy(groundedFraction = 0.0)
        repeat(3) { tx.step(air) }
        assertEquals(loaded, tx.engineRpm, 1.0)
        repeat(57) { tx.step(air) }
        assertTrue(tx.engineRpm > loaded * 1.5)
        repeat(60) { tx.step(stalled) }
        assertEquals(loaded, tx.engineRpm, 1.0)
    }
}
