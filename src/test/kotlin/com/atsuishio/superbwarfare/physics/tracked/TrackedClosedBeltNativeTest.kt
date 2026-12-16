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
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import kotlin.math.abs

/** Historical material-loop fixture; production 99A uses split wheel runs. */
class TrackedClosedBeltNativeTest {
    init { NativePhysicsLoader.load() }

    private class Host : PhysicsHost {
        override val physicsLevel: PhysicsLevel get() = error("native fixture has no level")
        override val allPhysicsBodies = linkedMapOf<String, PhysicsCollisionObject>()
    }

    private class Space : PhysicsSpace(BroadphaseType.DBVT) {
        var unmappedCollisionPairs = 0
        override fun needsCollision(a: PhysicsCollisionObject?, b: PhysicsCollisionObject?): Boolean {
            if (a == null || b == null) {
                unmappedCollisionPairs++
                return false
            }
            if (a.isStatic && b.isStatic) return false
            if ((a.collisionGroup and b.collideWithGroups) == 0 && (b.collisionGroup and a.collideWithGroups) == 0) return false
            return a.owner == null || a.owner !== b.owner ||
                (a.collideWithOwnerGroups and b.collisionGroup) != 0 || (b.collideWithOwnerGroups and a.collisionGroup) != 0
        }
    }

