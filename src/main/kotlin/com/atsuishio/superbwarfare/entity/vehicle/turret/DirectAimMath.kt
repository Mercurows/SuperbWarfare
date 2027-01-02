package com.atsuishio.superbwarfare.entity.vehicle.turret

import org.joml.Matrix3d
import org.joml.Matrix4d
import org.joml.Quaterniond
import org.joml.Vector3d

/** Direct-input motion math kept independent of the game runtime for regression tests. */
internal object DirectAimMath {
    /** Unwrap mouse motion separately from the existing hull/mount stabilization error. */
    fun yawLead(previousAimYaw: Float, currentAimYaw: Float, turretYaw: Float): Float =
        wrapDegrees(previousAimYaw - turretYaw) + wrapDegrees(currentAimYaw - previousAimYaw)

    /**
     * Buffer only mouse motion, never the correction needed to hold a world aim.
     * Tick boundaries can split a mouse sample across two very short render steps.
     * Keep at most half a tick of travel per joint. Ease it out over one tick.
     */
    class MouseAxis {
        private var pending = 0f
        private var brakeTime = 0f

        fun reset() {
            pending = 0f
            brakeTime = 0f
        }

        fun command(actual: Float, stabilized: Float, requested: Float, rate: Float, ticks: Float,
                    min: Float, max: Float): Float {
            val base = stabilized.coerceIn(min, max)
            val input = requested - base
            if (rate <= 0f) {
                reset()
                return base
            }
            val travel = rate * ticks
            // A lagging stabilizer keeps its reference, but the mouse cannot extend that lag.
            val low = maxOf(min, minOf(base, actual - travel))
            val high = minOf(max, maxOf(base, actual + travel))
            if (input == 0f) {
                if (pending == 0f) return base
                // Integrate a linear deceleration exactly, including frames that straddle a tick.
                val next = (brakeTime - ticks).coerceAtLeast(0f)
                val fraction = next / brakeTime
                val remaining = pending * fraction * fraction
                val goal = base + (pending - remaining)
                pending = remaining
                brakeTime = next
                val accepted = goal.coerceIn(low, high)
                if (accepted != goal || accepted == min || accepted == max) reset()
                return accepted
            }
            val reversing = input * pending < 0f
            if (reversing) reset()
            val goal = (requested + pending).coerceIn(min, max)
            // Reserve a small part of even a below-limit movement. Fine aim still ends
            // exactly where requested, without adding any extra distance on release.
            val reserve = if (reversing || goal == min || goal == max) 0f else input * 0.2f
            val accepted = (goal - reserve).coerceIn(low, high)
            pending = (goal - accepted).coerceIn(-rate * 0.5f, rate * 0.5f)
            brakeTime = 1f
            return accepted
        }
    }

    data class Angles(val yaw: Float, val pitch: Float)
    data class Limits(val minYaw: Float, val maxYaw: Float, val minPitch: Float, val maxPitch: Float)
    data class Target(val angles: Angles, val clamped: Boolean, val before: Angles)

    private fun mountRotation(mount: Matrix4d): Quaterniond =
        Quaterniond().setFromUnnormalized(Matrix3d(mount)).normalize()

    /** The complete mechanical frame, including its right/up axes at either pole. */
    fun aimRotation(mount: Matrix4d, yaw: Float, pitch: Float): Quaterniond = mountRotation(mount)
        .rotateY(Math.toRadians(yaw.toDouble()))
        .rotateX(Math.toRadians(pitch.toDouble()))
        .normalize()

    fun followMount(aim: Quaterniond, previous: Matrix4d, current: Matrix4d) {
        aim.premul(mountRotation(current).mul(mountRotation(previous).conjugate())).normalize()
    }

    fun localAngles(aim: Quaterniond, mount: Matrix4d, nearYaw: Float, nearPitch: Float): Angles =
        angles(mountRotation(mount).conjugate().mul(aim).normalize(), nearYaw, nearPitch)

    /** Minecraft's camera yaw has the opposite sign. At vertical aim use the barrel's right axis. */
    fun viewAngles(frame: Quaterniond): Angles {
        val forward = frame.transform(Vector3d(0.0, 0.0, 1.0))
        val horizontal = Math.hypot(forward.x, forward.z)
        val yaw = if (horizontal < 1.0e-4) {
            val right = frame.transform(Vector3d(1.0, 0.0, 0.0))
            Math.atan2(right.z, right.x)
        } else Math.atan2(-forward.x, forward.z)
        return Angles(Math.toDegrees(yaw).toFloat(), Math.toDegrees(Math.atan2(-forward.y, horizontal)).toFloat())
    }

