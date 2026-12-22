package com.atsuishio.superbwarfare.physics.ground

import cn.solarmoon.spark_core.physics.articulation.Vector3d
import com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainSurface
import com.jme3.math.Vector3f
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class WheelTerrainRecoveryTest {
    private val axle = Vector3d(1.0, 0.0, 0.0)
    private fun surface(y: Float, x: Float = 0f) = TrackedTerrainSurface(
        listOf(Vector3f(x, y, 0f), Vector3f(x, y, 1f), Vector3f(x + 1f, y, 1f), Vector3f(x + 1f, y, 0f)),
        intArrayOf(0, 1, 2, 0, 2, 3),
    )

    private fun WheelTerrainRecovery.Change.probe(x: Double = 0.5, z: Double = 0.5, y: Double = 0.4): Double {
        sample(Vector3d(x, y, z), axle, 0.4, 0.2)
        return lift
    }

    @Test fun newBlockLiftsAllWheelsOnceAndRemovalDoesNotPushDown() {
        val recovery = WheelTerrainRecovery()
        val floor = surface(0f)
        val block = surface(1f)
        assertNull(recovery.replace(floor))
        val change = recovery.replace(block)!!
        assertEquals(1.01, change.probe(), 1e-6)
        assertEquals(1.01, change.probe(z = 0.9), 1e-6)
        assertNull(recovery.replace(block))
        assertEquals(0.0, recovery.replace(surface(1f))!!.probe())
        assertEquals(0.0, recovery.replace(floor)!!.probe())
    }

    @Test fun handlesOuterTreadAndBlockBetweenTwoHubs() {
        fun change() = WheelTerrainRecovery.Change(surface(0f), surface(1f))
        assertEquals(1.01, change().probe(x = -0.1), 1e-6)
        assertEquals(0.61 + kotlin.math.sqrt(0.16 - 0.26 * 0.26), change().probe(z = -0.2), 1e-6)
        assertEquals(0.51, WheelTerrainRecovery.Change(surface(0f), surface(0.5f)).probe(), 1e-6)
    }

    @Test fun ignoresOrdinaryStepDistantEditsAndContactNoise() {
        assertEquals(0.0, WheelTerrainRecovery.Change(surface(1f), surface(1f)).probe())
        assertEquals(0.0, WheelTerrainRecovery.Change(surface(0f), surface(1f, 3f)).probe())
        assertEquals(0.0, WheelTerrainRecovery.Change(surface(0f), surface(0.02f)).probe())
        assertEquals(0.0, WheelTerrainRecovery.Change(surface(0f), surface(2f)).probe())
        assertEquals(0.0, WheelTerrainRecovery.Change(surface(0f), surface(1f)).probe(y = 1.5))
    }
}