    private class Rig(val fixedHull: Boolean = false, val groundEnabled: Boolean = true,
                      val bothSides: Boolean = false) : AutoCloseable {
        val spec = TrackedClosedBeltTest.compile(
            TrackedClosedBeltTest.definition().apply {
                track.envelope.closedLoop = true
                track.envelope.splitWheelRuns = false
                left.wheels.single { it.role == TrackWheelRole.IDLER_GUIDE }.tensioner =
                    TrackTensionerDefinition(travel = .15, preload = 60_000.0, damping = 12_000.0,
                        stiffness = 300_000.0, axis = net.minecraft.world.phys.Vec3(0.0, 0.0, -1.0))
                right.wheels.single { it.role == TrackWheelRole.IDLER_GUIDE }.tensioner =
                    TrackTensionerDefinition(travel = .15, preload = 60_000.0, damping = 12_000.0,
                        stiffness = 300_000.0, axis = net.minecraft.world.phys.Vec3(0.0, 0.0, -1.0))
            },
        )
        val side = spec.side(TrackedSide.LEFT)
        val envelope = side.envelope!!
        val chain = envelope.closedChain!!
        val host = Host()
        val space = Space()
        val joints = arrayListOf<New6Dof>()
        val hull: PhysicsRigidBody
        val wheels: Map<Int, PhysicsRigidBody>
        val mounts = linkedMapOf<Int, New6Dof>()
        val belt: TrackedDynamicBelt
        val dt = 1f / (60 * spec.solverSubsteps)
        var maxGap = 0.0
        var maxLateralOffset = 0.0
        var maxPinExtension = 0.0
        var wheelLinkImpulse = 0.0
        var trackTerrainImpulse = 0.0
        var wheelTerrainImpulse = 0.0
        val wheelContactIndices = linkedSetOf<Int>()
        val ground: PhysicsRigidBody
        private var otherBelt: TrackedDynamicBelt? = null
        private val otherWheels = linkedMapOf<Int, PhysicsRigidBody>()
        private val otherMounts = linkedMapOf<Int, New6Dof>()
        private val materialBodies = hashSetOf<PhysicsRigidBody>()

        init {
            space.setGravity(Vector3f(0f, -9.81f, 0f))
            // Match Core PhysicsSolverDefaults; a default standalone space has
            // a different friction basis and cannot qualify the production rig.
            space.solverInfo.setMode(SolverMode.SIMD or SolverMode.WarmStart or SolverMode.CacheFriendly or
                SolverMode.CacheDirection or SolverMode.ArticulatedWarmStart or SolverMode.Interleave or
                SolverMode.Use2Directions)
            space.solverInfo.setNumIterations(spec.solverIterations)
            val origin = Vector3f(0f, (envelope.thicknessM / 2 - envelope.bottom.start.y).toFloat(), 0f)
            ground = PhysicsRigidBody(BoxCollisionShape(Vector3f(50f, 1f, 250f)), 0f).apply {
                owner = host
                setPhysicsLocation(Vector3f(0f, -1f, 0f))
                TrackedEnvelopeCollision.terrain(wheelTerrainContact = false).applyTo(this)
                friction = .5f
            }
            if (groundEnabled) space.addCollisionObject(ground)
            val hullShape = com.jme3.bullet.collision.shapes.CompoundCollisionShape().apply {
                addChildShape(BoxCollisionShape(Vector3f(.5f, .5f, 3.0f)), Vector3f.ZERO)
                for (pad in (if (bothSides) spec.sides.values.flatMap { it.returnSupports } else side.returnSupports)) addChildShape(BoxCollisionShape(Vector3f(
                    pad.halfExtents.x.toFloat(), pad.halfExtents.y.toFloat(), pad.halfExtents.z.toFloat()
                )).apply { margin = .001f }, Vector3f(pad.center.x.toFloat(), pad.center.y.toFloat(), pad.center.z.toFloat()))
            }
            hull = PhysicsRigidBody(hullShape,
                 if (fixedHull) 0f else (spec.sprungAssemblyMassKg / (if (bothSides) 1 else 2)).toFloat()).apply {
                owner = host
                collisionGroup = CollisionGroups.CHASSIS
                setCollideWithGroups(CollisionGroups.TRACK_LINK)
                collideWithOwnerGroups = CollisionGroups.TRACK_LINK
                friction = TrackedClosedBeltDrive.PASSIVE_WHEEL_FRICTION
                setPhysicsLocation(origin)
                setDamping(.04f, .04f)
                if (!bothSides) {
                    setLinearFactor(Vector3f(0f, 1f, 1f))
                    setAngularFactor(Vector3f(1f, 0f, 0f))
                }
            }
            space.addCollisionObject(hull)
            wheels = side.wheels.associate { wheel ->
                val c = envelope.wheelCenters.getValue(wheel.index)
                wheel.index to PhysicsRigidBody(TrackedDynamicBelt.wheelShape(side, wheel), wheel.massKg.toFloat()).apply {
                    owner = host
                    TrackedEnvelopeCollision.closedWheel().applyTo(this)
                    setInverseInertiaLocal(TrackedDynamicBelt.wheelInverseInertia(wheel))
                    setPhysicsLocation(origin.add(c.x.toFloat(), c.y.toFloat(), c.z.toFloat()))
                    setDamping(.05f, .1f)
                    friction = TrackedClosedBeltDrive.wheelFriction(wheel.role, spec.drivetrain.friction)
                    space.addCollisionObject(this)
                }
            }
            for (mount in side.mounts) {
                val wheel = side.wheels.single { it.index == mount.wheelIndex }
                val joint = TrackedJointFactory.create(mount.joint!!, hull, wheels.getValue(wheel.index))
                mount.springRow?.let { TrackedSuspensionSprings.configure(joint, it) }
                wheel.tensioner?.let { TrackedTensionerSpring.configure(joint, it, chain.idlerOffsetM * it.axis.z) }
                mounts[wheel.index] = joint
                joints += joint
                space.addJoint(joint)
            }
            val world = object : BeltWorld {
                override fun configure(body: PhysicsRigidBody) {
                    body.owner = host
                    TrackedEnvelopeCollision.closedLink().applyTo(body)
                    body.friction = spec.drivetrain.friction.toFloat()
                }
                override fun addBody(body: PhysicsRigidBody) = space.addCollisionObject(body)
                override fun removeBody(body: PhysicsRigidBody) = space.removeCollisionObject(body)
                override fun recordJoint(joint: New6Dof) { joints += joint }
                override fun addJoint(joint: New6Dof) = space.addJoint(joint)
                override fun removeJoint(joint: New6Dof) { space.removeJoint(joint); joints.remove(joint); joint.destroy() }
                override fun terrainRay(from: Vector3f, to: Vector3f): Float? = null
            }
            belt = TrackedDynamicBelt(side, envelope, world, hull, wheels, "closed_native")
            belt.build(origin, Quaternion(), Vector3f(), Vector3f())
            materialBodies += belt.pieces.map { it.body }
            if (bothSides) {
                val right = spec.side(TrackedSide.RIGHT)
                for (wheel in right.wheels) {
                    val c = right.envelope!!.wheelCenters.getValue(wheel.index)
                    val body = PhysicsRigidBody(TrackedDynamicBelt.wheelShape(right, wheel), wheel.massKg.toFloat()).apply {
                        owner = host
                        TrackedEnvelopeCollision.closedWheel().applyTo(this)
                        setInverseInertiaLocal(TrackedDynamicBelt.wheelInverseInertia(wheel))
                        setPhysicsLocation(origin.add(c.x.toFloat(), c.y.toFloat(), c.z.toFloat()))
                        setDamping(.05f, .1f)
                        friction = TrackedClosedBeltDrive.PASSIVE_WHEEL_FRICTION
                    }
                    space.addCollisionObject(body)
                    otherWheels[wheel.index] = body
                    val mount = right.mount(wheel.index)
                    val joint = TrackedJointFactory.create(mount.joint!!, hull, body)
                    mount.springRow?.let { TrackedSuspensionSprings.configure(joint, it) }
                    wheel.tensioner?.let { TrackedTensionerSpring.configure(joint, it, right.envelope!!.closedChain!!.idlerOffsetM * it.axis.z) }
                    otherMounts[wheel.index] = joint
                    joints += joint
                    space.addJoint(joint)
                }
                otherBelt = TrackedDynamicBelt(right, right.envelope!!, world, hull, otherWheels, "closed_native_right").also {
                    it.build(origin, Quaternion(), Vector3f(), Vector3f())
                    materialBodies += it.closedBodies
                }
            }
        }

        fun step(seconds: Double, targetMps: Double? = null, collectContacts: Boolean = true) {
            val drive = side.wheels.single { it.receivesDrive }
            repeat(kotlin.math.round(seconds / dt).toInt()) {
                val measured = TrackedClosedBeltDrive.circulationSpeed(hull, belt.pieces.map { it.body })
                val target = targetMps ?: 0.0
                val torque = if (targetMps == null) 0.0 else spec.drivetrain.maxDriveTorqueNm
                val idler = side.wheels.single { it.tensioner != null }
                TrackedTensionerSpring.regulate(mounts.getValue(idler.index), idler.tensioner!!,
                    idlerTravel(), TrackedClosedBeltDrive.requestedForce(target, measured, torque, drive.radius), dt,
                    belt.closedSlackM(), belt.publishedPinExtensionM)
                belt.applyClosedGuides(dt)
                TrackedClosedBeltDrive.applyWrapForce(hull, wheels.getValue(drive.index), drive.radius,
                    envelope.thicknessM, belt.pieces.map { it.body }, target, measured, torque, dt)
                TrackedClosedBeltDrive.configure(mounts.getValue(drive.index), drive.radius, measured,
                    if (targetMps == null) 0.0 else TrackedClosedBeltDrive.SYNC_TORQUE_NM)
                if (targetMps != null) {
                    if (!hull.isActive && !hull.isStatic) hull.activate(true)
                    wheels.values.forEach { if (!it.isActive) it.activate(true) }
                    belt.pieces.forEach { if (!it.body.isActive) it.body.activate(true) }
                }
                for (wheel in side.wheels.filter { it.isSuspended }) {
                    val body = wheels.getValue(wheel.index)
                    val mount = side.mount(wheel.index)
                    val relative = body.getPhysicsLocation(null).subtract(hull.getPhysicsLocation(null))
                    val rotation = hull.getPhysicsRotation(null)
                    val local = rotation.inverse().toRotationMatrix().mult(relative, Vector3f())
                    val q = (local.y - wheel.bindCenter.y.toFloat())
                    val atAnchor = if (hull.isStatic) Vector3f() else
                        hull.getLinearVelocity(null).add(hull.getAngularVelocity(null).cross(relative, Vector3f()))
                    val axis = rotation.toRotationMatrix().mult(Vector3f(0f, 1f, 0f), Vector3f())
                    val rate = body.getLinearVelocity(null).subtract(atAnchor).dot(axis)
                    TrackedSuspensionSprings.update(mounts.getValue(wheel.index), mount.springRow!!, q, rate)
                }
                otherBelt?.let { rightBelt ->
                    if (targetMps != null) {
                        otherWheels.values.forEach { if (!it.isActive) it.activate(true) }
                        rightBelt.closedBodies.forEach { if (!it.isActive) it.activate(true) }
                    }
                    val right = spec.side(TrackedSide.RIGHT)
                    val driveWheel = right.wheels.single { it.receivesDrive }
                    val speed = TrackedClosedBeltDrive.circulationSpeed(hull, rightBelt.closedBodies)
                    val idlerWheel = right.wheels.single { it.tensioner != null }
                    val local = hull.getPhysicsRotation(null).inverse().toRotationMatrix().mult(
                        otherWheels.getValue(idlerWheel.index).getPhysicsLocation(null).subtract(hull.getPhysicsLocation(null)), Vector3f())
                    TrackedTensionerSpring.regulate(otherMounts.getValue(idlerWheel.index), idlerWheel.tensioner!!,
                        (local.z - idlerWheel.bindCenter.z) * idlerWheel.tensioner.axis.z,
                         TrackedClosedBeltDrive.requestedForce(target, speed, torque, driveWheel.radius), dt,
                         rightBelt.closedSlackM(), rightBelt.publishedPinExtensionM)
                    rightBelt.applyClosedGuides(dt)
                    TrackedClosedBeltDrive.applyWrapForce(hull, otherWheels.getValue(driveWheel.index), driveWheel.radius,
                        envelope.thicknessM, rightBelt.closedBodies, target, speed, torque, dt)
                    TrackedClosedBeltDrive.configure(otherMounts.getValue(driveWheel.index), driveWheel.radius, speed,
                        if (targetMps == null) 0.0 else TrackedClosedBeltDrive.SYNC_TORQUE_NM)
                    for (wheel in right.wheels.filter { it.isSuspended }) {
                        val body = otherWheels.getValue(wheel.index)
                        val relative = body.getPhysicsLocation(null).subtract(hull.getPhysicsLocation(null))
                        val rotation = hull.getPhysicsRotation(null)
                        val localWheel = rotation.inverse().toRotationMatrix().mult(relative, Vector3f())
                        val atAnchor = hull.getLinearVelocity(null).add(hull.getAngularVelocity(null).cross(relative))
                        val axis = rotation.toRotationMatrix().mult(Vector3f.UNIT_Y, Vector3f())
                        TrackedSuspensionSprings.update(otherMounts.getValue(wheel.index), right.mount(wheel.index).springRow!!,
                            localWheel.y - wheel.bindCenter.y.toFloat(), body.getLinearVelocity(null).subtract(atAnchor).dot(axis))
                    }
                }
                space.update(dt, 0)
                for (loop in listOfNotNull(belt, otherBelt)) {
                    loop.applyClosedGuides(dt, afterSolve = true)
                    loop.updateWheelSupports()
                    maxGap = maxOf(maxGap, loop.publishedWorstGapM)
                    maxLateralOffset = maxOf(maxLateralOffset, loop.publishedLateralOffsetM)
                    maxPinExtension = maxOf(maxPinExtension, abs(loop.publishedPinExtensionM))
                }
                for (m in if (collectContacts) space.listManifoldIds() else LongArray(0)) {
                    val a = space.rigidBodyList.firstOrNull { it.nativeId() == PersistentManifolds.getBodyAId(m) }
                    val b = space.rigidBodyList.firstOrNull { it.nativeId() == PersistentManifolds.getBodyBId(m) }
                    for (i in 0 until PersistentManifolds.countPoints(m)) {
                        val impulse = ManifoldPoints.getAppliedImpulse(PersistentManifolds.getPointId(m, i)).toDouble()
                        if (a === ground || b === ground) {
                            val other = if (a === ground) b else a
                            if (other in wheels.values) wheelTerrainImpulse += impulse else trackTerrainImpulse += impulse
                        } else if ((a in wheels.values && b in materialBodies) ||
                            (b in wheels.values && a in materialBodies)) {
                            wheelLinkImpulse += impulse
                            if (impulse > 0.0) wheels.entries.firstOrNull { it.value === a || it.value === b }?.let { wheelContactIndices += it.key }
                        }
                    }
                }
                assertTrue(hull.getPhysicsLocation(null).y.isFinite(), "nonfinite hull")
            }
        }

        fun idlerTravel(): Double {
            val wheel = side.wheels.single { it.tensioner != null }
            val local = hull.getPhysicsRotation(null).inverse().toRotationMatrix().mult(
                wheels.getValue(wheel.index).getPhysicsLocation(null).subtract(hull.getPhysicsLocation(null)), Vector3f())
            return (local.z - wheel.bindCenter.z) * wheel.tensioner!!.axis.z
        }

        override fun close() {
            belt.destroy()
            otherBelt?.destroy()
            joints.toList().forEach { space.removeJoint(it); it.destroy() }
            wheels.values.forEach { space.removeCollisionObject(it) }
            otherWheels.values.forEach { space.removeCollisionObject(it) }
            space.removeCollisionObject(hull)
            if (groundEnabled) space.removeCollisionObject(ground)
            space.destroy()
        }
    }

