package com.atsuishio.superbwarfare.physics.ground

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 通用地面物理变速箱单步输入（无 Minecraft / Bullet 依赖，纯 SI 单位）。
 */
data class GroundTransmissionInput(
    /** 驾驶员油门请求 `-1.0..+1.0`（正为前进，负为倒车）。 */
    val throttle: Double,
    /** 驾驶员转向请求 `-1.0..+1.0`（正为右转）。 */
    val steer: Double,
    /** 手刹 / 主制动踏板。 */
    val brake: Boolean,
    /** 发动机是否处于供电运行状态。 */
    val powered: Boolean,
    /** 车辆当前沿车身纵轴的有符号实测速度（m/s，前进为正）。 */
    val forwardSpeedMps: Double,
    /** 车辆所处地面沿纵轴的前向坡度 `sin(theta)`（车头朝上爬坡为正，下坡为负）。 */
    val forwardSlopeSin: Double,
    /** 当前驱动轮/履带有效着地比例 `0..1`。 */
    val groundedFraction: Double = 1.0,
    /** 物理步长（秒）。 */
    val dt: Double,
)

/**
 * 通用地面物理变速箱单步解算输出。
 *
 * 轮式与履带运行时均直接消费该结果来约束牵引扭矩上限、目标速度步进加速度、
 * 前进/倒车极速上限以及随速度自适应的转向灵敏度。
 */
data class GroundTransmissionOutput(
    /** 当前挡位：正数为前进挡（1..N），负数为倒挡（-1..-M），0 为空挡。 */
    val gear: Int,
    /** 当前发动机转速（RPM）。 */
    val engineRpm: Double,
    /** 当前是否正处于换挡离合过渡期。 */
    val shifting: Boolean,
    /** 驾驶员输入方向与当前车速相反、变速箱正在先制动减速准备换向。 */
    val reversingBrake: Boolean,
    /** 当前挡位下允许整车轮边输出的最大牵引力上限（N）。 */
    val maxDriveForceN: Double,
    /** 折算到驱动轮/主动轮轴上的总驱动扭矩上限（N·m）。 */
    val maxWheelTorqueNm: Double,
    /** 扣除气动与滚动阻力后的当前平地/坡道物理可用推进加速度（m/s²）。 */
    val availableAccelMps2: Double,
    /** 当前制动减速度（m/s²）。 */
    val brakeDecelMps2: Double,
    /** 当前输入方向对应的物理极速上限（m/s，始终非负）。 */
    val directionalMaxSpeedMps: Double,
    /** 变速箱建议的实际油门量（反向切挡制动时为 0）。 */
    val effectiveThrottle: Double,
    /** 滑行时由当前挡位提供的温和发动机制动力（N）。 */
    val engineBrakeForceN: Double,
    /** 随车速与挡位变化的转向敏捷倍率（低速高机动、高速稳健）。 */
    val steerAgilityScale: Double,
    /** 当前总传动比 `gearRatio * finalDriveRatio`（空挡为 0）。 */
    val totalGearRatio: Double,
    /** Normalised crankshaft demand, independent of chassis speed and converter multiplication. */
    val engineLoad: Double,
    val rpmAboveIdle: Double,
)

/**
 * 地面载具通用物理变速箱与发动机动力总成状态机。
 *
 * 同时驱动轮式载具（含硬性悬挂的轮椅）与履带载具，核心物理模型：
 * 1. **发动机外特性扭矩曲线**：怠速→峰值扭矩平台→额定功率段→红线断油；电驱直驱具备零速满扭特性；
 * 2. **多挡位前进/倒车变速箱与液力变矩器**：低挡高总速比放大轮边牵引力与爬坡能力，高挡低速比实现巡航极速，
 *    倒车走独立倒挡速比，体现不同车型的真实倒车速度差异；
 * 3. **坡道载荷感知自动换挡**：上坡提前降挡、延迟升挡并带滞回与防跳挡冷却，防止爬坡掉速憋熄火或拉锯跳挡；
 * 4. **换向制动保护**：高速前进直接按倒车先经行车制动减速至低速再挂入倒挡，符合真实车辆与物理稳定性；
 * 5. **真实行车阻力平衡**：纳入空气阻力 `0.5 * rho * CdA * v²` 与滚动阻力 `Crr * m * g * cos(theta)`，
 *    使起步迅猛、中段线性、高速渐进逼近极速，爬坡自然回落至低挡稳定爬升速度。
 */
