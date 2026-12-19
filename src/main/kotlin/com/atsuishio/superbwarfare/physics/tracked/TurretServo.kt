package com.atsuishio.superbwarfare.physics.tracked

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.sqrt

/*
 * Pure command shaping and gain selection for the turret and barrel joint servos.
 *
 * Nothing here touches Minecraft or Bullet, so every contract is unit-testable.
 * Units: radians, seconds, kilograms, metres, newton metres.
 */

/** Shortest signed angle equivalent to [angle], in (-pi, pi]. */
internal fun wrapAngle(angle: Double): Double {
    val turn = 2.0 * PI
    var wrapped = angle % turn
    if (wrapped > PI) wrapped -= turn
    if (wrapped <= -PI) wrapped += turn
    return wrapped
}

/** Slew limits and end stops of one servoed revolute joint. */
internal data class ServoLimits(
    val lowerRad: Double,
    val upperRad: Double,
    /** No end stops: commands take the shortest arc and are never clamped. */
    val continuous: Boolean,
    val maxRateRadPerS: Double,
    val maxAccelRadPerS2: Double,
) {
    fun clamp(angle: Double): Double = if (continuous) angle else angle.coerceIn(lowerRad, upperRad)

    /**
     * Signed travel from [from] to [to]. A limited joint must never take the shortest
     * arc, because that arc may run through its end stops.
     */
    fun travel(from: Double, to: Double): Double = if (continuous) wrapAngle(to - from) else to - from
}

/** Spread one 20 Hz input increment over its physics steps, never extrapolating past the sample. */
internal class DirectJointRamp(private val limits: ServoLimits, initial: Double) {
    private var previous = initial
    private var pending = 0.0
    private var timeLeft = 0.0

    fun sample(target: Double, dt: Double, enabled: Boolean, changed: Boolean, gyroRate: Double): Double {
        val delta = limits.travel(previous, target)
        previous = target + gyroRate * dt
        if (!enabled || !delta.isFinite() || dt >= INPUT_PERIOD) {
            pending = 0.0
            timeLeft = 0.0
        } else if (changed) {
            // Large slews are already motor-limited. Never smooth a branch switch or queue a reversal.
            // An early packet can arrive before the last increment has been consumed.
            val travel = pending + delta
            pending = if (abs(travel) <= limits.maxRateRadPerS * INPUT_PERIOD) travel else 0.0
            timeLeft = INPUT_PERIOD
        }
        if (timeLeft <= dt + 1e-8) {
            timeLeft = 0.0
            pending = 0.0
            return target
        }
        pending *= (timeLeft - dt) / timeLeft
        timeLeft -= dt
        return limits.clamp(target - pending)
    }

    private companion object {
        const val INPUT_PERIOD = 1.0 / 20.0
    }
}

/**
 * Closed-loop gains for one joint, sized from its effective inertia so every joint
 * has the same bandwidth and damping ratio whatever its mass.
 */
internal data class ServoGains(
    val effectiveInertia: Double,
    /** N m / rad. */
    val stiffness: Double,
    /** N m s / rad. */
    val damping: Double,
) {
    companion object {
        fun of(effectiveInertia: Double, bandwidthHz: Double, dampingRatio: Double): ServoGains {
            require(effectiveInertia > 0.0 && effectiveInertia.isFinite()) {
                "Servo effective inertia must be positive, was $effectiveInertia"
            }
            val omega = 2.0 * PI * bandwidthHz
            return ServoGains(
                effectiveInertia = effectiveInertia,
                stiffness = effectiveInertia * omega * omega,
                damping = 2.0 * dampingRatio * effectiveInertia * omega,
            )
        }

        /**
         * Pitch inertia about the trunnion. The cradle and the sliding barrel keep their
         * centres of mass on the trunnion axis (the runtime places both links with a zero
         * pivot-to-COM offset, as a balanced gun), so their own X inertias simply add.
         */
        fun pitchInertia(cradleInertiaX: Double, recoilInertiaX: Double): Double =
            cradleInertiaX + recoilInertiaX

        /**
         * Yaw inertia about the turret ring: the turret's own, the gun assembly's own and
         * the parallel-axis term of the gun mass sitting [trunnionOffsetM] (horizontal
         * distance) away from the ring axis. The small pitch dependence is neglected.
         */
        fun yawInertia(
            turretInertiaY: Double,
            gunInertiaY: Double,
            gunMassKg: Double,
            trunnionOffsetM: Double,
        ): Double = turretInertiaY + gunInertiaY + gunMassKg * trunnionOffsetM * trunnionOffsetM
    }
}