    @Test fun materialLoopCarriesTheVehicleThroughActualWheelContacts() {
        Rig().use { r ->
            assertFalse(r.space.needsCollision(r.wheels.values.first(), r.ground))
            assertFalse(r.space.needsCollision(r.ground, r.wheels.values.first()))
            assertTrue(r.space.needsCollision(r.belt.pieces.first().body, r.ground))
            assertEquals(r.chain.links.size, r.belt.bodyCount)
            assertEquals(r.belt.bodyCount, r.belt.jointCount)
            assertTrue(r.belt.renderClosureGapsM().values.max() < 1e-4)
            r.step(5.0)
            println("closed support: hull=${r.hull.getPhysicsLocation(null)} gap=${r.maxGap} idler=${r.idlerTravel()} wheelLink=${r.wheelLinkImpulse} terrain=${r.trackTerrainImpulse} contacted=${r.wheelContactIndices}")
            assertTrue(r.trackTerrainImpulse > 0.0)
            assertTrue(r.wheelLinkImpulse > 0.0)
            assertEquals(0.0, r.wheelTerrainImpulse)
            assertEquals(r.side.wheels.size, r.wheelContactIndices.size)
            assertTrue(abs(r.idlerTravel()) <= .151)
            assertTrue(r.maxGap < .02, "existing 20 mm closure diagnostic")
            assertTrue(r.hull.getPhysicsLocation(null).y > .7f, "vehicle must remain carried")
        }
    }

