package com.atsuishio.superbwarfare.physics

import cn.solarmoon.spark_core.physics.body.ManifoldPoint
import com.atsuishio.superbwarfare.compat.movingplatform.MovingPlatformCompat
import com.atsuishio.superbwarfare.compat.movingplatform.PlatformAssembly
import com.atsuishio.superbwarfare.physics.NativeBodyBuilder.toJoml
import com.atsuishio.superbwarfare.physics.terrain.terrainChildBlock
import com.google.gson.JsonParser
import com.jme3.bullet.PhysicsSpace
import com.jme3.bullet.collision.PhysicsCollisionObject
import com.jme3.bullet.collision.shapes.BoxCollisionShape
import com.jme3.bullet.collision.shapes.CompoundCollisionShape
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Vector3f
import com.simsilica.mathd.Quatd
import com.simsilica.mathd.Vec3d
import java.io.File
import kotlinx.serialization.json.Json
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.Vec3
import org.joml.Vector3d
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS

@EnabledOnOs(OS.WINDOWS, OS.LINUX)
class NativeChassisTest {
    companion object {
        @JvmStatic
        @org.junit.jupiter.api.BeforeAll
        fun loadBullet() {
            val windows = File.separatorChar == '\\'
            val platform = if (windows) "windows" else "linux"
            val name = System.mapLibraryName("bulletjme")
            val library = PhysicsSpace::class.java.getResourceAsStream("/natives/bullet_dp/$platform/x86_64/$name")
            org.junit.jupiter.api.Assumptions.assumeTrue(System.getProperty("os.arch") in setOf("amd64", "x86_64") && library != null)
            val file = File.createTempFile("sbw-chassis-", name)
            file.deleteOnExit()
            library!!.use { input -> file.outputStream().use { input.copyTo(it) } }
            System.load(file.absolutePath)
        }
    }

    @Test
    fun turretReactionCompensation() = com.atsuishio.superbwarfare.physics.turret.verifyTurretReaction()

    @Test
    fun unboundBodyUsesWorldVelocityAndGroundState() {
        val body = PhysicsRigidBody(BoxCollisionShape(0.5f), 5f)
        val linear = Vec3d(2.0, -3.0, 4.0)
        val angular = Vec3d(-1.0, 0.5, 0.25)
        body.setLinearVelocityDp(linear)
        body.setAngularVelocityDp(angular)
        assertEquals(linear, MovingPlatformCompat.relativeLinear(body, Vec3d()))
        assertEquals(angular, MovingPlatformCompat.relativeAngular(body, Vec3d()))
        assertTrue(MovingPlatformCompat.grounded(body, true))
        assertTrue(!MovingPlatformCompat.grounded(body, false))
        assertEquals(0.0, MovingPlatformCompat.rollingOffset(body, Vector3d(1.0, 0.0, 0.0)))
    }

    @Test
    fun turningCarrierChangesDriveReferenceAndParkingBrakeOnlyWhileSupported() {
        val carrier = VehicleRigidBody(BoxCollisionShape(0.5f), 100f)
        carrier.setPhysicsLocationDp(Vec3d(6500.0, 60.0, -8200.0))
        carrier.setLinearVelocityDp(Vec3d(8.0, 0.5, 3.0))
        carrier.setAngularVelocityDp(Vec3d(0.0, 0.25, 0.0))
        val hull = VehicleRigidBody(BoxCollisionShape(0.5f), 5f)
        hull.setPhysicsLocationDp(Vec3d(6504.0, 60.0, -8198.0))
        val assembly = PlatformAssembly(listOf(hull))
        assembly.beginContacts()
        assembly.total.add(3.0, null)
        assembly.total.add(1.0, assembly.deck.read(carrier))
        assembly.finishStep()
        assertEquals(Vec3d(8.5 * 0.25, 0.5 * 0.25, 2.0 * 0.25), assembly.parts.first().velocity())
        assertEquals(2.1125, MovingPlatformCompat.parkingGrip(hull), 1e-9)
        assembly.beginContacts()
        assembly.total.add(4.0, assembly.deck.read(carrier))
        assembly.finishStep()
        assertEquals(Vec3d(8.5, 0.5, 2.0), assembly.parts.first().velocity())
        assertEquals(3.5, MovingPlatformCompat.parkingGrip(hull))
        assembly.finishStep()
        assertEquals(Vec3d(), assembly.parts.first().velocity())
        assertEquals(1.65, MovingPlatformCompat.parkingGrip(hull))
    }

