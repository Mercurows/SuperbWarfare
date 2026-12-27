package com.atsuishio.superbwarfare.physics.tracked

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Pure drive/brake/coast policy for one tracked vehicle.
 *
 * This object decides **what the drivetrain is asked to do**; it does not touch
 * Bullet. Separating the two is what lets the control law be tested without a
 * physics world, and it keeps the runtime from smuggling a chassis or wheel
 * force in as if it were contact drive.
 *
 * Three states are distinct and must stay distinct:
 *
 * - [DriveState.DRIVE]: the driver asked for longitudinal motion; the demand is
 *   a target surface speed, not a force.
 * - [DriveState.BRAKE]: the driver asked to stop; the target is zero, and the
 *   controller must not reverse through zero.
 * - [DriveState.COAST]: no driver demand; nothing is commanded, so the vehicle
 *   keeps rolling until real contact losses stop it.
 *
 * Steering is a differential on the two side demands. It is applied before the
 * per-side normalisation so a large authored differential cannot cancel the
 * throttle: normalising each side first and averaging afterwards would let a
 * `+1.25 / -1.25` split turn a forward command into zero forward demand.
 */
object TrackedDriveController {

    enum class DriveState { DRIVE, BRAKE, COAST }

    /**
     * Asymmetric rate limit: move [current] toward [target] without exceeding
     * [accel] or [brake], and without reversing through zero in one step.
     *
     * This mirrors `ChassisDrivetrain.slew`: a sign change first spends time
     * decelerating to zero at the brake rate, then the remaining time
     * accelerates toward the target. If the target is closer to zero than the
     * current speed, the brake rate applies; otherwise the acceleration rate.
     * Units are m/s and m/s². Not a force and never written to a body directly.
     */
    internal fun slew(
        current: Double,
        target: Double,
        accelMps2: Double,
        brakeMps2: Double,
        dtSeconds: Double,
    ): Double {
        if (!current.isFinite() || !target.isFinite() ||
            !accelMps2.isFinite() || accelMps2 <= 0.0 ||
            !brakeMps2.isFinite() || brakeMps2 <= 0.0 ||
            !dtSeconds.isFinite() || dtSeconds <= 0.0
        ) {
            return target
        }
        var speed = current
        var remaining = dtSeconds
        if (speed != 0.0 && target * speed < 0.0) {
            val stopSeconds = abs(speed) / brakeMps2
            if (stopSeconds >= remaining) {
                return speed - signOf(speed) * brakeMps2 * remaining
            }
            remaining -= stopSeconds
            speed = 0.0
        }
        val rate = if (abs(target) < abs(speed)) brakeMps2 else accelMps2
        val delta = target - speed
        val step = rate * remaining
        return if (abs(delta) <= step) target else speed + signOf(delta) * step
    }

    private fun signOf(value: Double): Double = when {
        value > 0.0 -> 1.0
        value < 0.0 -> -1.0
        else -> 0.0
    }

    /**
     * Slip test: the belt surface is running faster than the craft in the
     * commanded direction by more than [SLIP_MPS]. It is an observation used to
     * bound how much pull a spinning slot may claim, not an error to null out.
     *
     * Left/right slots are not modelled here because this project commands one
     * slot per side; the sign convention is the same.
     */
    internal fun slipping(
        commandedSurfaceSpeedMps: Double,
        actualSurfaceSpeedMps: Double,
        craftSpeedMps: Double,
        thresholdMps: Double = SLIP_MPS,
    ): Boolean {
        if (!commandedSurfaceSpeedMps.isFinite() || !actualSurfaceSpeedMps.isFinite() ||
            !craftSpeedMps.isFinite() || !thresholdMps.isFinite() || thresholdMps < 0.0
        ) {
            return false
        }
        return (actualSurfaceSpeedMps - craftSpeedMps) * signOf(commandedSurfaceSpeedMps) > thresholdMps
    }