    @Test fun recoilMovesTheIdlerAndKeepsTheClosedMaterialLoop() {
        Rig(fixedHull = true, groundEnabled = false).use { r ->
            r.step(5.0)
            val before = r.idlerTravel()
            val idler = r.side.wheels.single { it.tensioner != null }
            r.wheels.getValue(idler.index).applyCentralImpulse(Vector3f(0f, 0f, -2_000f))
            var peak = before
            repeat(60) { r.step(1.0 / 120); peak = maxOf(peak, r.idlerTravel()) }
            r.step(2.0)
            println("recoil: before=$before peak=$peak after=${r.idlerTravel()} gap=${r.maxGap}")
            assertTrue(peak > before + .0001, "impact must retract the idler")
            assertTrue(abs(r.idlerTravel()) <= .151)
            assertTrue(r.idlerTravel() < peak, "spring must recover after the impact")
            assertTrue(r.maxGap < .02)
        }
    }

    @Test fun sprocketMotorCirculatesLinksAndGroundContactsMoveTheHull() {
        Rig().use { r ->
            r.step(3.0)
            val start = r.hull.getPhysicsLocation(null).clone()
            val shoe = r.belt.pieces.first()
            val initialInHull = r.hull.getPhysicsRotation(null).inverse().toRotationMatrix().mult(
                shoe.body.getPhysicsLocation(null).subtract(start), Vector3f())
            val drive = r.side.wheels.single { it.receivesDrive }
            r.step(3.0, 2.0)
            val end = r.hull.getPhysicsLocation(null)
            val finalInHull = r.hull.getPhysicsRotation(null).inverse().toRotationMatrix().mult(
                shoe.body.getPhysicsLocation(null).subtract(end), Vector3f())
            println("closed drive: start=$start end=$end driveOmega=${r.wheels.getValue(drive.index).getAngularVelocity(null)} gap=${r.maxGap}")
            assertTrue(end.z > start.z + .1f, "passive terrain contacts must propel the hull forward")
            assertTrue(initialInHull.distance(finalInHull) > .5f, "a material shoe must circulate relative to the hull")
            assertTrue(r.maxGap < .02)
        }
    }

