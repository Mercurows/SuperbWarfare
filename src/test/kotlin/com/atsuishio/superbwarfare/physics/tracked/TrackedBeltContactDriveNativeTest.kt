package com.atsuishio.superbwarfare.physics.tracked

import cn.solarmoon.spark_core.physics.NativePhysicsLoader
import cn.solarmoon.spark_core.physics.body.CollisionGroups
import com.jme3.bullet.PhysicsSpace
import com.jme3.bullet.SolverMode
import com.jme3.bullet.collision.ContactPointFlag
import com.jme3.bullet.collision.ManifoldPoints
import com.jme3.bullet.collision.PhysicsCollisionObject
import com.jme3.bullet.collision.shapes.BoxCollisionShape
import com.jme3.bullet.joints.New6Dof
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Quaternion
import com.jme3.math.Vector3f
import kotlinx.serialization.json.Json
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

/** Both production eleven-plate belts, all production mounts; only contacts drive. */
class TrackedBeltContactDriveNativeTest {
    init { NativePhysicsLoader.load() }

    @Test fun forward() = verify(0.4f, 0f)
    @Test fun reverse() = verify(-0.4f, 0f)
    @Test fun rightSteer() = verify(0.4f, 1f)
    @Test fun leftSteer() = verify(0.4f, -1f)
    @Test fun rightPivot() = verify(0f, 1f)
    @Test fun leftPivot() = verify(0f, -1f)
    @Test fun brakingCutsForwardSpeed() = verifyBrake(0.4f)
    @Test fun brakingCutsReverseSpeed() = verifyBrake(-0.4f)

    @Test
    fun contactDrivenVehicleCrossesRampWithPlateAndSuspensionDiagnostics() {
        Rig(withRamp = true).use { rig ->
            val start = rig.hull.getPhysicsLocation(null).clone()
            val samples = ArrayList<String>()
            repeat(8) { second ->
                rig.step(1.0, 0.4f, 0f, powered = true)
                if (second % 1 == 0) {
                    val travels = TrackedSide.entries.associateWith { side ->
                        rig.spec.side(side).mounts.filter { it.springRow != null }.map { mount ->
                            "%.0f".format(rig.mountTravel(side, mount.wheelIndex) * 1000.0)
                        }
                    }
                    val pitches = TrackedSide.entries.associateWith { side -> rig.bottomPitchDeg(side).map { "%.1f".format(it) } }
                    val clearances = TrackedSide.entries.associateWith { side -> rig.wheelClearances(side).values.map { "%.1f".format(it.first * 1000.0) } }
                    samples += "t=${second + 1}s z=${"%.2f".format(rig.hull.getPhysicsLocation(null).z)} " +
                        "y=${"%.2f".format(rig.hull.getPhysicsLocation(null).y)} " +
                        "hullPitchDeg=${"%.1f".format(rig.hullPitchDeg())} " +
                        "travelMm=$travels platePitchDeg=$pitches wheelGapMm=$clearances " +
                        "wheelPlate=${TrackedSide.entries.associateWith { side -> rig.wheelPlateContacts(side) }} " +
                        "pinGapMm=${"%.2f".format(rig.belts.values.maxOf { it.worstPinGapM() } * 1000.0)} " +
                        "contactImpulse=${rig.resolvedTerrainImpulse.contentToString()}"
                }
            }
            println(
                "[contact-ramp] delta=${rig.hull.getPhysicsLocation(null).subtract(start)} " +
                    "contacts=${rig.contacts.contentToString()} yaw=${rig.turned} " +
                    "pinBendDeg=${TrackedSide.entries.associateWith { side -> rig.pinBendDeg(side).map { "%.1f".format(it) } }}\n" +
                    samples.joinToString("\n"),
            )
            assertTrue(rig.contacts.all { it > 0 }, "both tracks must resolve real terrain contacts")
            assertTrue(rig.belts.values.all { it.bottomPieceCount == 11 }, "fixed bottom must retain all eleven rigid plates")
            assertTrue(rig.hull.getPhysicsLocation(null).z > start.z + 1f, "contact drive must move the hull across the ramp scene")
            assertTrue(rig.resolvedTerrainImpulse.all { it > 0.0 }, "terrain contacts must carry resolved impulse on both tracks")
        }
    }