    /**
     * A direction has TWO yaw/pitch branches: (y,p) and (y+180,180-p).
     * Always choose the branch near the continuous joints, BEFORE mechanical clamping.
     * Otherwise an outward pitch prediction at a stop becomes a legal, but spurious,
     * half-turn in yaw and inward pitch. At the pole the quaternion's right axis retains
     * heading; atan2 of the almost-zero forward.x/z cannot do so.
     */
    private fun angles(rotation: Quaterniond, nearYaw: Float, nearPitch: Float): Angles {
        val direction = rotation.transform(Vector3d(0.0, 0.0, 1.0))
        val horizontal = Math.hypot(direction.x, direction.z)
        if (horizontal < 1.0E-4) {
            // Regularize the tiny polar cone: a 1e-5 degree screen movement must
            // not demand 90 degrees of joint yaw. Heading comes from the FULL frame.
            val right = rotation.transform(Vector3d(1.0, 0.0, 0.0))
            val heading = Math.atan2(-right.z, right.x)
            val signedHorizontal = direction.x * Math.sin(heading) + direction.z * Math.cos(heading)
            return Angles(
                nearest(Math.toDegrees(heading), nearYaw),
                nearest(Math.toDegrees(Math.atan2(-direction.y, signedHorizontal)), nearPitch)
            )
        }
        val yaw = Math.toDegrees(Math.atan2(direction.x, direction.z))
        val pitch = Math.toDegrees(Math.atan2(-direction.y, horizontal))
        val first = Angles(nearest(yaw, nearYaw), nearest(pitch, nearPitch))
        val second = Angles(nearest(yaw + 180.0, nearYaw), nearest(180.0 - pitch, nearPitch))
        fun distance(candidate: Angles): Double {
            val dy = (candidate.yaw - nearYaw).toDouble()
            val dp = (candidate.pitch - nearPitch).toDouble()
            return dy * dy + dp * dp
        }
        return if (distance(second) < distance(first)) second else first
    }

    private fun nearest(angle: Double, reference: Float): Float {
        var delta = (angle - reference) % 360.0
        if (delta >= 180.0) delta -= 360.0
        if (delta < -180.0) delta += 360.0
        return (reference + delta).toFloat()
    }

    /**
     * Keep the quaternion target on continuous mechanical joints. Ground input
     * rotates about mount axes; camera input uses bounded screen-to-joint increments
     * rather than the singular inverse of a world-ray rotation. Never reconstruct
     * pitch axes from world-up x forward at a pole. Actual and target frames differ.
     */
    fun applyInput(
        aim: Quaterniond, mount: Matrix4d, reference: Angles,
        yawInput: Float, pitchInput: Float, inputUp: Vector3d,
        cameraFrame: Boolean, limits: Limits, inputRight: Vector3d? = null,
        targetReference: Angles = reference, maxCameraStep: Float = Float.POSITIVE_INFINITY,
    ): Target {
        // The target may lead the motor by up to 179 degrees. Its branch belongs to
        // its OWN joint history, not the lagging motor (especially near a pitch pole).
        val before = localAngles(aim, mount, targetReference.yaw, targetReference.pitch)
        val up = Vector3d(inputUp)
        if (up.lengthSquared() < 1.0E-12) mountRotation(mount).transform(up.set(0.0, 1.0, 0.0))
        up.normalize()
        val rotated = if (cameraFrame) {
            cameraJointTarget(mount, reference, before, yawInput, pitchInput, up, inputRight, maxCameraStep)
        } else {
            // Keep the ground/mount-up path unchanged (including HPJ11 at its upper pole).
            if (yawInput != 0f) {
                aim.premul(Quaterniond().rotationAxis(-Math.toRadians(yawInput.toDouble()), up.x, up.y, up.z)).normalize()
            }
            val afterYaw = localAngles(aim, mount, before.yaw - yawInput, before.pitch)
            if (pitchInput != 0f) {
                val right = aim.transform(Vector3d(1.0, 0.0, 0.0)).normalize()
                aim.premul(Quaterniond().rotationAxis(Math.toRadians(pitchInput.toDouble()), right.x, right.y, right.z)).normalize()
            }
            localAngles(aim, mount, afterYaw.yaw, afterYaw.pitch + pitchInput)
        }
        var targetYaw = rotated.yaw
        if (yawInput != 0f || (cameraFrame && targetYaw != before.yaw)) {
            // Screen roll can route pitch input into yaw, even past 180 degrees in
            // one tick. These are known joint increments: do not wrap away their sign.
            val lead = if (cameraFrame) targetYaw - reference.yaw
                else yawLead(before.yaw, targetYaw, reference.yaw)
            if (kotlin.math.abs(lead) >= 179f) {
                targetYaw = reference.yaw + lead.coerceIn(-179f, 179f)
            }
        }
        val bounded = Angles(
            targetYaw.coerceIn(limits.minYaw, limits.maxYaw),
            rotated.pitch.coerceIn(limits.minPitch, limits.maxPitch)
        )
        val clamped = bounded.yaw != targetYaw || bounded.pitch != rotated.pitch
        // Remove unrepresentable roll and recover the FULL target frame, not just
        // its direction. In particular, a hard pitch stop must not invert its up.
        aim.set(aimRotation(mount, bounded.yaw, bounded.pitch))
        return Target(bounded, clamped, before)
    }

