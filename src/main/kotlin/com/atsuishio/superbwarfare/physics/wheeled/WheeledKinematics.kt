package com.atsuishio.superbwarfare.physics.wheeled

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.tan

/**
 * Implicit load-proportional tyre slip compliance gain, carried with the pure
 * wheel-drive math after the old Bullet runtime was removed.
 */
internal const val DRIVE_SLIP_COMPLIANCE_GAIN = 8.0

/*
 * Pure geometry and statics of a front-steered wheeled running gear.
 *
 * Nothing here touches Minecraft or Bullet, so every contract is unit-testable.
 * Frame: chassis local, origin at the centre of mass, +X left, +Y up, +Z forward.
 * Units: metres, radians, newtons, seconds. A positive steering angle is a rotation
 * about +Y, which turns the nose to the left.
 */

/** Ground-plane position of one wheel in the chassis frame. */
internal data class WheelPlanPoint(val x: Double, val z: Double)

/** Stations closer than this along Z belong to the same axle, metres. */
private const val SAME_AXLE_TOLERANCE_M = 0.05

/** Vehicles with at least this many axles steer their two front axles (8x8 layout). */
private const val TWO_STEERED_AXLES_FROM = 4

/**
 * Which wheels steer, and the line the vehicle turns about.
 *
 * @property steered indices into the input list.
 * @property frontZ Z of the leading axle, which the steering command is expressed on.
 * @property pivotZ Z of the line through the turn centre: the mean of the unsteered axles.
 */
internal data class SteeringGeometry(val steered: Set<Int>, val frontZ: Double, val pivotZ: Double) {
    /** Distance from the leading axle to the turn-centre line, metres. */
    val baseM: Double get() = frontZ - pivotZ

    /**
     * Ackermann angle of [wheel] when a wheel on the centreline of the front axle
     * would stand at [leadAngle]. Every steered wheel then points square to the
     * same turn centre, so none of them has to scrub sideways.
     */
    fun wheelAngle(wheel: WheelPlanPoint, leadAngle: Double): Double {
        val slope = tan(leadAngle)
        return atan2((wheel.z - pivotZ) * slope, baseM - wheel.x * slope)
    }

    /**
     * Ground speed of [wheel] relative to the speed of the chassis origin line while
     * turning with [leadAngle]: the ratio of their distances from the turn centre.
     * This is what an open differential lets the wheels do.
     */
    fun speedFactor(wheel: WheelPlanPoint, leadAngle: Double): Double {
        val slope = tan(leadAngle)
        return hypot(baseM - wheel.x * slope, (wheel.z - pivotZ) * slope) / baseM
    }

    companion object {
        /** Null when the wheels form a single axle, which cannot be steered this way. */
        fun of(wheels: List<WheelPlanPoint>): SteeringGeometry? {
            val axles = ArrayList<MutableList<Int>>()
            for (index in wheels.indices.sortedByDescending { wheels[it].z }) {
                val axle = axles.lastOrNull()
                if (axle != null && abs(wheels[axle.first()].z - wheels[index].z) <= SAME_AXLE_TOLERANCE_M) {
                    axle.add(index)
                } else {
                    axles.add(mutableListOf(index))
                }
            }
            if (axles.size < 2) return null
            val steeredAxles = if (axles.size >= TWO_STEERED_AXLES_FROM) 2 else 1
            val steered = axles.take(steeredAxles).flatten().toSet()
            val fixedZ = axles.drop(steeredAxles).map { axle -> axle.map { wheels[it].z }.average() }
            return SteeringGeometry(steered, wheels[axles.first().first()].z, fixedZ.average())
        }
    }
}

/**
 * Largest lead angle whose turn, driven at [speedMps], asks no more than
 * [lateralAccelMps2] of the tyres.
 *
 * Limiting lateral acceleration requires `R >= v^2 / a`. On this geometry the
 * hull's turn radius is `baseM / tan(lead)`, so `tan(lead) <= baseM * a / v^2`. Without
 * it, full lock at road speed asks several g and the vehicle can only slide.
 */
internal fun corneringSteerLimit(speedMps: Double, baseM: Double, lateralAccelMps2: Double): Double =
    atan2(baseM * lateralAccelMps2, speedMps * speedMps)