    @Test
    fun releasingThrottleClearsBothConveyorRows() {
        Rig().use { rig ->
            rig.step(20.0, 0f, 0f, powered = false)
            rig.step(3.0, 0.4f, 0f, powered = true)
            val before = rig.hull.getLinearVelocity(null).z
            assertTrue(before > 0.6f, "fixture must first drive: $before")
            rig.step(0.5, 0f, 0f, powered = false)
            val after = rig.hull.getLinearVelocity(null).z
            println("[belt-contact-coast] before=$before after=$after cleared=${rig.clearedContacts}")
            assertEquals(TrackedDriveController.DriveState.COAST, rig.demand.state)
            assertTrue(rig.clearedContacts > 0, "release must clear existing contacts")
            assertTrue(after < before, "release must not retain a propelling target: $before -> $after")
        }
    }

    private fun verifyBrake(throttle: Float) {
        Rig().use { rig ->
            rig.step(20.0, 0f, 0f, powered = false)
            rig.step(3.0, throttle, 0f, powered = true)
            val before = rig.hull.getLinearVelocity(null).z * kotlin.math.sign(throttle)
            assertTrue(before > 0.6f, "fixture must first drive: $before")
            rig.step(1.0, throttle, 0f, powered = true, brake = true)
            val after = rig.hull.getLinearVelocity(null).z * kotlin.math.sign(throttle)
            println("[belt-contact-brake] throttle=$throttle before=$before after=$after")
            assertEquals(TrackedDriveController.DriveState.BRAKE, rig.demand.state)
            assertTrue(abs(after) < before - 0.02f, "brake must reduce speed: $before -> $after")
        }
    }

    private fun verify(throttle: Float, steer: Float) {
        Rig().use { rig ->
            rig.step(20.0, 0f, 0f, powered = false)
            val start = rig.hull.getPhysicsLocation(null)
            rig.step(5.0, throttle, steer, powered = true)
            val delta = rig.hull.getPhysicsLocation(null).subtract(start)
            println("[belt-contact-native] throttle=$throttle steer=$steer delta=$delta yaw=${rig.turned} " +
                "demand=${rig.demand} contacts=${rig.contacts.contentToString()} angular=${rig.hull.getAngularVelocity(null)}")
            assertTrue(delta.x.isFinite() && delta.y.isFinite() && delta.z.isFinite())
            assertTrue(rig.contacts.all { it > 0 })
            assertTrue(rig.belts.values.all { it.bottomPieceCount == 11 })
            if (steer != 0f) assertTrue(rig.turned * steer < -0.1, "signed yaw=${rig.turned * steer}")
            else assertTrue(abs(rig.turned) < 0.1, "straight travel must not steer: ${rig.turned}")
            if (throttle != 0f) assertTrue(delta.z * throttle > 0.25, "signed travel=${delta.z * throttle}")
        }
    }

    private class Rig(private val withRamp: Boolean = false) : PhysicsSpace(BroadphaseType.DBVT), AutoCloseable {
        val spec = Json { ignoreUnknownKeys = true }.let { json ->
            TrackedVehicleCompiler.compile("superbwarfare:ztz_99a",
                json.decodeFromString<TrackedVehicleDefinition>(File("src/main/resources/data/superbwarfare/sbw/tracked/ztz_99a.json").readText()).legacyEnvelopeFixture(),
                File("src/main/resources/assets/superbwarfare/models/bedrock/vehicle/ztz_99a.geo.json").readText()).requireSpec()
        }
        val dt = 1f / 60f / spec.solverSubsteps
        val hull: PhysicsRigidBody
        val ground: PhysicsRigidBody
        val belts = linkedMapOf<TrackedSide, TrackedDynamicBelt>()
        val wheels = linkedMapOf<Pair<TrackedSide, Int>, PhysicsRigidBody>()
        val mountJoints = linkedMapOf<Pair<TrackedSide, Int>, New6Dof>()
        val driven = linkedMapOf<PhysicsCollisionObject, TrackedSide>()
        val controller = TrackedDriveController.Controller()
        var demand = TrackedDriveController.Demand.COAST
        val contacts = intArrayOf(0, 0)
        var turned = 0.0
        var clearedContacts = 0
        val resolvedTerrainImpulse = doubleArrayOf(0.0, 0.0)
        private val terrain = linkedSetOf<PhysicsCollisionObject>()