    /** Diagnostic slip-speed band (`SLIP_MPS`), not an acceptance limit. */
    const val SLIP_MPS = 0.5
    // Full throttle compensates uphill gravity g*sin(theta) up to a 1:1 grade (3.0x = 10.5 m/s²)
    // while crestingUnload clears supportRise at the crest to prevent post-crest surge.
    private const val FULL_CLIMB_RISE = 0.7071067811865476
    internal const val MAX_CLIMB_ACCEL_MULTIPLIER = 3.0
    /** 低速斜坡起步/过折角有界牵引滑移保底（m/s）：防止 20 迭代 PGS 下重型履带车被单步微小目标锁死，且在高速或越顶时归零。 */
    internal const val LOW_SPEED_CLIMB_HEADROOM_MPS = 0.80
    /** 低速爬坡滑移保底保持满额的平顶车速上限（m/s），覆盖重型坦克跨入多级缓坡脚的起步区间。 */
    internal const val LOW_SPEED_CLIMB_PLATEAU_MPS = 2.5
    /** 低速爬坡滑移保底平滑衰减至零的车速上限（m/s）。 */
    internal const val LOW_SPEED_CLIMB_BLEND_END_MPS = 3.8
    /** 单向主动驱动下补偿 20 迭代 PGS 质量比滑移衰减的爬坡倍率（取代旧双边 3.0x 超频，兼顾爬坡力与防虚空加速）。 */
    internal const val UNILATERAL_CLIMB_ACCEL_MULTIPLIER = 2.45
    /** 单向主动驱动下低速陡坡起步防 20 迭代 PGS 粘滞余量（m/s），3.2 m/s 以上严格归零。 */
    internal const val UNILATERAL_START_HEADROOM_MPS = 0.65

    /** At low speed, allow each track to deviate by 36% of travel or its authored split. */
    private const val MOVING_TURN_SHARE = 0.36
    private const val HIGH_SPEED_TURN_MPS = 10.0

    /**
     * How much of a commanded surface speed a slipping slot may still claim,
     * given the measured longitudinal traction and the normal load it carried.
     *
     * Expresses measured slot grip as a traction-to-budget ratio: a slot
     * already spinning may only claim the fraction of the demanded force the
     * contact actually delivered. It returns 1 when there is no evidence to
     * reduce the command, and never raises it. `tractionN` and `supportedN` are
     * forces, so the ratio is dimensionless.
     */
    internal fun tractionGripFraction(
        tractionN: Double,
        supportedN: Double,
        friction: Double,
    ): Double {
        if (!tractionN.isFinite() || !supportedN.isFinite() || supportedN <= 0.0 ||
            !friction.isFinite() || friction <= 0.0
        ) {
            return 1.0
        }
        val available = abs(tractionN) / (supportedN * friction)
        return available.coerceIn(0.0, 1.0)
    }

    /**
     * Stateful rate-limited tracked drive policy.
     *
     * The stateless [resolve] is still the contract for a single isolated
     * command. This class keeps two pieces of state across substeps:
     * the steering lever (`lever += clamp(steer - lever, ±dt/steerTime)`) and
     * the per-side speed slew. It is deliberately still a *target* generator:
     * the contact layer is the only place that turns the target into motion.
     */
    class Controller {
        private var lever = 0.0
        private var leftSpeedMps = 0.0
        private var rightSpeedMps = 0.0

        /** Current commanded surface speed, m/s. Diagnostics only, not traction. */
        fun leftSpeedMps(): Double = leftSpeedMps
        fun rightSpeedMps(): Double = rightSpeedMps
        fun lever(): Double = lever

        fun reset() {
            lever = 0.0
            leftSpeedMps = 0.0
            rightSpeedMps = 0.0
        }