class GroundTransmission(val spec: ResolvedGroundTransmissionSpec) {
    /** 当前挡位：`> 0` 为前进挡，`< 0` 为倒挡，`0` 为空挡。 */
    var currentGear: Int = 0
        private set

    /** 当前发动机转速（RPM）。 */
    var engineRpm: Double = spec.idleRpm
        private set

    private var shiftTimerS: Double = 0.0
    private var shiftCooldownS: Double = 0.0
    private var pendingGear: Int = 0
    private var smoothedThrottle: Double = 0.0
    private var unloadedSeconds = 0.0

    fun reset() {
        currentGear = 0
        engineRpm = spec.idleRpm
        shiftTimerS = 0.0
        shiftCooldownS = 0.0
        pendingGear = 0
        smoothedThrottle = 0.0
        unloadedSeconds = 0.0
    }

    /**
     * 发动机在给定转速 [rpm] 下的满油门输出扭矩（N·m）。
     */
    fun engineTorqueNm(rpm: Double): Double {
        if (!rpm.isFinite()) return 0.0
        val clampedRpm = rpm.coerceAtLeast(0.0)
        if (clampedRpm >= spec.redlineRpm * 1.04) return 0.0

        if (spec.driveKind == GroundDriveKind.ELECTRIC_DIRECT) {
            // 永磁/直流电机外特性：低速恒最大扭矩，越过基速后进入恒功率区平滑下降至红线
            val baseRpm = spec.peakTorqueRpm.coerceAtLeast(100.0)
            return if (clampedRpm <= baseRpm) {
                spec.peakTorqueNm
            } else {
                val powerLimited = (9549.29658551372 * spec.enginePowerKw / clampedRpm).coerceAtMost(spec.peakTorqueNm)
                val softCut = ((spec.redlineRpm * 1.04 - clampedRpm) / (spec.redlineRpm * 0.06)).coerceIn(0.0, 1.0)
                powerLimited * softCut
            }
        }

        // 内燃机（柴油/汽油/燃气轮机）外特性：
        // 1. 怠速以下维持 62% 峰值扭矩避免低速熄火；
        // 2. 怠速至峰值扭矩点平滑上升（62% -> 100%）；
        // 3. 峰值扭矩点至红线按功率包络与扭矩回落曲线平滑过渡（100% -> ~76%），超红线柔和断油。
        val idle = spec.idleRpm
        val peak = spec.peakTorqueRpm
        val redline = spec.redlineRpm
        val raw = when {
            clampedRpm <= idle -> spec.peakTorqueNm * 0.68
            clampedRpm <= peak -> {
                val u = ((clampedRpm - idle) / max(peak - idle, 1.0)).coerceIn(0.0, 1.0)
                val eased = 1.0 - (1.0 - u) * (1.0 - u)
                spec.peakTorqueNm * (0.68 + 0.32 * eased)
            }
            clampedRpm <= redline -> {
                val u = ((clampedRpm - peak) / max(redline - peak, 1.0)).coerceIn(0.0, 1.0)
                val torqueDrop = spec.peakTorqueNm * (1.0 - 0.24 * u * u)
                val powerCap = 9549.29658551372 * spec.enginePowerKw / clampedRpm
                min(torqueDrop, powerCap * 1.06)
            }
            else -> {
                val tail = ((redline * 1.04 - clampedRpm) / (redline * 0.04)).coerceIn(0.0, 1.0)
                spec.peakTorqueNm * 0.72 * tail
            }
        }
        return raw.coerceAtLeast(0.0)
    }

    /** 根据轮速与给定挡位计算对应的耦合发动机转速（RPM）。 */
    fun coupledRpmFor(speedMps: Double, gear: Int): Double {
        val totalRatio = spec.gearRatio(gear) * spec.finalDriveRatio
        if (totalRatio <= 1.0e-6) return spec.idleRpm
        val wheelRpm = (abs(speedMps) / spec.driveWheelRadiusM) * (60.0 / (2.0 * PI))
        return wheelRpm * totalRatio
    }