        init {
            setGravity(Vector3f(0f, -9.81f, 0f))
            solverInfo.setNumIterations(spec.solverIterations)
            solverInfo.setMode(SolverMode.SIMD or SolverMode.WarmStart or SolverMode.CacheFriendly or
                SolverMode.CacheDirection or SolverMode.ArticulatedWarmStart or SolverMode.Interleave or SolverMode.Use2Directions)
            ground = PhysicsRigidBody(BoxCollisionShape(100f, 1f, 100f), 0f)
            ground.setPhysicsLocation(Vector3f(0f, -1f, 0f))
            ground.collisionGroup = TrackedTerrainCollision.TERRAIN_MESH
            // Collision masks are ORed by the production filter: terrain must
            // not opt every support-wheel group back into direct ground contact.
            // Plates and guide-wheel wraps opt themselves into terrain instead.
            ground.setCollideWithGroups(CollisionGroups.NONE)
            ground.friction = 1f
            addCollisionObject(ground)
            terrain += ground
            if (withRamp) {
                val angle = Math.toRadians(18.435).toFloat()
                val halfAngle = -angle * 0.5f
                val rotation = Quaternion(kotlin.math.sin(halfAngle), 0f, 0f, kotlin.math.cos(halfAngle)).normalizeLocal()
                // Leave a flat approach before the vehicle reaches the toe. The
                // previous 3 m ramp started inside the initial belt envelope and
                // trapped the chassis against its vertical end face.
                val half = Vector3f(5f, 0.5f, 8f)
                val toe = rotation.toRotationMatrix().mult(Vector3f(0f, half.y, -half.z), Vector3f())
                val ramp = PhysicsRigidBody(BoxCollisionShape(half), 0f)
                ramp.setPhysicsRotation(rotation)
                ramp.setPhysicsLocation(Vector3f(0f, 0f, 4f).subtract(toe))
                ramp.collisionGroup = TrackedTerrainCollision.TERRAIN_MESH
                ramp.setCollideWithGroups(ground.collideWithGroups)
                ramp.friction = ground.friction
                addCollisionObject(ramp)
                terrain += ramp
            }
            val envelope = spec.side(TrackedSide.LEFT).envelope!!
            val origin = Vector3f(0f, (envelope.thicknessM / 2 - envelope.bottom.start.y).toFloat(), 0f)
            hull = PhysicsRigidBody(BoxCollisionShape(0.9f, 0.4f, 1.6f), spec.sprungAssemblyMassKg.toFloat())
            hull.setPhysicsLocation(origin)
            hull.collisionGroup = CollisionGroups.CHASSIS
            hull.setCollideWithGroups(CollisionGroups.NONE)
            hull.setSleepingThresholds(0f, 0f)
            addCollisionObject(hull)
            for (side in TrackedSide.entries) {
                val compiled = spec.side(side)
                val belt = compiled.envelope!!
                val sideWheels = compiled.wheels.associate { wheel ->
                    val body = PhysicsRigidBody(TrackedDynamicBelt.wheelShape(compiled, wheel), wheel.massKg.toFloat())
                    body.setInverseInertiaLocal(TrackedDynamicBelt.wheelInverseInertia(wheel))
                    val at = belt.wheelCenters.getValue(wheel.index)
                    body.setPhysicsLocation(origin.add(at.x.toFloat(), at.y.toFloat(), at.z.toFloat()))
                    val supportOrdinal = compiled.wheels.filter { it.role == TrackWheelRole.SUPPORT }
                        .indexOfFirst { it.index == wheel.index }
                    TrackedEnvelopeCollision.wheel(
                        fixedBottom = true, side = side, role = wheel.role, supportOrdinal = supportOrdinal,
                    ).applyTo(body)
                    body.friction = spec.drivetrain.friction.toFloat()
                    body.setDamping(.05f, .1f)
                    body.setSleepingThresholds(.02f, .02f)
                    addCollisionObject(body)
                    wheels[side to wheel.index] = body
                    driven[body] = side
                    wheel.index to body
                }
                for (mount in compiled.mounts) {
                    val joint = TrackedJointFactory.create(mount.joint!!, hull, sideWheels.getValue(mount.wheelIndex))
                    mount.springRow?.let { TrackedSuspensionSprings.configure(joint, it) }
                    addJoint(joint)
                    mountJoints[side to mount.wheelIndex] = joint
                }
                val world = object : BeltWorld {
                    override fun configure(body: PhysicsRigidBody) {
                        TrackedEnvelopeCollision.span(fixedBottom = true).applyTo(body)
                        body.friction = spec.drivetrain.friction.toFloat()
                        body.setSleepingThresholds(.05f, .05f)
                    }
                    override fun addBody(body: PhysicsRigidBody) { driven[body] = side; addCollisionObject(body) }
                    override fun removeBody(body: PhysicsRigidBody) { driven.remove(body); removeCollisionObject(body) }
                    override fun recordJoint(joint: New6Dof) = Unit
                    override fun addJoint(joint: New6Dof) { this@Rig.addJoint(joint) }
                    override fun removeJoint(joint: New6Dof) { this@Rig.removeJoint(joint); joint.destroy() }
                    override fun terrainRay(from: Vector3f, to: Vector3f): Float? = null
                }
                belts[side] = TrackedDynamicBelt(compiled, belt, world, hull, sideWheels, "drive_${side.name}").also {
                    it.build(origin, Quaternion(), Vector3f(), Vector3f())
                }
            }
        }

