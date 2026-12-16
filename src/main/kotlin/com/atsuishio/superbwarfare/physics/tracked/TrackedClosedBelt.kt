package com.atsuishio.superbwarfare.physics.tracked

import cn.solarmoon.spark_core.physics.body.PhysicsJoints
import com.jme3.bullet.joints.New6Dof
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

/** Immutable assembly geometry only. Live links are never projected back onto this envelope. */
data class CompiledClosedBelt(
    val links: List<CompiledClosedBeltLink>,
    val pitchM: Double,
    val idlerOffsetM: Double,
    val maxBendDegrees: Double,
    val minInnerClearanceM: Double,
) {
    val lengthM: Double get() = links.size * pitchM
}

data class CompiledClosedBeltLink(val index: Int, val start: Vec3, val end: Vec3, val massKg: Double) {
    val center: Vec3 get() = start.add(end).scale(0.5)
    val pitchRad: Double get() = atan2(-(end.y - start.y), end.z - start.z)
    val lengthM: Double get() = start.distanceTo(end)
}

object TrackedClosedBeltCompiler {
    fun compile(side: CompiledTrackSide, envelope: CompiledEnvelopeBelt, pitchM: Double,
                declaredCount: Int, clearanceM: Double): CompiledClosedBelt {
        val wheels = side.beltWheels
        require(wheels.all { it.wrap == TrackWrap.OUTSIDE }) { "closed convex belt requires Outside wheel wraps" }
        val idler = wheels.indexOfFirst { it.role == TrackWheelRole.IDLER_GUIDE }
        require(idler >= 0)
        val tensioner = requireNotNull(wheels[idler].tensioner) { "closed belt requires an authored idler tensioner" }
        require(abs(abs(tensioner.axis.z) - 1.0) < 1e-6 && abs(tensioner.axis.y) < 1e-6 && abs(tensioner.axis.x) < 1e-6) {
            "closed belt tensioner must travel fore/aft"
        }
        val idlerZ = envelope.wheelCenters.getValue(wheels[idler].index).z
        val driveZ = envelope.wheelCenters.getValue(envelope.driveWheel).z
        require(tensioner.axis.z * (idlerZ - driveZ) < 0.0) {
            "tensioner Axis must point inward; spring preload pushes opposite the travel axis"
        }
        val half = envelope.thicknessM / 2
        val circles = wheels.map { wheel ->
            val c = envelope.wheelCenters.getValue(wheel.index)
            ClosedTrackLoopSolver.Circle(c.z, c.y,
                ClosedTrackLoopSolver.pinLocusRadius(wheel.radius, half, clearanceM, pitchM), wheel.radius)
        }
        val counts = if (declaredCount > 0) declaredCount..declaredCount
            else ClosedTrackLoopSolver.candidateCounts(circles, pitchM)
        val candidates = counts.mapNotNull { count ->
            ClosedTrackLoopSolver.solve(circles, pitchM, count, idler, tensioner.travel)
                ?.takeIf { it.valid && it.maxJointAngleDegrees <= Math.toDegrees(envelope.policy.maxBendRad) + 1e-6 }
        }
        val solved = requireNotNull(candidates.minByOrNull { abs(it.idlerOffset) }) {
            "equal-pitch loop cannot close inside the authored tensioner travel/angle limits"
        }
        require(abs(solved.idlerOffset) < tensioner.travel * 0.9) { "assembled idler leaves less than 10% travel reserve" }
        val pins = solved.pins.map { Vec3(side.belt.centerPlaneX, it.y, it.z) }
        val links = pins.indices.map { i ->
            CompiledClosedBeltLink(i, pins[i], pins[(i + 1) % pins.size], side.runMassTotalKg / pins.size)
        }
        // Check the finite inner face against every wheel, not just the pin locus.
        val minimum = links.minOf { link ->
            wheels.minOf { wheel ->
                var c = envelope.wheelCenters.getValue(wheel.index)
                if (wheel.index == wheels[idler].index) c = c.add(0.0, 0.0, solved.idlerOffset)
                val d = link.end.subtract(link.start)
                val u = c.subtract(link.start).dot(d).div(d.lengthSqr()).coerceIn(0.0, 1.0)
                val p = link.start.add(d.scale(u))
                hypot(p.y - c.y, p.z - c.z) - wheel.radius - half
            }
        }
        require(minimum >= -1e-5) { "closed belt inner face intersects a wheel by ${-minimum} m" }
        return CompiledClosedBelt(links, pitchM, solved.idlerOffset, solved.maxJointAngleDegrees, minimum)
    }
}