/**
 * Speed-dependent steering authority, as a fraction of full lock.
 * Speed-dependent steering authority breakpoints: (m/s, fraction), linear in between.
 */
internal fun steeringAuthority(speedMps: Double): Double {
    val speed = abs(speedMps)
    var previous = STEERING_AUTHORITY.first()
    for (point in STEERING_AUTHORITY) {
        if (speed <= point.first) {
            if (point.first == previous.first) return point.second
            val share = (speed - previous.first) / (point.first - previous.first)
            return previous.second + (point.second - previous.second) * share
        }
        previous = point
    }
    return previous.second
}

private val STEERING_AUTHORITY = listOf(0.0 to 1.0, 8.0 to 0.7, 16.0 to 0.4, 28.0 to 0.2)

/**
 * Surface speed to ask of one wheel for the coming step: the measured ground speed
 * moved toward the demanded speed by at most the allowed acceleration.
 *
 * Anchoring to the measured speed means a blocked or slipping wheel cannot wind up a
 * command, and on a slope the friction row compensates gravity without stored state.
 * Reducing the magnitude of the speed, or reversing it, uses [brakeMps2].
 */
internal fun slewSurfaceSpeed(
    measuredMps: Double,
    demandMps: Double,
    accelMps2: Double,
    brakeMps2: Double,
    dt: Double,
): Double {
    val slowing = abs(demandMps) < abs(measuredMps) || demandMps * measuredMps < 0.0
    val limit = (if (slowing) brakeMps2 else accelMps2) * dt
    return measuredMps + (demandMps - measuredMps).coerceIn(-limit, limit)
}

/** Move the measured tangential speed towards the driver's request in m/s.
 *  The compliant row needs a velocity offset to supply a steady uphill force. */
internal fun drivenSurfaceSpeed(
    measured: Double, demand: Double, tangentY: Double, gravity: Double,
    acceleration: Double, braking: Double, dt: Double, normalY: Double = 1.0,
): Double {
    val speed = slewSurfaceSpeed(measured, demand, acceleration, braking, dt)
    if (tangentY * demand <= 0.0 || normalY <= 0.0) return speed
    // The row's supported mass is N/g. On a grade the corresponding mass
    // share is N/(g * normalY), so convert gravity to the required target slip.
    val slip = gravity * tangentY * dt / (DRIVE_SLIP_COMPLIANCE_GAIN * normalY)
    return speed + slip
}

/** 单轮主动驱动约束行的目标速度与冲量上下界（生产与单测共享纯函数）。 */
internal data class WheeledDriveRowCommand(
    val targetSpeedMps: Double,
    val lowerBoundNs: Double,
    val upperBoundNs: Double,
)

/**
 * 计算轮式载具主动踩油门时的单轮驱动目标速度与不对称冲量边界。
 *
 * 物理设计要点：
 * 1. **消除爬坡抬头哑火**：进坡抬头（`ω_pitch < 0`）使轮底接触点切向速度 [contactSpeed] 比质心
 *    速度 [chassisSpeed] 高出 0.5–2.0 m/s；在同向未超速或需要上坡抗重力时以不低于 [contactSpeed]
 *    的锚点叠加所需推进/抗重力滑移，避免求解器因 `target < contactSpeed` 误判超速而输出零推力；
 * 2. **消除着陆低头幽灵加速**：着陆低头（`ω_pitch > 0`）使 `contactSpeed < chassisSpeed` 时，
 *    将驱动方向的冲量上限同时受限于引擎真实加速+抗重力推力预算（而非完整轮胎附着极限 ~1.18g），
 *    平地与离坡落地绝不会爆发 11 m/s² 弹射；
 * 3. **多轴悬空抗重力协同**：按本轮载荷占比分担整车质量 [sharedMassKg]，在部分车轴跨越折角悬空
 *    或前后轮跨骑坡脚/平地时由着地轮无缝接管整车爬坡牵引与重力平衡。
 */
