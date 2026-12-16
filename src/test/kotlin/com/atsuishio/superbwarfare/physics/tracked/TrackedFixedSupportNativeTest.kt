package com.atsuishio.superbwarfare.physics.tracked

import cn.solarmoon.spark_core.physics.NativePhysicsLoader
import cn.solarmoon.spark_core.physics.PhysicsHost
import cn.solarmoon.spark_core.physics.body.CollisionGroups
import cn.solarmoon.spark_core.physics.body.collideWithOwnerGroups
import cn.solarmoon.spark_core.physics.body.owner
import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import com.jme3.bullet.PhysicsSpace
import com.jme3.bullet.SolverMode
import com.jme3.bullet.collision.ManifoldPoints
import com.jme3.bullet.collision.PersistentManifolds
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
import java.util.LinkedHashMap
import java.util.TreeMap
import kotlin.math.abs

/** Production springs, bodies and joints: no kinematic wheel and no traction surrogate. */
class TrackedFixedSupportNativeTest {
    init {
        NativePhysicsLoader.load()
        com.jme3.bullet.objects.PhysicsBody.setDeactivationDeadline(3f)
    }

    private class CollisionTestHost : PhysicsHost {
        override val physicsLevel: PhysicsLevel get() = error("collision-filter test has no PhysicsLevel")
        override val allPhysicsBodies = LinkedHashMap<String, PhysicsCollisionObject>()
    }

    private class OwnerFilteringSpace : PhysicsSpace(BroadphaseType.DBVT) {
        var suppressSupportWheelTrackContacts = false

        override fun needsCollision(bodyA: PhysicsCollisionObject, bodyB: PhysicsCollisionObject): Boolean {
            if (bodyA.isStatic && bodyB.isStatic) return false
            if (suppressSupportWheelTrackContacts &&
                ((TrackedEnvelopeCollision.isSupportWheelGroup(bodyA.collisionGroup) &&
                    (bodyB.collisionGroup == CollisionGroups.TRACK_LINK ||
                        TrackedEnvelopeCollision.isSupportWheelGroup(bodyB.collisionGroup))) ||
                    (TrackedEnvelopeCollision.isSupportWheelGroup(bodyB.collisionGroup) &&
                        (bodyA.collisionGroup == CollisionGroups.TRACK_LINK ||
                            TrackedEnvelopeCollision.isSupportWheelGroup(bodyA.collisionGroup))))
            ) return false
            val masksAllow = (bodyA.collisionGroup and bodyB.collideWithGroups) != 0 ||
                (bodyB.collisionGroup and bodyA.collideWithGroups) != 0
            if (!masksAllow) return false
            val ownerA = bodyA.owner
            val ownerB = bodyB.owner
            return ownerA == null || ownerA !== ownerB ||
                (bodyA.collideWithOwnerGroups and bodyB.collisionGroup) != 0 ||
                (bodyB.collideWithOwnerGroups and bodyA.collisionGroup) != 0
        }
    }

    @Test
    fun supportWheelPairGroupsAreUniqueAcrossSidesAndOrdinals() {
        val host = CollisionTestHost()
        val space = OwnerFilteringSpace()
        val wheel = PhysicsRigidBody(BoxCollisionShape(.1f), 1f).apply { owner = host }
        val plate = PhysicsRigidBody(BoxCollisionShape(.1f), 1f).apply { owner = host }
        val groups = linkedSetOf<Int>()
        try {
            for (side in TrackedSide.entries) {
                for (ordinal in 0 until 6) {
                    val group = TrackedEnvelopeCollision.supportWheelGroup(side, ordinal)
                    assertEquals(1, Integer.bitCount(group), "each support pair group must be one Bullet bit")
                    assertTrue(groups.add(group), "each side/ordinal pair must own a unique collision bit")

                    TrackedEnvelopeCollision.wheel(true, side, TrackWheelRole.SUPPORT, ordinal).applyTo(wheel)
                    TrackedEnvelopeCollision.plate(side, ordinal).applyTo(plate)
                    assertTrue(space.needsCollision(wheel, plate), "the owned support wheel/plate pair must collide")

                    TrackedEnvelopeCollision.plate(side, (ordinal + 1) % 6).applyTo(plate)
                    assertFalse(space.needsCollision(wheel, plate), "a wheel must not collide with another plate")

                    val oppositeSide = if (side == TrackedSide.LEFT) TrackedSide.RIGHT else TrackedSide.LEFT
                    TrackedEnvelopeCollision.plate(oppositeSide, ordinal).applyTo(plate)
                    assertFalse(space.needsCollision(wheel, plate), "same ordinal on the opposite side must be filtered")
                }
            }
            assertEquals(12, groups.size)
        } finally {
            space.destroy()
        }
    }