        override fun needsCollision(a: PhysicsCollisionObject, b: PhysicsCollisionObject): Boolean {
            if (a === hull || b === hull) return false
            return (a.collisionGroup and b.collideWithGroups) != 0 ||
                (b.collisionGroup and a.collideWithGroups) != 0
        }

        fun step(seconds: Double, throttle: Float, steer: Float, powered: Boolean, brake: Boolean = false) {
            var previous = yaw()
            repeat(kotlin.math.ceil(seconds / dt).toInt()) {
                for (side in TrackedSide.entries) {
                    belts.getValue(side).updateWheelSupports()
                    for (mount in spec.side(side).mounts) {
                        val row = mount.springRow ?: continue
                        val body = wheels.getValue(side to mount.wheelIndex)
                        val frame = mount.joint!!.frameInA
                        val q = frame.rotation
                        val rotation = Quaternion(q.x, q.y, q.z, q.w).normalizeLocal()
                        val local = hull.getPhysicsRotation(null).inverse().toRotationMatrix().mult(
                            body.getPhysicsLocation(null).subtract(hull.getPhysicsLocation(null)), Vector3f())
                        val fromAnchor = local.subtract(Vector3f(frame.origin.x.toFloat(), frame.origin.y.toFloat(), frame.origin.z.toFloat()))
                        val travel = rotation.inverse().toRotationMatrix().mult(fromAnchor, Vector3f()).y
                        val axis = hull.getPhysicsRotation(null).toRotationMatrix().mult(rotation.toRotationMatrix().mult(Vector3f.UNIT_Y, Vector3f()), Vector3f()).normalize()
                        val offset = body.getPhysicsLocation(null).subtract(hull.getPhysicsLocation(null))
                        val relative = body.getLinearVelocity(null).subtract(hull.getLinearVelocity(null).add(hull.getAngularVelocity(null).cross(offset))).dot(axis)
                        TrackedSuspensionSprings.update(mountJoints.getValue(side to mount.wheelIndex), row, travel, relative)
                    }
                }
                demand = controller.resolve(throttle, steer, brake, powered, spec.drivetrain, dt.toDouble())
                if (powered) driven.keys.filterIsInstance<PhysicsRigidBody>().forEach { if (!it.isActive) it.activate(true) }
                update(dt, 0, false, true, false)
                if (withRamp) accumulateTerrainImpulses()
                val now = yaw()
                var delta = now - previous
                while (delta > Math.PI) delta -= 2 * Math.PI
                while (delta < -Math.PI) delta += 2 * Math.PI
                if (powered) turned += delta
                previous = now
            }
        }

        private fun yaw(): Double {
            val q = hull.getPhysicsRotation(null)
            return atan2(2.0 * (q.w * q.y + q.z * q.x), 1.0 - 2.0 * (q.y * q.y + q.x * q.x))
        }

        fun hullPitchDeg(): Double {
            val q = hull.getPhysicsRotation(null)
            val forward = q.toRotationMatrix().mult(Vector3f(0f, 0f, 1f), Vector3f())
            return Math.toDegrees(atan2(forward.y.toDouble(), forward.z.toDouble()))
        }

