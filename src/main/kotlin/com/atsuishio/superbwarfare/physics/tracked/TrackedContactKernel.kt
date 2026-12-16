package com.atsuishio.superbwarfare.physics.tracked

import com.jme3.bullet.collision.ContactPointFlag
import com.jme3.bullet.collision.ManifoldPoints
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Vector3f
import cn.solarmoon.spark_core.physics.level.SubstepStamp
import net.minecraft.world.phys.Vec3
import kotlin.math.sqrt

/** Production and native fixtures use exactly the same contact/command adapter. */
internal object TrackedContactKernel {
    data class Feedback(val count: Int = 0, val normalImpulseNs: Double = 0.0,
                        val tractionImpulseNs: Double = 0.0, val dtSeconds: Double = 0.0)
    data class Result(val tangentSpeedMps: Double, val targetSpeedMps: Double,
                      val frame: ContactFrame? = null) {
        val driven: Boolean get() = frame != null
    }
    data class Window(val feedback: Feedback, val tangentialSpeedMps: Double = 0.0,
                      val targetSpeedMps: Double = 0.0, val commandSamples: Int = 0,
                      val stamp: SubstepStamp? = null)

    /** Commands are pre-solve observations; feedback counts only resolved support points. */
    class Accumulator {
        private var stamp: SubstepStamp? = null
        private var dt = 0.0
        private var normal = 0.0
        private var traction = 0.0
        private var count = 0
        private var speed = 0.0
        private var target = 0.0
        private var commandSamples = 0

        fun begin(dtSeconds: Double, stamp: SubstepStamp? = null) {
            require(dtSeconds.isFinite() && dtSeconds > 0.0)
            require(stamp == null || stamp.dtSeconds == dtSeconds)
            reset()
            this.stamp = stamp
            dt = dtSeconds
        }

        /** Drop the current window when the running gear is retired. */
        fun reset() {
            stamp = null
            dt = 0.0
            normal = 0.0
            traction = 0.0
            count = 0
            speed = 0.0
            target = 0.0
            commandSamples = 0
        }

        fun command(tangentSpeedMps: Double, targetSpeedMps: Double) {
            if (!tangentSpeedMps.isFinite() || !targetSpeedMps.isFinite()) return
            speed += tangentSpeedMps; target += targetSpeedMps; commandSamples++
        }

        /** Returns the measured friction reaction only when this is a support point. */
        fun resolved(normalImpulseNs: Double, normalVector: Vec3, impulse: Vec3, forward: Vec3,
                     sourceStamp: SubstepStamp? = stamp): Double? {
            require(sourceStamp == stamp) { "Resolved contact belongs to another native solve" }
            if (!normalImpulseNs.isFinite() || normalImpulseNs <= 0 || normalVector.y <= .4) return null
            val tangent = traction(impulse, normalVector, forward)
            if (!tangent.isFinite()) return null
            normal += normalImpulseNs; traction += tangent; count++
            return tangent
        }

        fun snapshot() = Window(Feedback(count, normal, traction, dt),
            if (commandSamples == 0) 0.0 else speed / commandSamples,
            if (commandSamples == 0) 0.0 else target / commandSamples, commandSamples, stamp)
    }

    fun resolve(
        controller: TrackedDriveController.Controller,
        command: TrackedVehicleRuntime.DriveCommand,
        drivetrain: CompiledDrivetrain,
        dtSeconds: Double,
        speeds: Pair<Double, Double>,
        supportRise: Double = 0.0,
        hullSpeedMps: Double = 0.0,
        unilateralDrive: Boolean = false,
    ): TrackedDriveController.Demand =
        if (drivetrain.hasResponse) controller.resolve(command.throttle, command.steer, command.brake,
            command.powered, drivetrain, dtSeconds, speeds.first, speeds.second, supportRise, hullSpeedMps,
            unilateralDrive = unilateralDrive)
        else TrackedDriveController.resolve(command.throttle, command.steer, command.brake, command.powered,
            drivetrain.differential, drivetrain.maxSpeedMps)

    /** Fixed spans deform in place. Their angular velocity is not belt circulation. */
    fun travelSpeed(chassis: PhysicsRigidBody, side: CompiledTrackSide): Double {
        if (!chassis.isDynamic) return 0.0
        val rotation = chassis.getPhysicsRotation(null).toRotationMatrix()
        val roads = side.wheels.filter { it.isSuspended }
        val z = if (roads.isEmpty()) 0.0 else roads.map { it.bindCenter.z }.average()
        val lever = rotation.mult(Vector3f(side.belt.centerPlaneX.toFloat(), 0f, z.toFloat()), Vector3f())
        val velocity = chassis.getLinearVelocity(null).add(chassis.getAngularVelocity(null).cross(lever, Vector3f()))
        return velocity.dot(TrackedVehicleFrame.worldForward(rotation)).toDouble()
    }

    private const val FLAT_GROUND_DRIVE_FRICTION = 1.25
    private const val FLAT_NORMAL_Y = 0.95
    private const val STEEP_NORMAL_Y = 0.75

