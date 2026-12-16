package com.atsuishio.superbwarfare.client.renderer.entity

import org.joml.Quaternionf
import org.joml.Vector3f
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import kotlin.math.cos
import kotlin.math.sin

class WheelBonePoseTest {
    @Test
    fun theAxleOfASteeredWheelStaysLevelThroughoutItsRoll() {
        val steering = 0.5f
        for (step in 0 until 16) {
            val spin = step * (Math.PI / 8.0).toFloat()
            val axle = WheelBonePose.apply(Quaternionf(), spin, steering).transform(Vector3f(1f, 0f, 0f))

            assertEquals(cos(steering), axle.x, 1.0e-5f)
            assertEquals(0f, axle.y, 1.0e-5f)
            assertEquals(-sin(steering), axle.z, 1.0e-5f)
        }
    }

    @Test
    fun anUnsteeredWheelRollsAboutItsAxle() {
        val top = WheelBonePose.apply(Quaternionf(), (Math.PI / 2.0).toFloat()).transform(Vector3f(0f, 1f, 0f))

        assertEquals(0f, top.x, 1.0e-5f)
        assertEquals(0f, top.y, 1.0e-5f)
        assertEquals(1f, top.z, 1.0e-5f)
    }
}
