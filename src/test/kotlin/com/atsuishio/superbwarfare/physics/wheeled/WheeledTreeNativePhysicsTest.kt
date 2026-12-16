package com.atsuishio.superbwarfare.physics.wheeled

import cn.solarmoon.spark_core.physics.NativePhysicsLoader
import cn.solarmoon.spark_core.physics.articulation.MultiBodyAttachment
import cn.solarmoon.spark_core.physics.articulation.MultiBodyDefinition
import cn.solarmoon.spark_core.physics.articulation.MultiBodyInitialState
import cn.solarmoon.spark_core.physics.articulation.MultiBodyQueries
import cn.solarmoon.spark_core.physics.articulation.MultiBodySteps
import cn.solarmoon.spark_core.physics.articulation.Rotation3d
import cn.solarmoon.spark_core.physics.articulation.Vector3d
import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelRole
import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelSide
import com.atsuishio.superbwarfare.physics.VehicleMassPlan
import com.atsuishio.superbwarfare.physics.VehiclePhysicsSettings
import com.atsuishio.superbwarfare.physics.WheelStationSpec
import com.atsuishio.superbwarfare.physics.tracked.AnimatedBeltRuntime
import com.atsuishio.superbwarfare.physics.tracked.ServoGains
import com.atsuishio.superbwarfare.physics.tracked.TrackedContactDrive
import com.atsuishio.superbwarfare.physics.tracked.TrackedContactKernel
import com.atsuishio.superbwarfare.physics.tracked.TrackedDriveController
import com.atsuishio.superbwarfare.physics.tracked.TrackedMassProperties
import com.atsuishio.superbwarfare.physics.tracked.TrackedSide
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleRuntime
import com.atsuishio.superbwarfare.physics.tracked.belt.AnimatedBeltNativePhysicsTest
import com.atsuishio.superbwarfare.physics.tracked.linkMaterial
import com.atsuishio.superbwarfare.physics.tracked.toArticulation
import com.atsuishio.superbwarfare.physics.tracked.toMinecraft
import com.jme3.bullet.MultiBody
import com.jme3.bullet.MultiBodySpace
import com.jme3.bullet.PhysicsSpace
import com.jme3.bullet.SolverMode
import com.jme3.bullet.StepFlag
import com.jme3.bullet.collision.ContactPointFlag
import com.jme3.bullet.collision.ManifoldPoints
import com.jme3.bullet.collision.PersistentManifolds
import com.jme3.bullet.collision.PhysicsCollisionObject
import com.jme3.bullet.collision.shapes.BoxCollisionShape
import com.jme3.bullet.collision.shapes.MeshCollisionShape
import com.jme3.bullet.collision.shapes.infos.IndexedMesh
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Vector3f
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Native 60 Hz physics contracts for wheeled multibody rest stability, anti-roll cornering grip,
 * and tracked 99A anisotropic grouser lateral grip (without impeding pivot turns).
 */
class WheeledTreeNativePhysicsTest {
    companion object {
        init {
            System.setProperty("spark.physics.articulation.level", "true")
            NativePhysicsLoader.load()
        }
    }

    private data class WheelRig(
        val station: WheelStationSpec,
        val point: WheelPlanPoint,
        val suspensionLink: Int,
        val wheelLink: Int,
        val steered: Boolean,
        val massKg: Double,
        var staticLoadN: Double = 0.0,
        var stiffnessNPerM: Double = 0.0,
        var dampingNsPerM: Double = 0.0,
        var steerGains: ServoGains? = null,
        var steerRow: MultiBodyAttachment? = null,
        var driveRow: MultiBodyAttachment? = null,
        var lateralRow: MultiBodyAttachment? = null,
        var steerTargetRad: Double = 0.0,
        var contactImpulseNs: Double = 0.0,
        var contactNormal: Vec3? = null,
        var driveImpulseNs: Double = 0.0,
        var colliderId: Long = 0L,
    )

    private data class AntiRollPair(
        val left: WheelRig,
        val right: WheelRig,
        val row: MultiBodyAttachment,
        val stiffness: Double,
        val damping: Double,
        val maxImpulse: Double,
    )