        /**
         * Advance one substep.
         *
         * [actualLeftMps]/[actualRightMps] are belt surface speeds. They are
         * used to follow free roll and to bound the common drive speed under load.
         * [supportRise] is the loaded forward tangent's vertical component.
         * [hullSpeedMps] is signed travel along the chassis, in m/s.
         */
        fun resolve(
            throttle: Float,
            steer: Float,
            brake: Boolean,
            powered: Boolean,
            drivetrain: CompiledDrivetrain,
            dtSeconds: Double,
            actualLeftMps: Double = Double.NaN,
            actualRightMps: Double = Double.NaN,
            supportRise: Double = 0.0,
            hullSpeedMps: Double = 0.0,
            unilateralDrive: Boolean = false,
        ): Demand {
            val maxSpeed = drivetrain.maxSpeedMps
            if (!throttle.isFinite() || !steer.isFinite() ||
                !maxSpeed.isFinite() || maxSpeed <= 0.0 ||
                !dtSeconds.isFinite() || dtSeconds <= 0.0
            ) {
                return coast(actualLeftMps, actualRightMps)
            }
            if (!powered) return coast(actualLeftMps, actualRightMps)

            val leverLimit = drivetrain.steerTimeSeconds?.let { time ->
                if (time.isFinite() && time > 0.0) dtSeconds / time else 2.0
            } ?: 2.0
            lever += (steer.coerceIn(-1f, 1f).toDouble() - lever).coerceIn(-leverLimit, leverLimit)
            lever = lever.coerceIn(-1.0, 1.0)

            if (brake) {
                val brakeRate = drivetrain.brakeMps2
                val accelRate = drivetrain.accelMps2
                if (brakeRate != null && accelRate != null) {
                    leftSpeedMps = slew(leftSpeedMps, 0.0, accelRate, brakeRate, dtSeconds)
                    rightSpeedMps = slew(rightSpeedMps, 0.0, accelRate, brakeRate, dtSeconds)
                } else {
                    // No authored rate: keep the historical instantaneous stop
                    // target instead of inventing a deceleration.
                    leftSpeedMps = 0.0
                    rightSpeedMps = 0.0
                }
                return Demand(DriveState.BRAKE, 0.0, 0.0, 0.0)
            }

            val center = throttle.coerceIn(-1f, 1f).toDouble()
            val pivot = drivetrain.pivotSpeedMps
            val leftTarget: Double
            val rightTarget: Double
            val normalised: Boolean
            if (pivot != null && pivot.isFinite() && pivot >= 0.0) {
                // Mix an absolute pivot speed with throttle,
                // then scale the pair only when its peak exceeds maxSpeed.
                // Note coordinate handedness: this asset faces +Z with left
                // at +X. Preserve physical right-turn torque, not a raw X sign.
                // Speed-sensitive differential (like real dual-flow tank steering): full pivot authority
                // at low speed / in pits, tapering smoothly at highway speed to prevent snap drift.
                val effectivePivot = if (actualLeftMps.isFinite() && actualRightMps.isFinite()) {
                    val hullSpeed = abs(0.5 * (actualLeftMps + actualRightMps))
                    if (hullSpeed <= 2.0) {
                        pivot
                    } else {
                        val t = ((hullSpeed - 2.0) / 8.0).coerceIn(0.0, 1.0)
                        pivot * (1.0 - 0.48 * t)
                    }
                } else {
                    pivot
                }
                val base = center * maxSpeed
                val turn = lever * effectivePivot
                val rawLeft = base + turn
                val rawRight = base - turn
                val peak = max(abs(rawLeft), abs(rawRight))
                val scale = if (peak > maxSpeed) maxSpeed / peak else 1.0
                leftTarget = rawLeft * scale
                rightTarget = rawRight * scale
                normalised = scale < 1.0
            } else {
                // Existing SBW contract: the differential is a normalised split.
                val turn = (lever * drivetrain.differential).coerceIn(-1.5, 1.5)
                val rawLeft = center + turn
                val rawRight = center - turn
                val peak = max(abs(rawLeft), abs(rawRight))
                val scale = if (peak > 1.0) 1.0 / peak else 1.0
                leftTarget = rawLeft * scale * maxSpeed
                rightTarget = rawRight * scale * maxSpeed
                normalised = scale < 1.0
            }

            val accel = drivetrain.accelMps2
            val brakeRate = drivetrain.brakeMps2
            if (accel != null && brakeRate != null) {
                val measuredPair = actualLeftMps.isFinite() && actualRightMps.isFinite()
                if (unilateralDrive && measuredPair && pivot != null && center != 0.0) {
                    // The lever already limits steering rate. Applying the engine's acceleration
                    // limit to both sides again delays both turn-in and return to straight.
                    val previous = 0.5 * (leftSpeedMps + rightSpeedMps)
                    val requested = 0.5 * (leftTarget + rightTarget)
                    val travel = max(0.0, 0.5 * (actualLeftMps + actualRightMps) * signOf(center))
                    val common = slew(previous, requested, accel, brakeRate, dtSeconds)
                    val split = 0.5 * (leftTarget - rightTarget)
                    // A short reverse gear may already call for a tighter turn. Preserve that
                    // ratio without reversing the inner track or overspeeding the outer one.
                    val authoredShare = abs(split) / abs(requested).coerceAtLeast(1.0e-4)
                    val rollingLimit = travel * authoredShare.coerceIn(MOVING_TURN_SHARE, 1.0)
                    val headroom = (maxSpeed - abs(common)).coerceAtLeast(0.0)
                    val limit = min(rollingLimit, headroom)
                    // Above the pivot curve's last breakpoint, taper part of the differential
                    // as 1/v to reserve more lateral grip at road speed (a = v * yaw rate).
                    val speedScale = HIGH_SPEED_TURN_MPS / max(HIGH_SPEED_TURN_MPS, travel)
                    val turn = (split * (0.75 + 0.25 * speedScale)).coerceIn(-limit, limit)
                    leftSpeedMps = common + turn
                    rightSpeedMps = common - turn
                } else {
                    // Preserve the proportional response for pivots and drives without feedback.
                    val peak = max(abs(leftTarget), abs(rightTarget))
                    val leftRatio = if (peak > 0.0) leftTarget / peak else 0.0
                    val rightRatio = if (peak > 0.0) rightTarget / peak else 0.0
                    val magnitude = if (peak > 0.0) {
                        val norm = leftRatio * leftRatio + rightRatio * rightRatio
                        val current = (leftSpeedMps * leftRatio + rightSpeedMps * rightRatio) / norm
                        slew(current, peak, accel, brakeRate, dtSeconds)
                    } else {
                        0.0
                    }
                    leftSpeedMps = slew(leftSpeedMps, magnitude * leftRatio, accel, brakeRate, dtSeconds)
                    rightSpeedMps = slew(rightSpeedMps, magnitude * rightRatio, accel, brakeRate, dtSeconds)
                }
                if (measuredPair) {
                    val measured = 0.5 * (actualLeftMps + actualRightMps)
                    val common = 0.5 * (leftSpeedMps + rightSpeedMps)
                    val requested = 0.5 * (leftTarget + rightTarget)
                    val lead = accel * dtSeconds
                    val direction = signOf(requested)
                    val signedSlope = center * supportRise / FULL_CLIMB_RISE
                    val climb = signedSlope.coerceIn(0.0, 1.0)
                    val downhill = (-signedSlope).coerceIn(0.0, 1.0)
                    val slopeFactor = max(climb, downhill)
                    val accelerating = common * direction >= 0.0 && abs(requested) >= abs(common)
                    val bounded = if (unilateralDrive) {
                        // 单向主动驱动模式（Core ContactFriction.setDriveDirection(±1) 已根治反向手刹）：
                        // 仅在真实斜坡（slopeFactor > 0.05，屏蔽平地 1e-4 浮点噪声！）启用温和 PGS 补偿与
                        // max(measured, hullSpeed)；纯平地严格按 conservativeDriveSpeed + lead 推进，彻底杜绝平地 7 m/s² 超调。
                        val speedMag = abs(measured)
                        val onRealSlope = slopeFactor > 0.05
                        val gain = if (onRealSlope) 1.0 + slopeFactor * (UNILATERAL_CLIMB_ACCEL_MULTIPLIER - 1.0) else 1.0
                        val startWeight = when {
                            !onRealSlope || !accelerating || speedMag >= 3.2 -> 0.0
                            speedMag <= 1.8 -> 1.0
                            else -> ((3.2 - speedMag) / 1.4).coerceIn(0.0, 1.0)
                        }
                        val lowSlopeGain = if (onRealSlope) max(slopeFactor, 0.45) else 0.0
                        val stepLead = max(lead * gain, UNILATERAL_START_HEADROOM_MPS * lowSlopeGain * startWeight)
                        if (accelerating) {
                            val travel = if (onRealSlope) {
                                max(measured * direction, hullSpeedMps * direction)
                            } else {
                                measured * direction
                            }
                            val positiveTravel = max(0.0, travel)
                            val headroom = maxSpeed - 0.5 * abs(leftSpeedMps - rightSpeedMps)
                            direction * minOf(abs(requested), positiveTravel + stepLead, headroom)
                        } else {
                            common.coerceIn(min(0.0, measured) - lead, max(0.0, measured) + lead)
                        }
                    } else if (accelerating && (slopeFactor > 0.0 || measured * direction > abs(common))) {
                        // When the hull spans a ramp and a level landing/floor (either climbing uphill
                        // or reversing downhill onto the floor), averaging two tangential projections
                        // or clamping to flat accel*dt makes the level wheels apply full bilateral brake
                        // against gravity and the sloped wheels.
                        val travel = if (slopeFactor > 0.0) {
                            max(measured * direction, hullSpeedMps * direction)
                        } else {
                            measured * direction
                        }
                        val gain = 1.0 + slopeFactor * (MAX_CLIMB_ACCEL_MULTIPLIER - 1.0)
                        val positiveTravel = max(0.0, travel)
                        val lowSpeedWeight = when {
                            slopeFactor <= 0.05 || positiveTravel >= LOW_SPEED_CLIMB_BLEND_END_MPS -> 0.0
                            positiveTravel <= LOW_SPEED_CLIMB_PLATEAU_MPS -> 1.0
                            else -> ((LOW_SPEED_CLIMB_BLEND_END_MPS - positiveTravel) /
                                (LOW_SPEED_CLIMB_BLEND_END_MPS - LOW_SPEED_CLIMB_PLATEAU_MPS)).coerceIn(0.0, 1.0)
                        }
                        // 半油门或浅混合斜坡起步时不要把低速防互锁余量连乘压缩过小，仍严格受 abs(requested) 封顶。
                        val lowSpeedSlopeGain = if (slopeFactor > 0.05) max(slopeFactor, 0.45) else 0.0
                        val lowSpeedThrottleGain = if (abs(center) > 1.0e-3) max(abs(center), 0.55) else 0.0
                        val effectiveLead = max(
                            lead * gain,
                            LOW_SPEED_CLIMB_HEADROOM_MPS * lowSpeedThrottleGain * lowSpeedSlopeGain * lowSpeedWeight,
                        )
                        val headroom = maxSpeed - 0.5 * abs(leftSpeedMps - rightSpeedMps)
                        direction * minOf(abs(requested), positiveTravel + effectiveLead, headroom)
                    } else {
                        // A stalled track cannot accumulate a launch command at the crest.
                        common.coerceIn(min(0.0, measured) - lead, max(0.0, measured) + lead)
                    }
                    val excess = common - bounded
                    leftSpeedMps -= excess
                    rightSpeedMps -= excess
                }
            } else {
                leftSpeedMps = leftTarget
                rightSpeedMps = rightTarget
            }

            if (abs(leftSpeedMps) < 1.0e-4 && abs(rightSpeedMps) < 1.0e-4) {
                return coast(actualLeftMps, actualRightMps)
            }

            return Demand(
                state = DriveState.DRIVE,
                left = (leftSpeedMps / maxSpeed).coerceIn(-1.0, 1.0),
                right = (rightSpeedMps / maxSpeed).coerceIn(-1.0, 1.0),
                targetSpeedMps = max(abs(leftSpeedMps), abs(rightSpeedMps)),
                leftTargetSpeedMps = leftSpeedMps,
                rightTargetSpeedMps = rightSpeedMps,
                speedLimited = normalised,
                normalised = normalised,
                leftSteadySpeedMps = leftTarget,
                rightSteadySpeedMps = rightTarget,
            )
        }