internal fun computeActiveWheeledDriveRow(
    contactSpeed: Double,
    chassisSpeed: Double,
    baseForwardSpeed: Double,
    demand: Double,
    tangentY: Double,
    hullForwardY: Double,
    normalY: Double,
    gravity: Double,
    accel: Double,
    brake: Double,
    dt: Double,
    cornerMassKg: Double,
    sharedMassKg: Double,
    boundNs: Double,
    rollingBoundNs: Double,
    staticImpulseNs: Double,
    onSlope: Boolean,
    crestingUnload: Boolean,
    trailingAxle: Boolean = false,
    leadGroundedOnSlope: Boolean = false,
    trailingGroundedOnSlope: Boolean = false,
    leadSlopeSin: Double = 0.0,
): WheeledDriveRowCommand {
    val demandSign = if (demand >= 0.0) 1.0 else -1.0
    val wheelClimbSin = (tangentY * demandSign).coerceAtLeast(0.0)
    val hullClimbSin = (hullForwardY * demandSign).coerceAtLeast(0.0)
    val onWheelSlope = wheelClimbSin > 0.04
    // 进坡与连续缓坡平台过渡期精准协同：
    // 1. 前轴已压上斜坡、当前轮为坡脚平地后轴（pushingIntoSlope）：结合前轴实测坡度与车身仰角全力协同分担进坡重力；
    // 2. 连续缓坡夹短平台：前轴刚踏上平台而驱动后轴仍在斜坡上且车身仍上仰（pullingOntoPlatform）：
    //    前轴按车身仰角分担抗重力平衡（不额外乘净加速倍率），防止每上一级平台卸力掉速；
    // 3. 一旦后轴也离开斜坡上到最终平顶（trailingGroundedOnSlope == false），立即归零，确保离坡绝无虚空加速。
    val pushingIntoSlope = trailingAxle && leadGroundedOnSlope && !crestingUnload && hullClimbSin <= 0.50
    val pullingOntoPlatform = !trailingAxle && !onWheelSlope && trailingGroundedOnSlope &&
        !crestingUnload && hullClimbSin in 0.06..0.50
    val hullAssistSin = when {
        pushingIntoSlope -> maxOf(hullClimbSin * 0.95, leadSlopeSin * 0.82, 0.25).coerceIn(0.0, 0.48)
        pullingOntoPlatform -> (hullClimbSin * 0.88).coerceIn(0.0, 0.45)
        else -> 0.0
    }
    val effectiveSlopeSin = if (crestingUnload) 0.0 else maxOf(wheelClimbSin, hullAssistSin)

    val signedChassis = chassisSpeed * demandSign
    val signedContact = contactSpeed * demandSign
    val signedDemand = demand * demandSign
    val speedGap = signedDemand - signedChassis
    val mildEngineBrake = minOf(boundNs, maxOf(rollingBoundNs, staticImpulseNs * 0.05))

    // 明显超速（高于目标 0.6 m/s 以上）或反打油门制动：恢复全额双边发动机制动控速。
    if (speedGap < -0.6 || (signedChassis < -0.25 && signedDemand > 0.0)) {
        val target = slewSurfaceSpeed(chassisSpeed, demand, accel, brake, dt)
        return WheeledDriveRowCommand(target, -boundNs, boundNs)
    }

    val safeCornerMass = cornerMassKg.coerceAtLeast(1.0e-3)
    // 严格遵守质量守恒：Σ sharedMassKg == totalTreeMassKg（受压时绝不虚增总推进质量，卸载时由着地轮接管整车份额）。
    val effectiveSharedMass = sharedMassKg.coerceAtLeast(1.0e-3)
    val massRatio = (effectiveSharedMass / safeCornerMass).coerceIn(0.4, 4.0)
    val gain = DRIVE_SLIP_COMPLIANCE_GAIN

    val target: Double
    val driveLimitNs: Double
    if (crestingUnload) {
        // 高速越顶抛射卸载：仅允许极弱维持推力，清零爬坡重力滑移以杜绝撑杆跳加速。
        val effAccel = accel * 0.25
        target = slewSurfaceSpeed(chassisSpeed, demand, effAccel, brake, dt)
        driveLimitNs = minOf(boundNs, maxOf(rollingBoundNs, effectiveSharedMass * effAccel * 1.05 * dt))
    } else {
        val climbing = effectiveSlopeSin > 0.02
        // 防翘头姿态保护：中高速（>= 15 km/h）地形为 2:1 / 3:1 缓坡（<= 26.6°），严格在 29°..38°（sin 0.485..0.615）收敛防高速冲坡后空翻；
        // 低速（< 4.2 m/s，Band 0 1:1 45° 陡坡）当车轮贴在 45° 斜坡面上时按真实轮下坡角放宽，确保贴坡起步顺畅登顶且单轮翘头仍受抑制。
        val lowSpeedSteepBoost = if (abs(chassisSpeed) < 4.2) (wheelClimbSin + 0.02).coerceAtMost(0.72) else 0.485
        val slopeRefSin = maxOf(0.485, lowSpeedSteepBoost)
        val wheelieZeroSin = (slopeRefSin + 0.13).coerceAtMost(0.78)
        val wheelieFactor = ((wheelieZeroSin - hullClimbSin) / (wheelieZeroSin - slopeRefSin).coerceAtLeast(0.05)).coerceIn(0.0, 1.0)
        // 仅真正在斜坡面上的车轮或正在坡脚助推入坡的后轮给予温和低挡扭矩余量（1.40×），平顶/平台前轮严格 1.0×。
        val effectiveAccel = (if (onWheelSlope || pushingIntoSlope) accel * CLIMB_ACCEL_BOOST else accel) * wheelieFactor
        val desiredNetAccel = if (speedGap > 0.0) {
            minOf(speedGap / dt, effectiveAccel)
        } else {
            // 贴近极速线（-0.6..0.0 m/s）时不再继续加速，仅保留温和抗重力维持极速。
            0.0
        }
        // 进坡折角瞬间若质心前向速度高于沿坡投影（法向折角投影吃速），保留前向动量锚点避免入坡顿挫。
        val enteringSlope = (wheelClimbSin > 0.06 || pushingIntoSlope) && baseForwardSpeed * demandSign > signedChassis
        val anchorSigned = if (enteringSlope && speedGap > 0.0) {
            minOf(signedDemand, maxOf(signedChassis, baseForwardSpeed * demandSign * 0.99))
        } else {
            signedChassis
        }
        // 关键：仅在爬坡抬头时（onSlope || climbing || 车身已有明显爬坡仰角 >3.4°）且仍需推进或抗重力，
        // 将约束锚点抬高至轮底接触点速度，彻底消除爬坡抬头导致的 `target < contactSpeed` 驱动哑火；
        // 平地正常加速（仰角 <2°）关闭该补偿，避免加速抬头（squat）反馈放大。
        val pitchLead = if ((onSlope || climbing || hullClimbSin > 0.06) && (speedGap > 0.0 || climbing) && wheelieFactor > 0.0) {
            (signedContact - anchorSigned).coerceIn(0.0, MAX_PITCH_LEAD_COMPENSATION_MPS) * wheelieFactor
        } else {
            0.0
        }
        val baseSigned = anchorSigned + pitchLead
        // 隐式阻尼行精确反解：净加速项补足 (1 + m_share / (m_corner * G))，重力平衡项补足 m_share / (m_corner * G)。
        // 全轮贴同一连续斜坡匀速巡航时，massRatio == 1 / normalY，与原稳态公式严格等价；
        // 当车身仰角超过 1:1 陡坡自然仰角（>43°, sin=0.68）时平滑收敛至 0（49° 归零），杜绝短轴距载具前轮离地后继续顶翻。
        val gravFadeStart = if (abs(chassisSpeed) < 4.2) maxOf(0.54, (wheelClimbSin + 0.03).coerceAtMost(0.73)) else 0.54
        val gravFactor = if (hullClimbSin > gravFadeStart) {
            ((gravFadeStart + 0.16 - hullClimbSin) / 0.16).coerceIn(0.25, 1.0)
        } else {
            1.0
        }
        val gravSlip = if (climbing) gravity * effectiveSlopeSin * gravFactor * dt * massRatio / gain else 0.0
        val accelDelta = if (desiredNetAccel > 0.0) {
            desiredNetAccel * dt * (1.0 + massRatio / gain)
        } else if (speedGap < 0.0 && !climbing) {
            maxOf(speedGap, -brake * dt)
        } else {
            0.0
        }
        target = (baseSigned + accelDelta + gravSlip) * demandSign

        // 引擎真实推进冲量封顶（Σ effectiveSharedMass == M_total）：
        // - 平地/越顶着陆低头时严格封在标定加速度以内（彻底杜绝低头 ω×r 或着陆受压引发的离坡暴走）；
        // - 斜坡段开放至抗重力 + 温和恢复推力并受防翘头因子约束，绝不超轮胎附着或扭矩上限。
        val engineAccelBudget = if (climbing) {
            desiredNetAccel * 1.15 + gravity * effectiveSlopeSin * gravFactor * 1.15 + 0.25 * wheelieFactor
        } else {
            desiredNetAccel * 1.06 + 0.15
        }
        driveLimitNs = minOf(boundNs, maxOf(rollingBoundNs, effectiveSharedMass * engineAccelBudget * dt))
    }

    return if (demand >= 0.0) {
        WheeledDriveRowCommand(target, -mildEngineBrake, driveLimitNs)
    } else {
        WheeledDriveRowCommand(target, -driveLimitNs, mildEngineBrake)
    }
}

