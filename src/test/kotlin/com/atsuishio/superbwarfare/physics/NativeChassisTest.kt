package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.physics.NativeBodyBuilder.toJoml
import com.google.gson.JsonParser
import com.jme3.bullet.PhysicsSpace
import com.jme3.bullet.collision.shapes.BoxCollisionShape
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Vector3f
import com.simsilica.mathd.Quatd
import com.simsilica.mathd.Vec3d
import kotlinx.serialization.json.Json
import org.joml.Vector3d
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import java.io.File

class NativeChassisTest {
    @Test
    @EnabledOnOs(OS.WINDOWS, OS.LINUX)
    fun nativeServoTurnsBothWaysAndHoldsPivotUnderRollImpulse() {
        val windows = File.separatorChar == '\\'
        val platform = if (windows) "windows" else "linux"
        val name = System.mapLibraryName("bulletjme")
        val library = PhysicsSpace::class.java.getResourceAsStream("/natives/bullet_dp/$platform/x86_64/$name")
        org.junit.jupiter.api.Assumptions.assumeTrue(System.getProperty("os.arch") in setOf("amd64", "x86_64") && library != null)
        val file = File.createTempFile("sbw-chassis-", name)
        file.deleteOnExit()
        library!!.use { input -> file.outputStream().use { input.copyTo(it) } }
        System.load(file.absolutePath)

        val data = File("src/main/resources/data/superbwarfare/sbw/vehicles/fh_77bw.json").readText()
        val physics = JsonParser.parseString(data).asJsonObject["Physics"]
        val joint = Json.decodeFromString(VehiclePhysicsSettings.serializer(), physics.toString()).orderedJoints().single()
        val space = PhysicsSpace(PhysicsSpace.BroadphaseType.DBVT)
        space.setGravity(Vector3f.ZERO)
        val rear = PhysicsRigidBody(BoxCollisionShape(Vector3f(2f, 1f, 4f)), 10340f)
        val cab = PhysicsRigidBody(BoxCollisionShape(Vector3f(2f, 1f, 2f)), 11630f)
        val tuning = VehicleBody.wheeledHullTuning(.7f)
        for (body in listOf(rear, cab)) {
            body.setSleepingThresholds(tuning.linearSleepingThreshold, tuning.angularSleepingThreshold)
            body.setDamping(tuning.linearDamping, tuning.angularDamping)
        }
        cab.setPhysicsLocation(Vector3f(0f, 0f, 6f))
        val link = joint.connect(rear, cab, Vector3d(0.0, 0.0, 4.0), Vector3d(), Vector3d(0.0, 0.0, 6.0))
        space.addCollisionObject(rear)
        space.addCollisionObject(cab)
        space.addJoint(link)
        fun anchor(body: PhysicsRigidBody, z: Double): Vector3d {
            val pos = body.getPhysicsLocationDp(Vec3d())
            return body.getPhysicsRotationDp(Quatd()).toJoml().transform(Vector3d(0.0, 0.0, z)).add(pos.x, pos.y, pos.z)
        }
        try {
            val steering = ChassisSteering(joint.yaw, link)
            fun yaw() = ChassisRotation.from(org.joml.Quaternionf(rear.getPhysicsRotationDp(Quatd()).toJoml()
                .conjugate().mul(cab.getPhysicsRotationDp(Quatd()).toJoml()))).yaw()
            fun drive(input: Double, speed: Double, steps: Int): Double {
                repeat(steps) {
                    if (input != 0.0 && speed != 0.0) {
                        rear.activate(true)
                        cab.activate(true)
                    }
                    steering.step(input, speed, 1.0, yaw(), cab.chassisHeading())
                    space.update(1f / 60f)
                    assertTrue(anchor(rear, 4.0).distance(anchor(cab, -2.0)) < .02)
                }
                return Math.toDegrees(yaw().toDouble())
            }
            assertEquals(0.0, drive(1.0, 0.0, 90), .1)
            val partial = drive(1.0, 3.0, 35)
            assertTrue(partial in 5.0..20.0)
            assertEquals(partial, drive(0.0, 0.0, 120), .5)
            assertEquals(partial, drive(-1.0, .03, 120), .5)
            rear.activate()
            cab.activate()
            val reverse = drive(-1.0, -2.0, 60)
            assertTrue(reverse < partial - 10.0)
            assertEquals(reverse, drive(-1.0, 0.0, 120), .5)
            assertEquals(reverse, drive(0.0, -2.0, 60), .5)
            // Crossing the world yaw seam must use the short turn. A fresh input cancels follow.
            steering.step(0.0, 3.0, 1.0, .2f, Math.PI - .01)
            steering.step(0.0, 3.0, 1.0, .18f, -Math.PI + .01)
            assertEquals(-.03, steering.wheelCorrection!!, 1e-6)
            steering.step(1.0, 3.0, 1.0, .18f, 0.0)
            assertTrue(steering.wheelCorrection == null)
            steering.step(0.0, 3.0, 1.0, .1f, 1.0)
            steering.step(0.0, 3.0, 1.0, 0f, 1.0)
            steering.step(0.0, 3.0, 1.0, 0f, 1.3)
            assertEquals(0.0, steering.wheelCorrection!!, 1e-6)
            // Model two rolling axles by driving each centre along its local tyre direction.
            // The native hinge, not the test, determines both bodies' angular velocities.
            for (direction in listOf(1.0, -1.0)) {
                rear.activate()
                cab.activate()
                drive(direction, 3.0, 240)
                val course = cab.chassisHeading()
                fun error(body: PhysicsRigidBody): Double {
                    val delta = course - body.chassisHeading()
                    return Math.toDegrees(kotlin.math.atan2(kotlin.math.sin(delta), kotlin.math.cos(delta)))
                }
                val initialError = kotlin.math.abs(error(rear))
                assertEquals(kotlin.math.abs(Math.toDegrees(joint.yaw.nativeTarget(direction).toDouble())), initialError, 1.0)
                repeat(600) { step ->
                    steering.step(0.0, 4.0, 1.0, yaw(), cab.chassisHeading())
                    for (body in listOf(rear, cab)) {
                        val angle = body.chassisHeading() + if (body == cab) steering.wheelCorrection!! else 0.0
                        body.setLinearVelocityDp(Vec3d(4.0 * kotlin.math.sin(angle), 0.0, 4.0 * kotlin.math.cos(angle)))
                    }
                    space.update(1f / 60f)
                    assertTrue(anchor(rear, 4.0).distance(anchor(cab, -2.0)) < .02)
                    assertEquals(0.0, error(cab), 2.0, "cab at step " + step)
                    if (step == 45) assertTrue(kotlin.math.abs(error(rear)) in 2.0..(initialError - 2.0))
                }
                assertEquals(0.0, error(rear), .5)
                assertEquals(0.0, error(cab), .5)
                for (body in listOf(rear, cab)) body.setLinearVelocityDp(Vec3d())
            }
            for (direction in listOf(1.0, -1.0)) {
                rear.activate()
                cab.activate()
                cab.applyTorqueImpulse(Vector3f(0f, 0f, 8000f))
                drive(direction, 3.0, 240)
                val relative = rear.getPhysicsRotationDp(Quatd()).toJoml().conjugate()
                    .mul(cab.getPhysicsRotationDp(Quatd()).toJoml()).getEulerAnglesYXZ(Vector3d())
                assertEquals(-Math.toDegrees(joint.yaw.nativeTarget(direction).toDouble()), Math.toDegrees(relative.y), 1.0, relative.toString())
                assertEquals(0.0, Math.toDegrees(relative.x), 1.0)
                assertTrue(kotlin.math.abs(Math.toDegrees(relative.z)) <= 13.0)
            }
        } finally {
            space.removeJoint(link)
            space.destroy()
        }
    }
}
