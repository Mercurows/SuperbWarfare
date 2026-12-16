package com.atsuishio.superbwarfare.physics.tracked

import cn.solarmoon.spark_core.physics.level.SubstepStamp
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class TrackedSubstepKernelTest {
    private val stamp = SubstepStamp(0, 1, 0, 4, 1, 1.0 / 240, 0.0)

    @Test fun duplicateAndAlteredSubstepsCannotRepeatForcesOrAdvanceTheDriveController() {
        val kernel = TrackedSubstepKernel()
        val calls = arrayListOf<String>()
        var demand = 0
        val operations = object : TrackedSubstepKernel.Operations {
            override fun beginContactWindow() { calls += "begin" }
            override fun suspension() { calls += "spring" }
            override fun drive() { calls += "drive"; demand++ }
            override fun geometry() { calls += "geometry:$demand" }
        }
        assertTrue(kernel.prepare(stamp, operations))
        assertEquals(listOf("begin", "spring", "drive", "geometry:1"), calls)
        assertFalse(kernel.prepare(stamp, operations))
        assertThrows(IllegalArgumentException::class.java) { kernel.prepare(stamp.copy(dtSeconds = 1.0 / 120), operations) }
        assertEquals(4, calls.size)
        val next = stamp.copy(subdivision = 1, substep = 2, simulationSeconds = stamp.completedSeconds)
        assertTrue(kernel.prepare(next, operations))
        assertEquals("geometry:2", calls.last(), "geometry consumes this substep's demand")
        assertThrows(IllegalArgumentException::class.java) { kernel.prepare(stamp, operations) }
        assertEquals(next, kernel.lastPrepared)
        assertEquals(8, calls.size)
    }
}