        private fun coast(actualLeftMps: Double, actualRightMps: Double): Demand {
            if (actualLeftMps.isFinite()) leftSpeedMps = actualLeftMps
            if (actualRightMps.isFinite()) rightSpeedMps = actualRightMps
            return Demand.COAST
        }
    }

    /**
     * One substep's control output.
     *
     * [left]/[right] are normalised demands in `-1..1`; positive is forward.
     * [targetSpeedMps] is the surface speed the side is asked to reach, already
     * limited by the authored maximum. It is a **target**, not a velocity write.
     */
    data class Demand(
        val state: DriveState,
        val left: Double,
        val right: Double,
        val targetSpeedMps: Double,
        /** Surface speed already scaled by [left]. Do not multiply by [left] again. */
        val leftTargetSpeedMps: Double = 0.0,
        /** Surface speed already scaled by [right]. Do not multiply by [right] again. */
        val rightTargetSpeedMps: Double = 0.0,
        /** True when the request exceeded the authored speed cap. */
        val speedLimited: Boolean = false,
        /** True when the per-side normalisation changed the split. */
        val normalised: Boolean = false,
        /** Steady-state requested surface speed for the left track under the current throttle/steer input. */
        val leftSteadySpeedMps: Double = leftTargetSpeedMps,
        /** Steady-state requested surface speed for the right track under the current throttle/steer input. */
        val rightSteadySpeedMps: Double = rightTargetSpeedMps,
    ) {
        companion object {
            val COAST = Demand(DriveState.COAST, 0.0, 0.0, 0.0)
        }
    }