    /** 推进一个物理子步的变速箱状态与牵引解算。 */
    fun step(input: GroundTransmissionInput): GroundTransmissionOutput {
        val dt = input.dt.takeIf { it.isFinite() && it > 0.0 } ?: (1.0 / 60.0)
        val rawThrottle = if (input.powered && !input.brake && input.throttle.isFinite()) {
            input.throttle.coerceIn(-1.0, 1.0)
        } else {
            0.0
        }
        val speed = if (input.forwardSpeedMps.isFinite()) input.forwardSpeedMps else 0.0
        val absSpeed = abs(speed)
        val slopeSin = if (input.forwardSlopeSin.isFinite()) input.forwardSlopeSin.coerceIn(-0.85, 0.85) else 0.0

        // 平滑油门响应（模拟真实电子/拉线油门与涡轮建压，避免瞬间跳阶，保持爽快跟手）
        val throttleTau = if (spec.driveKind == GroundDriveKind.ELECTRIC_DIRECT) 0.025 else 0.045
        val throttleAlpha = (dt / throttleTau).coerceIn(0.0, 1.0)
        smoothedThrottle += (rawThrottle - smoothedThrottle) * throttleAlpha
        if (abs(rawThrottle) < 1.0e-4 && abs(smoothedThrottle) < 0.01) smoothedThrottle = 0.0

        shiftCooldownS = (shiftCooldownS - dt).coerceAtLeast(0.0)

        // 1. 判定换向制动与目标挡位方向
        val wantsForward = rawThrottle > THROTTLE_DEADZONE
        val wantsReverse = rawThrottle < -THROTTLE_DEADZONE
        val reversingBrake = (wantsForward && speed < -REVERSE_ENGAGE_SPEED_MPS) ||
            (wantsReverse && speed > REVERSE_ENGAGE_SPEED_MPS)

        val activeGradeSin = when {
            reversingBrake -> 0.0
            wantsForward -> slopeSin
            wantsReverse -> -slopeSin
            else -> 0.0
        }
        val uphillSin = activeGradeSin.coerceIn(0.0, 0.75)

        if (!input.powered || input.brake) {
            shiftTimerS = 0.0
            pendingGear = 0
            if (absSpeed < 0.25) currentGear = 0
        } else if (reversingBrake) {
            // 反向切挡保护：先通过行车制动减速至低速，暂不强挂反方向挡位
            shiftTimerS = 0.0
            pendingGear = 0
        } else {
            updateGearSelection(wantsForward, wantsReverse, speed, absSpeed, activeGradeSin, abs(input.steer), dt)
        }

        // 2. 更新发动机转速（结合液力变矩器/离合器打滑模型）
        val activeGear = currentGear
        val totalRatio = spec.gearRatio(activeGear) * spec.finalDriveRatio
        val coupledRpm = if (activeGear != 0) coupledRpmFor(speed, activeGear) else spec.idleRpm
        val stallFloorRpm = if (abs(rawThrottle) > THROTTLE_DEADZONE && !reversingBrake) {
            spec.idleRpm + (spec.peakTorqueRpm - spec.idleRpm) * 0.45 * abs(rawThrottle)
        } else {
            spec.idleRpm
        }
        // Debounce lost contacts over bumps. With the driven axle suspended, engine
        // speed is no longer limited to converter stall RPM by a stationary chassis.
        unloadedSeconds = if (input.groundedFraction <= 0.0 && abs(rawThrottle) > THROTTLE_DEADZONE && !reversingBrake) {
            (unloadedSeconds + dt).coerceAtMost(0.45)
        } else 0.0
        val freeRev = ((unloadedSeconds - 0.08) / 0.37).coerceIn(0.0, 1.0)
        val rpmFloor = stallFloorRpm + (spec.redlineRpm - stallFloorRpm) * freeRev * abs(rawThrottle)
        val targetRpm = when {
            !input.powered -> 0.0
            activeGear == 0 -> spec.idleRpm + (spec.peakTorqueRpm - spec.idleRpm) * 0.35 * abs(rawThrottle)
            shiftTimerS > 0.0 -> {
                val nextCoupled = if (pendingGear != 0) coupledRpmFor(speed, pendingGear) else spec.idleRpm
                max(spec.idleRpm, nextCoupled.coerceIn(spec.idleRpm, spec.redlineRpm))
            }
            else -> max(coupledRpm, rpmFloor).coerceIn(spec.idleRpm, spec.redlineRpm * 1.03)
        }
        val rpmAlpha = (dt / 0.10).coerceIn(0.0, 1.0)
        engineRpm += (targetRpm - engineRpm) * rpmAlpha

        // 3. 计算液力变矩器低速增扭倍率：当实测轮速远低于变矩器失速区间时提供平滑增扭，车速起来后自动锁止为 1.0
        val converterRatio = if (activeGear != 0 && !reversingBrake && abs(rawThrottle) > THROTTLE_DEADZONE) {
            val speedRatio = (coupledRpm / max(stallFloorRpm, 1.0)).coerceIn(0.0, 1.0)
            1.0 + (spec.torqueConverterRatio - 1.0) * (1.0 - speedRatio) * (1.0 - speedRatio)
        } else {
            1.0
        }

        // 4. 换挡过渡期扭矩保持系数（上坡启用带载动力换挡 Power-Shift 保持率，消除爬坡换挡断动力掉速）
        val shifting = shiftTimerS > 0.0
        val shiftTorqueRetention = when {
            !shifting -> 1.0
            spec.driveKind == GroundDriveKind.ELECTRIC_DIRECT -> 1.0
            uphillSin > 0.04 -> 0.94
            spec.driveKind == GroundDriveKind.TRACKED -> 0.78
            else -> 0.70
        }

        // 5. 计算当前挡位物理轮边总驱动力与扭矩
        val engineTorque = if (input.powered) engineTorqueNm(engineRpm) else 0.0
        val rawWheelTorqueNm = if (activeGear != 0) {
            engineTorque * totalRatio * spec.efficiency * converterRatio * shiftTorqueRetention
        } else {
            0.0
        }
        val baseMaxDriveForceN = if (rawWheelTorqueNm > 0.0) rawWheelTorqueNm / spec.driveWheelRadiusM else 0.0

        // 6. 扣除空气阻力与滚动阻力，并结合体素坡度负载增扭补偿计算可用推进力与净加速度：
        // Minecraft 中 1:3 / 1:2 缓坡的几何坡度已达 31.6%..44.7%，高挡平地巡航牵引力 (~0.17mg) 若无负载增扭会被坡道重力迅速拖垮；
        // 平地与下坡（uphillSin <= 0.02）该补偿严格为零，越顶或到达极速上限时平滑归零，绝不引发平地超速或飞坡。
        val cosSlope = sqrt((1.0 - slopeSin * slopeSin).coerceAtLeast(0.1))
        val aeroDragN = 0.5 * AIR_DENSITY * spec.dragAreaM2 * absSpeed * absSpeed
        val rollingDragN = spec.rollingResistance * spec.vehicleMassKg * spec.gravity * cosSlope

        val dirSign = when {
            activeGear > 0 -> 1.0
            activeGear < 0 -> -1.0
            wantsForward -> 1.0
            wantsReverse -> -1.0
            else -> 0.0
        }
        val directionalMaxSpeed = when {
            dirSign < 0.0 -> spec.maxReverseSpeedMps
            else -> spec.maxForwardSpeedMps
        }
        // 临近最高挡极速时通过软限速衰减净加速输出；上坡时推迟净推力衰减起点至 0.985× 极速且坡道抗重力支撑保留至 1.00× 极速，
        // 确保满速入缓坡折角后迅速平滑恢复巡航车速，而平地极速与越顶防飞特性保持不变
        val softCapStart = if (uphillSin > 0.04) 0.985 else 0.95
        val softCapSpan = (1.02 - softCapStart).coerceAtLeast(0.02)
        val speedCapRatio = if (directionalMaxSpeed > 0.5 && absSpeed > directionalMaxSpeed * softCapStart) {
            ((directionalMaxSpeed * 1.02 - absSpeed) / (directionalMaxSpeed * softCapSpan)).coerceIn(0.0, 1.0)
        } else {
            1.0
        }
        val gradeCapRatio = if (directionalMaxSpeed > 0.5 && absSpeed > directionalMaxSpeed) {
            ((directionalMaxSpeed * 1.04 - absSpeed) / (directionalMaxSpeed * 0.04)).coerceIn(0.0, 1.0)
        } else {
            1.0
        }

        val activeThrottleMag = if (reversingBrake) 0.0 else abs(smoothedThrottle)
        val throttleScale = activeThrottleMag.coerceAtLeast(if (abs(rawThrottle) > THROTTLE_DEADZONE) 0.35 else 0.0)
        val throttleDemand = if (reversingBrake) 0.0 else max(activeThrottleMag, abs(rawThrottle) * 0.85).coerceIn(0.0, 1.0)
        val steepFade = ((uphillSin - 0.48) / 0.24).coerceIn(0.0, 1.0)
        val gradeCompShare = 1.00 - 0.28 * steepFade
        val gradeSupportForceN = if (activeGear != 0 && !reversingBrake && abs(rawThrottle) > THROTTLE_DEADZONE && uphillSin > 0.02) {
            spec.vehicleMassKg * spec.gravity * uphillSin * gradeCompShare * throttleDemand * gradeCapRatio
        } else {
            0.0
        }
        // 入缓坡折角动量恢复余量：当车速因坡脚法线折角略低于极速时提供充沛恢复加速度，贴近极速自动随 speedCapRatio 归零
        val slopeRecoveryReserveN = if (gradeSupportForceN > 0.0) {
            spec.vehicleMassKg * spec.gravity * 0.20 * (uphillSin / 0.26).coerceIn(0.0, 1.0) * throttleDemand
        } else {
            0.0
        }

        val effectiveDriveForceN = (baseMaxDriveForceN + slopeRecoveryReserveN) * throttleScale * speedCapRatio
        val netPropulsiveForceN = (effectiveDriveForceN - aeroDragN - rollingDragN).coerceAtLeast(0.0)
        // 真实物理最大加速度上限（附着极限封顶 0.95g；短轴距电驱直驱封顶 0.62g 低于坡脚翘头倾覆极限，兼顾轻快提速与防翻可控性）
        val maxPhysicalAccel = spec.gravity * if (spec.driveKind == GroundDriveKind.ELECTRIC_DIRECT) 0.62 else 0.95
        val availableAccel = if (reversingBrake) {
            spec.maxBrakeDecelMps2
        } else {
            (netPropulsiveForceN / spec.vehicleMassKg).coerceIn(0.0, maxPhysicalAccel)
        }
        val totalMaxDriveForceN = (baseMaxDriveForceN + slopeRecoveryReserveN * throttleScale) * speedCapRatio + gradeSupportForceN
        val totalMaxWheelTorqueNm = totalMaxDriveForceN * spec.driveWheelRadiusM

        // 7. 滑行发动机制动阻力（温和可控，保持自然滑行手感）
        val engineBrakeN = if (activeGear != 0 && abs(rawThrottle) <= THROTTLE_DEADZONE && !input.brake) {
            val rpmFactor = ((engineRpm - spec.idleRpm) / max(spec.redlineRpm - spec.idleRpm, 1.0)).coerceIn(0.0, 1.0)
            (spec.peakTorqueNm * 0.10 * (0.3 + 0.7 * rpmFactor) * totalRatio / spec.driveWheelRadiusM)
                .coerceAtMost(spec.vehicleMassKg * spec.gravity * 0.14)
        } else {
            0.0
        }

        // 8. 转向敏捷度系数：低速（1–2 挡 / 原地起步）放大敏捷性，高速巡航收敛至稳健曲线
        val speedNorm = (absSpeed / max(spec.maxForwardSpeedMps, 4.0)).coerceIn(0.0, 1.0)
        val steerAgility = (spec.lowSpeedAgilityBoost * (1.0 - 0.35 * speedNorm) + 0.35 * speedNorm)
            .coerceIn(0.65, 1.65)

        val effectiveThrottle = when {
            !input.powered || input.brake || reversingBrake -> 0.0
            else -> smoothedThrottle
        }

        // A neutral turn drives the two belts against one another, even at zero hull speed.
        // Match the pivot torque floor in AnimatedBeltRuntime; steering wheels alone do no work.
        val pivot = if (spec.driveKind == GroundDriveKind.TRACKED && input.powered && !input.brake &&
            !reversingBrake && abs(rawThrottle) < 0.15 && abs(input.steer) > 0.10
        ) abs(input.steer) * 0.65 else 0.0
        val demand = abs(effectiveThrottle) * shiftTorqueRetention * speedCapRatio * engineTorque / spec.peakTorqueNm
        return GroundTransmissionOutput(
            engineLoad = max(demand, pivot).coerceIn(0.0, 1.0),
            rpmAboveIdle = ((engineRpm - spec.idleRpm) / (spec.redlineRpm - spec.idleRpm)).coerceIn(0.0, 1.0),
            gear = activeGear,
            engineRpm = engineRpm,
            shifting = shifting,
            reversingBrake = reversingBrake,
            maxDriveForceN = totalMaxDriveForceN,
            maxWheelTorqueNm = totalMaxWheelTorqueNm,
            availableAccelMps2 = availableAccel,
            brakeDecelMps2 = spec.maxBrakeDecelMps2,
            directionalMaxSpeedMps = directionalMaxSpeed,
            effectiveThrottle = effectiveThrottle,
            engineBrakeForceN = engineBrakeN,
            steerAgilityScale = steerAgility,
            totalGearRatio = totalRatio,
        )
    }

