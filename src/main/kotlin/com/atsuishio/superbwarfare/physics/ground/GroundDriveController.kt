package com.atsuishio.superbwarfare.physics.ground

import kotlin.math.*

/** 驾驶员按住制动键后，从 0 线性升到 1（完全抱死）所需的秒数。 */
internal const val BRAKE_RAMP_SECONDS = 0.1

/** 水模块发布的上一物理步采样。水速相对水流，阻力只用于前馈，不重复施加。 */
data class GroundWaterState(
    val immersion: Double = 0.0,
    val floatSupport: Double = 0.0,
    val depthM: Double = 0.0,
    val forwardSpeedMps: Double = 0.0,
    val dragN: Double = 0.0,
    val propulsionScale: Double = 1.0,
)

data class GroundDriveInput(
    val throttle: Double,
    val steer: Double,
    /** 驾驶员制动键按住。由控制器按时间积分为 [GroundDriveOutput.brakeStrength]。 */
    val brake: Boolean,
    val powered: Boolean,
    val forwardSpeedMps: Double,
    val forwardSlopeSin: Double,
    val groundedFraction: Double = 1.0,
    val dt: Double,
    val water: GroundWaterState = GroundWaterState(),
    val groundSupport: Double = groundedFraction,
    val gripLimitN: Double = Double.POSITIVE_INFINITY,
    val stepContact: Double = 0.0,
    /** 无人驾驶驻车制动：立即生效，不参与渐进刹车。 */
    val parkingBrake: Boolean = false,
    val invertTrackedSteering: Boolean = true,
)

/** driveForceN 是所有地面电机共享的非负力预算，方向由目标速度决定；waterForceN 带符号。 */
data class GroundDriveOutput(
    val targetSpeedMps: Double,
    val driveForceN: Double,
    val pivotSpeedMps: Double,
    val brakeDecelMps2: Double,
    val effectiveThrottle: Double,
    val steering: Double,
    val reversingBrake: Boolean,
    val engineBrakeForceN: Double,
    val steerAgilityScale: Double,
    val engineLoad: Double,
    val engineRev: Double,
    val flooding: Double,
    val flooded: Boolean,
    val waterForceN: Double,
    val waterSteer: Double,
    val climb: Double = 0.0,
    /** 0..1 渐进式行车制动强度；达到 1 时车轮完全抱死。 */
    val brakeStrength: Double = 0.0,
) {
    val brakeLocked: Boolean get() = brakeStrength >= 1.0 - 1.0e-6
}

/** 轮式、履带和水上推进共用一个轮边功率包络。只输出力和执行器目标，不改刚体速度。 */
class GroundDriveController(private val config: GroundDriveConfig) {
    // 主线程只发布部件状态，物理线程不访问实体同步数据。
    private data class Damage(val leftLoss: Double, val rightLoss: Double, val speedScale: Double)
    @Volatile private var damage = Damage(0.0, 0.0, 1.0)

    internal fun updateRecovery(left: Double, right: Double, engine: Double) {
        val current = damage
        val speedScale = engineSpeedScale(engine)
        if (current.leftLoss != 1.0 - left || current.rightLoss != 1.0 - right || current.speedScale != speedScale)
            damage = Damage(1.0 - left, 1.0 - right, speedScale)
    }

    /** 单侧损伤向故障侧偏航。转向请求仍经过实际履带差速或车轮转角限制。 */
    internal fun damagedSteer(input: Double, throttle: Double): Double {
        val parts = damage
        val bias = 0.15 * (parts.leftLoss - parts.rightLoss)
        if (bias == 0.0) return input
        return (input + bias * abs(throttle)).coerceIn(-1.0, 1.0)
    }

    private val mass = config.massKg
    private val weight = mass * config.gravity
    private val powerW = config.ratedPowerW
    private val stallForce = weight * config.traction * (if (config.tracked) 0.85 else 0.95)
    private val response = (0.06 + 0.24 * mass / (mass + 12000.0))
    private var throttle = 0.0
    private var directionChangeTime = 0.0
    private var steer = 0.0
    private var slope = 0.0
    private var brakeStrength = 0.0
    private var rev = 0.0
    private var flooding = 0.0
    private var flooded = false