    private class Rig(
        twoWheels: Boolean,
        val plateGround: Boolean,
        val wheelGround: Boolean,
        val wheelTrackContact: Boolean = true,
        private val fixedBottom: Boolean = true,
        private val fixedHull: Boolean = false,
    ) : AutoCloseable {
        private val host = CollisionTestHost()
        val spec: TrackedVehicleSpec
        val space = OwnerFilteringSpace()
        val hull: PhysicsRigidBody
        val wheels: Map<Int, PhysicsRigidBody>
        val belt: TrackedDynamicBelt
        val joints = ArrayList<New6Dof>()
        val side: CompiledTrackSide
        val envelope: CompiledEnvelopeBelt
        val ground: PhysicsRigidBody
        val dt: Float
        var time = 0.0
        /** Forward push on the hull, newtons; diagnostic fixtures only. */
        var pushN = 0f

        init {
            val definition = Json { ignoreUnknownKeys = true }.decodeFromString<TrackedVehicleDefinition>(
                File("src/main/resources/data/superbwarfare/sbw/tracked/ztz_99a.json").readText()).legacyEnvelopeFixture()
            definition.track.envelope.bottomLayout = if (fixedBottom) TrackBottomLayout.EQUAL_WHEEL_PLATES else TrackBottomLayout.ADAPTIVE
            if (twoWheels) for (s in listOf(definition.left, definition.right)) {
                val supports = s.wheels.filter { it.role == TrackWheelRole.SUPPORT }
                val remove = supports.drop(1).dropLast(1).map { it.bone }.toSet()
                s.wheels.removeAll { it.bone in remove }
                s.beltOrder.removeAll(remove)
            }
            spec = TrackedVehicleCompiler.compile("superbwarfare:ztz_99a", definition,
                File("src/main/resources/assets/superbwarfare/models/bedrock/vehicle/ztz_99a.geo.json").readText()).requireSpec()
            side = spec.side(TrackedSide.LEFT)
            envelope = side.envelope!!
            dt = 1f / 60f / spec.solverSubsteps
            space.setGravity(Vector3f(0f, -9.81f, 0f))
            space.solverInfo.setNumIterations(spec.solverIterations)
            space.solverInfo.setMode(SolverMode.SIMD or SolverMode.WarmStart or SolverMode.CacheFriendly or
                SolverMode.CacheDirection or SolverMode.ArticulatedWarmStart or SolverMode.Interleave or SolverMode.Use2Directions)
            ground = PhysicsRigidBody(BoxCollisionShape(Vector3f(30f, 1f, 30f)), 0f)
            ground.owner = host
            ground.setPhysicsLocation(Vector3f(0f, -1f, 0f))
            ground.collisionGroup = TrackedTerrainCollision.TERRAIN_MESH
            ground.setCollideWithGroups(CollisionGroups.NONE)
            ground.collideWithOwnerGroups = CollisionGroups.TRACK_LINK or CollisionGroups.WHEEL or
                TrackedEnvelopeCollision.supportGroupMask()
            space.addCollisionObject(ground)
            val origin = Vector3f(0f, (envelope.thicknessM / 2 - envelope.bottom.start.y).toFloat(), 0f)
            hull = PhysicsRigidBody(BoxCollisionShape(0.5f), (spec.sprungAssemblyMassKg / 2).toFloat())
            hull.owner = host
            hull.collisionGroup = CollisionGroups.CHASSIS
            hull.setCollideWithGroups(CollisionGroups.NONE)
            hull.setPhysicsLocation(origin)
            // Suspension isolation must hold the hull before settling; stopping
            // a freely falling assembly later can leave both wheels on a stop.
            hull.isKinematic = fixedHull
            hull.setLinearFactor(Vector3f(0f, 1f, 1f))
            hull.setAngularFactor(Vector3f(1f, 0f, 0f))
            hull.setSleepingThresholds(.05f, .05f)
            hull.setInverseInertiaLocal(Vector3f(12f / (hull.mass * 51.25f), 0f, 0f))
            space.addCollisionObject(hull)
            wheels = side.wheels.associate { wheel ->
                val body = PhysicsRigidBody(TrackedDynamicBelt.wheelShape(side, wheel), wheel.massKg.toFloat())
                body.owner = host
                body.setInverseInertiaLocal(TrackedDynamicBelt.wheelInverseInertia(wheel))
                body.setSleepingThresholds(.02f, .02f)
                val supportOrdinal = side.wheels.filter { it.role == TrackWheelRole.SUPPORT }
                    .indexOfFirst { it.index == wheel.index }
                TrackedEnvelopeCollision.wheel(fixedBottom, TrackedSide.LEFT, wheel.role, supportOrdinal).applyTo(body)
                // Isolation switches can remove contacts, never grant extra pairs.
                if (!wheelGround) body.setCollideWithGroups(body.collideWithGroups and TrackedTerrainCollision.TERRAIN_MESH.inv())
                if (!wheelTrackContact) {
                    body.collideWithOwnerGroups = CollisionGroups.NONE
                    body.setCollideWithGroups(body.collideWithGroups and
                        (TrackedEnvelopeCollision.supportGroupMask() or CollisionGroups.TRACK_LINK).inv())
                }
                body.friction = spec.drivetrain.friction.toFloat()
                body.restitution = 0f
                body.setDamping(.05f, .1f)
                val c = envelope.wheelCenters.getValue(wheel.index)
                body.setPhysicsLocation(origin.add(c.x.toFloat(), c.y.toFloat(), c.z.toFloat()))
                space.addCollisionObject(body)
                wheel.index to body
            }
            for (mount in side.mounts) {
                val joint = TrackedJointFactory.create(mount.joint!!, hull, wheels.getValue(mount.wheelIndex))
                mount.springRow?.let { TrackedSuspensionSprings.configure(joint, it) }
                joints += joint
                space.addJoint(joint)
            }
            val world = object : BeltWorld {
                override fun configure(body: PhysicsRigidBody) {
                    body.owner = host
                    TrackedEnvelopeCollision.span(fixedBottom).applyTo(body)
                    if (!plateGround) body.setCollideWithGroups(body.collideWithGroups and TrackedTerrainCollision.TERRAIN_MESH.inv())
                    body.friction = spec.drivetrain.friction.toFloat()
                    body.setSleepingThresholds(.05f, .05f)
                }
                override fun addBody(body: PhysicsRigidBody) = space.addCollisionObject(body)
                override fun removeBody(body: PhysicsRigidBody) = space.removeCollisionObject(body)
                override fun recordJoint(joint: New6Dof) { joints += joint }
                override fun addJoint(joint: New6Dof) = space.addJoint(joint)
                override fun removeJoint(joint: New6Dof) { space.removeJoint(joint); joints.remove(joint); joint.destroy() }
                override fun terrainRay(from: Vector3f, to: Vector3f): Float? = null
            }
            belt = TrackedDynamicBelt(side, envelope, world, hull, wheels, "fixed_fixture")
            belt.build(origin, Quaternion(), Vector3f(), Vector3f())
            if (fixedBottom && !wheelTrackContact) space.suppressSupportWheelTrackContacts = true
            if (fixedBottom && !wheelTrackContact) {
                belt.pieces.filter { it.kind == TrackedDynamicBelt.Kind.BOTTOM }.forEach { piece ->
                    piece.body.collideWithOwnerGroups = TrackedTerrainCollision.TERRAIN_MESH
                }
            }
            if (fixedBottom && !plateGround) {
                belt.pieces.filter { it.kind == TrackedDynamicBelt.Kind.BOTTOM }.forEach { piece ->
                    piece.body.setCollideWithGroups(piece.body.collideWithGroups and TrackedTerrainCollision.TERRAIN_MESH.inv())
                }
            }
        }

        fun step(seconds: Double) {
            repeat(kotlin.math.ceil(seconds / dt).toInt()) {
                belt.updateWheelSupports()
                if (pushN != 0f) hull.applyCentralForce(Vector3f(0f, 0f, pushN))
                for (mount in side.mounts) {
                    val row = mount.springRow ?: continue
                    val body = wheels.getValue(mount.wheelIndex)
                    val local = hull.getPhysicsRotation(null).inverse().toRotationMatrix().mult(body.getPhysicsLocation(null).subtract(hull.getPhysicsLocation(null)), Vector3f())
                    val frame = mount.joint!!.frameInA
                    val fromAnchor = local.subtract(Vector3f(
                        frame.origin.x.toFloat(), frame.origin.y.toFloat(), frame.origin.z.toFloat(),
                    ))
                    val rotation = frame.rotation
                    val frameInverse = Quaternion(rotation.x, rotation.y, rotation.z, rotation.w)
                        .normalizeLocal().inverse().toRotationMatrix()
                    val x = frameInverse.mult(fromAnchor, Vector3f()).y
                    val axisLocal = Quaternion(rotation.x, rotation.y, rotation.z, rotation.w)
                        .normalizeLocal().toRotationMatrix().mult(Vector3f.UNIT_Y, Vector3f())
                    val axis = hull.getPhysicsRotation(null).toRotationMatrix().mult(axisLocal, Vector3f()).normalize()
                    val offset = body.getPhysicsLocation(null).subtract(hull.getPhysicsLocation(null))
                    val hullVelocity = if (fixedHull) Vector3f() else hull.getLinearVelocity(null)
                        .add(hull.getAngularVelocity(null).cross(offset))
                    val v = body.getLinearVelocity(null).subtract(hullVelocity).dot(axis)
                    val joint = joints.single { it.bodyA === hull && it.bodyB === body }
                    TrackedSuspensionSprings.update(joint, row, x, v)
                }
                space.update(dt, 0, false, true, false)
                time += dt
            }
        }

        /** Raise a plane of [angleDeg] starting at world [startZ]; its top face meets the flat ground there. */
        fun addSlope(angleDeg: Float, startZ: Float) {
            val halfAngle = -Math.toRadians(angleDeg.toDouble()).toFloat() * 0.5f
            val rotation = Quaternion(kotlin.math.sin(halfAngle), 0f, 0f, kotlin.math.cos(halfAngle)).normalizeLocal()
            val half = Vector3f(5f, 0.5f, 12f)
            val toe = rotation.toRotationMatrix().mult(Vector3f(0f, half.y, -half.z), Vector3f())
            val slope = PhysicsRigidBody(BoxCollisionShape(half), 0f)
            slope.setPhysicsRotation(rotation)
            slope.setPhysicsLocation(Vector3f(0f, 0f, startZ).subtract(toe))
            slope.collisionGroup = TrackedTerrainCollision.TERRAIN_MESH
            slope.setCollideWithGroups(CollisionGroups.NONE)
            space.addCollisionObject(slope)
        }

        /** Mount-frame travel of each road wheel, metres, in mount order. */
        fun travels(): List<Double> = side.mounts.filter { it.springRow != null }.map { mount ->
            val frame = mount.joint!!.frameInA
            val rotation = Quaternion(frame.rotation.x, frame.rotation.y, frame.rotation.z, frame.rotation.w).normalizeLocal()
            val local = hull.getPhysicsRotation(null).inverse().toRotationMatrix().mult(
                wheels.getValue(mount.wheelIndex).getPhysicsLocation(null).subtract(hull.getPhysicsLocation(null)), Vector3f())
            val fromAnchor = local.subtract(Vector3f(frame.origin.x.toFloat(), frame.origin.y.toFloat(), frame.origin.z.toFloat()))
            rotation.inverse().toRotationMatrix().mult(fromAnchor, Vector3f()).y.toDouble()
        }

        /** Signed pitch of each bottom plate in the world, degrees; positive rises forward. */
        fun plateWorldPitchDeg(): List<Double> = belt.pieces.filter { it.kind == TrackedDynamicBelt.Kind.BOTTOM }.map {
            val z = it.body.getPhysicsRotation(null).toRotationMatrix().mult(Vector3f(0f, 0f, 1f), Vector3f())
            Math.toDegrees(kotlin.math.atan2(z.y.toDouble(), z.z.toDouble()))
        }

        /**
         * Per road wheel: distance from its centre to the nearest plate centre line minus the
         * belt-fit radius (wheel radius + half thickness), metres, and which plate that is.
         * Negative: the plate is inside the wheel circle (belt folded in). Positive: belt lifted off.
         */
        fun wheelClearances(): Map<Int, Pair<Double, Int>> {
            val plates = belt.pieces.filter { it.kind == TrackedDynamicBelt.Kind.BOTTOM }
            val halfThick = envelope.thicknessM * 0.5
            return side.wheels.filter { it.role == TrackWheelRole.SUPPORT }.associate { wheel ->
                val centre = wheels.getValue(wheel.index).getPhysicsLocation(null)
                var best = Double.MAX_VALUE
                var which = -1
                plates.forEachIndexed { index, piece ->
                    val local = piece.body.getPhysicsRotation(null).inverse()
                        .toRotationMatrix().mult(centre.subtract(piece.body.getPhysicsLocation(null)), Vector3f())
                    val along = kotlin.math.max(0.0, abs(local.z.toDouble()) - piece.lengthM * 0.5)
                    val distance = kotlin.math.hypot(along, local.y.toDouble())
                    if (distance < best) { best = distance; which = index }
                }
                wheel.index to ((best - (wheel.radius + halfThick)) to which)
            }
        }

        fun impulses(): Pair<Double, Double> {
            var plate = 0.0
            var wheel = 0.0
            val plates = belt.pieces.map { it.body }.toSet()
            for (m in space.listManifoldIds()) {
                val a = PhysicsCollisionObject.findInstance(PersistentManifolds.getBodyAId(m))
                val b = PhysicsCollisionObject.findInstance(PersistentManifolds.getBodyBId(m))
                val other = if (a === ground) b else if (b === ground) a else continue
                val impulse = PersistentManifolds.listPointIds(m).sumOf { ManifoldPoints.getAppliedImpulse(it).coerceAtLeast(0f).toDouble() }
                if (other in plates) plate += impulse
                if (other in wheels.values) wheel += impulse
            }
            return plate to wheel
        }

        fun wheelPlateContacts(): Map<Int, Pair<Int, Double>> {
            val plates = belt.pieces.filter { it.kind == TrackedDynamicBelt.Kind.BOTTOM }.map { it.body }.toSet()
            val plateBodies = belt.pieces.filter { it.kind == TrackedDynamicBelt.Kind.BOTTOM }.map { it.body }
            val supportByBody = side.wheels.filter { it.role == TrackWheelRole.SUPPORT }
                .associate { wheels.getValue(it.index) to it.index }
            val counts = TreeMap<Int, Int>()
            val impulses = TreeMap<Int, Double>()
            for (manifold in space.listManifoldIds()) {
                val a = PhysicsCollisionObject.findInstance(PersistentManifolds.getBodyAId(manifold))
                val b = PhysicsCollisionObject.findInstance(PersistentManifolds.getBodyBId(manifold))
                val plate = if (a in plates) a else if (b in plates) b else continue
                val wheelBody = if (a in supportByBody) a else if (b in supportByBody) b else continue
                val plateIndex = plateBodies.indexOfFirst { it === plate }
                val ownerWheel = envelope.bottomPlates[plateIndex].wheelIndex ?: continue
                val wheelIndex = supportByBody[wheelBody] ?: continue
                if (ownerWheel != wheelIndex) continue
                val points = PersistentManifolds.listPointIds(manifold)
                counts[wheelIndex] = counts.getOrDefault(wheelIndex, 0) + points.size
                impulses[wheelIndex] = impulses.getOrDefault(wheelIndex, 0.0) +
                    points.sumOf { ManifoldPoints.getAppliedImpulse(it).coerceAtLeast(0f).toDouble() }
            }
            return supportByBody.values.associateWith { counts.getOrDefault(it, 0) to impulses.getOrDefault(it, 0.0) }
        }

        fun supportWheelGroundImpulse(): Double {
            val supports = side.wheels.filter { it.role == TrackWheelRole.SUPPORT }.map { wheels.getValue(it.index) }.toSet()
            var impulse = 0.0
            for (manifold in space.listManifoldIds()) {
                val a = PhysicsCollisionObject.findInstance(PersistentManifolds.getBodyAId(manifold))
                val b = PhysicsCollisionObject.findInstance(PersistentManifolds.getBodyBId(manifold))
                val body = if (a === ground) b else if (b === ground) a else continue
                if (body !in supports) continue
                impulse += PersistentManifolds.listPointIds(manifold)
                    .sumOf { ManifoldPoints.getAppliedImpulse(it).coerceAtLeast(0f).toDouble() }
            }
            return impulse
        }

        override fun close() {
            belt.destroy()
            for (j in joints.asReversed()) { space.removeJoint(j); j.destroy() }
            space.destroy()
            host.allPhysicsBodies.values.toList().forEach { it.owner = null }
        }
    }