    private class WheeledRig(
        val totalMassKg: Float,
        val hullHalf: Vec3,
        val stations: List<WheelStationSpec>,
        val settings: VehiclePhysicsSettings = VehiclePhysicsSettings(),
        val useMeshFloor: Boolean = false,
        val grade: Double = 0.0,
    ) : AutoCloseable {
        val dt = 1.0 / MultiBodySteps.LEVEL_STEP_HZ
        val space: MultiBodySpace
        val tree: MultiBody
        val query: MultiBodyQueries
        val wheels: List<WheelRig>
        val antiRollPairs: List<AntiRollPair>
        val steering: SteeringGeometry
        val rolloverLateralAccelMps2: Double
        val attachments = ArrayList<AutoCloseable>()
        val floor: PhysicsRigidBody
        val wheelByColliderId = HashMap<Long, WheelRig>()
        var leadSteerRad = 0.0

        init {
            space = object : MultiBodySpace(Vector3f(-500f, -100f, -500f), Vector3f(500f, 100f, 500f), PhysicsSpace.BroadphaseType.DBVT) {
                override fun needsCollision(a: PhysicsCollisionObject?, b: PhysicsCollisionObject?): Boolean =
                    a != null && b != null && a.isStatic != b.isStatic

                override fun onContactConceived(pointId: Long, manifoldId: Long, a: PhysicsCollisionObject, b: PhysicsCollisionObject): Boolean {
                    handleContact(pointId, a, b)
                    return true
                }

                override fun onContactProcessed(a: PhysicsCollisionObject, b: PhysicsCollisionObject, pointId: Long) {
                    handleContact(pointId, a, b)
                }
            }
            space.setGravity(Vector3f(0f, -settings.gravity.toFloat(), 0f))
            space.solverInfo.setMode(
                SolverMode.SIMD or SolverMode.WarmStart or SolverMode.CacheFriendly or
                    SolverMode.CacheDirection or SolverMode.ArticulatedWarmStart or SolverMode.Interleave or
                    SolverMode.Use2Directions,
            )
            space.solverInfo.setNumIterations(20)

            floor = if (useMeshFloor) {
                val verts = ArrayList<Vector3f>()
                for (x in -16 until 16) {
                    for (z in -16 until 16) {
                        val x0 = x.toFloat(); val x1 = (x + 1).toFloat()
                        val z0 = z.toFloat(); val z1 = (z + 1).toFloat()
                        verts += Vector3f(x0, 0f, z0); verts += Vector3f(x0, 0f, z1); verts += Vector3f(x1, 0f, z1)
                        verts += Vector3f(x0, 0f, z0); verts += Vector3f(x1, 0f, z1); verts += Vector3f(x1, 0f, z0)
                    }
                }
                val mesh = IndexedMesh(verts.toTypedArray(), IntArray(verts.size) { it })
                val shape = MeshCollisionShape(true, mesh).apply { margin = 0.02f }
                PhysicsRigidBody(shape, 0f).apply { friction = 0.5f; restitution = 0f; setPhysicsLocation(Vector3f(0f, -0.02f, 0f)) }
            } else {
                val shape = BoxCollisionShape(400f, 0.5f, 400f).apply { margin = 0.001f }
                val pitch = kotlin.math.atan(grade)
                val tilt = com.jme3.math.Quaternion().fromAngleNormalAxis(-pitch.toFloat(), Vector3f.UNIT_X)
                PhysicsRigidBody(shape, 0f).apply {
                    friction = 0.5f
                    restitution = 0f
                    setPhysicsRotation(tilt)
                    setPhysicsLocation(Vector3f(0f, (-0.5 * kotlin.math.cos(pitch)).toFloat(),
                        (0.5 * kotlin.math.sin(pitch)).toFloat()))
                }
            }
            space.addCollisionObject(floor)

            val plan = VehicleMassPlan.wheeled(totalMassKg, settings, false, true, null, null)
            val links = ArrayList<MultiBodyDefinition.Link>()
            val points = stations.map { WheelPlanPoint(it.center.x, it.center.z) }
            steering = SteeringGeometry.of(points)!!
            val wheelMassKg = plan.wheelMassKg.toDouble() / stations.size

            wheels = stations.mapIndexed { ordinal, station ->
                val steered = ordinal in steering.steered
                val carrierMassKg = if (steered) wheelMassKg * WheeledTreeRuntime.KNUCKLE_MASS_SHARE else wheelMassKg
                val suspensionLink = links.size
                links += makeWheelLink(station, carrierMassKg, MultiBodyDefinition.Joint.PRISMATIC, -1, station.center)
                val rollingLink = if (steered) {
                    links += makeWheelLink(station, wheelMassKg - carrierMassKg, MultiBodyDefinition.Joint.REVOLUTE, suspensionLink, Vec3.ZERO)
                    suspensionLink + 1
                } else suspensionLink
                WheelRig(station, points[ordinal], suspensionLink, rollingLink, steered, wheelMassKg)
            }

            val hullShape = BoxCollisionShape(hullHalf.x.toFloat(), hullHalf.y.toFloat(), hullHalf.z.toFloat()).apply { margin = 0.001f }
            val baseMaterial = linkMaterial(hullShape, plan.chassisMassKg)
            val definition = MultiBodyDefinition(baseMaterial, false, false, links)
            val loads = staticWheelLoads(points, plan.chassisMassKg.toDouble() * settings.gravity, 0.0, 0.0)
            for ((i, w) in wheels.withIndex()) w.staticLoadN = loads[i]

            val minHalfTrack = stations.minOf { abs(it.center.x) }.coerceAtLeast(0.2)
            val cgHeight = stations.map { -(it.center.y - it.contactRadius) }.average().coerceAtLeast(0.2)
            rolloverLateralAccelMps2 = settings.gravity * (minHalfTrack / cgHeight) * WheeledTreeRuntime.ROLLOVER_SAFETY_SHARE

            tree = definition.create(settings.linearDamping.toDouble(), settings.angularDamping.toDouble())
            val lowestWheelBottom = stations.minOf { it.center.y - it.contactRadius }
            val pitch = kotlin.math.atan(grade)
            val height = -lowestWheelBottom + 0.05
            MultiBodyInitialState.initialize(
                tree, Vector3d(0.0, height * kotlin.math.cos(pitch), -height * kotlin.math.sin(pitch)),
                Rotation3d(-kotlin.math.sin(pitch * 0.5), 0.0, 0.0, kotlin.math.cos(pitch * 0.5)),
                Vector3d.ZERO, Vector3d.ZERO, DoubleArray(tree.countPositionVariables()), DoubleArray(tree.countDofs()),
            )
            tree.addBaseCollider(hullShape).apply { friction = settings.friction; restitution = 0f }
            for (wheel in wheels) {
                val shape = WheeledTreeRuntime.crownedWheelShape(wheel.station.contactRadius, wheel.station.halfWidth, WheeledTreeRuntime.COLLIDER_SIDES)
                val collider = tree.getLink(wheel.wheelLink).addCollider(shape)
                collider.friction = 0f; collider.restitution = 0f
                wheel.colliderId = collider.nativeId()
                wheelByColliderId[collider.nativeId()] = wheel
            }
            space.addMultiBody(tree)
            query = MultiBodyQueries(space, tree)
            attachments += query

            val omega = 2.0 * PI * settings.wheelSuspensionFrequency.coerceIn(0.5f, 5f)
            val sagM = settings.gravity / (omega * omega)
            for (wheel in wheels) {
                val stiffness = wheel.staticLoadN / sagM
                val cornerMassKg = wheel.staticLoadN / settings.gravity
                val damping = 2.0 * settings.wheelSuspensionDampingRatio * sqrt(stiffness * cornerMassKg)
                val maxForce = max(settings.suspensionMaxForce.toDouble(), wheel.staticLoadN * WheeledTreeRuntime.MAX_LOAD_MULTIPLE)
                wheel.stiffnessNPerM = stiffness
                wheel.dampingNsPerM = damping
                attachments += MultiBodyAttachment.suspension(space, tree, wheel.suspensionLink, stiffness, damping, -sagM, maxForce)
                attachments += MultiBodyAttachment.prismaticLimit(space, tree, wheel.suspensionLink, -settings.suspensionTravelDown.toDouble(), settings.suspensionTravelUp.toDouble(), maxForce * dt)
                if (wheel.steered) {
                    val inertiaY = TrackedMassProperties.cylinder(
                        "steer", wheel.massKg * (1.0 - WheeledTreeRuntime.KNUCKLE_MASS_SHARE),
                        wheel.station.contactRadius, wheel.station.halfWidth, Vec3(1.0, 0.0, 0.0),
                    ).inertiaKgM2.y
                    wheel.steerGains = ServoGains.of(inertiaY, WheeledTreeRuntime.STEER_BANDWIDTH_HZ, 1.0)
                    val maxSteerRad = settings.wheelSteeringAngle.toDouble() * settings.steeringScale
                    val stopRad = max(abs(steering.wheelAngle(wheel.point, maxSteerRad)), abs(steering.wheelAngle(wheel.point, -maxSteerRad))) + WheeledTreeRuntime.STEER_STOP_MARGIN_RAD
                    val steerLimitN = max(settings.wheelSteeringForce.toDouble(), wheel.staticLoadN * wheel.station.contactRadius * 4.0)
                    attachments += MultiBodyAttachment.jointLimit(space, tree, wheel.wheelLink, -stopRad, stopRad, steerLimitN * dt * 2.0)
                    wheel.steerRow = MultiBodyAttachment.weightedRow(space, tree).also { attachments += it }
                }
                wheel.driveRow = MultiBodyAttachment.weightedRow(space, tree).also { attachments += it }
                wheel.lateralRow = MultiBodyAttachment.weightedRow(space, tree).also { attachments += it }
            }

            val antiRollShare = (settings.suspensionAntiRoll.toDouble() * WheeledTreeRuntime.ANTI_ROLL_STIFFNESS_FACTOR).coerceIn(0.0, 0.5)
            val pairs = ArrayList<AntiRollPair>()
            if (antiRollShare > 0.0) {
                val leftWheels = wheels.filter { it.station.side == WheelSide.LEFT }
                val rightWheels = wheels.filter { it.station.side == WheelSide.RIGHT }
                for (lw in leftWheels) {
                    val rw = rightWheels.minByOrNull { abs(it.point.z - lw.point.z) } ?: continue
                    if (abs(rw.point.z - lw.point.z) > WheeledTreeRuntime.ANTI_ROLL_AXLE_TOLERANCE_M) continue
                    val kMean = 0.5 * (lw.stiffnessNPerM + rw.stiffnessNPerM)
                    val cMean = 0.5 * (lw.dampingNsPerM + rw.dampingNsPerM)
                    val loadMean = 0.5 * (lw.staticLoadN + rw.staticLoadN)
                    val row = MultiBodyAttachment.weightedRow(space, tree).also { attachments += it }
                    pairs += AntiRollPair(lw, rw, row, kMean * antiRollShare, cMean * antiRollShare, loadMean * WheeledTreeRuntime.ANTI_ROLL_MAX_LOAD_MULTIPLE * dt)
                }
            }
            antiRollPairs = pairs
        }

        private fun makeWheelLink(station: WheelStationSpec, massKg: Double, joint: MultiBodyDefinition.Joint, parent: Int, pivot: Vec3): MultiBodyDefinition.Link {
            val mass = TrackedMassProperties.cylinder("w", massKg, station.contactRadius, station.halfWidth, Vec3(1.0, 0.0, 0.0))
            return MultiBodyDefinition.Link(
                MultiBodyDefinition.Material(mass.massKg, mass.inertiaKgM2.toArticulation()),
                joint, parent, Rotation3d.IDENTITY, Vector3d(0.0, 1.0, 0.0), pivot.toArticulation(), Vector3d.ZERO, true,
            )
        }

        private fun handleContact(pointId: Long, a: PhysicsCollisionObject, b: PhysicsCollisionObject) {
            val wheelIsA = wheelByColliderId.containsKey(a.nativeId())
            val wheelIsB = wheelByColliderId.containsKey(b.nativeId())
            if (!wheelIsA && !wheelIsB) return
            if (useMeshFloor) {
                val sign = if (wheelIsA) 1f else -1f
                ManifoldPoints.setNormalWorldOnB(pointId, Vector3f(0f, sign, 0f))
            }
            ManifoldPoints.setCombinedFriction(pointId, 0f)
        }

        fun step(throttle: Double = 0.0, steer: Double = 0.0, targetSpeed: Double = 29.6, engineActive: Boolean = false, brake: Boolean = false) {
            val base = query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO))
            val groundSpeed = base.velocity().toMinecraft().horizontalDistance()
            val positions = query.jointPositions()
            val maxSteerRad = settings.wheelSteeringAngle.toDouble() * settings.steeringScale
            val grip = settings.wheelLateralFriction.toDouble() * settings.gravity
            val corneringAccel = min(grip * settings.wheelCorneringGripShare, rolloverLateralAccelMps2)
            val lock = min(maxSteerRad * steeringAuthority(groundSpeed), corneringSteerLimit(groundSpeed, steering.baseM, corneringAccel))
            val goal = -steer.coerceIn(-1.0, 1.0) * lock
            val rate = maxSteerRad / settings.wheelSteerTime.toDouble()
            leadSteerRad += (goal - leadSteerRad).coerceIn(-rate * dt, rate * dt)