/** Native preloaded recoil spring, with optional finite-rate take-up regulation. */
object TrackedTensionerSpring {
    fun equilibrium(tensioner: CompiledTensioner, workingTravelM: Double): Double =
        workingTravelM - tensioner.preloadN / tensioner.stiffnessNPerM

    fun outwardForce(tensioner: CompiledTensioner, workingTravelM: Double, travelM: Double, rateMps: Double): Double =
        tensioner.stiffnessNPerM * (travelM - equilibrium(tensioner, workingTravelM)) + tensioner.dampingNsPerM * rateMps

    fun configure(joint: New6Dof, tensioner: CompiledTensioner, workingTravelM: Double) {
        joint.enableSpring(PhysicsJoints.LIN_Y, true)
        joint.setStiffness(PhysicsJoints.LIN_Y, tensioner.stiffnessNPerM.toFloat(), false)
        joint.setDamping(PhysicsJoints.LIN_Y, tensioner.dampingNsPerM.toFloat(), false)
        joint.setEquilibriumPoint(PhysicsJoints.LIN_Y, equilibrium(tensioner, workingTravelM).toFloat())
    }

    /** Pressure-like take-up, with a rate-limited spring rest point and passive recoil.
     * The native spring still carries the complete hull/idler reaction pair.
     */
    fun regulate(joint: New6Dof, tensioner: CompiledTensioner, travelM: Double, pullN: Double, dt: Float,
                  slackM: Double = 0.0, pinExtensionM: Double = 0.0) {
        val takeUp = (slackM.coerceAtLeast(0.0) * tensioner.stiffnessNPerM).coerceAtMost(tensioner.preloadN)
        // Pin separation is solver compliance, not free material to take up.
        // Relieve the regulator when its preload is stretching the whole ring;
        // retain a quarter of the authored preload and the passive recoil spring.
        val relief = pinExtensionM.coerceAtLeast(0.0) * tensioner.stiffnessNPerM
        val force = (tensioner.preloadN + pullN.coerceAtLeast(0.0) + takeUp - relief)
            .coerceAtLeast(tensioner.preloadN * .25)
        val wanted = travelM - force / tensioner.stiffnessNPerM
        val previous = joint.get(com.jme3.bullet.joints.motors.MotorParam.Equilibrium, PhysicsJoints.LIN_Y).toDouble()
        // Hydraulic take-up is finite-speed; never move a body or a joint anchor.
        val delta = (wanted - previous).coerceIn(-0.4 * dt, 0.4 * dt)
        joint.setEquilibriumPoint(PhysicsJoints.LIN_Y, (previous + delta).toFloat())
    }
}

/** Internal axle actuation shared by production and native fixtures. */
object TrackedClosedBeltDrive {
    /** Road wheels and return pads must not act as brakes on the circulating belt. */
    const val PASSIVE_WHEEL_FRICTION = 0.05f
    /** Explicit wrap force is capped so one substep cannot tear the hinge chain. */
    const val WRAP_FORCE_CAP_N = 90_000.0
    /** Holds the sprocket against wrap reaction without racing ahead of the belt. */
    const val SYNC_TORQUE_NM = 80_000.0

    fun requestedForce(targetMps: Double, measuredMps: Double, torqueNm: Double, radiusM: Double): Double {
        if (!torqueNm.isFinite() || torqueNm <= 0.0 || !radiusM.isFinite() || radiusM <= 0.0 ||
            !targetMps.isFinite() || !measuredMps.isFinite()) return 0.0
        val error = abs(targetMps - measuredMps)
        return if (error < 0.05) 0.0 else minOf(torqueNm / radiusM, WRAP_FORCE_CAP_N) * (error / 2.0).coerceAtMost(1.0)
    }

    // Explicit wrap actuation carries sprocket traction. A second, high-friction
    // smooth-cylinder drive fights that actuator whenever the sampled belt speed
    // and local shoe speed differ around the polygonal wrap.
    fun wheelFriction(role: TrackWheelRole, authored: Double): Float = PASSIVE_WHEEL_FRICTION

    fun configure(joint: New6Dof, radiusM: Double, targetMps: Double, torqueNm: Double) {
        require(radiusM.isFinite() && radiusM > 0.0 && targetMps.isFinite() && torqueNm.isFinite() && torqueNm >= 0.0)
        // Spring2 motor velocity is A relative to B: chassis A, wheel B. A
        // negative target therefore produces positive wheel omega about +X,
        // whose bottom surface travels toward -Z (vehicle forward is +Z).
        PhysicsJoints.setRotationMotor(joint, PhysicsJoints.ANG_X, (-targetMps / radiusM).toFloat(), torqueNm.toFloat())
    }