    @Test
    fun twoWheelThreePlateLoadPathUsesRealSameOwnerContacts() {
        Rig(true, plateGround = true, wheelGround = false, wheelTrackContact = true).use { rig ->
            assertEquals(3, rig.belt.bottomPieceCount)
            val bottom = rig.belt.pieces.filter { it.kind == TrackedDynamicBelt.Kind.BOTTOM }
            assertFalse(rig.space.needsCollision(bottom.first().body, rig.hull), "same-owner plate/hull collision remains filtered")
            assertFalse(rig.space.needsCollision(bottom.first().body, bottom.last().body), "same-owner sibling links remain filtered")
            for ((plateIndex, plate) in bottom.withIndex()) {
                val wheelIndex = rig.envelope.bottomPlates[plateIndex].wheelIndex
                if (wheelIndex != null) {
                    assertTrue(rig.space.needsCollision(plate.body, rig.wheels.getValue(wheelIndex)),
                        "assigned wheel/plate pair must be admitted")
                }
                for (wheel in rig.side.wheels) {
                    assertEquals(wheel.index == wheelIndex,
                        rig.space.needsCollision(plate.body, rig.wheels.getValue(wheel.index)),
                        "only the assigned wheel may contact this fixed plate")
                    assertFalse(rig.space.needsCollision(rig.wheels.getValue(wheel.index), rig.ground),
                        "this fixture excludes every wheel/terrain pair")
                }
            }
            val roads = rig.side.wheels.filter { it.role == TrackWheelRole.SUPPORT }.map { rig.wheels.getValue(it.index) }
            assertFalse(rig.space.needsCollision(roads.first(), roads.last()), "road wheels must not collide with each other")
            rig.step(8.0)
            val (plate, wheel) = rig.impulses()
            val wheelContacts = rig.wheelPlateContacts()
            println("two wheel support plate=$plate wheel=$wheel wheelPlate=$wheelContacts y=${rig.hull.getPhysicsLocation(null).y} gap=${rig.belt.worstPinGap()}")
            assertTrue(plate > 0.0)
            assertEquals(0.0, wheel)
            assertTrue(wheelContacts.values.all { (points, impulse) -> points > 0 && impulse > 0.0 })
            assertTrue(rig.hull.getPhysicsLocation(null).y > 0.5f, "plates alone must carry the hull")
            val supportRows = rig.joints.filter { joint ->
                joint.bodyA in bottom.map { it.body } &&
                    joint.bodyB in rig.side.wheels.filter { it.role == TrackWheelRole.SUPPORT }.map { rig.wheels.getValue(it.index) }
            }
            assertTrue(supportRows.isEmpty(), "real contact must not run in parallel with wheel support rows")
        }
    }