    /**
     * Screen input specifies bounded mechanical joint increments, not a world-ray
     * arc that the yaw motor must reproduce. Direction IK for the latter divides
     * by cos(pitch): at 89 degrees a .1-degree mouse move demands 5.7 degrees yaw.
     * Quaternions alone cannot remove that two-axis mechanism's singular Jacobian.
     *
     * Resolve the screen angular command on the ACTUAL frame's orthonormal up/right
     * axes, then integrate the leading target's joints. An aligned bone camera gives
     * (-mouseYaw, mousePitch) at every pitch, including either pole; screen roll
     * naturally mixes the commands without amplifying their norm. Do not use the
     * lagging target's axes, which would feed motor lag back into the next input.
     */
    private fun cameraJointTarget(
        mount: Matrix4d, actual: Angles, target: Angles,
        yawInput: Float, pitchInput: Float, screenUp: Vector3d, inputRight: Vector3d?, maxStep: Float,
    ): Angles {
        val frame = aimRotation(mount, actual.yaw, actual.pitch)
        val jointUp = frame.transform(Vector3d(0.0, 1.0, 0.0))
        val jointRight = frame.transform(Vector3d(1.0, 0.0, 0.0))
        val screenRight = if (inputRight != null) Vector3d(inputRight)
            else Vector3d(screenUp).cross(frame.transform(Vector3d(0.0, 0.0, 1.0)))
        // Camera axes are orthonormal in-game; also keep fallback/roundoff bounded.
        screenRight.sub(Vector3d(screenUp).mul(screenRight.dot(screenUp)))
        if (screenRight.lengthSquared() < 1.0E-12) {
            screenRight.set(if (kotlin.math.abs(jointRight.dot(screenUp)) < 0.9) jointRight else jointUp)
            screenRight.sub(Vector3d(screenUp).mul(screenRight.dot(screenUp)))
        }
        screenRight.normalize()
        val command = Vector3d(screenRight).mul(pitchInput.toDouble())
            .sub(Vector3d(screenUp).mul(yawInput.toDouble()))
        // The rendered camera may lag by one tick. An enormous blocked pitch
        // command must not amplify a tiny yaw mismatch on each feedback iteration.
        // Runtime supplies the combined motor-speed budget, not an arbitrary pole cone.
        val magnitude = command.length()
        if (magnitude > maxStep.coerceAtLeast(0f)) {
            command.mul(maxStep.coerceAtLeast(0f).toDouble() / magnitude)
        }
        return Angles(
            target.yaw + command.dot(jointUp).toFloat(),
            target.pitch + command.dot(jointRight).toFloat()
        )
    }

    /** Express a full aiming frame in a new mount, retaining continuous joint branches. */
    fun rebase(
        previous: Matrix4d, current: Matrix4d, yaw: Float, pitch: Float,
        nearYaw: Float = yaw, nearPitch: Float = pitch,
    ): Angles = localAngles(aimRotation(previous, yaw, pitch), current, nearYaw, nearPitch)

    data class Motion(val angles: Angles, val yawVelocity: Float, val pitchVelocity: Float)

    /** Stabilization and user inertia are transported separately, including roll/pitch. */
    fun stabilize(previous: Matrix4d?, current: Matrix4d, yaw: Float, pitch: Float,
                  yawVelocity: Float, pitchVelocity: Float): Motion {
        if (previous == null) return Motion(Angles(yaw, pitch), 0f, 0f)
        val stable = rebase(previous, current, yaw, pitch)
        val velocity = transportVelocity(previous, current, yaw, stable.yaw, yawVelocity, pitchVelocity)
        return Motion(stable, velocity.yaw, velocity.pitch)
    }