    @Test fun internalAxleMotorExchangesAngularMomentumWithoutExternalThrust() {
        val space = PhysicsSpace(PhysicsSpace.BroadphaseType.DBVT)
        val hull = PhysicsRigidBody(BoxCollisionShape(Vector3f(1f, 1f, 2f)), 10_000f)
        val wheel = PhysicsRigidBody(BoxCollisionShape(Vector3f(.2f, .35f, .35f)), 400f)
        var joint: New6Dof? = null
        try {
            space.setGravity(Vector3f())
            for (body in listOf(hull, wheel)) {
                body.setCollideWithGroups(0)
                body.setDamping(0f, 0f)
                space.addCollisionObject(body)
            }
            val compiledSide = TrackedClosedBeltTest.compile().side(TrackedSide.LEFT)
            val driveIndex = compiledSide.wheels.single { it.receivesDrive }.index
            val plan = compiledSide.mount(driveIndex).joint!!
            joint = TrackedJointFactory.create(plan.copy(
                frameInA = CompiledConstraintFrame(net.minecraft.world.phys.Vec3.ZERO),
                frameInB = CompiledConstraintFrame(net.minecraft.world.phys.Vec3.ZERO)), hull, wheel)
            space.addJoint(joint)
            TrackedClosedBeltDrive.configure(joint, .35, 2.0, 10_000.0)
            repeat(120) { space.update(1f / 240, 0) }
            val hullW = hull.getAngularVelocity(null).x.toDouble()
            val wheelW = wheel.getAngularVelocity(null).x.toDouble()
            val momentum = hullW / hull.getInverseInertiaLocal(null).x + wheelW / wheel.getInverseInertiaLocal(null).x
            assertTrue(wheelW > 0.0 && hullW < 0.0, "chassis must carry the motor reaction")
            assertEquals(0.0, momentum, .05, "internal motor cannot create net angular momentum")
            assertTrue(hull.getPhysicsLocation(null).length() < 1e-5 && wheel.getPhysicsLocation(null).length() < 1e-5)
            TrackedClosedBeltDrive.configure(joint, .35, 0.0, 0.0)
            val speedBeforeCoast = wheelW - hullW
            repeat(120) { space.update(1f / 240, 0) }
            val speedAfterCoast = wheel.getAngularVelocity(null).x - hull.getAngularVelocity(null).x
            assertEquals(speedBeforeCoast, speedAfterCoast.toDouble(), 1e-3, "coast must remove motor torque")
        } finally {
            joint?.let { space.removeJoint(it); it.destroy() }
            space.removeCollisionObject(wheel)
            space.removeCollisionObject(hull)
            space.destroy()
        }
    }