        fun mountTravel(side: TrackedSide, wheelIndex: Int): Double {
            val mount = spec.side(side).mount(wheelIndex)
            val frame = mount.joint!!.frameInA
            val rotation = Quaternion(frame.rotation.x, frame.rotation.y, frame.rotation.z, frame.rotation.w).normalizeLocal()
            val local = hull.getPhysicsRotation(null).inverse().toRotationMatrix().mult(
                wheels.getValue(side to wheelIndex).getPhysicsLocation(null).subtract(hull.getPhysicsLocation(null)), Vector3f())
            val fromAnchor = local.subtract(Vector3f(frame.origin.x.toFloat(), frame.origin.y.toFloat(), frame.origin.z.toFloat()))
            return rotation.inverse().toRotationMatrix().mult(fromAnchor, Vector3f()).y.toDouble()
        }

        fun bottomPitchDeg(side: TrackedSide): List<Double> = belts.getValue(side).pieces
            .filter { it.kind == TrackedDynamicBelt.Kind.BOTTOM }
            .map { piece ->
                val axis = piece.body.getPhysicsRotation(null).toRotationMatrix().mult(Vector3f(0f, 0f, 1f), Vector3f())
                val raw = Math.toDegrees(atan2(axis.y.toDouble(), axis.z.toDouble()))
                wrapDegrees(raw - 180.0)
            }

        fun pinBendDeg(side: TrackedSide): List<Double> = bottomPitchDeg(side).zipWithNext { a, b -> wrapDegrees(b - a) }

        fun wheelClearances(side: TrackedSide): Map<Int, Pair<Double, Int>> {
            val compiled = spec.side(side)
            val belt = compiled.envelope!!
            val plates = belts.getValue(side).pieces.filter { it.kind == TrackedDynamicBelt.Kind.BOTTOM }
            val halfThickness = belt.thicknessM * 0.5
            return compiled.wheels.filter { it.role == TrackWheelRole.SUPPORT }.associate { wheel ->
                val center = wheels.getValue(side to wheel.index).getPhysicsLocation(null)
                val plateIndex = belt.bottomPlates.single { it.wheelIndex == wheel.index }.index
                val piece = plates[plateIndex]
                val local = piece.body.getPhysicsRotation(null).inverse()
                    .toRotationMatrix().mult(center.subtract(piece.body.getPhysicsLocation(null)), Vector3f())
                val along = kotlin.math.max(0.0, kotlin.math.abs(local.z.toDouble()) - piece.lengthM * 0.5)
                val distance = kotlin.math.hypot(along, local.y.toDouble())
                wheel.index to ((distance - (wheel.radius + halfThickness)) to plateIndex)
            }
        }

        fun wheelPlateContacts(side: TrackedSide): Map<Int, Pair<Int, Double>> {
            val compiled = spec.side(side)
            val belt = compiled.envelope!!
            val plateBodies = belts.getValue(side).pieces.filter { it.kind == TrackedDynamicBelt.Kind.BOTTOM }.map { it.body }
            val supportByBody = compiled.wheels.filter { it.role == TrackWheelRole.SUPPORT }
                .associate { wheels.getValue(side to it.index) to it.index }
            val counts = linkedMapOf<Int, Int>()
            val impulses = linkedMapOf<Int, Double>()
            for (manifold in listManifoldIds()) {
                val a = PhysicsCollisionObject.findInstance(com.jme3.bullet.collision.PersistentManifolds.getBodyAId(manifold))
                val b = PhysicsCollisionObject.findInstance(com.jme3.bullet.collision.PersistentManifolds.getBodyBId(manifold))
                val plate = if (a in plateBodies) a else if (b in plateBodies) b else continue
                val wheel = if (a in supportByBody) a else if (b in supportByBody) b else continue
                val plateIndex = plateBodies.indexOfFirst { it === plate }
                val owner = belt.bottomPlates[plateIndex].wheelIndex ?: continue
                val wheelIndex = supportByBody[wheel] ?: continue
                if (owner != wheelIndex) continue
                val points = com.jme3.bullet.collision.PersistentManifolds.listPointIds(manifold)
                counts[wheelIndex] = counts.getOrDefault(wheelIndex, 0) + points.size
                impulses[wheelIndex] = impulses.getOrDefault(wheelIndex, 0.0) +
                    points.sumOf { ManifoldPoints.getAppliedImpulse(it).coerceAtLeast(0f).toDouble() }
            }
            return supportByBody.values.associateWith { counts.getOrDefault(it, 0) to impulses.getOrDefault(it, 0.0) }
        }