            for (wheel in wheels) {
                val row = wheel.steerRow ?: continue
                val gains = wheel.steerGains ?: continue
                val target = steering.wheelAngle(wheel.point, leadSteerRad)
                val targetRate = (target - wheel.steerTargetRad) / dt
                wheel.steerTargetRad = target
                val limit = settings.wheelSteeringForce.toDouble() * dt
                row.updateJointRow(intArrayOf(wheel.wheelLink), doubleArrayOf(1.0), positions[wheel.wheelLink] - target, gains.stiffness, gains.damping, -limit, limit, targetRate)
            }

            for (pair in antiRollPairs) {
                val diff = positions[pair.left.suspensionLink] - positions[pair.right.suspensionLink]
                pair.row.updateJointRow(
                    intArrayOf(pair.left.suspensionLink, pair.right.suspensionLink),
                    WheeledTreeRuntime.ANTI_ROLL_WEIGHTS,
                    diff, pair.stiffness, pair.damping, -pair.maxImpulse, pair.maxImpulse, 0.0,
                )
            }

            val parkedRest = (!engineActive || brake) && groundSpeed < WheeledTreeRuntime.PARKED_LOCK_SPEED_MPS

            for (wheel in wheels) {
                val driveRow = wheel.driveRow!!
                val lateralRow = wheel.lateralRow!!
                val normal = wheel.contactNormal
                val heading = query.direction(wheel.wheelLink, Vector3d(0.0, 0.0, 1.0)).toMinecraft()
                val along = normal?.let { heading.subtract(it.scale(heading.dot(it))) }
                if (normal == null || along == null || along.lengthSqr() < 1e-6) {
                    driveRow.deactivateRow()
                    lateralRow.deactivateRow()
                    continue
                }
                val tangent = along.normalize()
                val across = normal.cross(tangent).normalize()
                val radius = wheel.station.contactRadius
                val offset = normal.scale(-radius)
                val local = Vector3d(
                    offset.dot(query.direction(wheel.wheelLink, Vector3d(1.0, 0.0, 0.0)).toMinecraft()),
                    offset.dot(query.direction(wheel.wheelLink, Vector3d(0.0, 1.0, 0.0)).toMinecraft()),
                    offset.dot(heading),
                )
                val contactState = query.point(MultiBodyQueries.Point(wheel.wheelLink, local))
                val at = contactState.position()
                val speed = contactState.velocity().toMinecraft().dot(tangent)
                val load = wheel.contactImpulseNs
                val tyreImpulse = settings.wheelTyreFriction.toDouble() * load
                val torqueImpulse = settings.wheelDriveTorque.toDouble() / radius * dt
                val demand = throttle * targetSpeed * steering.speedFactor(wheel.point, leadSteerRad)
                val target: Double
                val bound: Double
                val driveCompliance: Boolean
                when {
                    !engineActive || brake -> {
                        target = slewSurfaceSpeed(speed, 0.0, settings.wheelAcceleration.toDouble(), settings.wheelBrakeDeceleration.toDouble(), dt)
                        bound = min(tyreImpulse, torqueImpulse)
                        driveCompliance = !parkedRest
                    }
                    abs(throttle) < WheeledTreeRuntime.COAST_THROTTLE -> {
                        target = 0.0
                        bound = settings.wheelRollingResistance.toDouble() * load
                        driveCompliance = false
                    }
                    else -> {
                        target = drivenSurfaceSpeed(speed, demand, tangent.y, settings.gravity,
                            settings.wheelAcceleration.toDouble(), settings.wheelBrakeDeceleration.toDouble(), dt, normal.y)
                        bound = min(tyreImpulse, torqueImpulse)
                        driveCompliance = true
                    }
                }
                val links = intArrayOf(wheel.suspensionLink)
                val point = doubleArrayOf(at.x(), at.y(), at.z())
                val cornerMass = (load / dt) / settings.gravity
                if (driveCompliance && tyreImpulse > 0.0 && cornerMass > 0.0) {
                    val slipDamping = (cornerMass / dt) * WheeledTreeRuntime.DRIVE_SLIP_COMPLIANCE_GAIN
                    driveRow.updatePointRow(
                        links, point, doubleArrayOf(1.0), tangent.toArticulation(),
                        0.0, WheeledTreeRuntime.IMPLICIT_DAMPING_EPSILON_STIFFNESS, slipDamping, -bound, bound, target,
                    )
                } else {
                    driveRow.updatePointRow(links, point, doubleArrayOf(1.0), tangent.toArticulation(), 0.0, 0.0, 0.0, -bound, bound, target)
                }

                val used = if (tyreImpulse > 0.0) min(abs(wheel.driveImpulseNs) / tyreImpulse, WheeledTreeRuntime.MAX_DRIVE_FRICTION_SHARE) else 0.0
                val cornering = settings.wheelLateralFriction.toDouble() * load * sqrt(1.0 - used * used)
                if (!parkedRest && cornering > 0.0 && cornerMass > 0.0) {
                    val latGain = if (wheel.steered) WheeledTreeRuntime.FRONT_LATERAL_COMPLIANCE_GAIN else WheeledTreeRuntime.REAR_LATERAL_COMPLIANCE_GAIN
                    val latDamping = (cornerMass / dt) * latGain
                    lateralRow.updatePointRow(
                        links, point, doubleArrayOf(1.0), across.toArticulation(),
                        0.0, WheeledTreeRuntime.IMPLICIT_DAMPING_EPSILON_STIFFNESS, latDamping, -cornering, cornering, 0.0,
                    )
                } else {
                    lateralRow.updatePointRow(links, point, doubleArrayOf(1.0), across.toArticulation(), 0.0, 0.0, 0.0, -cornering, cornering, 0.0)
                }
            }