    private fun effectiveGradeResistanceN(uphillSin: Double): Double {
        if (uphillSin <= 0.0) return 0.0
        val steepFade = ((uphillSin - 0.50) / 0.24).coerceIn(0.0, 1.0)
        val uncompensatedShare = (1.0 - (0.94 - 0.30 * steepFade)).coerceIn(0.06, 0.45)
        return spec.vehicleMassKg * spec.gravity * uphillSin * uncompensatedShare
    }

    private fun updateGearSelection(
        wantsForward: Boolean,
        wantsReverse: Boolean,
        speed: Double,
        absSpeed: Double,
        activeGradeSin: Double,
        steerMag: Double,
        dt: Double,
    ) {
        if (shiftTimerS > 0.0) {
            shiftTimerS = (shiftTimerS - dt).coerceAtLeast(0.0)
            if (shiftTimerS <= 0.0 && pendingGear != 0) {
                currentGear = pendingGear
                pendingGear = 0
                shiftCooldownS = spec.shiftCooldownSeconds
            }
            return
        }

        val maxFwdGear = spec.forwardGears.size
        val maxRevGear = spec.reverseGears.size

        // 方向挂挡 / 初始起步入挡
        if (wantsForward && currentGear <= 0) {
            currentGear = bestGearForSpeed(absSpeed, forward = true, activeGradeSin = activeGradeSin)
            shiftCooldownS = spec.shiftCooldownSeconds * 0.5
            return
        }
        if (wantsReverse && currentGear >= 0) {
            currentGear = -bestGearForSpeed(absSpeed, forward = false, activeGradeSin = activeGradeSin)
            shiftCooldownS = spec.shiftCooldownSeconds * 0.5
            return
        }
        if (!wantsForward && !wantsReverse) {
            // 滑行状态：原地停稳后回空挡；滑行中按车速柔和降挡，保持随时再给油时的动力响应
            if (absSpeed < 0.35 && abs(steerMag) < 0.10) {
                currentGear = 0
                return
            }
            // 履带车原地零油门纯转向时保持 1 挡提供中心双流转向扭矩
            if (spec.driveKind == GroundDriveKind.TRACKED && abs(steerMag) >= 0.10 && currentGear == 0) {
                currentGear = 1
                return
            }
            if (currentGear != 0 && shiftCooldownS <= 0.0) {
                val coupled = coupledRpmFor(speed, currentGear)
                if (coupled < spec.redlineRpm * 0.32 && abs(currentGear) > 1) {
                    currentGear = if (currentGear > 0) currentGear - 1 else currentGear + 1
                    shiftCooldownS = spec.shiftCooldownSeconds
                }
            }
            return
        }

        if (shiftCooldownS > 0.0) return

        val inForward = currentGear > 0
        val gearIndex = abs(currentGear)
        val maxGear = if (inForward) maxFwdGear else maxRevGear
        val coupledRpm = coupledRpmFor(speed, currentGear)

        // 坡道载荷感知修正：上坡越大，越晚升挡、越早降挡，防止爬坡高挡动力不足掉速！
        val uphillFactor = activeGradeSin.coerceIn(0.0, 0.55)
        val shiftUpRpm = spec.redlineRpm * (spec.shiftUpRpmRatio + 0.10 * (uphillFactor / 0.45).coerceIn(0.0, 1.0))
            .coerceAtMost(0.96)
        val shiftDownRpm = spec.redlineRpm * (spec.shiftDownRpmRatio + 0.18 * (uphillFactor / 0.45).coerceIn(0.0, 1.0))
            .coerceAtMost(0.74)

        // 1. 优先判断降挡：转速跌落或爬坡净阻力超出当前挡位能力时果断降挡（支持跨 2 挡直降 Kickdown，消除逐级连降延迟）
        if (gearIndex > 1) {
            val currentTorque = engineTorqueNm(max(coupledRpm, spec.idleRpm))
            val currentForce = currentTorque * spec.gearRatio(currentGear) * spec.finalDriveRatio * spec.efficiency / spec.driveWheelRadiusM
            val gradeResist = effectiveGradeResistanceN(max(0.0, activeGradeSin))
            val rollResist = spec.rollingResistance * spec.vehicleMassKg * spec.gravity
            val overloadedOnGrade = activeGradeSin > 0.08 && currentForce < (gradeResist + rollResist) * 1.18
            if (coupledRpm < shiftDownRpm || overloadedOnGrade) {
                var targetIndex = gearIndex - 1
                if (targetIndex > 1 && activeGradeSin > 0.08) {
                    val twoDown = if (inForward) gearIndex - 2 else -(gearIndex - 2)
                    if (coupledRpmFor(speed, twoDown) <= spec.redlineRpm * 0.88) {
                        targetIndex = gearIndex - 2
                    }
                }
                val targetGear = if (inForward) targetIndex else -targetIndex
                // 确认降挡后不会严重超红线（允许轻微补油到 1.05× 红线）
                if (coupledRpmFor(speed, targetGear) <= spec.redlineRpm * 1.05) {
                    beginShift(targetGear)
                    return
                }
            }
        }

        // 2. 判断升挡：转速到达升挡线且升挡后扭矩仍足以维持当前坡道加速
        if (gearIndex < maxGear && coupledRpm >= shiftUpRpm) {
            val nextGear = if (inForward) gearIndex + 1 else -(gearIndex + 1)
            val nextRpm = coupledRpmFor(speed, nextGear)
            val nextTorque = engineTorqueNm(max(nextRpm, spec.idleRpm))
            val nextForce = nextTorque * spec.gearRatio(nextGear) * spec.finalDriveRatio * spec.efficiency / spec.driveWheelRadiusM
            val gradeResist = effectiveGradeResistanceN(max(0.0, activeGradeSin))
            val rollResist = spec.rollingResistance * spec.vehicleMassKg * spec.gravity
            val aeroResist = 0.5 * AIR_DENSITY * spec.dragAreaM2 * absSpeed * absSpeed
            val nextCanPull = activeGradeSin <= 0.05 || nextForce > (gradeResist + rollResist + aeroResist) * 1.20
            if (nextRpm >= spec.idleRpm * 1.05 && nextCanPull) {
                beginShift(nextGear)
            }
        }
    }