    fun friction(
        drivetrain: CompiledDrivetrain,
        side: CompiledTrackSide,
        massKg: Double,
        braking: Boolean,
        supportNormalY: Double = 0.0,
    ): Double {
        val full = TrackedContactDrive.frictionCoefficient(drivetrain.friction,
            if (braking) drivetrain.maxBrakeTorqueNm else drivetrain.maxDriveTorqueNm,
            side.wheels.firstOrNull { it.receivesDrive }?.radius ?: .3, massKg / 2)
        if (braking || supportNormalY <= STEEP_NORMAL_Y || full <= FLAT_GROUND_DRIVE_FRICTION) return full
        // Flat ground keeps realistic 1.25 traction (eliminating 2.25g flat-mesh step-launch wheel hop
        // and high-speed skid snap), while inclines smoothly engage full steep-slope grouser bite.
        val flat = minOf(full, FLAT_GROUND_DRIVE_FRICTION)
        if (supportNormalY >= FLAT_NORMAL_Y) return flat
        val blend = ((FLAT_NORMAL_Y - supportNormalY) / (FLAT_NORMAL_Y - STEEP_NORMAL_Y)).coerceIn(0.0, 1.0)
        return flat + (full - flat) * blend
    }

    /** Signed friction reaction only; a slope's normal support is excluded. */
    fun traction(impulse: Vec3, normal: Vec3, forward: Vec3): Double {
        val normalLength = normal.lengthSqr()
        if (normalLength < 1e-12) return 0.0
        return impulse.subtract(normal.scale(impulse.dot(normal) / normalLength)).dot(forward)
    }

    fun apply(pointId: Long, belt: PhysicsRigidBody, beltIsA: Boolean, chassis: PhysicsRigidBody,
               side: CompiledTrackSide, drivetrain: CompiledDrivetrain, massKg: Double,
               demand: TrackedDriveController.Demand, feedback: Feedback,
               surfaceVelocity: ((PhysicsRigidBody, Vector3f) -> Vector3f)? = null,
               coupledFriction: Boolean = false): Result {
        val normal = Vector3f().also { ManifoldPoints.getNormalWorldOnB(pointId, it) }
        if (normal.lengthSquared() < 1e-8f) { clear(pointId); return Result(0.0, 0.0) }
        normal.divideLocal(normal.length())
        val rotation = chassis.getPhysicsRotation(null).toRotationMatrix()
        val forward = TrackedVehicleFrame.worldForward(rotation).vec()
        val axle = rotation.mult(Vector3f.UNIT_X, Vector3f()).vec()
        val n = normal.vec()
        val point = Vector3f()
        if (beltIsA) ManifoldPoints.getPositionWorldOnA(pointId, point) else ManifoldPoints.getPositionWorldOnB(pointId, point)
        val preferred = if (side.segmentedEnvelopeRuns) TrackedContactDrive.beltDirection(n, axle, forward)
            else TrackedContactDrive.projectOntoPlane(n, forward)
        val velocity = surfaceVelocity?.invoke(belt, point)?.vec() ?: velocityAt(belt, point)
        val tangentSpeed = velocity.dot(preferred ?: forward)
        if (demand.state == TrackedDriveController.DriveState.COAST || preferred == null) {
            clear(pointId)
            return Result(tangentSpeed, 0.0)
        }
        val braking = demand.state == TrackedDriveController.DriveState.BRAKE
        val commanded = if (braking) 0.0 else if (side.side == TrackedSide.LEFT) demand.leftTargetSpeedMps
            else demand.rightTargetSpeedMps
        if (!commanded.isFinite()) { clear(pointId); return Result(tangentSpeed, 0.0) }
        val coefficient = friction(drivetrain, side, massKg, braking)
        val craftSpeed = velocityAt(chassis, point).dot(preferred)
        val target = if (drivetrain.tractionLimit && !braking && feedback.count > 0 && feedback.dtSeconds > 0 &&
            TrackedDriveController.slipping(commanded, tangentSpeed, craftSpeed)) {
            commanded * TrackedDriveController.tractionGripFraction(feedback.tractionImpulseNs / feedback.dtSeconds,
                feedback.normalImpulseNs / feedback.dtSeconds, coefficient)
        } else commanded
        val frame = if (coupledFriction) TrackedContactDrive.contactFrame(n, preferred)
            else TrackedContactDrive.slidingFrame(n, preferred, target, velocity)
        if (frame == null) { clear(pointId); return Result(tangentSpeed, 0.0) }
        ManifoldPoints.setCombinedFriction(pointId, (if (coupledFriction) coefficient else coefficient / sqrt(2.0)).toFloat())
        TrackedContactDrive.setFrictionFrame(pointId, frame)
        val sign = if (beltIsA) 1.0 else -1.0
        val targetVelocity = preferred.scale(target * sign)
        ManifoldPoints.setContactMotion1(pointId, targetVelocity.dot(frame.dir1).toFloat())
        ManifoldPoints.setContactMotion2(pointId, targetVelocity.dot(frame.dir2).toFloat())
        ManifoldPoints.setFlags(pointId, ManifoldPoints.getFlags(pointId) or ContactPointFlag.LATERAL_FRICTION)
        return Result(tangentSpeed, target, frame)
    }

    private fun velocityAt(body: PhysicsRigidBody, point: Vector3f): Vec3 = if (!body.isDynamic) Vec3.ZERO else
        body.getLinearVelocity(null).add(body.getAngularVelocity(null).cross(
            point.subtract(body.getPhysicsLocation(null)), Vector3f())).vec()

    private fun clear(pointId: Long) {
        ManifoldPoints.setContactMotion1(pointId, 0f)
        ManifoldPoints.setContactMotion2(pointId, 0f)
        ManifoldPoints.setFlags(pointId, ManifoldPoints.getFlags(pointId) and ContactPointFlag.LATERAL_FRICTION.inv())
    }

    private fun Vector3f.vec() = Vec3(x.toDouble(), y.toDouble(), z.toDouble())
}
