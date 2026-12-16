package com.atsuishio.superbwarfare.client.debug

import net.minecraft.world.phys.Vec3
import org.joml.Matrix4d
import org.joml.Quaternionf
import org.joml.Quaterniond
import org.joml.Vector3d
import org.joml.Vector3f
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import kotlin.math.PI

class VehicleRenderTransformTest {
    @Test
    fun pivotedModelTransformMapsCollisionFrameOriginToPhysicsBodyCenter() {
        val entityOrigin = Vec3(12.0, 70.0, -4.0)
        val pivot = 2.75
        val rotation = Quaternionf().rotationYXZ(0.71f, -0.19f, 0.13f)
        val bodyOriginInModelFrame = Vec3(0.0, 1.0938, -0.094)
        val localCenter = bodyOriginInModelFrame.add(0.0, -pivot, 0.0)

        val world = VehicleRenderTransform.fromPose(entityOrigin, rotation, pivot)
            .transformPosition(Vector3d(bodyOriginInModelFrame.x, bodyOriginInModelFrame.y, bodyOriginInModelFrame.z))
        val rotatedCenter = rotation.transform(Vector3d(localCenter.x, localCenter.y, localCenter.z))

        assertEquals(entityOrigin.x + rotatedCenter.x, world.x, 1e-6)
        assertEquals(entityOrigin.y + pivot + rotatedCenter.y, world.y, 1e-6)
        assertEquals(entityOrigin.z + rotatedCenter.z, world.z, 1e-6)
    }

    @Test
    fun modelLocalCollisionPointUsesTheSamePivotedTransform() {
        val entityOrigin = Vec3(-3.0, 11.0, 8.0)
        val pivot = 2.75
        val rotation = Quaternionf().rotationYXZ(-0.4f, 0.27f, -0.11f)
        val bodyOriginInModelFrame = Vec3(0.0, 1.0938, -0.094)
        val collisionPartInBodyFrame = Vec3(0.0, 0.1562, -0.156)
        val localPhysicsPoint = bodyOriginInModelFrame.add(collisionPartInBodyFrame)
        val localCenter = localPhysicsPoint.add(0.0, -pivot, 0.0)

        val world = VehicleRenderTransform.fromPose(entityOrigin, rotation, pivot)
            .transformPosition(Vector3d(localPhysicsPoint.x, localPhysicsPoint.y, localPhysicsPoint.z))
        val rotatedCenter = rotation.transform(Vector3d(localCenter.x, localCenter.y, localCenter.z))

        assertEquals(entityOrigin.x + rotatedCenter.x, world.x, 1e-6)
        assertEquals(entityOrigin.y + pivot + rotatedCenter.y, world.y, 1e-6)
        assertEquals(entityOrigin.z + rotatedCenter.z, world.z, 1e-6)
    }

    @Test
    fun physicsFrameTransformMatchesTheVehicleRendererBasisAndPivot() {
        val entityOrigin = Vec3(7.0, 42.0, -13.0)
        val pivot = 2.75
        val rotation = Quaternionf().rotationYXZ(0.83f, -0.31f, 0.22f)
        val physicsPoint = Vector3d(1.4, 0.72, -2.1)

        val physicsWorld = VehicleRenderTransform.fromPose(entityOrigin, rotation, pivot)
            .transformPosition(Vector3d(physicsPoint))

        // GeoVehicleRenderer rotates the baked model by yaw + pi and negates
        // pitch/roll. Bedrock model x/z are the mirrored physics x/z axes, so
        // transform the same physical point through that rendered basis too.
        val modelWorld = org.joml.Matrix4d()
            .translation(entityOrigin.x, entityOrigin.y, entityOrigin.z)
            .translate(0.0, pivot, 0.0)
            .rotate(VehicleRenderTransform.modelRotation(rotation))
            .translate(0.0, -pivot, 0.0)
            .transformPosition(Vector3d(-physicsPoint.x, physicsPoint.y, -physicsPoint.z))

        assertEquals(physicsWorld.x, modelWorld.x, 1e-5)
        assertEquals(physicsWorld.y, modelWorld.y, 1e-5)
        assertEquals(physicsWorld.z, modelWorld.z, 1e-5)
    }

    @Test
    fun rebasingAnObbFromEntityPoseToPhysicsPosePreservesItsLocalPointAndOrientation() {
        val fromOrigin = Vec3(14.0, 70.0, -8.0)
        val toOrigin = Vec3(15.2, 69.6, -6.9)
        val pivot = 2.75
        val fromRotation = Quaternionf().rotationYXZ(-0.4f, 0.16f, -0.08f)
        val toRotation = Quaternionf().rotationYXZ(-0.22f, 0.21f, -0.05f)
        val from = VehicleRenderTransform.fromPose(fromOrigin, fromRotation, pivot)
        val to = VehicleRenderTransform.fromPose(toOrigin, toRotation, pivot)
        val localCenter = Vector3d(0.1, 1.4, -2.3)
        val localRotation = Quaterniond().rotateY(0.18).rotateX(-0.07)
        val sourceCenter = Matrix4d(from).transformPosition(Vector3d(localCenter))
        val sourceRotation = Quaterniond(fromRotation).mul(localRotation)

        val rebasedCenter = VehicleRenderTransform.rebasePosition(sourceCenter, from, to)
        val rebasedRotation = VehicleRenderTransform.rebaseRotation(sourceRotation, from, to)
        val expectedCenter = Matrix4d(to).transformPosition(Vector3d(localCenter))
        val expectedRotation = Quaterniond(toRotation).mul(localRotation)

        assertEquals(expectedCenter.x, rebasedCenter.x, 1e-6)
        assertEquals(expectedCenter.y, rebasedCenter.y, 1e-6)
        assertEquals(expectedCenter.z, rebasedCenter.z, 1e-6)
        assertEquals(1.0, kotlin.math.abs(expectedRotation.dot(rebasedRotation)), 1e-6)
    }

    @Test
    fun modelRotationMatchesAxisTransformAcrossFullLoopAndInvertedFlight() {
        val origin = Vec3(-12.0, 120.0, 45.0)
        val pivot = 1.85
        val point = Vector3d(1.75, -0.45, 3.2)
        // 完整涵盖正飞、垂直爬升 ±90°、180° 倒飞及桶滚姿态
        for (pitchDeg in -180..180 step 15) {
            for (rollDeg in listOf(0, 45, 90, 135, 180, -90, -45)) {
                val q = Quaternionf()
                    .rotateY(Math.toRadians(37.0).toFloat())
                    .rotateX(Math.toRadians(pitchDeg.toDouble()).toFloat())
                    .rotateZ(Math.toRadians(rollDeg.toDouble()).toFloat())
                    .normalize()
                val physicsWorld = VehicleRenderTransform.fromPose(origin, q, pivot)
                    .transformPosition(Vector3d(point))
                val modelWorld = Matrix4d()
                    .translation(origin.x, origin.y, origin.z)
                    .translate(0.0, pivot, 0.0)
                    .rotate(VehicleRenderTransform.modelRotation(q))
                    .translate(0.0, -pivot, 0.0)
                    .transformPosition(Vector3d(-point.x, point.y, -point.z))
                assertEquals(physicsWorld.x, modelWorld.x, 1e-4, "pitch=$pitchDeg roll=$rollDeg x")
                assertEquals(physicsWorld.y, modelWorld.y, 1e-4, "pitch=$pitchDeg roll=$rollDeg y")
                assertEquals(physicsWorld.z, modelWorld.z, 1e-4, "pitch=$pitchDeg roll=$rollDeg z")
            }
        }
    }
}