        private fun accumulateTerrainImpulses() {
            for (manifold in listManifoldIds()) {
                val a = PhysicsCollisionObject.findInstance(com.jme3.bullet.collision.PersistentManifolds.getBodyAId(manifold))
                val b = PhysicsCollisionObject.findInstance(com.jme3.bullet.collision.PersistentManifolds.getBodyBId(manifold))
                val body = if (a in terrain) b else if (b in terrain) a else continue
                val side = driven[body] ?: continue
                resolvedTerrainImpulse[side.ordinal] += com.jme3.bullet.collision.PersistentManifolds.listPointIds(manifold)
                    .sumOf { ManifoldPoints.getAppliedImpulse(it).coerceAtLeast(0f).toDouble() }
            }
        }

        private fun wrapDegrees(angle: Double): Double {
            var wrapped = (angle + 180.0) % 360.0
            if (wrapped < 0.0) wrapped += 360.0
            return wrapped - 180.0
        }

        override fun onContactConceived(p: Long, manifold: Long, a: PhysicsCollisionObject, b: PhysicsCollisionObject): Boolean { configure(p, a, b); return true }
        override fun onContactProcessed(a: PhysicsCollisionObject, b: PhysicsCollisionObject, p: Long) = configure(p, a, b)

        private fun configure(p: Long, a: PhysicsCollisionObject, b: PhysicsCollisionObject) {
            val body = (if (a in terrain) b else if (b in terrain) a else return) as? PhysicsRigidBody ?: return
            val side = driven[body] ?: return
            if (demand.state == TrackedDriveController.DriveState.COAST) {
                ManifoldPoints.setContactMotion1(p, 0f)
                ManifoldPoints.setContactMotion2(p, 0f)
                ManifoldPoints.setFlags(p, ManifoldPoints.getFlags(p) and ContactPointFlag.LATERAL_FRICTION.inv())
                clearedContacts++
                return
            }
            contacts[side.ordinal]++
            val braking = demand.state == TrackedDriveController.DriveState.BRAKE
            val speed = if (braking) 0.0 else if (side == TrackedSide.LEFT) demand.leftTargetSpeedMps else demand.rightTargetSpeedMps
            val point = Vector3f()
            if (body === a) ManifoldPoints.getPositionWorldOnA(p, point) else ManifoldPoints.getPositionWorldOnB(p, point)
            val n = Vector3f(); ManifoldPoints.getNormalWorldOnB(p, n)
            val forward = TrackedVehicleFrame.worldForward(hull.getPhysicsRotation(null).toRotationMatrix())
            val velocity = body.getLinearVelocity(null).add(body.getAngularVelocity(null).cross(point.subtract(body.getPhysicsLocation(null))))
            fun Vector3f.vec() = Vec3(x.toDouble(), y.toDouble(), z.toDouble())
            val direction = TrackedContactDrive.projectOntoPlane(n.vec(), forward.vec()) ?: return
            val frame = TrackedContactDrive.slidingFrame(n.vec(), direction, speed, velocity.vec()) ?: return
            val sign = if (body === a) 1.0 else -1.0
            val wheel = spec.side(side).wheels.first { it.receivesDrive }
            val torque = if (braking) spec.drivetrain.maxBrakeTorqueNm else spec.drivetrain.maxDriveTorqueNm
            val mu = TrackedContactDrive.frictionCoefficient(spec.drivetrain.friction, torque, wheel.radius, spec.massKg / 2)
            ManifoldPoints.setCombinedFriction(p, (mu / sqrt(2.0)).toFloat())
            TrackedContactDrive.setFrictionFrame(p, frame)
            ManifoldPoints.setContactMotion1(p, (direction.scale(speed).dot(frame.dir1) * sign).toFloat())
            ManifoldPoints.setContactMotion2(p, (direction.scale(speed).dot(frame.dir2) * sign).toFloat())
            ManifoldPoints.setFlags(p, ManifoldPoints.getFlags(p) or ContactPointFlag.LATERAL_FRICTION)
        }

        override fun close() {
            belts.values.forEach { it.destroy() }
            mountJoints.values.toList().asReversed().forEach { removeJoint(it); it.destroy() }
            destroy()
        }
    }
}