    private fun bestGearForSpeed(absSpeed: Double, forward: Boolean, activeGradeSin: Double): Int {
        val gears = if (forward) spec.forwardGears else spec.reverseGears
        if (gears.size <= 1 || absSpeed < 1.2) return 1
        val desiredRatio = if (activeGradeSin > 0.10) 0.72 else 0.62
        var chosen = 1
        for (idx in 1..gears.size) {
            val signed = if (forward) idx else -idx
            val rpm = coupledRpmFor(absSpeed, signed)
            if (rpm <= spec.redlineRpm * desiredRatio) {
                chosen = idx
                break
            }
            chosen = idx
        }
        return chosen
    }

    private fun beginShift(targetGear: Int) {
        if (targetGear == currentGear) return
        if (spec.shiftDurationSeconds <= 1.0e-4 || spec.driveKind == GroundDriveKind.ELECTRIC_DIRECT) {
            currentGear = targetGear
            pendingGear = 0
            shiftTimerS = 0.0
            shiftCooldownS = spec.shiftCooldownSeconds
        } else {
            pendingGear = targetGear
            shiftTimerS = spec.shiftDurationSeconds
        }
    }

    companion object {
        private const val AIR_DENSITY = 1.225
        private const val THROTTLE_DEADZONE = 0.02
        /** 高于该反向车速时按反方向油门先走制动减速，待低于阈值再挂入反向挡位。 */
        private const val REVERSE_ENGAGE_SPEED_MPS = 1.5
    }
}