    @Test
    fun carrierAndPlatformMovingTogetherAreSubtractedOnce() {
        val hull = VehicleRigidBody(BoxCollisionShape(0.5f), 5f)
        val carrier = VehicleRigidBody(BoxCollisionShape(0.5f), 100f)
        val assembly = PlatformAssembly(listOf(hull))
        hull.setPhysicsLocationDp(Vec3d(2.0, 0.0, 0.0))
        hull.setLinearVelocityDp(Vec3d(10.0, 0.0, -1.0))
        hull.setAngularVelocityDp(Vec3d(0.0, 0.5, 0.0))
        carrier.setLinearVelocityDp(Vec3d(10.0, 0.0, 0.0))
        carrier.setAngularVelocityDp(Vec3d(0.0, 0.5, 0.0))
        assembly.beginContacts()
        assembly.total.add(3.0, assembly.deck.read(carrier))
        assembly.total.add(1.0, assembly.deck.set(Vec3(0.0, 0.0, 4.0), Vec3(12.0, 0.0, 0.0), Vec3(0.0, 0.5, 0.0)))
        assembly.finishStep()
        assertEquals(Vec3d(), MovingPlatformCompat.relativeLinear(hull, Vec3d()))
        assertEquals(Vec3d(), MovingPlatformCompat.relativeAngular(hull, Vec3d()))
        assertEquals(1.65 + 0.75 * (3.5 - 1.65), MovingPlatformCompat.parkingGrip(hull), 1e-9)
    }

    @Test
    fun mixedAxlesUseTheirOwnRoadSpeedForTheRollingTarget() {
        val hull = VehicleRigidBody(BoxCollisionShape(0.5f), 5f)
        val front = VehicleRigidBody(BoxCollisionShape(0.25f), 1f)
        val rear = VehicleRigidBody(BoxCollisionShape(0.25f), 1f)
        val carrier = VehicleRigidBody(BoxCollisionShape(0.5f), 100f)
        carrier.setLinearVelocityDp(Vec3d(0.0, 0.0, 8.0))
        val assembly = PlatformAssembly(listOf(hull, front, rear))
        assembly.beginContacts()
        val deck = assembly.deck.set(Vec3.ZERO, Vec3(0.0, 0.0, 4.0), Vec3.ZERO)
        assembly.total.add(3.0, deck)
        assembly.parts[1].sum.add(3.0, deck)
        val movingVehicle = assembly.deck.read(carrier)
        assembly.total.add(1.0, movingVehicle)
        assembly.parts[2].sum.add(1.0, movingVehicle)
        assembly.finishStep()

        val forward = Vector3d(0.0, 0.0, 1.0)
        hull.setLinearVelocityDp(Vec3d(0.0, 0.0, 5.0))
        assertEquals(Vec3d(), MovingPlatformCompat.relativeLinear(hull, Vec3d()))
        assertEquals(1.0, MovingPlatformCompat.rollingOffset(front, forward))
        assertEquals(-3.0, MovingPlatformCompat.rollingOffset(rear, forward))
        assembly.finishStep()
        assertEquals(0.0, MovingPlatformCompat.rollingOffset(front, forward))
        assertEquals(0.0, MovingPlatformCompat.rollingOffset(rear, forward))
    }

    @Test
    fun passThroughChildDoesNotBlockTheVehicleOrHideTheWallBehindIt() {
        val terrain = CompoundCollisionShape()
        terrain.addChildShape(BoxCollisionShape(0.5f), 0f, 0f, 0f)
        terrain.addChildShape(BoxCollisionShape(0.5f), 2f, 0f, 0f)
        val wall = PhysicsRigidBody(terrain, 0f)
        val vehicle = PhysicsRigidBody(BoxCollisionShape(0.2f), 5f)
        val origin = BlockPos(-32, 64, 16)
        val leaves = origin.offset(8, 8, 8)
        val contacts = mutableSetOf<BlockPos>()
        val breaks = BlockContacts()
        breaks.beginTick(true)
        val space = object : PhysicsSpace(BroadphaseType.DBVT) {
            override fun onContactConceived(id: Long, manifold: Long, a: PhysicsCollisionObject, b: PhysicsCollisionObject): Boolean {
                val point = ManifoldPoint(id, if (a === wall) 0 else 1)
                val pos = terrainChildBlock(terrain, point.triangleIndex, origin) ?: return true
                contacts.add(pos)
                if (pos != leaves) return true
                breaks.observe(Vec3(4.0, 0.0, 0.0), point.getNormalWorld(Vector3f()), pos)
                return false
            }
        }
        try {
            space.setGravity(Vector3f.ZERO)
            vehicle.setPhysicsLocation(Vector3f(-1f, 0f, 0f))
            vehicle.setLinearVelocity(Vector3f(4f, 0f, 0f))
            space.addCollisionObject(wall)
            space.addCollisionObject(vehicle)
            repeat(120) { space.update(1f / 120f, 0, false, true, false, true) }
            breaks.beginTick(true)
            assertEquals(setOf(leaves, leaves.east(2)), contacts)
            assertEquals(setOf(leaves), breaks.current.keys)
            assertTrue(vehicle.getPhysicsLocation(Vector3f()).x in 0.8f..1.4f)
        } finally {
            space.destroy()
        }
    }

    @Test
    fun nativeServoTurnsBothWaysAndHoldsPivotUnderRollImpulse() {

        val data = File(System.getProperty("sbw.projectDir", "."), "src/main/resources/data/superbwarfare/sbw/vehicles/fh_77bw.json").readText()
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
