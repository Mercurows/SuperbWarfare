package com.atsuishio.superbwarfare.physics.air

import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import org.joml.Vector3f
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.abs

class AttitudeIndicatorsTest {
    @Test
    fun invertedFlightAndRightBankHaveExpectedSignsWithoutSingularity() {
        // +roll = 右翼下沉（右倾）
        val rightBank = Quaternionf().rotationYXZ(0f, 0f, Math.toRadians(30.0).toFloat()).normalize()
        val bankAtt = AttitudeIndicators.fromQuaternion(rightBank)
        assertEquals(30f, bankAtt.rollDeg, 0.05f)
        assertEquals(0f, bankAtt.pitchDeg, 0.05f)

        // 180° 倒飞：up.y = -1，roll 接近 ±180°
        val inverted = Quaternionf().rotationYXZ(0f, 0f, PI.toFloat()).normalize()
        val invAtt = AttitudeIndicators.fromQuaternion(inverted)
        assertEquals(-1f, invAtt.uprightness, 1e-4f)
        assertTrue(abs(abs(invAtt.rollDeg) - 180f) < 0.05f, "roll=${invAtt.rollDeg}")
    }

    @Test
    fun cameraScreenRollTracksContinuousFullLoopOverZenith() {
        var lastRoll = 0f
        // 从水平一直向上拉筋斗 360°（pitch 从 0° -> -90°(朝天) -> -180°(倒飞) -> -270°(朝地) -> -360°）
        for (step in 0..72) {
            val theta = Math.toRadians((-step * 5).toDouble()).toFloat()
            val q = Quaternionf().rotateY(Math.toRadians(-40.0).toFloat()).rotateX(theta).normalize()
            val look = Vector3f().also { q.transformPositiveZ(it) }
            val lookVec = Vec3(look.x.toDouble(), look.y.toDouble(), look.z.toDouble())
            val screenRoll = AttitudeIndicators.cameraScreenRollDegrees(q, lookVec, lastRoll)
            assertTrue(screenRoll.isFinite(), "non-finite roll at step $step")
            lastRoll = screenRoll
            if (step == 36) {
                // 正倒飞顶峰 (-180° pitch) 时，屏幕应翻转 ~180° 保持天地倒转连续感
                assertTrue(abs(abs(screenRoll) - 180f) < 1.0f, "expected inverted screen roll ~180, got $screenRoll")
            }
        }
    }

    @Test
    fun aircraftHorizonCameraTransformForwardStaysContinuousThroughVerticalClimb() {
        val pos = Vec3(0.0, 100.0, 0.0)
        var prevDir: Vec3? = null
        for (pitchDeg in -60 downTo -120 step 5) {
            val q = Quaternionf().rotateY(0.3f).rotateX(Math.toRadians(pitchDeg.toDouble()).toFloat()).normalize()
            val mat = AttitudeIndicators.aircraftCameraTransform(
                position = pos,
                pivotHeight = 1.85,
                vehicleRotation = q,
                freeYawDeg = 0.0,
                freePitchDeg = 0.0,
                followRoll = false,
            )
            val f = Vector3f()
            mat.getNormalizedRotation(Quaternionf()).transformPositiveZ(f)
            val expected = Vector3f().also { q.transformPositiveZ(it) }
            assertEquals(expected.x, f.x, 1e-4f)
            assertEquals(expected.y, f.y, 1e-4f)
            assertEquals(expected.z, f.z, 1e-4f)
            val dir = Vec3(f.x.toDouble(), f.y.toDouble(), f.z.toDouble())
            prevDir?.let { prev ->
                assertTrue(prev.dot(dir) > 0.95, "camera forward jumped at pitch=$pitchDeg: dot=${prev.dot(dir)}")
            }
            prevDir = dir
        }
    }
}