    @Test
    fun elevenPlateContactOwnershipAndSnapshotsUseRealBodies() {
        for ((plateGround, wheelGround) in listOf(true to false, true to true)) {
            Rig(false, plateGround, wheelGround).use { rig ->
                rig.step(8.0)
                val impulses = rig.impulses()
                println("fixed contact plates=$plateGround wheels=$wheelGround impulses=$impulses hullY=${rig.hull.getPhysicsLocation(null).y}")
                assertTrue(impulses.first > 0.0, "fixed plates must be the only support-wheel terrain path")
                assertEquals(0.0, rig.supportWheelGroundImpulse(), "support wheels must not bypass their plates")
                assertTrue(rig.wheelPlateContacts().values.all { (points, impulse) -> points > 0 && impulse > 0.0 },
                    "every support wheel must have a manifold and impulse with its owned plate")
                val snapshots = rig.belt.renderSegments().filter { it.id.startsWith("bottom_") }
                assertEquals(11, snapshots.size)
                for ((piece, pose) in rig.belt.pieces.filter { it.kind == TrackedDynamicBelt.Kind.BOTTOM }.zip(snapshots)) {
                    val local = rig.hull.getPhysicsRotation(null).inverse().toRotationMatrix().mult(piece.body.getPhysicsLocation(null).subtract(rig.hull.getPhysicsLocation(null)), Vector3f())
                    assertEquals(local.y.toDouble(), pose.y, 1e-7)
                    assertEquals(piece.lengthM, pose.point(-pose.length / 2).distance(pose.point(pose.length / 2)), 1e-8)
                }
            }
        }
    }