/** What the servo row must be asked for during one step. */
internal data class ServoSetpoint(
    /** Planned joint angle, rad. */
    val angle: Double,
    /** Planned joint rate, rad/s (already bounded by motor maxRateRadPerS). */
    val rate: Double,
    /** Planned acceleration, rad/s^2; the controller turns it into a spring-angle lead. */
    val accel: Double,
    /** True when the joint was found blocked this step and the command was pulled back to it. */
    val slipped: Boolean,
    /** True while the planner remains in compliance-hold against an obstacle in the blocked direction. */
    val blocked: Boolean = false,
    /** `+1` / `-1` side currently obstructed, or `0` when free (used for one-sided torque limiting). */
    val blockedDirection: Int = 0,
    /** True on the exact step an operator commands away from an obstacle and releases the block latch. */
    val releasedFromBlock: Boolean = false,
)

/**
 * Rate- and acceleration-limited command for one joint.
 *
 * The command never runs far ahead of the joint: when something blocks it (a wall at
 * the muzzle), the following error exceeds [slipHoldBandRad] and the command is held
 * gently against the obstacle with one-sided compliance. Commanding away from the
 * blocked side immediately releases the lock at full torque with zero overshoot.
 */
internal class JointCommandPlanner(
    private val limits: ServoLimits,
    private val slipHoldBandRad: Double,
    initialAngle: Double,
) {
    var angle: Double = limits.clamp(initialAngle)
        private set
    var rate: Double = 0.0
        private set
    private var blockedSign: Int = 0
    private var freeSteps: Int = 0
    private var escapeGraceSteps: Int = 0
    private var escapeAllowedSign: Int = 0

    /** Snaps the planned angle onto [measured] with zero rate and clears block state (e.g., passive turret deflection). */
    fun syncTo(measured: Double) {
        if (!measured.isFinite()) return
        angle = limits.clamp(measured)
        rate = 0.0
        blockedSign = 0
        freeSteps = 0
        escapeGraceSteps = 0
        escapeAllowedSign = 0
    }

    /**
     * Advances the joint setpoint by [dt].
     *
     * [targetVelocityRadPerS] is the velocity of [target] in the joint's local frame (e.g.
     * gyroscopic stabilizer counter-rotation `-omega_hull · u_axis`), kept `0.0` when unstabilized
     * so all pure step/trapezoid contracts remain exact.
     */
    fun advance(
        target: Double,
        measured: Double,
        dt: Double,
        targetVelocityRadPerS: Double = 0.0,
        directInput: Boolean = false,
    ): ServoSetpoint {
        require(dt > 0.0) { "dt must be positive, was $dt" }
        val previousRate = rate
        val goal = limits.clamp(if (target.isFinite()) target else angle)
        val ffRate = if (targetVelocityRadPerS.isFinite()) targetVelocityRadPerS else 0.0
        var releasedThisStep = false

        if (blockedSign != 0) {
            val goalFromMeasured = limits.travel(measured, goal)
            if (goalFromMeasured * blockedSign <= -RELEASE_DEADBAND_RAD) {
                // Operator is commanding away from the obstruction: snap command onto [measured],
                // immediately clear compliance lock and grant a short escape grace window in the
                // unblocked direction so the joint leaves the wall at full torque on this very step.
                val oldBlockedSign = blockedSign
                blockedSign = 0
                freeSteps = 0
                escapeAllowedSign = -oldBlockedSign
                escapeGraceSteps = ESCAPE_GRACE_STEPS
                angle = limits.clamp(measured)
                rate = 0.0
                releasedThisStep = true
            } else if (goalFromMeasured * blockedSign <= 0.0) {
                // Target is no longer pushing into the obstacle: hold softly at [measured] without
                // probing into the wall, and release once clear for [FREE_STEPS_TO_RELEASE] steps.
                freeSteps++
                angle = limits.clamp(measured)
                rate = 0.0
                if (freeSteps >= FREE_STEPS_TO_RELEASE) {
                    blockedSign = 0
                    freeSteps = 0
                    releasedThisStep = true
                } else {
                    return ServoSetpoint(
                        angle, 0.0, 0.0,
                        slipped = false, blocked = true, blockedDirection = blockedSign,
                    )
                }
            } else {
                val ahead = limits.travel(measured, angle) * blockedSign
                if (ahead <= 0.0) {
                    freeSteps++
                    if (freeSteps >= FREE_STEPS_TO_RELEASE) {
                        blockedSign = 0
                        freeSteps = 0
                        releasedThisStep = true
                    } else {
                        rate = 0.0
                        return ServoSetpoint(
                            angle, 0.0, 0.0,
                            slipped = false, blocked = true, blockedDirection = blockedSign,
                        )
                    }
                } else {
                    // 仅当外部撞击将炮管推退、提前量超过探测带时回拉 angle；若炮管在柔顺力矩下
                    // 正在自由向 angle 推进（0 < ahead <= CONTACT_PROBE_RAD），保持探测基准角不动，
                    // 障碍物消失并走完 ~0.25° 自由行程后即可干净解锁，防止永远追不上前移探测点而永久卡在柔顺态。
                    freeSteps = 0
                    if (ahead > CONTACT_PROBE_RAD) {
                        angle = limits.clamp(measured + blockedSign * CONTACT_PROBE_RAD)
                    }
                    rate = 0.0
                    return ServoSetpoint(
                        angle, 0.0, 0.0,
                        slipped = true, blocked = true, blockedDirection = blockedSign,
                    )
                }
            }
        }

        if (!releasedThisStep) {
            val following = limits.travel(measured, angle)
            val followingSign = sign(following).toInt()
            val band = if (escapeGraceSteps > 0) {
                escapeGraceSteps--
                if (followingSign == escapeAllowedSign) {
                    slipHoldBandRad * ESCAPE_GRACE_BAND_MULTIPLIER
                } else {
                    slipHoldBandRad
                }
            } else {
                escapeAllowedSign = 0
                slipHoldBandRad
            }
            // Allow for the lag one or two steps of commanded motion naturally produce.
            if (abs(following) > band + 2.0 * abs(rate) * dt) {
                blockedSign = followingSign.takeIf { it != 0 } ?: 1
                freeSteps = 0
                escapeGraceSteps = 0
                escapeAllowedSign = 0
                angle = limits.clamp(measured + blockedSign * CONTACT_PROBE_RAD)
                rate = 0.0
                return ServoSetpoint(
                    angle, 0.0, 0.0,
                    slipped = true, blocked = true, blockedDirection = blockedSign,
                )
            }
        }

        val remaining = limits.travel(angle, goal)
        val accel = limits.maxAccelRadPerS2
        val distance = abs(remaining)
        val stopSpeed = stoppingSpeed(distance, accel, dt)

        // When a gyroscopic stabilizer tracks a world-fixed aim while the hull rotates, the target
        // itself moves in the local joint frame at [ffRate]. Blend the bounded feed-forward rate
        // while keeping total motor rate within [-maxRateRadPerS, +maxRateRadPerS] and never
        // overshooting a stationary goal.
        val hasMovingTarget = abs(ffRate) > 1.0e-5
        if (hasMovingTarget && directInput) {
            // The gyro advances the goal once. Brake against the error in that moving frame,
            // not the predicted error plus the same gyro velocity a second time. The implicit
            // motor row needs the actual step velocity even on the step that reaches the goal.
            val predicted = limits.clamp(goal + ffRate * dt)
            val drift = limits.travel(goal, predicted)
            val wanted = (drift / dt + sign(remaining) * stopSpeed)
                .coerceIn(-limits.maxRateRadPerS, limits.maxRateRadPerS)
            // Tiny chassis vibrations must not switch a normal mouse slew to emergency acceleration.
            val relativeRate = rate - drift / dt
            val braking = remaining * relativeRate < 0.0 || abs(relativeRate) > stopSpeed + accel * dt + 1e-9
            val maxDv = if (braking) accel * URGENT_BRAKE_ACCEL_MULTIPLIER * dt
                else min(accel * STABILIZER_ACCEL_MULTIPLIER * dt, accel * dt + abs(drift / dt))
            val step = (rate + (wanted - rate).coerceIn(-maxDv, maxDv)) * dt
            val travel = limits.travel(angle, predicted)
            val bounded = if (step * travel > 0.0 && abs(step) > abs(travel)) travel else step
            val next = limits.clamp(angle + bounded)
            rate = limits.travel(angle, next) / dt
            angle = next
        } else if (hasMovingTarget) {
            // Predict target angle at end of step under hull rotation so tracking has zero lag.
            val predictedGoal = limits.clamp(goal + ffRate * dt)
            val trackingRem = limits.travel(angle, predictedGoal)
            val trackingDist = abs(trackingRem)
            val trackingStop = stoppingSpeed(trackingDist, accel, dt)
            val rawWanted = ffRate + sign(trackingRem) * min(limits.maxRateRadPerS, trackingStop)
            val wanted = rawWanted.coerceIn(-limits.maxRateRadPerS, limits.maxRateRadPerS)
            val maxDv = accel * STABILIZER_ACCEL_MULTIPLIER * dt
            val change = (wanted - rate).coerceIn(-maxDv, maxDv)
            rate = (rate + change).coerceIn(-limits.maxRateRadPerS, limits.maxRateRadPerS)
            val step = rate * dt
            // If moving toward the predicted goal and we would pass it without ff pushing past,
            // land cleanly on predictedGoal to avoid any oscillation.
            if (trackingRem * step > 0.0 && abs(step) >= trackingDist && abs(ffRate) < limits.maxRateRadPerS) {
                angle += trackingRem
                rate = ffRate.coerceIn(-limits.maxRateRadPerS, limits.maxRateRadPerS)
            } else {
                angle += step
            }
        } else {
            // Stationary targets always satisfy |rate| - accel * dt <= stopSpeed and rate * remaining >= 0,
            // so they follow the exact discrete trapezoid profile with zero overshoot.
            // When an external target halts suddenly or reverses, brake decisively without crossing [goal].
            val urgentBrake = (remaining * rate < -1.0e-12) || (abs(rate) - accel * dt > stopSpeed + 1.0e-9)
            if (urgentBrake) {
                val brakeAccel = accel * URGENT_BRAKE_ACCEL_MULTIPLIER
                val urgentStop = stoppingSpeed(distance, brakeAccel, dt)
                val wanted = sign(remaining) * min(limits.maxRateRadPerS, urgentStop)
                val change = (wanted - rate).coerceIn(-brakeAccel * dt, brakeAccel * dt)
                rate = (rate + change).coerceIn(-limits.maxRateRadPerS, limits.maxRateRadPerS)
                val step = rate * dt
                if (remaining * step > 0.0 && abs(step) >= distance) {
                    angle += remaining
                    rate = if (directInput) (remaining / dt).coerceIn(-brakeAccel * dt, brakeAccel * dt) else 0.0
                } else {
                    angle += step
                }
            } else {
                val wanted = sign(remaining) * min(limits.maxRateRadPerS, stopSpeed)
                val change = (wanted - rate).coerceIn(-accel * dt, accel * dt)
                rate = (rate + change).coerceIn(-limits.maxRateRadPerS, limits.maxRateRadPerS)
                val step = rate * dt
                if (remaining * step > 0.0 && abs(step) > distance + 1.0e-12) {
                    angle += remaining
                    rate = if (directInput) remaining / dt else 0.0
                } else {
                    angle += step
                }
            }
        }

        // No settle snap: the exact stopping speed lands on the goal, and the rate returns to
        // zero on the next step within the acceleration limit.
        if (!limits.continuous) angle = angle.coerceIn(limits.lowerRad, limits.upperRad)
        return ServoSetpoint(
            angle = angle,
            rate = rate,
            accel = (rate - previousRate) / dt,
            slipped = false,
            blocked = false,
            blockedDirection = 0,
            releasedFromBlock = releasedThisStep,
        )
    }

    private companion object {
        /** Small lead probe beyond measured angle while blocked so obstacle pressure stays gentle. */
        val CONTACT_PROBE_RAD = Math.toRadians(0.25)
        val RELEASE_DEADBAND_RAD = Math.toRadians(0.15)
        const val FREE_STEPS_TO_RELEASE = 2
        const val ESCAPE_GRACE_STEPS = 10
        const val ESCAPE_GRACE_BAND_MULTIPLIER = 2.5
        const val URGENT_BRAKE_ACCEL_MULTIPLIER = 2.5
        const val STABILIZER_ACCEL_MULTIPLIER = 2.5
    }

    /**
     * Largest speed whose remaining travel, braking by `accel * dt` every step, is exactly
     * [distance]. The continuous `sqrt(2 a d)` envelope overshoots by up to `a dt^2 / 8` here.
     *
     * In units `u = v / (a dt)`, `D = d / (a dt^2)` and with `u = n + r`, `0 <= r < 1`, the
     * discrete braking travel is `(n + 1) r + n (n + 1) / 2 = D`, solved below. It never
     * exceeds `distance / dt`.
     */
    private fun stoppingSpeed(distance: Double, accel: Double, dt: Double): Double {
        val scaled = distance / (accel * dt * dt)
        val whole = floor((sqrt(1.0 + 8.0 * scaled) - 1.0) / 2.0)
        val fraction = (scaled - whole * (whole + 1.0) / 2.0) / (whole + 1.0)
        return accel * dt * (whole + fraction)
    }
}

/**
 * Holds a blocked direction between slips.
 *
 * A joint pushed against an obstacle does not slip on every step: after each pull-back the command
 * needs a few steps to run ahead again. A reader sampling slower than the physics step would see
 * the flag flicker, so the direction is held for [holdSteps] steps after the last slip.
 */
internal class BlockedLatch(private val holdSteps: Int = DEFAULT_HOLD_STEPS) {
    private var remaining = 0

    /** `+1` or `-1` while a block is recent, else `0`. */
    var direction: Int = 0
        private set

    /** Immediately clears any held block state (e.g., when operator commands away from the wall). */
    fun clear() {
        direction = 0
        remaining = 0
    }

    /** Records one step; [slippedDirection] is `0` when the command did not slip. */
    fun update(slippedDirection: Int) {
        if (slippedDirection != 0) {
            direction = slippedDirection
            remaining = holdSteps
        } else if (remaining > 0 && --remaining == 0) {
            direction = 0
        }
    }

    private companion object {
        /** A quarter second at 60 Hz: several slip cycles and several published snapshots. */
        const val DEFAULT_HOLD_STEPS = 15
    }
}
