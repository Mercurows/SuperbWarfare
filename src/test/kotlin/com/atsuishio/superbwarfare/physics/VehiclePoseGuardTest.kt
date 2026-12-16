package com.atsuishio.superbwarfare.physics

import org.joml.Quaternionf
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class VehiclePoseGuardTest {
    @Test fun aRapidlyAdvancingPhysicsPoseIsNotAnExternalEntityEdit() {
        val applied = Quaternionf().rotationYXZ(.8f, -.1f, .04f)
        val currentPhysics = Quaternionf().rotationYXZ(1.3f, -.4f, .2f)
        assertTrue(VehiclePoseGuard.externallyRotated(applied, currentPhysics), "old comparison would spuriously reset")
        assertFalse(VehiclePoseGuard.externallyRotated(Quaternionf(applied), applied))
        assertTrue(VehiclePoseGuard.externallyRotated(Quaternionf(applied).rotateY(.5f), applied))
        val sameRotation = Quaternionf(-applied.x, -applied.y, -applied.z, -applied.w)
        assertFalse(VehiclePoseGuard.externallyRotated(sameRotation, applied))
    }

    @Test fun equivalentEulerWrapAtVerticalPitchDoesNotResetWhenQuaternionMatches() {
        // 接近垂直 +90° 俯仰时，Euler YXZ 分解的 yaw/roll 可能与上一帧发生 180° 共轭反转而代表完全相同的四元数
        val qVert = Quaternionf().rotateY(0.5f).rotateX(Math.toRadians(89.9).toFloat()).normalize()
        val appliedEuler = VehiclePoseGuard.EulerPose(-28.64789f, 89.9f, 0f)
        val wrappedEquivalent = VehiclePoseGuard.EulerPose(151.35211f, 89.9f, 180f)
        assertFalse(
            VehiclePoseGuard.externallyRotatedWithQuaternion(wrappedEquivalent, appliedEuler, qVert),
            "gimbal-lock conjugate Euler wrap must not trigger a tree reset",
        )
        val realExternalYawEdit = VehiclePoseGuard.EulerPose(75f, 89.9f, 0f)
        assertTrue(
            VehiclePoseGuard.externallyRotatedWithQuaternion(realExternalYawEdit, appliedEuler, qVert),
            "genuine external heading edit must still be detected",
        )
    }
}