    @Test fun materialLoopRemainsStableAtProductionTopSpeed() {
        Rig().use { r ->
            r.step(5.0, collectContacts = false)
            r.maxGap = 0.0
            var peakSpeed = 0.0
            var maxAngular = 0.0
            var maxAngularStep = 0.0
            var lastAngular = r.hull.getAngularVelocity(null).clone()
            val startZ = r.hull.getPhysicsLocation(null).z
            repeat(2400) { i ->
                // Ramp the actual axle command instead of launching a stationary
                // belt at 15.6 m/s in one solver step.
                val target = r.spec.drivetrain.maxSpeedMps * minOf(1.0, i / 1200.0)
                r.step(r.dt.toDouble(), target, collectContacts = false)
                val angular = r.hull.getAngularVelocity(null)
                maxAngular = maxOf(maxAngular, angular.length().toDouble())
                maxAngularStep = maxOf(maxAngularStep, angular.distance(lastAngular).toDouble())
                lastAngular.set(angular)
                peakSpeed = maxOf(peakSpeed, r.hull.getLinearVelocity(null).z.toDouble())
                if (i % 480 == 479) {
                    val drive = r.side.wheels.single { it.receivesDrive }
                    val driveSpeed = r.wheels.getValue(drive.index).getAngularVelocity(null).x * drive.radius
                    println("high-speed sample t=${(i + 1) * r.dt} target=$target hull=${r.hull.getLinearVelocity(null).z} " +
                        "axle=$driveSpeed idler=${r.idlerTravel()} gap=${r.maxGap}")
                }
                assertTrue(abs(r.idlerTravel()) <= .151, "tensioner must remain inside its mechanical stops")
            }
            println("closed high speed: speed=$peakSpeed distance=${r.hull.getPhysicsLocation(null).z - startZ} " +
                "gap=${r.maxGap} omega=$maxAngular deltaOmega=$maxAngularStep unmappedPairs=${r.space.unmappedCollisionPairs}")
            assertTrue(peakSpeed >= 8.0, "must actually reach high speed")
            assertTrue(r.maxGap < .02, "unchanged 20 mm closure diagnostic")
            assertTrue(maxAngular < 1.0 && maxAngularStep < .15, "no violent pitch impulse on flat ground")
        }
    }