    fun reset() {
        throttle = 0.0
        directionChangeTime = 0.0
        steer = 0.0
        slope = 0.0
        brakeStrength = 0.0
        rev = 0.0
        flooding = 0.0
        flooded = false
    }

    private fun updateFlooding(depth: Double, dt: Double) {
        if (config.wadingDepth < 0.0) return
        val excess = depth - config.wadingDepth
        val rate = if (excess > 0.0) min(1.0, 0.3 + excess * 0.4) else -0.5
        flooding = (flooding + dt * rate).coerceIn(0.0, 1.0)
        // 熄火后须充分排水才允许重启，避免临界水深反复消耗启动能量。
        if (flooding >= 1.0) flooded = true else if (flooding <= 0.25) flooded = false
    }

    fun step(input: GroundDriveInput): GroundDriveOutput {
        val dt = input.dt.coerceIn(0.0, 0.1)
        // 只在驾驶员按住制动键时渐进；松开即完全释放。驻车制动不经过此坡道。
        brakeStrength = if (input.brake) min(1.0, brakeStrength + dt / BRAKE_RAMP_SECONDS) else 0.0
        val braking = input.brake || input.parkingBrake
        val water = input.water
        updateFlooding(water.depthM, dt)
        val running = input.powered && !flooded
        val health = if (running) 1.0 - smooth(0.3, 1.0, flooding) else 0.0
        val support = input.groundSupport.coerceIn(0.0, 1.0)
        val wet = if (config.maxWaterSpeed > 0.0) smooth(0.0, 0.2, water.immersion) else 0.0
        val afloat = wet * smooth(0.15, 0.85, water.floatSupport) * (1.0 - support)
        val groundShare = 1.0 - afloat
        val waterShare = afloat * water.propulsionScale.coerceIn(0.0, 1.0)
        val speed = input.forwardSpeedMps
        // 驾驶员制动不再清零油门：刹车力矩与发动机驱动力在车轮端并存，按住空格不应丢失油门功率。
        // 无人驻车仍保持原有语义（油门归零，由模块直接执行驻车）。
        val parts = damage
        val speedScale = parts.speedScale
        // Bound both new requests and stored throttle on the first step after damage.
        throttle = throttle.coerceIn(-speedScale, speedScale)
        val request = if (running && !input.parkingBrake) input.throttle.coerceIn(-1.0, 1.0) * speedScale else 0.0
        // 水上反向靠反推；岸上先制动。已在爬坡时不因短暂后溜切断正向牵引。
        val shiftSpeed = if (config.tracked) 0.45 else 0.15
        val reversing = request != 0.0 && request * throttle <= 0.0 &&
            speed * request.sign < -shiftSpeed && support > 0.05
        directionChangeTime = if (reversing && !config.tracked) min(0.25, directionChangeTime + dt) else 0.0
        if (request == 0.0 || reversing || request * throttle < 0.0) throttle = 0.0
        val turningOnTracks = config.tracked && support > 0.05 && (abs(steer) > 0.1 || abs(input.steer) > 0.1)
        val throttleTime = if (turningOnTracks && abs(speed) < config.pivotSpeedMps) min(response, 0.085) else response
        if (!reversing) throttle += (request - throttle) * (1.0 - exp(-dt / throttleTime))
        // 旧引擎每游戏 tick 衰减一次动力，换算到实际物理步长。
        // Retain 97.5% with one side destroyed, 93% with both. Fade both penalties during repair.
        val wheelRetention = 1.0 - 0.025 * (parts.leftLoss + parts.rightLoss) - 0.02 * parts.leftLoss * parts.rightLoss
        if (wheelRetention < 1.0) throttle *= wheelRetention.pow(20.0 * dt)
        // 制动和熄火时仍允许转动车轮，但不允许水推或履带差速输出动力。
        val steerTarget = input.steer.coerceIn(-1.0, 1.0)
        val steerTime = when {
            support <= 0.05 -> config.steeringResponseSeconds
            !config.tracked -> config.steeringResponseSeconds * (1.0 - .35 * smooth(.5, 4.0, abs(speed)))
            steerTarget == 0.0 -> min(0.035, config.steeringResponseSeconds * 0.25)
            else -> config.steeringResponseSeconds * 0.55
        }
        steer += (steerTarget - steer) * (1.0 - exp(-dt / steerTime))
        if (steerTarget == 0.0 && abs(steer) < 0.001) steer = 0.0
        slope += (input.forwardSlopeSin.coerceIn(-1.0, 1.0) - slope) * (1.0 - exp(-dt / 0.1))

        // Ease into a rolling stop before engaging the opposite gear. Only compensate
        // for downhill gravity when it would otherwise keep the vehicle moving.
        val brakeDecel = if (reversing && !config.tracked) {
            val ramp = 0.20 + 0.80 * smooth(0.0, 0.25, directionChangeTime)
            val comfort = min(config.brakePower * 0.55, 4.2)
            val slowdown = min(comfort, 1.0 + 2.5 * abs(speed))
            val downhill = max(0.0, -config.gravity * slope * speed.sign)
            min(config.brakePower, downhill + slowdown * ramp)
        } else config.brakePower

        val dir = throttle.sign
        val reverseTracks = config.tracked && input.invertTrackedSteering &&
            (speed < -shiftSpeed || (abs(speed) <= shiftSpeed && dir < 0.0))
        val groundSteer = if (reverseTracks) -steer else steer
        val demand = abs(throttle)
        val speedLimit = if (dir < 0 || (dir == 0.0 && speed < 0.0)) config.maxReverseSpeedMps else config.maxForwardSpeedMps
        val target = speedLimit * throttle
        val speedRatio = (abs(speed) / speedLimit).coerceIn(0.0, 1.0)
        // Keep the pivot limit through launch, even with throttle. Blend back to
        // the original road-speed steering curve between 12.6 and 27 km/h.
        val pivotScale = 0.70 + 0.30 * smooth(3.5, 7.5, abs(speed))
        val pivot = if (config.tracked && !braking && !reversing && running)
            config.pivotSpeedMps * speedScale * pivotScale * (1.0 - 0.18 * smooth(2.5, 12.5, abs(speed))) else 0.0
        val turn = if (pivot > 0.0) abs(steer) else 0.0
        // Supply the work against gravity separately from the flat-road acceleration budget.
        // Respond immediately on entry and release quickly when cresting a stair.
        val grade = max(slope * dir, input.forwardSlopeSin * dir).coerceIn(0.0, 0.82)
        val step = input.stepContact.coerceIn(0.0, 1.0)
        val contact = smooth(0.0, 0.25, support) * smooth(0.0, 0.15, input.groundedFraction)
        val climb = max(smooth(0.025, 0.38, grade), step) * contact * smooth(0.0, 0.25, demand)
        val resistance = weight * (grade + 0.05 * climb + 0.32 * step * (1.0 - grade)) * contact
        val reserve = resistance * demand
        val groundCap = min(stallForce * (1.0 + 0.85 * climb),
            powerW / max(0.5, abs(speed) + pivot * turn) + reserve)
        val accel = min(config.acceleration * demand, max(0.0, (target - speed) * dir / 0.65))
        val rolling = weight * (if (config.tracked) 0.02 else 0.012)
        val drag = water.dragN * (water.forwardSpeedMps * dir).sign
        // 仅增加电机可用扭矩；重力、浮力、阻力及其反作用由物理世界结算。
        // A high-centred hull may be pitched downhill but unable to roll under gravity.
        // Keep launch torque until the tracks actually make progress in the requested direction.
        val gravityShare = if (config.tracked) smooth(0.5, 2.0, speed * dir) else 1.0
        val feedForward = (weight * min(0.0, slope * dir) * gravityShare + rolling + drag) * demand + reserve
        val forwardForce = max(0.0, mass * accel + feedForward)
        val forceRequest = forwardForce + turn * stallForce * 0.65
        val groundForce = min(input.gripLimitN.coerceAtLeast(0.0),
            min(forceRequest, groundCap) * groundShare * health)

        // 被动水阻独立存在。仅在驾驶方向上补偿阻力，驶上岸时绝不因超过航速而反推。
        val waterSpeed = water.forwardSpeedMps
        val waterTarget = throttle * config.maxWaterSpeed * (if (dir < 0.0) 0.55 else 1.0)
        val waterDemand = (waterTarget - waterSpeed) * dir
        val waterAccel = min(config.waterAcceleration * demand, max(0.0, waterDemand * 1.5))
        val waterCap = powerW / max(0.5, abs(waterSpeed))
        val assist = max(0.0, drag) * demand * smooth(-0.2, 0.0, waterDemand)
        val propulsion = when {
            braking && support < 0.05 -> -waterSpeed.sign * mass * min(abs(waterSpeed), config.waterAcceleration)
            reversing -> 0.0
            else -> dir * max(0.0, mass * waterAccel + assist)
        }
        // Use actual hull motion, so throttle against a bank or a current alone cannot turn a parked car.
        val yaw = when {
            braking || !running || reversing -> 0.0
            config.tracked -> steer * if (request == 0.0) 0.70 + 0.30 * smooth(0.10, 0.75, abs(speed)) else 1.0
            else -> steer * smooth(0.10, 1.0, abs(speed))
        }
        val waterForce = propulsion.coerceIn(-waterCap, waterCap) * waterShare * health * (1.0 - 0.25 * abs(yaw))
        val waterSteer = yaw * waterShare * health
        val groundLoad = groundForce / groundCap
        val waterLoad = abs(waterForce) / min(waterCap, max(1.0, mass * config.waterAcceleration))
        val load = (groundLoad + waterLoad + 0.25 * abs(waterSteer)).coerceIn(0.0, 1.0)
        val waterRatio = (abs(waterSpeed) / max(config.maxWaterSpeed, 0.01)).coerceAtMost(1.0)
        val motion = speedRatio * groundShare + waterRatio * afloat
        val intensity = 0.55 * motion + 0.45 * load
        rev = if (running) rev + (intensity - rev) * (1.0 - exp(-dt / 0.18)) else 0.0
        // 下坡时牵引请求可能已经降至零。只在越过驾驶员请求的极速后平滑制动，
        // 不按尚在上升的平滑油门限速，否则重新踩油门会反而减速。
        val overspeed = speed * dir - speedLimit * abs(request)
        val retard = when {
            !running || turn > 0.01 || reversing -> 0.0
            demand == 0.0 -> min(config.brakePower, (if (config.tracked) 2.7 else 1.9) +
                max(0.0, -config.gravity * slope * speed.sign))
            groundForce <= 0.0 && overspeed > 0.0 -> min(config.brakePower,
                1.5 * overspeed + max(0.0, -config.gravity * slope * dir) * smooth(0.0, 0.35, overspeed))
            else -> 0.0
        }
        return GroundDriveOutput(
            climb = climb, targetSpeedMps = target, driveForceN = groundForce, pivotSpeedMps = pivot,
            brakeDecelMps2 = brakeDecel, effectiveThrottle = throttle, steering = groundSteer, reversingBrake = reversing,
            engineBrakeForceN = mass * retard * groundShare, steerAgilityScale = 1.0 - 0.4 * speedRatio,
            engineLoad = load, engineRev = rev, flooding = flooding, flooded = flooded,
            waterForceN = waterForce, waterSteer = waterSteer,
            brakeStrength = brakeStrength,
        )
    }

    private fun smooth(lo: Double, hi: Double, value: Double): Double {
        val t = ((value - lo) / (hi - lo)).coerceIn(0.0, 1.0)
        return t * t * (3.0 - 2.0 * t)
    }
}
