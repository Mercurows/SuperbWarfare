package com.atsuishio.superbwarfare.entity.vehicle

import com.atsuishio.superbwarfare.data.vehicle.subdata.TurretInfo
import com.atsuishio.superbwarfare.entity.vehicle.turret.VehicleTurretRuntime
import net.minecraft.nbt.CompoundTag
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class HandwheelControlTest {
    @Test fun reloadRestoresPoseAndBothIndependentServoTargets() {
        val turret = VehicleTurretRuntime(TurretInfo()) { error("No geometry needed") }
        turret.restoreHandwheelAngles(CompoundTag().apply {
            putFloat("Yaw", 8f)
            putFloat("Pitch", -22f)
        })
        with(turret) {
            assertEquals(listOf(8f, 8f, 8f, 8f), listOf(yaw, yawO, syncedYaw, servoTargetYaw))
            assertEquals(listOf(-22f, -22f, -22f, -22f), listOf(pitch, pitchO, syncedPitch, servoTargetPitch))
            // Simulate a lagging physical pose and the unmanned reset before each command.
            yaw = 7.9f
            pitch = -21.9f
            servoTargetActive = false
            holdHandwheelAngles(8.1f, -22f)
            assertTrue(servoTargetActive)
            assertEquals(-22f, servoTargetPitch)
            servoTargetActive = false
            holdHandwheelAngles(8.1f, -22.1f)
            assertEquals(8.1f, servoTargetYaw)
        }
    }

    @Test fun tapsStayPreciseAndContinuousInputRampsToACap() {
        val wheel = HandwheelControl()
        assertEquals(.1f, wheel.step(1, false, false, 0))
        assertEquals(0f, wheel.step(1, false, false, 0))
        for (i in 1L..3L) assertEquals(0f, wheel.step(1, false, false, i))
        var speed = 0f
        for (i in 4L..50L) {
            val next = wheel.step(1, false, false, i)
            assertTrue(next >= speed)
            speed = next
        }
        assertEquals(.65f, speed, 1e-6f)
        assertTrue(wheel.stop())
        assertFalse(wheel.ownedBy(1))
        assertEquals(.1f, wheel.step(1, false, false, 51))
        assertFalse(wheel.stop())
    }

    @Test fun changingAxisDirectionOrOperatorAndMissingInputRestartFineAdjustment() {
        val wheel = HandwheelControl()
        for (i in 0L..30L) wheel.step(1, false, false, i)
        assertEquals(-.1f, wheel.step(1, true, false, 31))
        for (i in 32L..52L) wheel.step(1, true, false, i)
        assertEquals(.1f, wheel.step(1, true, true, 53))
        assertEquals(.1f, wheel.step(2, true, true, 54))
        assertTrue(wheel.expired(58))
        assertEquals(.1f, wheel.step(2, true, true, 58))
    }
}
