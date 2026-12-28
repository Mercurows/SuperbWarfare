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
                    steering.step(input, speed, 1.0, yaw())
                    space.update(1f / 60f)
                    assertTrue(anchor(rear, 4.0).distance(anchor(cab, -2.0)) < .02)
                }
                return Math.toDegrees(yaw().toDouble())
            }
            assertEquals(0.0, drive(1.0, 0.0, 90), .1)
            val partial = drive(1.0, 3.0, 35)
            assertTrue(partial in 5.0..20.0)
            assertEquals(partial, drive(0.0, 3.0, 120), .5)
            assertEquals(partial, drive(-1.0, .03, 120), .5)
            rear.activate()
            cab.activate()
            val reverse = drive(-1.0, -2.0, 60)
            assertTrue(reverse < partial - 10.0)
            assertEquals(reverse, drive(-1.0, 0.0, 120), .5)
            for (direction in listOf(1.0, -1.0)) {
                rear.activate()
                cab.activate()
                cab.applyTorqueImpulse(Vector3f(0f, 0f, 8000f))
                drive(direction, 3.0, 240)
                val relative = rear.getPhysicsRotationDp(Quatd()).toJoml().conjugate()
                    .mul(cab.getPhysicsRotationDp(Quatd()).toJoml()).getEulerAnglesYXZ(Vector3d())
                assertEquals(35.0 * direction, Math.toDegrees(relative.y), 1.0, relative.toString())
                assertEquals(0.0, Math.toDegrees(relative.x), 1.0)
                assertTrue(kotlin.math.abs(Math.toDegrees(relative.z)) <= 13.0)
            }
        } finally {
            space.removeJoint(link)
            space.destroy()
        }
    }
}