    @Test
    fun supportWheelsExchangeRealContactImpulseWithPlates() {
        Rig(twoWheels = false, plateGround = true, wheelGround = false, wheelTrackContact = true).use { rig ->
            assertEquals(11, rig.belt.bottomPieceCount)
            rig.step(2.0)
            val contacts = rig.wheelPlateContacts()
            val (plateGroundImpulse, wheelGroundImpulse) = rig.impulses()
            println("wheel-plate contacts=$contacts plateGround=$plateGroundImpulse wheelGround=$wheelGroundImpulse hullY=${rig.hull.getPhysicsLocation(null).y}")
            assertTrue(contacts.values.all { (points, impulse) -> points > 0 && impulse > 0.0 },
                "each support wheel must transfer resolved impulse to its own plate")
            assertTrue(plateGroundImpulse > 0.0, "plates must remain the only terrain load path")
            assertEquals(0.0, rig.supportWheelGroundImpulse(), "support wheels must not bypass the plates into terrain")
            assertTrue(rig.hull.getPhysicsLocation(null).y > 0.5f, "the contact-coupled assembly must remain supported")
            val supportRows = rig.joints.filter { joint ->
                joint.bodyA in rig.belt.pieces.filter { it.kind == TrackedDynamicBelt.Kind.BOTTOM }.map { it.body } &&
                    joint.bodyB in rig.side.wheels.filter { it.role == TrackWheelRole.SUPPORT }.map { rig.wheels.getValue(it.index) }
            }
            assertTrue(supportRows.isEmpty(), "fixed plates must not retain the parallel wheel support rows")
        }
    }