    /**
     * Transport angular velocity, NOT the difference of two inverse-kinematic poses.
     * Both motor axes are orthogonal in angular-velocity space even at +/-90 pitch.
     * Project onto the available current axes; an unrepresentable roll component
     * must not be amplified into yaw by the singular direction-only inverse Jacobian.
     * Units can stay degrees/tick because rotation/projection are linear.
     */
    fun transportVelocity(previous: Matrix4d, current: Matrix4d, previousYaw: Float, currentYaw: Float,
                          yawVelocity: Float, pitchVelocity: Float): Angles {
        val oldYaw = Math.toRadians(previousYaw.toDouble())
        val omega = Vector3d(Math.cos(oldYaw) * pitchVelocity, yawVelocity.toDouble(), -Math.sin(oldYaw) * pitchVelocity)
        mountRotation(current).conjugate().mul(mountRotation(previous)).transform(omega)
        val newYaw = Math.toRadians(currentYaw.toDouble())
        return Angles(omega.y.toFloat(), (omega.x * Math.cos(newYaw) - omega.z * Math.sin(newYaw)).toFloat())
    }

    /** Compensation and user motion still share the physical motor slew budget. */
    fun limitSlew(previousYaw: Float, previousPitch: Float, yaw: Float, pitch: Float,
                  yawSpeed: Float, pitchSpeed: Float, continuousYaw: Boolean = false): Angles = Angles(
        previousYaw + (if (continuousYaw) yaw - previousYaw else wrapDegrees(yaw - previousYaw))
            .coerceIn(-yawSpeed, yawSpeed),
        previousPitch + (pitch - previousPitch).coerceIn(-pitchSpeed, pitchSpeed)
    )

    /** A joint at its stop cannot carry outward user inertia into the next prediction. */
    fun stopAtLimits(angle: Float, velocity: Float, min: Float, max: Float): Float =
        if ((angle <= min && velocity < 0f) || (angle >= max && velocity > 0f)) 0f else velocity

    fun moveTowardZero(current: Float, accel: Float): Float {
        if (!current.isFinite() || !accel.isFinite()) return 0f
        return if (current > 0f) maxOf(current - accel, 0f) else minOf(current + accel, 0f)
    }

    private fun wrapDegrees(value: Float): Float {
        val wrapped = value % 360f
        return when {
            wrapped >= 180f -> wrapped - 360f
            wrapped < -180f -> wrapped + 360f
            else -> wrapped
        }
    }
}

/** Coast in the release frame, never in the subsequently rotating hull/mount frame. */
internal class DirectAimCoast(
    rotation: Matrix4d,
    private var yaw: Float,
    private var pitch: Float,
    private var yawVelocity: Float,
    private var pitchVelocity: Float,
) {
    private val reference = Matrix4d(rotation)

    fun step(rotation: Matrix4d, nearYaw: Float, yawAccel: Float, pitchAccel: Float,
             nearPitch: Float = pitch): DirectAimMath.Angles {
        yawVelocity = DirectAimMath.moveTowardZero(yawVelocity, yawAccel)
        pitchVelocity = DirectAimMath.moveTowardZero(pitchVelocity, pitchAccel)
        yaw += yawVelocity
        pitch += pitchVelocity
        return DirectAimMath.rebase(reference, rotation, yaw, pitch, nearYaw, nearPitch)
    }

    /** Cancel blocked CURRENT motor axes, not potentially rolled release-frame axes. */
    fun accept(rotation: Matrix4d, actualYaw: Float, actualPitch: Float) {
        val desired = DirectAimMath.rebase(reference, rotation, yaw, pitch, actualYaw, actualPitch)
        val blockedYaw = kotlin.math.abs(desired.yaw - actualYaw) > 0.001f
        val blockedPitch = kotlin.math.abs(desired.pitch - actualPitch) > 0.001f
        if (!blockedYaw && !blockedPitch) return
        val velocity = DirectAimMath.transportVelocity(reference, rotation, yaw, desired.yaw, yawVelocity, pitchVelocity)
        yawVelocity = if (blockedYaw) 0f else velocity.yaw
        pitchVelocity = if (blockedPitch) 0f else velocity.pitch
        // Re-anchor only at an actual constraint: the unblocked motor keeps its easing,
        // and future mount movement cannot restart inertia on the blocked motor axis.
        reference.set(rotation)
        yaw = actualYaw
        pitch = actualPitch
    }
}
