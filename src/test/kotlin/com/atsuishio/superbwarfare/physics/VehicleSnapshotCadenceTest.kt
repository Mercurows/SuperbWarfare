package com.atsuishio.superbwarfare.physics

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class VehicleSnapshotCadenceTest {
    @Test fun subdivisionsDoNotMultiplyCompleteSnapshotWork() {
        for (subdivisions in listOf(1, 2, 4, 8)) {
            val cadence = VehicleSnapshotCadence()
            val published = (1..60 * subdivisions).filter { cadence.advance(1.0 / 60 / subdivisions) }
            assertEquals((1..60).map { it * subdivisions }, published)
        }
    }

    @Test fun changingSubdivisionsPreservesAccumulatedSimulationTime() {
        val cadence = VehicleSnapshotCadence()
        assertFalse(cadence.advance(1.0 / 240))
        assertFalse(cadence.advance(1.0 / 240))
        assertTrue(cadence.advance(1.0 / 120))
        assertTrue(cadence.advance(1.0 / 60))
    }
}