    /**
     * Resolve one substep of control.
     *
     * [throttle] is `-1..1`, [steer] is `-1..1` (positive turns right),
     * [differential] is the authored skid-steer split and [maxSpeedMps] the
     * authored top speed. Every non-finite input degrades to coast rather than
     * producing a NaN demand that a later stage would have to filter.
     */
    fun resolve(
        throttle: Float,
        steer: Float,
        brake: Boolean,
        powered: Boolean,
        differential: Double,
        maxSpeedMps: Double,
    ): Demand {
        if (!throttle.isFinite() || !steer.isFinite() ||
            !differential.isFinite() || !maxSpeedMps.isFinite() || maxSpeedMps <= 0.0
        ) {
            return Demand.COAST
        }
        if (!powered) return Demand.COAST

        if (brake) {
            // Braking asks for zero surface speed. The sign of the current speed
            // belongs to the contact layer, which alone knows which way the belt
            // is actually moving; guessing it here would drive downhill on a
            // slope when the hull happens to roll backwards.
            return Demand(DriveState.BRAKE, 0.0, 0.0, 0.0)
        }

        val center = throttle.coerceIn(-1f, 1f).toDouble()
        val turn = (steer.coerceIn(-1f, 1f) * differential).coerceIn(-1.5, 1.5)
        var left = center + turn
        var right = center - turn
        val peak = max(abs(left), abs(right))
        val normalised = peak > 1.0
        if (normalised) {
            left /= peak
            right /= peak
        }

        if (abs(left) < 1.0e-4 && abs(right) < 1.0e-4) return Demand.COAST

        // [left] and [right] are already inside -1..1. Multiplying by max speed
        // here is the only scaling; the contact layer must not multiply again.
        val leftSpeed = left * maxSpeedMps
        val rightSpeed = right * maxSpeedMps
        return Demand(
            state = DriveState.DRIVE,
            left = left,
            right = right,
            targetSpeedMps = max(abs(leftSpeed), abs(rightSpeed)),
            leftTargetSpeedMps = leftSpeed,
            rightTargetSpeedMps = rightSpeed,
            speedLimited = normalised,
            normalised = normalised,
        )
    }
}