    @Test
    fun fixedPlateHasNoParallelSupportRowAndWheelCanLiftOff() {
        Rig(true, plateGround = false, wheelGround = false, wheelTrackContact = true).use { rig ->
            rig.space.setGravity(Vector3f.ZERO)
            val bottom = rig.belt.pieces.filter { it.kind == TrackedDynamicBelt.Kind.BOTTOM }.map { it.body }.toSet()
            val supports = rig.side.wheels.filter { it.role == TrackWheelRole.SUPPORT }.map { rig.wheels.getValue(it.index) }.toSet()
            assertTrue(rig.joints.none { it.bodyA in bottom && it.bodyB in supports })
            val wheel = supports.first()
            val rest = wheel.getPhysicsLocation(null)
            val lift = wheel.getPhysicsRotation(null).toRotationMatrix().mult(Vector3f(0f, 0.6f, 0f), Vector3f())
            wheel.setPhysicsLocation(rest.add(lift))
            repeat(12) { rig.space.update(rig.dt, 0, false, true, false) }
            assertTrue(rig.wheelPlateContacts().values.sumOf { it.first } < 6,
                "lifting a road wheel must remove its assigned plate manifold")
        }
    }

    @Test
    fun fixedAssemblySleepsWakesOnAnImpulseAndRebuildsCleanly() {
        Rig(false, plateGround = true, wheelGround = true).use { rig ->
            rig.step(15.0)
            val bodies = rig.belt.pieces.map { it.body } + rig.wheels.values + rig.hull
            println("fixed sleep t=${rig.time} states=" + bodies.map { "${it.activationState}/${it.deactivationTime} v=${it.getLinearVelocity(null)} w=${it.getAngularVelocity(null)}" })
            assertTrue(bodies.none { it.isActive }, "fixed assembly must sleep naturally")
            val start = rig.hull.getPhysicsLocation(null).z
            rig.hull.applyCentralImpulse(Vector3f(0f, 0f, rig.hull.mass * 2f))
            rig.hull.activate(true)
            rig.step(1.0)
            assertTrue(abs(rig.hull.getPhysicsLocation(null).z - start) > 0.01f, "an external impulse must move the sleeping assembly")
            rig.step(15.0)
            val parked = rig.hull.getPhysicsLocation(null).z
            rig.step(30.0)
            val drift = abs(rig.hull.getPhysicsLocation(null).z - parked)
            println("fixed post-impulse driftMm=${drift * 1000} travels=${rig.travels()} " +
                "states=${bodies.map { "${it.activationState}/${it.deactivationTime} v=${it.getLinearVelocity(null)}" }}")
            assertTrue(drift <= 0.005f, "assembly must stop after the impulse: ${drift * 1000} mm/30s")
            val oldBodies = rig.belt.pieces.map { it.body }
            val oldJoints = rig.joints.filter { it.bodyA in oldBodies || it.bodyB in oldBodies }
            rig.belt.rebuild(rig.hull.getPhysicsLocation(null), rig.hull.getPhysicsRotation(null), Vector3f(), Vector3f())
            assertEquals(11, rig.belt.bottomPieceCount)
            assertTrue(oldBodies.none { it.isInWorld })
            // destroy() detaches the joint ends; Libbulletjme retains its native
            // handle until GC, so handle assignment does not mean it is installed.
            assertTrue(oldJoints.all { it.physicsSpace == null })
            assertTrue(rig.wheels.values.all { wheel -> wheel.listJoints().none { it in oldJoints } })
        }
    }