    @Test fun guideReactionPreservesMomentumAndDoesNotBrakeCirculation() {
        val space = PhysicsSpace(PhysicsSpace.BroadphaseType.DBVT)
        val shoe = PhysicsRigidBody(BoxCollisionShape(Vector3f(.3f, .05f, .1f)), 72f)
        val wheel = PhysicsRigidBody(BoxCollisionShape(Vector3f(.2f, .35f, .35f)), 400f)
        try {
            space.setGravity(Vector3f())
            for (b in listOf(shoe, wheel)) { b.setCollideWithGroups(0); space.addCollisionObject(b) }
            shoe.setPhysicsLocation(Vector3f(.03f, -.40f, 0f))
            shoe.setLinearVelocity(Vector3f(.5f, 0f, -3f))
            val before = shoe.getLinearVelocity(null).mult(shoe.mass).add(wheel.getLinearVelocity(null).mult(wheel.mass))
            TrackedWheelGuide.constrain(shoe, wheel, Vector3f.UNIT_X, Vector3f(0f, -.40f, 0f), .4f, 1f / 240)
            val after = shoe.getLinearVelocity(null).mult(shoe.mass).add(wheel.getLinearVelocity(null).mult(wheel.mass))
            assertEquals(before.x.toDouble(), after.x.toDouble(), 1e-4)
            assertEquals(before.y.toDouble(), after.y.toDouble(), 1e-4)
            assertEquals(before.z.toDouble(), after.z.toDouble(), 1e-4)
            assertEquals(-3.0, shoe.getLinearVelocity(null).z.toDouble(), 1e-6)
            assertTrue(shoe.getLinearVelocity(null).x < .5f)
            assertTrue(wheel.getLinearVelocity(null).x > 0f)
        } finally {
            space.removeCollisionObject(shoe); space.removeCollisionObject(wheel); space.destroy()
        }
    }

    @Test fun forwardBrakeReverseKeepsGuidedShoesAndTensionerReserve() {
        Rig().use { r ->
            r.step(2.0)
            r.step(2.0, 4.0, collectContacts = false)
            val forward = r.hull.getLinearVelocity(null).z
            r.step(1.5, 0.0, collectContacts = false)
            val stopped = r.hull.getLinearVelocity(null).z
            r.step(2.0, -3.0, collectContacts = false)
            val reversed = r.hull.getLinearVelocity(null).z
            println("guided reversal forward=$forward brake=$stopped reverse=$reversed idler=${r.idlerTravel()} gap=${r.maxGap}")
            assertTrue(forward > .5f)
            assertTrue(abs(stopped) < abs(forward))
            assertTrue(reversed < -.5f)
            assertTrue(r.maxGap < .02)
            assertTrue(abs(r.idlerTravel()) < .14, "must retain useful idler travel")
        }
    }

    @Test fun bothSidesCarryAnUnrestrictedHullThroughReversal() {
        Rig(bothSides = true).use { r ->
            val started = System.nanoTime()
            r.step(2.0, collectContacts = false)
            r.step(2.0, 4.0, collectContacts = false)
            val forward = r.hull.getLinearVelocity(null).z
            r.step(1.5, 0.0, collectContacts = false)
            val brake = r.hull.getLinearVelocity(null).z
            r.step(2.0, -3.0, collectContacts = false)
            r.belt.updateWheelSupports()
            println("full-native forward=$forward brake=$brake reverse=${r.hull.getLinearVelocity(null).z} " +
                "lateralPeak=${r.maxLateralOffset} extensionPeak=${r.maxPinExtension} gap=${r.maxGap} wall=${(System.nanoTime() - started) / 1e9}")
            assertTrue(forward > .5f)
            assertTrue(abs(brake) < 1f)
            assertTrue(r.hull.getLinearVelocity(null).z < -.5f)
            assertTrue(r.maxLateralOffset < .03)
            assertTrue(r.maxGap < .02)
        }
    }

}