            MultiBodySteps.step60(space, StepFlag.contactConceived or StepFlag.contactProcessed)

            for (wheel in wheels) {
                wheel.driveImpulseNs = if (wheel.contactImpulseNs > 0.0) wheel.driveRow?.impulses()?.firstOrNull() ?: 0.0 else 0.0
                wheel.contactImpulseNs = 0.0
                wheel.contactNormal = null
            }
            val nSum = HashMap<WheelRig, Triple<Double, Double, Double>>()
            for (manifoldId in space.listManifoldIds()) {
                val bodyA = PersistentManifolds.getBodyAId(manifoldId)
                val bodyB = PersistentManifolds.getBodyBId(manifoldId)
                val wheel = wheelByColliderId[bodyA] ?: wheelByColliderId[bodyB] ?: continue
                val wheelIsA = wheelByColliderId.containsKey(bodyA)
                val normalVec = Vector3f()
                for (pointId in PersistentManifolds.listPointIds(manifoldId)) {
                    val imp = ManifoldPoints.getAppliedImpulse(pointId).toDouble()
                    if (imp <= 0.0) continue
                    ManifoldPoints.getNormalWorldOnB(pointId, normalVec)
                    val s = if (wheelIsA) 1.0 else -1.0
                    wheel.contactImpulseNs += imp
                    val prev = nSum[wheel] ?: Triple(0.0, 0.0, 0.0)
                    nSum[wheel] = Triple(prev.first + normalVec.x * s * imp, prev.second + normalVec.y * s * imp, prev.third + normalVec.z * s * imp)
                }
            }
            for ((wheel, n) in nSum) {
                val v = Vec3(n.first, n.second, n.third)
                if (v.lengthSqr() > 1e-12) wheel.contactNormal = v.normalize()
            }
        }

        override fun close() {
            attachments.reversed().forEach { it.close() }
            space.removeMultiBody(tree)
            space.removeCollisionObject(floor)
        }
    }

    @Test
    fun drivenWheelsHoldSpeedOnAContinuousGradeInBothDirections() {
        NativePhysicsLoader.load()
        val targetSpeed = 5.0
        for (sign in listOf(-1.0, 1.0)) {
            val grade = 0.5 * sign
            val length = hypot(1.0, grade)
            val tangent = Vector3d(0.0, grade / length, 1.0 / length)
            WheeledRig(3000f, Vec3(1.1875, 0.5, 3.41), pickupStations(), grade = grade).use { rig ->
                repeat(90) { rig.step(brake = true) }
                rig.tree.setBaseVelocity(Vector3f(0f, (tangent.y() * targetSpeed * sign).toFloat(),
                    (tangent.z() * targetSpeed * sign).toFloat()))
                var sum = 0.0
                var count = 0
                var entryMinimum = targetSpeed
                for (step in 0 until 60) {
                    rig.step(throttle = sign, targetSpeed = targetSpeed, engineActive = true)
                    val speed = rig.query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO)).velocity().dot(tangent) * sign
                    entryMinimum = min(entryMinimum, speed)
                    if (step >= 30) {
                        sum += speed
                        count++
                    }
                }
                val steady = sum / count
                println("[WHEELED_GRADE] sign=$sign target=$targetSpeed minimum=$entryMinimum steady=$steady")
                assertTrue(abs(steady - targetSpeed) < 0.006, "settled uphill speed was $steady for direction $sign")
            }
        }
    }

    private fun pickupStations(): List<WheelStationSpec> {
        val ox = 0.0; val oy = 0.719; val oz = 0.563
        return listOf(
            WheelStationSpec(0, WheelSide.LEFT, WheelRole.SUPPORT, Vec3(1.0 - ox, 0.5 - oy, 2.875 - oz), 0.5, 0.25, 0.5, true, 0.5),
            WheelStationSpec(1, WheelSide.LEFT, WheelRole.SUPPORT, Vec3(1.0 - ox, 0.5 - oy, -1.28 - oz), 0.5, 0.25, 0.5, false, 0.5),
            WheelStationSpec(0, WheelSide.RIGHT, WheelRole.SUPPORT, Vec3(-1.0 - ox, 0.5 - oy, 2.875 - oz), 0.5, 0.25, 0.5, true, 0.5),
            WheelStationSpec(1, WheelSide.RIGHT, WheelRole.SUPPORT, Vec3(-1.0 - ox, 0.5 - oy, -1.28 - oz), 0.5, 0.25, 0.5, false, 0.5),
        )
    }

    private fun truckStations(): List<WheelStationSpec> {
        val ox = 0.0; val oy = 1.625; val oz = 0.71875
        return listOf(
            WheelStationSpec(0, WheelSide.LEFT, WheelRole.SUPPORT, Vec3(1.0156 - ox, 0.547 - oy, 3.203 - oz), 0.547, 0.2656, 0.547, true, 0.547),
            WheelStationSpec(1, WheelSide.LEFT, WheelRole.SUPPORT, Vec3(1.0156 - ox, 0.547 - oy, -1.66 - oz), 0.547, 0.2656, 1.1563, false, 0.547),
            WheelStationSpec(0, WheelSide.RIGHT, WheelRole.SUPPORT, Vec3(-1.0156 - ox, 0.547 - oy, 3.203 - oz), 0.547, 0.2656, 0.547, true, 0.547),
            WheelStationSpec(1, WheelSide.RIGHT, WheelRole.SUPPORT, Vec3(-1.0156 - ox, 0.547 - oy, -1.66 - oz), 0.547, 0.2656, 1.1563, false, 0.547),
        )
    }

    @Test
    fun crownedWheelEliminatesRestChatteringOnFlatMesh() {
        for ((label, mass, half, stations) in listOf(
            listOf("pickup", 3000f, Vec3(1.1875, 0.5, 3.41), pickupStations()),
            listOf("truck", 100000f, Vec3(1.25, 0.6875, 4.2188), truckStations()),
        )) {
            WheeledRig(mass as Float, half as Vec3, @Suppress("UNCHECKED_CAST") (stations as List<WheelStationSpec>), useMeshFloor = true).use { rig ->
                var maxSpeed = 0.0
                var maxSpin = 0.0
                for (step in 1..360) {
                    rig.step()
                    if (step > 300) {
                        val m = rig.query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO))
                        maxSpeed = max(maxSpeed, hypot(hypot(m.velocity().x(), m.velocity().y()), m.velocity().z()))
                        maxSpin = max(maxSpin, hypot(hypot(m.angularVelocity().x(), m.angularVelocity().y()), m.angularVelocity().z()))
                    }
                }
                println("[WHEELED_REST $label] maxSpeed=${"%.6f".format(maxSpeed)} maxSpin=${"%.6f".format(maxSpin)}")
                assertTrue(maxSpeed < 0.002, "$label rest linear speed must be near zero, was $maxSpeed")
                assertTrue(maxSpin < 0.002, "$label rest angular speed must be near zero, was $maxSpin")
            }
        }
    }

    @Test
    fun wheeledHighSpeedCorneringAndParkedShoveHoldGrip() {
        // Low-CG pickup (throttle, coast, brake) and high-CG truck (rollover-protected cornering)
        for ((label, mass, half, stations, topSpeed) in listOf(
            listOf("pickup", 3000f, Vec3(1.1875, 0.5, 3.41), pickupStations(), 29.6),
            listOf("truck", 100000f, Vec3(1.25, 0.6875, 4.2188), truckStations(), 25.0),
        )) {
            for (mode in listOf("THROTTLE_TURN", "COAST_TURN", "BRAKE_TURN")) {
                if (label == "truck" && mode != "THROTTLE_TURN") continue
                WheeledRig(
                    mass as Float, half as Vec3,
                    @Suppress("UNCHECKED_CAST") (stations as List<WheelStationSpec>),
                    useMeshFloor = false,
                ).use { rig ->
                    repeat(60) { rig.step(engineActive = false) }
                    repeat(240) { rig.step(throttle = 1.0, steer = 0.0, targetSpeed = topSpeed as Double, engineActive = true) }
                    var maxRearSlip = 0.0
                    var maxRoll = 0.0
                    var totalYawDeg = 0.0
                    for (step in 1..180) {
                        when (mode) {
                            "THROTTLE_TURN" -> rig.step(throttle = 1.0, steer = 1.0, targetSpeed = topSpeed as Double, engineActive = true)
                            "COAST_TURN" -> rig.step(throttle = 0.0, steer = 1.0, targetSpeed = topSpeed as Double, engineActive = true)
                            "BRAKE_TURN" -> rig.step(throttle = 0.0, steer = 1.0, targetSpeed = topSpeed as Double, engineActive = true, brake = true)
                        }
                        val base = rig.query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO))
                        val v = base.velocity().toMinecraft()
                        val w = base.angularVelocity().toMinecraft()
                        val fwd = rig.query.direction(-1, Vector3d(0.0, 0.0, 1.0)).toMinecraft()
                        val left = rig.query.direction(-1, Vector3d(1.0, 0.0, 0.0)).toMinecraft()
                        val vF = v.dot(fwd); val vL = v.dot(left)
                        val vRearLat = vL + w.y * rig.steering.pivotZ
                        if (v.horizontalDistance() > 1.0) {
                            maxRearSlip = max(maxRearSlip, Math.toDegrees(atan2(abs(vRearLat), max(abs(vF), 0.1))))
                        }
                        maxRoll = max(maxRoll, Math.toDegrees(asin(abs(left.y).coerceIn(0.0, 1.0))))
                        totalYawDeg += Math.toDegrees(abs(w.y)) * rig.dt
                    }
                    println("[WHEELED_CORNER $label $mode] maxRearSlipDeg=${"%.2f".format(maxRearSlip)} maxRollDeg=${"%.2f".format(maxRoll)} totalYawDeg=${"%.1f".format(totalYawDeg)}")
                    assertTrue(maxRearSlip < 5.0, "$label $mode rear axle slip must stay < 5 deg, was $maxRearSlip")
                    assertTrue(maxRoll < 8.0, "$label $mode body roll must stay controlled < 8 deg, was $maxRoll")
                    assertTrue(totalYawDeg > 15.0, "$label $mode must actually turn cleanly, was $totalYawDeg deg")
                }
            }
        }

        // Parked shove distance contract (matches WheeledSuspensionGameTests.parkedPickUpStopsAfterAShove)
        WheeledRig(3000f, Vec3(1.1875, 0.5, 3.41), pickupStations(), useMeshFloor = false).use { rig ->
            repeat(120) { rig.step() }
            for (along in listOf(true, false)) {
                val p0 = rig.query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO)).position()
                val axis = if (along) Vector3d(0.0, 0.0, 1.0) else Vector3d(1.0, 0.0, 0.0)
                MultiBodyAttachment.applyPointImpulse(rig.space, rig.tree, -1, Vector3d(axis.x() * 3000.0 * 2.0, 0.0, axis.z() * 3000.0 * 2.0), p0)
                repeat(90) { rig.step() }
                val p1 = rig.query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO)).position()
                val moved = (p1.x() - p0.x()) * axis.x() + (p1.z() - p0.z()) * axis.z()
                val decel = if (along) rig.settings.wheelBrakeDeceleration.toDouble() else rig.settings.wheelLateralFriction * rig.settings.gravity
                val expected = 4.0 / (2.0 * decel)
                println("[WHEELED_SHOVE along=$along] moved=${"%.3f".format(moved)} expected=${"%.3f".format(expected)} ratio=${"%.2f".format(moved / expected)}")
                assertTrue(moved > expected * 0.5 && moved < expected * 2.5, "along=$along moved=$moved expected=$expected")
            }
        }
    }

    @Test
    fun tracked99AGrouserLateralGripHoldsCorneringWithoutImpedingPivot() {
        val helper = AnimatedBeltNativePhysicsTest()
        val spec = helper.compile99A()
        val dt = 1.0 / MultiBodySteps.LEVEL_STEP_HZ
        val driveController = TrackedDriveController.Controller()
        var currentDemand = TrackedDriveController.Demand.COAST
        var stepForward = Vec3(0.0, 0.0, 1.0)
        var stepAxle = Vec3(1.0, 0.0, 0.0)
        val colliderToSide = HashMap<Long, com.atsuishio.superbwarfare.physics.tracked.CompiledTrackSide>()

        val space = object : MultiBodySpace(Vector3f(-500f, -100f, -500f), Vector3f(500f, 100f, 500f), PhysicsSpace.BroadphaseType.DBVT) {
            override fun needsCollision(a: PhysicsCollisionObject?, b: PhysicsCollisionObject?): Boolean = a != null && b != null && a.isStatic != b.isStatic
            override fun onContactConceived(pointId: Long, manifoldId: Long, a: PhysicsCollisionObject, b: PhysicsCollisionObject): Boolean { applyTrackContact(pointId, a, b); return true }
            override fun onContactProcessed(a: PhysicsCollisionObject, b: PhysicsCollisionObject, pointId: Long) { applyTrackContact(pointId, a, b) }
            private fun applyTrackContact(pointId: Long, a: PhysicsCollisionObject, b: PhysicsCollisionObject) {
                val sideA = colliderToSide[a.nativeId()]; val sideB = colliderToSide[b.nativeId()]
                val compiled = sideA ?: sideB ?: return
                val wheelIsA = sideA != null
                val rawNormal = Vector3f(); ManifoldPoints.getNormalWorldOnB(pointId, rawNormal)
                if (rawNormal.lengthSquared() < 1e-8f) return
                rawNormal.divideLocal(rawNormal.length())
                val nSupport = if (wheelIsA) Vec3(rawNormal.x.toDouble(), rawNormal.y.toDouble(), rawNormal.z.toDouble())
                else Vec3(-rawNormal.x.toDouble(), -rawNormal.y.toDouble(), -rawNormal.z.toDouble())
                val preferred = TrackedContactDrive.beltDirection(nSupport, stepAxle, stepForward)
                val demand = currentDemand
                if (demand.state == TrackedDriveController.DriveState.COAST || preferred == null) {
                    ManifoldPoints.setContactMotion1(pointId, 0f); ManifoldPoints.setContactMotion2(pointId, 0f)
                    ManifoldPoints.setFlags(pointId, ManifoldPoints.getFlags(pointId) and ContactPointFlag.LATERAL_FRICTION.inv())
                    ManifoldPoints.setCombinedFriction(pointId, spec.drivetrain.friction.toFloat())
                    return
                }
                val braking = demand.state == TrackedDriveController.DriveState.BRAKE
                val target = if (braking) 0.0 else if (compiled.side == TrackedSide.LEFT) demand.leftTargetSpeedMps else demand.rightTargetSpeedMps
                val frame = TrackedContactDrive.contactFrame(nSupport, preferred) ?: return
                val mu = TrackedContactKernel.friction(spec.drivetrain, compiled, spec.massKg, braking, supportNormalY = nSupport.y)
                ManifoldPoints.setCombinedFriction(pointId, mu.toFloat())
                TrackedContactDrive.setFrictionFrame(pointId, frame)
                val sign = if (wheelIsA) 1.0 else -1.0
                val desired = preferred.scale(target * sign)
                ManifoldPoints.setContactMotion1(pointId, desired.dot(frame.dir1).toFloat())
                ManifoldPoints.setContactMotion2(pointId, desired.dot(frame.dir2).toFloat())
                ManifoldPoints.setFlags(pointId, ManifoldPoints.getFlags(pointId) or ContactPointFlag.LATERAL_FRICTION)
            }
        }
        space.setGravity(Vector3f(0f, -9.81f, 0f))
        space.solverInfo.setMode(
            SolverMode.SIMD or SolverMode.WarmStart or SolverMode.CacheFriendly or
                SolverMode.CacheDirection or SolverMode.ArticulatedWarmStart or SolverMode.Interleave or
                SolverMode.Use2Directions,
        )
        space.solverInfo.setNumIterations(20)
        val floorBody = PhysicsRigidBody(BoxCollisionShape(400f, 1f, 400f).apply { margin = 0.001f }, 0f).apply {
            friction = 0.5f; restitution = 0f; setPhysicsLocation(Vector3f(0f, -1f, 0f))
        }
        space.addCollisionObject(floorBody)

        val config = spec.animatedBelt!!
        val links = ArrayList<MultiBodyDefinition.Link>()
        val attachments = ArrayList<AutoCloseable>()
        var hullBeltShare = 0.0; var fixedGuideMass = 0.0
        data class WLink(val side: TrackedSide, val link: Int, val radius: Double, val halfW: Double, val mount: com.atsuishio.superbwarfare.physics.tracked.CompiledWheelMount, val isRoad: Boolean)
        val wLinks = ArrayList<WLink>()
        for (side in TrackedSide.entries) {
            val compiled = spec.side(side)
            val restCenters = compiled.envelope!!.wheelCenters
            val mounts = compiled.mounts.associateBy { it.wheelIndex }
            val roadSpecs = compiled.wheels.filter { it.isSuspended }
            val beltMassKg = compiled.runMassTotalKg
            val wheelBeltMassKg = beltMassKg * config.wheelBeltMassFraction
            val perRoadExtraKg = wheelBeltMassKg / roadSpecs.size
            hullBeltShare += beltMassKg - wheelBeltMassKg
            for (wheel in compiled.wheels) {
                val mount = mounts.getValue(wheel.index); val restCenter = restCenters.getValue(wheel.index)
                val isRoad = wheel.isSuspended; val linkMassKg = wheel.massKg + if (isRoad) perRoadExtraKg else 0.0
                if (!isRoad) fixedGuideMass += linkMassKg
                val r = wheel.radius + compiled.belt.thicknessM + if (isRoad) config.wheelContactExtraRadiusM else 0.0
                val mp = TrackedMassProperties.cylinder(wheel.bone, linkMassKg, r, config.contactHalfWidthM, wheel.axleDirection)
                val joint = if (mount.kind == com.atsuishio.superbwarfare.physics.tracked.WheelMountKind.FIXED) MultiBodyDefinition.Joint.FIXED else MultiBodyDefinition.Joint.PRISMATIC
                val idx = links.size
                links += MultiBodyDefinition.Link(MultiBodyDefinition.Material(mp.massKg, mp.inertiaKgM2.toArticulation()), joint, -1, Rotation3d.IDENTITY, mount.axis.toArticulation(), restCenter.toArticulation(), Vector3d.ZERO, true)
                wLinks += WLink(side, idx, r, config.contactHalfWidthM, mount, isRoad)
            }
        }
        val baseMassKg = spec.sprungAssemblyMassKg + hullBeltShare
        val hullShape = BoxCollisionShape(1.8f, 0.7f, 4.1f).apply { margin = 0.001f }
        val baseMat = linkMaterial(hullShape, baseMassKg.toFloat())
        val tree = MultiBodyDefinition(baseMat, false, false, links).create(0.01, 0.15)
        val minBottom = wLinks.filter { it.isRoad }.minOf { spec.side(it.side).envelope!!.wheelCenters.getValue(it.mount.wheelIndex).y - it.radius }
        MultiBodyInitialState.initialize(tree, Vector3d(0.0, -minBottom + 0.02, 0.0), Rotation3d.IDENTITY, Vector3d.ZERO, Vector3d.ZERO, DoubleArray(tree.countPositionVariables()), DoubleArray(tree.countDofs()))
        tree.addBaseCollider(hullShape).apply { friction = 0.7f; restitution = 0f }
        for (wl in wLinks) {
            val shape = AnimatedBeltRuntime.wheelPrismShape(wl.radius, wl.halfW, config.colliderSides)
            val col = tree.getLink(wl.link).addCollider(shape)
            col.friction = spec.drivetrain.friction.toFloat(); col.restitution = 0f
            colliderToSide[col.nativeId()] = spec.side(wl.side)
        }
        space.addMultiBody(tree)
        val query = MultiBodyQueries(space, tree)
        attachments += query
        val sprungScale = (spec.sprungAssemblyMassKg + hullBeltShare + fixedGuideMass) / spec.stationMassTotal
        for (wl in wLinks) {
            if (!wl.isRoad) continue
            val row = wl.mount.springRow!!
            val k = row.stiffnessNPerM.toDouble() * sprungScale
            val c = com.atsuishio.superbwarfare.physics.tracked.TrackedSuspensionSprings.jointDamping(row).toDouble() * sprungScale
            val mf = row.maxForceN.toDouble() * sprungScale
            attachments += MultiBodyAttachment.suspension(space, tree, wl.link, k, c, -row.staticSagM.toDouble(), mf)
            attachments += MultiBodyAttachment.prismaticLimit(space, tree, wl.link, -wl.mount.limitDownM, wl.mount.limitUpM, mf * dt)
        }
        val lateralGripRow = MultiBodyAttachment.weightedRow(space, tree).also { attachments += it }
        var prevTotalNormalNs = 0.0

        try {
            fun stepTank(cmd: TrackedVehicleRuntime.DriveCommand) {
                val base = query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO))
                val fwd = query.direction(-1, Vector3d(0.0, 0.0, 1.0))
                val axle = query.direction(-1, Vector3d(1.0, 0.0, 0.0))
                val up = query.direction(-1, Vector3d(0.0, 1.0, 0.0))
                stepForward = fwd.toMinecraft(); stepAxle = axle.toMinecraft()
                val centerSpeed = base.velocity().dot(fwd)
                val axleSpd = base.angularVelocity().cross(axle).dot(fwd)
                val ls = centerSpeed + axleSpd * spec.side(TrackedSide.LEFT).belt.centerPlaneX
                val rs = centerSpeed + axleSpd * spec.side(TrackedSide.RIGHT).belt.centerPlaneX
                currentDemand = TrackedContactKernel.resolve(driveController, cmd, spec.drivetrain, dt, ls to rs)

                if (prevTotalNormalNs > 0.0 && up.y() > 0.45) {
                    val bp = base.position()
                    val bound = prevTotalNormalNs * 1.15
                    lateralGripRow.updatePointRow(
                        intArrayOf(-1),
                        doubleArrayOf(bp.x() + up.x() * minBottom, bp.y() + up.y() * minBottom, bp.z() + up.z() * minBottom),
                        doubleArrayOf(1.0),
                        axle, 0.0, 0.0, 0.0, -bound, bound, 0.0,
                    )
                } else {
                    lateralGripRow.deactivateRow()
                }

                MultiBodySteps.step60(space, StepFlag.contactConceived or StepFlag.contactProcessed)

                var normalSum = 0.0
                for (manifoldId in space.listManifoldIds()) {
                    val a = PersistentManifolds.getBodyAId(manifoldId); val b = PersistentManifolds.getBodyBId(manifoldId)
                    if (!colliderToSide.containsKey(a) && !colliderToSide.containsKey(b)) continue
                    for (pt in PersistentManifolds.listPointIds(manifoldId)) {
                        val imp = ManifoldPoints.getAppliedImpulse(pt).toDouble()
                        if (imp > 0.0) normalSum += imp
                    }
                }
                prevTotalNormalNs = normalSum
            }

            repeat(60) { stepTank(TrackedVehicleRuntime.DriveCommand.COAST) }
            var pivotYawRate = 0.0
            for (s in 1..90) {
                stepTank(TrackedVehicleRuntime.DriveCommand(0f, 1f, false, true))
                pivotYawRate = max(pivotYawRate, abs(query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO)).angularVelocity().y()))
            }

            repeat(360) { stepTank(TrackedVehicleRuntime.DriveCommand(1f, 0f, false, true)) }
            var maxSlip = 0.0; var totalYawDeg = 0.0
            for (s in 1..180) {
                stepTank(TrackedVehicleRuntime.DriveCommand(1f, 1f, false, true))
                val base = query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO))
                val v = base.velocity().toMinecraft(); val w = base.angularVelocity().toMinecraft()
                val vF = v.dot(stepForward); val vL = v.dot(stepAxle)
                maxSlip = max(maxSlip, Math.toDegrees(atan2(abs(vL), max(abs(vF), 0.1))))
                totalYawDeg += Math.toDegrees(abs(w.y)) * dt
            }
            var coastMaxSlip = 0.0
            for (s in 1..120) {
                stepTank(TrackedVehicleRuntime.DriveCommand(0f, 1f, false, true))
                val v = query.point(MultiBodyQueries.Point(-1, Vector3d.ZERO)).velocity().toMinecraft()
                val vF = v.dot(stepForward); val vL = v.dot(stepAxle)
                if (v.horizontalDistance() > 1.0) coastMaxSlip = max(coastMaxSlip, Math.toDegrees(atan2(abs(vL), max(abs(vF), 0.1))))
            }
            println(
                "[TRACK99A_GRIP] pivotYawRate=${"%.3f".format(pivotYawRate)}rad/s " +
                    "turnMaxSlip=${"%.2f".format(maxSlip)}deg coastMaxSlip=${"%.2f".format(coastMaxSlip)}deg totalYaw=${"%.1f".format(totalYawDeg)}deg",
            )
            assertTrue(pivotYawRate >= 0.45, "Pivot turn must remain responsive, was $pivotYawRate rad/s")
            assertTrue(maxSlip < 3.0, "High-speed cornering sideslip must stay < 3 deg, was $maxSlip")
            assertTrue(coastMaxSlip < 3.0, "Coast cornering sideslip must stay < 3 deg, was $coastMaxSlip")
            assertTrue(totalYawDeg > 45.0, "High-speed turn must rotate cleanly, was $totalYawDeg deg")
        } finally {
            attachments.reversed().forEach { it.close() }
            space.removeMultiBody(tree)
            space.removeCollisionObject(floorBody)
        }
    }
}