    @Test
    fun twoRoadWheelsKeepIndependentSuspensionAndTheMiddlePlateBendsAtItsPins() {
        Rig(true, plateGround = false, wheelGround = false, wheelTrackContact = false, fixedHull = true).use { rig ->
            rig.step(8.0)
            val roads = rig.envelope.roadFeet.map { it.wheelIndex }
            fun travel(index: Int): Double {
                val wheel = rig.wheels.getValue(index)
                val frame = rig.side.mount(index).joint!!.frameInA
                val local = rig.hull.getPhysicsRotation(null).inverse().toRotationMatrix()
                    .mult(wheel.getPhysicsLocation(null).subtract(rig.hull.getPhysicsLocation(null)), Vector3f())
                val fromAnchor = local.subtract(Vector3f(
                    frame.origin.x.toFloat(), frame.origin.y.toFloat(), frame.origin.z.toFloat(),
                ))
                val rotation = frame.rotation
                val frameInverse = Quaternion(rotation.x, rotation.y, rotation.z, rotation.w)
                    .normalizeLocal().inverse().toRotationMatrix()
                return frameInverse.mult(fromAnchor, Vector3f()).y.toDouble()
            }
            val before = roads.map(::travel)
            val firstIndex = roads.first()
            val wheel = rig.wheels.getValue(firstIndex)
            val frame = rig.side.mount(firstIndex).joint!!.frameInA.rotation
            val axis = Quaternion(frame.x, frame.y, frame.z, frame.w).normalizeLocal()
                .toRotationMatrix().mult(Vector3f.UNIT_Y, Vector3f())
            val worldAxis = rig.hull.getPhysicsRotation(null).toRotationMatrix().mult(axis, Vector3f()).normalize()
            wheel.applyCentralImpulse(worldAxis.mult(wheel.mass * 2f))
            wheel.activate(true)
            rig.step(rig.dt.toDouble())
            val change = roads.mapIndexed { i, index -> travel(index) - before[i] }
            println("two wheel suspension independent changes=$change")
            assertTrue(change[0] > 0.0, "the lifted wheel must compress its own suspension")
            assertTrue(abs(change[0]) > abs(change[1]), "the adjacent wheel must keep an independent travel")
            val middle = rig.belt.pieces.filter { it.kind == TrackedDynamicBelt.Kind.BOTTOM }[1]
            middle.body.applyImpulse(
                Vector3f(0f, middle.body.mass * .4f, 0f),
                Vector3f(0f, 0f, middle.lengthM.toFloat() * .45f),
            )
            middle.body.activate(true)
            var bend = 0.0
            repeat(kotlin.math.ceil(0.2 / rig.dt).toInt()) {
                rig.step(rig.dt.toDouble())
                bend = maxOf(bend, rig.belt.worstBottomBendRad())
            }
            println("two wheel middle plate bend=$bend pinGap=${rig.belt.worstSpanPinGapM()}")
            assertTrue(bend > 1e-4, "an external load must bend the chain at the shared pins")
            assertTrue(bend <= rig.envelope.policy.maxBendRad + 0.01, "pins must retain their declared bend limit")
        }
    }

