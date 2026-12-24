package com.atsuishio.superbwarfare.physics.ground

import com.atsuishio.superbwarfare.data.vehicle.subdata.OBBInfo
import com.atsuishio.superbwarfare.physics.VehiclePhysicsSettings
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GroundContactBudgetTest {
    @Test fun suspendedPickupOnlyDrivesRearAxle() {
        for (suffix in listOf("", "_hmg", "_rocket", "_tow")) {
            val path = "/data/superbwarfare/sbw/vehicles/sodayo_pick_up$suffix.json"
            val text = checkNotNull(javaClass.getResourceAsStream(path)).bufferedReader().use { it.readText() }
            val vehicle = Json.parseToJsonElement(text).jsonObject
            val physics = vehicle.getValue("Physics").jsonObject
            val layout = Json { ignoreUnknownKeys = true }.decodeFromJsonElement<VehiclePhysicsSettings>(physics).wheelDrive
            val boxes = Json.decodeFromJsonElement<List<OBBInfo>>(vehicle.getValue("OBB"))
            for (side in listOf("L", "R")) for (front in listOf(true, false)) {
                val bone = "obb_wheel$side" + if (front) "0Turn" else "1"
                val driven = layout.drives(front, boxes.single { it.bone == bone }.driven)
                val budget = GroundContactBudget(1, 10000.0, 1f)
                budget.record(0, driven, 0.0, 0.0, 0.0, 0.0)
                assertEquals(!front, budget.driveN(0, 1000.0) > 0.0)
            }
        }
    }

    @Test fun tractionFollowsSupportedDrivenWheelsOnly() {
        val budget = GroundContactBudget(4, 10000.0, 1f)
        budget.record(0, false, 1000.0, 0.5, 0.0, 0.0)
        budget.record(1, true, 3000.0, 0.0, 0.0, 0.0)
        budget.record(2, true, 1000.0, 0.5, 0.0, 0.0)
        budget.record(3, true, 0.0, 0.0, 0.0, 0.0)
        assertEquals(0.5, budget.support)
        assertEquals(0.2, budget.slopeSin)
        assertEquals(4000.0, budget.gripLimitN)
        assertEquals(0.0, budget.driveN(0, 2000.0))
        assertEquals(1500.0, budget.driveN(1, 2000.0))
        assertEquals(500.0, budget.driveN(2, 2000.0))
        assertEquals(0.0, budget.driveN(3, 2000.0))
        assertEquals(2000.0, (0..3).sumOf { budget.brakeN(it, 2000.0) })
    }

    @Test fun stairGripUsesLoadedDrivenAxlesAndRespectsDirection() {
        val budget = GroundContactBudget(3, 10000.0, 1f)
        budget.record(0, false, 3000.0, 0.0, 0.0, 0.0)
        budget.record(1, true, 4000.0, 0.0, 0.0, 0.0)
        budget.record(2, true, 0.0, 0.0, 0.0, 0.0)
        budget.prepareClimb(-1.0, 0.0, 1.0)
        assertEquals(0.0, budget.stepContact)
        assertEquals(4000.0, budget.gripLimitN)
        budget.prepareClimb(1.0, 0.0, 1.0)
        assertEquals(1.0, budget.stepContact)
        assertEquals(0.0, budget.driveN(0, 8000.0))
        assertEquals(8000.0, budget.driveN(1, 8000.0))
        assertEquals(0.0, budget.driveN(2, 8000.0))
        budget.clear()
        budget.record(1, true, 4000.0, 0.0, 0.0, 0.0)
        budget.prepareClimb(1.0, .707, 0.0)
        assertEquals(.707, budget.driveSlope)
        assertEquals(0.0, budget.stepContact)
    }

    @Test fun freeSpinIsLimitedAndNeverPreservedAfterLanding() {
        val budget = GroundContactBudget(2, 10000.0, 1f)
        repeat(2) { budget.record(it, true, 0.0, 0.0, 0.0, 1.0) }
        assertEquals(0.0, budget.support)
        assertTrue(budget.driveN(0, 10000.0) in 1.0..150.0)
        budget.clear()
        budget.record(0, true, 1000.0, 0.0, 1.0, 1.0)
        budget.record(1, true, 0.0, 0.0, 0.0, 1.0)
        assertEquals(0.0, budget.driveN(1, 10000.0))
        assertEquals(1000.0, budget.driveN(0, 10000.0))
    }

    @Test fun counterRotatingTracksDoNotTriggerWheelspinReduction() {
        val budget = GroundContactBudget(2, 10000.0, 1f)
        budget.record(0, true, 5000.0, 0.0, -2.0, -2.0)
        budget.record(1, true, 5000.0, 0.0, 2.0, 2.0)
        assertEquals(10000.0, budget.gripLimitN)
        budget.clear()
        budget.record(0, true, 5000.0, 0.0, -2.0, -8.0)
        budget.record(1, true, 5000.0, 0.0, 2.0, 2.0)
        assertTrue(budget.gripLimitN < 6000.0)
        assertTrue(budget.driveN(0, 4000.0) < budget.driveN(1, 4000.0))
        assertEquals(4000.0, (0..1).sumOf { budget.driveN(it, 4000.0) }, 1e-8)
    }
}