/** 轮式斜坡段与坡脚助推后轮允许的低挡牵引加速恢复倍率（平地/平顶前轮严格 1.0）。 */
private const val CLIMB_ACCEL_BOOST = 1.40
/** 抬头角速度在轮底产生的正向接触速度补偿上限（m/s）。 */
private const val MAX_PITCH_LEAD_COMPENSATION_MPS = 4.0

/**
 * Static load on each wheel for a rigid hull of weight [weightN] with its centre of
 * mass at ([comX], [comZ]), resting level on equal-sag springs.
 *
 * The loads form a plane `F = a + b x + c z` that satisfies vertical force and both
 * moments. When the centre of mass lies so far toward one end that a wheel would need
 * less than [MIN_LOAD_SHARE] of the mean, that wheel is held at the minimum and the
 * total is preserved; the hull then rests slightly tilted.
 */
internal fun staticWheelLoads(
    wheels: List<WheelPlanPoint>,
    weightN: Double,
    comX: Double,
    comZ: Double,
): DoubleArray {
    require(wheels.isNotEmpty()) { "Static loads need at least one wheel" }
    require(weightN > 0.0 && weightN.isFinite()) { "Weight must be positive, was $weightN" }
    val mean = weightN / wheels.size

    // Centre the coordinates on the wheel centroid so the 3x3 system separates.
    val centreX = wheels.sumOf { it.x } / wheels.size
    val centreZ = wheels.sumOf { it.z } / wheels.size
    var xx = 0.0
    var zz = 0.0
    var xz = 0.0
    for (wheel in wheels) {
        val x = wheel.x - centreX
        val z = wheel.z - centreZ
        xx += x * x
        zz += z * z
        xz += x * z
    }
    val momentX = weightN * (comX - centreX)
    val momentZ = weightN * (comZ - centreZ)
    val determinant = xx * zz - xz * xz
    val slopeX: Double
    val slopeZ: Double
    if (determinant > 1.0e-9) {
        slopeX = (momentX * zz - momentZ * xz) / determinant
        slopeZ = (momentZ * xx - momentX * xz) / determinant
    } else {
        // All wheels on one line: only the moment along that line can be balanced.
        slopeX = if (xx > 1.0e-9) momentX / xx else 0.0
        slopeZ = if (zz > 1.0e-9) momentZ / zz else 0.0
    }

    val loads = DoubleArray(wheels.size) {
        mean + slopeX * (wheels[it].x - centreX) + slopeZ * (wheels[it].z - centreZ)
    }
    val floor = mean * MIN_LOAD_SHARE
    if (loads.all { it >= floor }) return loads
    val clamped = DoubleArray(loads.size) { maxOf(loads[it], floor) }
    val scale = weightN / clamped.sum()
    return DoubleArray(clamped.size) { clamped[it] * scale }
}

private const val MIN_LOAD_SHARE = 0.2