    /** Positive when the bottom run moves rearward relative to the hull, the forward-drive sense. */
    fun circulationSpeed(hull: com.jme3.bullet.objects.PhysicsRigidBody, links: List<com.jme3.bullet.objects.PhysicsRigidBody>): Double {
        if (links.size < 3) return 0.0
        val inverse = hull.getPhysicsRotation(null).inverse().toRotationMatrix()
        val origin = hull.getPhysicsLocation(null)
        val velocity = if (hull.isStatic) com.jme3.math.Vector3f() else hull.getLinearVelocity(null)
        val angular = if (hull.isStatic) com.jme3.math.Vector3f() else hull.getAngularVelocity(null)
        val count = minOf(links.size, maxOf(4, links.size / 8))
        val heights = DoubleArray(count) { Double.POSITIVE_INFINITY }
        val speeds = DoubleArray(count)
        for (body in links) {
            val relative = body.getPhysicsLocation(null).subtract(origin)
            val local = inverse.mult(relative, com.jme3.math.Vector3f())
            var slot = count - 1
            if (local.y >= heights[slot]) continue
            val relativeVelocity = body.getLinearVelocity(null).subtract(velocity).subtract(angular.cross(relative, com.jme3.math.Vector3f()))
            while (slot > 0 && local.y < heights[slot - 1]) {
                heights[slot] = heights[slot - 1]
                speeds[slot] = speeds[slot - 1]
                slot--
            }
            heights[slot] = local.y.toDouble()
            speeds[slot] = -inverse.mult(relativeVelocity, com.jme3.math.Vector3f()).z.toDouble()
        }
        return speeds.average()
    }

    /**
     * Push only the links seated on the sprocket. The opposite force is applied
     * at the same contact on the wheel, so the pair cannot shove the vehicle;
     * ground friction on the links remains the only external drive.
     */
    fun applyWrapForce(
        hull: com.jme3.bullet.objects.PhysicsRigidBody,
        wheel: com.jme3.bullet.objects.PhysicsRigidBody,
        radiusM: Double,
        thicknessM: Double,
        links: List<com.jme3.bullet.objects.PhysicsRigidBody>,
        targetMps: Double,
        measuredMps: Double,
        torqueNm: Double,
        dtSeconds: Float,
    ) {
        if (torqueNm <= 0.0 || !torqueNm.isFinite() || dtSeconds <= 0f || links.isEmpty()) return
        if (!radiusM.isFinite() || radiusM <= 0.0 || !targetMps.isFinite() || !measuredMps.isFinite()) return
        val error = targetMps - measuredMps
        if (kotlin.math.abs(error) < 0.05) return
        val axle = hull.getPhysicsRotation(null).toRotationMatrix().mult(com.jme3.math.Vector3f.UNIT_X, com.jme3.math.Vector3f()).normalize()
        if (axle.lengthSquared() < 1e-8f) return
        val center = wheel.getPhysicsLocation(null)
        val seat = radiusM + thicknessM * 0.5
        val engaged = links.mapNotNull { body ->
            val relative = body.getPhysicsLocation(null).subtract(center)
            val radial = relative.subtract(axle.mult(relative.dot(axle), com.jme3.math.Vector3f()))
            val distance = radial.length().toDouble()
            if (kotlin.math.abs(distance - seat) > 0.045) null else body to radial
        }
        if (engaged.isEmpty()) return
        val force = (requestedForce(targetMps, measuredMps, torqueNm, radiusM) / engaged.size).toFloat()
        val sign = kotlin.math.sign(error).toFloat()
        for ((body, radial) in engaged) {
            if (radial.lengthSquared() < 1e-8f) continue
            val tangent = axle.cross(radial).normalize()
            if (!tangent.x.isFinite()) continue
            val applied = tangent.mult(force * sign, com.jme3.math.Vector3f())
            val contact = center.add(radial.normalize().mult(radiusM.toFloat()))
            body.applyForce(applied, contact.subtract(body.getPhysicsLocation(null)))
            wheel.applyForce(applied.negate(), contact.subtract(center))
            if (!body.isActive) body.activate(true)
        }
        if (!wheel.isActive) wheel.activate(true)
    }
}