    @Test
    fun diagnosticFlatStaticLoadReportsSuspensionAndContactGeometry() {
        Rig(twoWheels = false, plateGround = true, wheelGround = false, wheelTrackContact = true).use { rig ->
            rig.step(8.0)
            println(
                "fixed diagnostic flat " +
                    "travel=${rig.travels().map { "%.3f".format(it) }} " +
                    "platePitch=${rig.plateWorldPitchDeg().map { "%.3f".format(it) }} " +
                    "clearance=${rig.wheelClearances()} " +
                    "wheelPlate=${rig.wheelPlateContacts()} " +
                    "impulses=${rig.impulses()} pinGap=${rig.belt.worstPinGapM()} " +
                    "closureMm=${rig.belt.renderClosureGapsM().mapValues { it.value * 1000.0 }}",
            )
            assertTrue(rig.belt.closureTransitionGapsM().values.all { it < 0.02 },
                "flat span/wrap transitions must stay closed: ${rig.belt.closureTransitionGapsM()}")
            assertTrue(rig.wheelPlateContacts().values.all { (points, impulse) -> points > 0 && impulse > 0.0 })
        }
    }

    @Test
    fun diagnosticSlopeLoadReportsSuspensionAndContactGeometry() {
        Rig(twoWheels = false, plateGround = true, wheelGround = false, wheelTrackContact = true).use { rig ->
            rig.addSlope(angleDeg = 8f, startZ = 1.5f)
            rig.pushN = 12000f
            rig.step(4.0)
            println(
                "fixed diagnostic slope " +
                    "travel=${rig.travels().map { "%.3f".format(it) }} " +
                    "platePitch=${rig.plateWorldPitchDeg().map { "%.3f".format(it) }} " +
                    "clearance=${rig.wheelClearances()} " +
                    "wheelPlate=${rig.wheelPlateContacts()} " +
                    "impulses=${rig.impulses()} pinGap=${rig.belt.worstPinGapM()} " +
                    "closureMm=${rig.belt.renderClosureGapsM().mapValues { it.value * 1000.0 }} " +
                    "closureWorld=${rig.belt.closureEndpointWorld()} slide=${rig.belt.tensionSlideM()} " +
                    "renderWorld=${rig.belt.renderClosureEndpointWorld()} " +
                    "hull=${rig.hull.getPhysicsLocation(null)}",
            )
            assertTrue(rig.belt.closureTransitionGapsM().values.all { it < 0.02 },
                "slope span/wrap transitions must stay closed: ${rig.belt.closureTransitionGapsM()}")
            assertTrue(rig.wheelPlateContacts().values.any { (points, impulse) -> points > 0 && impulse > 0.0 })
        }
    }
}
