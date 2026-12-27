package com.atsuishio.superbwarfare.physics.water

import com.atsuishio.superbwarfare.data.vehicle.DefaultVehicleData
import com.atsuishio.superbwarfare.physics.CollisionPart
import com.atsuishio.superbwarfare.physics.VehiclePhysicsSettings
import com.atsuishio.superbwarfare.physics.WheelStationSpec
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleSpec
import com.jme3.math.Vector3f
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 两栖地面载具（履带与轮式，JSON 中 `EngineInfo.Buoyancy > 0`）的纯值浮水与水动力规范。
 *
 * 与 [ShipPhysicsSpec] 共用同一套 5 点主线程水面采样（[WaterSurfaceSampler]）与分布式阿基米德浮力原理，
 * 不持有任何 Minecraft 实体或世界引用，可在 60 Hz 多体物理线程安全消费。
 */
data class AmphibiousWaterSpec(
    val vehicleId: String,
    /** 5 个局部浮力采样点（相对 Bullet Base COM）：中心 + 左前 + 右前 + 左后 + 右后。 */
    val buoyancyPointsLocal: List<Vec3>,
    /** 静水平衡吃水深度（m）：5 点浸没至此深度时总静浮力精确等于整车重力。 */
    val designDraftM: Double,
    val maxForwardSpeedMps: Double,
    val maxBackwardSpeedMps: Double,
    val maxYawRateRadPerS: Double,
    val tracked: Boolean,
)

/**
 * 主线程每 tick 向两栖地面载具 60 Hz 物理线程传递的水面采样与损伤快照。
 *
 * 仅两栖载具分配；当载具处于干燥陆地（[hasWater] 为 false）时，物理线程以 O(1) 跳过且不影响原生休眠。
 */
internal class AmphibiousWaterInput {
    var hasWater: Boolean = false
    var wrecked: Boolean = false
    var mainEngineDamaged: Boolean = false
    /** 对应 [AmphibiousWaterSpec.buoyancyPointsLocal] 5 点处的水面绝对高度 Y（无水为 NaN）。 */
    val waterSurfaceY: DoubleArray = DoubleArray(BUOYANCY_POINT_COUNT) { Double.NaN }

    fun refreshHasWater(): Boolean {
        var found = false
        for (y in waterSurfaceY) {
            if (y.isFinite()) {
                found = true
                break
            }
        }
        hasWater = found
        return found
    }

    fun setFrom(src: AmphibiousWaterInput) {
        hasWater = src.hasWater
        wrecked = src.wrecked
        mainEngineDamaged = src.mainEngineDamaged
        System.arraycopy(src.waterSurfaceY, 0, waterSurfaceY, 0, BUOYANCY_POINT_COUNT)
    }

    fun clear() {
        hasWater = false
        wrecked = false
        mainEngineDamaged = false
        waterSurfaceY.fill(Double.NaN)
    }

    companion object {
        const val BUOYANCY_POINT_COUNT = ShipControlInput.BUOYANCY_POINT_COUNT
    }
}

/**
 * 数据驱动两栖规格解析器：自动识别 `EngineInfo.Buoyancy > 0` 的履带与轮式载具
 * （如 `bmp_2`、`bradley`、`lav_150`、`lav_25`、`lav_ad`、`wheel_chair`），
 * 依据实车履带/轮轴包络与车身 OBB 推导 5 点龙骨浮筒与写实吃水深度。
 */
object AmphibiousWaterSpecResolver {
    fun resolve(
        vehicleId: String,
        data: DefaultVehicleData,
        settings: VehiclePhysicsSettings,
        hullParts: List<CollisionPart>,
        wheelStations: List<WheelStationSpec>,
        trackedSpec: TrackedVehicleSpec?,
        fallbackHalfWidth: Double,
        fallbackHeight: Double,
    ): AmphibiousWaterSpec? = resolve(
        vehicleId = vehicleId,
        engineInfo = data.engineInfo,
        settings = settings,
        hullParts = hullParts,
        wheelStations = wheelStations,
        trackedSpec = trackedSpec,
        fallbackHalfWidth = fallbackHalfWidth,
        fallbackHeight = fallbackHeight,
    )

    fun resolve(
        vehicleId: String,
        engineInfo: JsonObject,
        settings: VehiclePhysicsSettings,
        hullParts: List<CollisionPart>,
        wheelStations: List<WheelStationSpec>,
        trackedSpec: TrackedVehicleSpec?,
        fallbackHalfWidth: Double,
        fallbackHeight: Double,
    ): AmphibiousWaterSpec? {
        fun num(key: String, default: Double): Double =
            engineInfo[key]?.jsonPrimitive?.doubleOrNull?.takeIf { it.isFinite() } ?: default

        val buoyancy = num("Buoyancy", 0.0)
        if (buoyancy <= 1.0e-4) return null

        val maxFwdRate = num("MaxForwardSpeedRate", 0.85)
        val maxBackRate = num("MaxBackwardSpeedRate", 0.55)
        val tracked = trackedSpec != null

        var minBottomY = Double.POSITIVE_INFINITY
        var maxTopY = Double.NEGATIVE_INFINITY
        var maxAbsX = 0.0
        var minZ = Double.POSITIVE_INFINITY
        var maxZ = Double.NEGATIVE_INFINITY

        if (trackedSpec != null) {
            for (side in trackedSpec.sides.values) {
                maxAbsX = max(maxAbsX, abs(side.belt.centerPlaneX))
                for (w in side.wheels) {
                    val c = side.envelope?.wheelCenters?.get(w.index) ?: w.bindCenter
                    minBottomY = min(minBottomY, c.y - w.radius - side.belt.thicknessM)
                    minZ = min(minZ, c.z - w.radius)
                    maxZ = max(maxZ, c.z + w.radius)
                }
            }
        } else if (wheelStations.isNotEmpty()) {
            for (s in wheelStations) {
                maxAbsX = max(maxAbsX, abs(s.center.x))
                minBottomY = min(minBottomY, s.center.y - s.contactRadius)
                minZ = min(minZ, s.center.z - s.contactRadius)
                maxZ = max(maxZ, s.center.z + s.contactRadius)
            }
        }

        for (part in hullParts) {
            maxTopY = max(maxTopY, part.center.y + part.half.y)
            if (!minBottomY.isFinite()) minBottomY = min(minBottomY, part.center.y - part.half.y)
            if (maxAbsX < 0.25) maxAbsX = max(maxAbsX, abs(part.center.x) + part.half.x)
            if (!minZ.isFinite()) minZ = min(minZ, part.center.z - part.half.z)
            if (!maxZ.isFinite()) maxZ = max(maxZ, part.center.z + part.half.z)
        }

        val fallbackHalfY = fallbackHeight * 0.5
        if (!minBottomY.isFinite()) minBottomY = -fallbackHalfY - settings.centerOfMassOffset.y
        if (!maxTopY.isFinite()) maxTopY = fallbackHalfY - settings.centerOfMassOffset.y
        if (maxAbsX < 0.25) maxAbsX = fallbackHalfWidth.coerceAtLeast(0.4)
        if (!minZ.isFinite() || !maxZ.isFinite() || maxZ - minZ < 0.4) {
            val hz = fallbackHalfWidth.coerceAtLeast(0.5)
            minZ = -hz
            maxZ = hz
        }

        val centerZ = 0.5 * (minZ + maxZ)
        val halfSpanZ = (0.5 * (maxZ - minZ)).coerceAtLeast(0.45)
        val halfSpanX = maxAbsX.coerceAtLeast(0.4)
        val hullHeight = (maxTopY - minBottomY).coerceIn(0.6, 3.2)

        // 浮筒基面设在车底装甲/下轮缘略上方，5 点对称覆盖重心与四隅，提供自然纵/横静稳性恢复力矩
        val keelY = minBottomY + min(0.16, hullHeight * 0.10)
        val bx = halfSpanX * 0.85
        val bzFront = centerZ + halfSpanZ * 0.78
        val bzRear = centerZ - halfSpanZ * 0.78
        val points = listOf(
            Vec3(0.0, keelY, centerZ),
            Vec3(bx, keelY, bzFront),
            Vec3(-bx, keelY, bzFront),
            Vec3(bx, keelY, bzRear),
            Vec3(-bx, keelY, bzRear),
        )

        // 写实两栖吃水线：装甲两栖车浸没轮/履带与下车体（约 46% 车高），车体上部与炮塔稳稳露出水面；
        // 轻型低浮力载具（如 wheel_chair, Buoyancy < 0.03）采用浅吃水稳定漂浮。
        val isLight = buoyancy < 0.03
        val designDraft = if (isLight) {
            (hullHeight * 0.36).coerceIn(0.22, 0.55)
        } else {
            (hullHeight * 0.46).coerceIn(0.48, 1.15)
        }

        val waterFwd = if (isLight) {
            (4.2 * maxFwdRate.coerceIn(0.3, 2.0)).coerceIn(2.5, 6.0)
        } else {
            (8.2 * maxFwdRate.coerceIn(0.3, 2.0)).coerceIn(4.8, 9.5)
        }
        val waterBack = if (isLight) {
            (2.8 * maxBackRate.coerceIn(0.2, 1.5)).coerceIn(1.5, 4.0)
        } else {
            (6.8 * maxBackRate.coerceIn(0.2, 1.5)).coerceIn(3.2, 5.8)
        }
        val waterYawDegPerS = when {
            isLight -> 75.0
            tracked -> 52.0
            else -> 44.0
        }

        return AmphibiousWaterSpec(
            vehicleId = vehicleId,
            buoyancyPointsLocal = points,
            designDraftM = designDraft,
            maxForwardSpeedMps = waterFwd,
            maxBackwardSpeedMps = waterBack,
            maxYawRateRadPerS = Math.toRadians(waterYawDegPerS),
            tracked = tracked,
        )
    }
}

/**
 * 60 Hz 两栖地面载具水动力求解控制器（复用于 [com.atsuishio.superbwarfare.physics.tracked.AnimatedBeltRuntime]
 * 与 [com.atsuishio.superbwarfare.physics.wheeled.WheeledTreeRuntime]）。
 *
 * 物理特性：
 * - 5 点分布式阿基米德浮力 + 过阻尼垂向水阻尼（入水平稳吃水不蹦跳、残骸按 0.25× 浮力缓慢下沉）；
 * - 深水浮游时提供水上前进、倒车、转向（履带支持零速差速原地转向）与纵横抗侧滑/抗翻覆稳性；
 * - 浅滩与河岸坡面触地时自动退让推进权重、保留浮力自然减重且不向高速陆行施加逆向水刹，确保无缝爬上岸。
 */
internal class AmphibiousWaterController(val spec: AmphibiousWaterSpec) {
    var inWater: Boolean = false
        private set
    var floating: Boolean = false
        private set
    var wetRatio: Double = 0.0
        private set

    private var throttleSmoothed = 0.0
    private var steerSmoothed = 0.0

    // 预分配 scratch，物理线程零 GC 分配
    private val tmpLocalPt = org.joml.Vector3f()
    private val tmpR = org.joml.Vector3f()
    private val tmpInvQ = Quaternionf()
    private val tmpLocalVel = org.joml.Vector3f()
    private val tmpLocalAng = org.joml.Vector3f()
    private val tmpFwd = org.joml.Vector3f()
    private val tmpRight = org.joml.Vector3f()
    private val tmpUp = org.joml.Vector3f()
    private val tmpExtra = org.joml.Vector3f()
    private val outForce = Vector3f()
    private val outTorque = Vector3f()

    data class StepOutput(
        val inWater: Boolean,
        val floating: Boolean,
        val wetRatio: Double,
        val forceWorld: Vector3f,
        val torqueWorld: Vector3f,
    )

    fun step(
        input: AmphibiousWaterInput?,
        basePosX: Double,
        basePosY: Double,
        basePosZ: Double,
        rotation: Quaternionf,
        velWorldX: Double,
        velWorldY: Double,
        velWorldZ: Double,
        angVelWorldX: Double,
        angVelWorldY: Double,
        angVelWorldZ: Double,
        totalMassKg: Double,
        gravity: Double,
        inertiaX: Double,
        inertiaY: Double,
        inertiaZ: Double,
        throttleInput: Double,
        steerInput: Double,
        powered: Boolean,
        groundSupported: Boolean,
        overturned: Boolean,
        dt: Double,
        shoreForceN: Double = 0.0,
    ): StepOutput {
        outForce.set(0f, 0f, 0f)
        outTorque.set(0f, 0f, 0f)
        if (input == null || !input.hasWater || totalMassKg <= 0.0 || dt <= 0.0) {
            inWater = false
            floating = false
            wetRatio = 0.0
            val decay = exp(-4.0 * dt.coerceAtLeast(0.0))
            throttleSmoothed *= decay
            steerSmoothed *= decay
            return StepOutput(false, false, 0.0, outForce, outTorque)
        }

        val weightN = totalMassKg * gravity
        val points = spec.buoyancyPointsLocal
        val pointCount = points.size
        val pointWeightN = weightN / pointCount.toDouble()
        val pointMassKg = totalMassKg / pointCount.toDouble()
        val draft = spec.designDraftM
        val buoyancyMult = if (input.wrecked) 0.25 else 1.0

        var submergedCount = 0
        var totalSubFraction = 0.0
        var fx = 0.0
        var fy = 0.0
        var fz = 0.0
        var tx = 0.0
        var ty = 0.0
        var tz = 0.0

        // 1. 5 点分布式阿基米德浮力与过阻尼垂向水阻尼
        for (i in 0 until pointCount) {
            val surfaceY = input.waterSurfaceY[i]
            if (!surfaceY.isFinite()) continue
            val lp = points[i]
            tmpLocalPt.set(lp.x.toFloat(), lp.y.toFloat(), lp.z.toFloat())
            tmpR.set(tmpLocalPt).rotate(rotation)
            val rx = tmpR.x.toDouble()
            val ry = tmpR.y.toDouble()
            val rz = tmpR.z.toDouble()
            val worldY = basePosY + ry
            val depth = surfaceY - worldY
            if (depth <= 0.0) continue

            submergedCount++
            val frac = (depth / draft).coerceIn(0.0, 2.6)
            totalSubFraction += frac.coerceAtMost(1.0)

            // 采样点垂向速度 vy + (ω × r)_y = vy + ω_z * r_x - ω_x * r_z
            val ptVy = velWorldY + (angVelWorldZ * rx - angVelWorldX * rz)
            val pointFy = (pointWeightN * frac * buoyancyMult - pointMassKg * VERTICAL_WATER_DAMPING * ptVy)
                .coerceIn(-weightN * 0.85, weightN * 1.55)
            fy += pointFy
            // 力矩 r × (0, pointFy, 0) = (-r_z * pointFy, 0, r_x * pointFy)
            tx += -rz * pointFy
            tz += rx * pointFy
        }

        val wet = (totalSubFraction / pointCount.toDouble()).coerceIn(0.0, 1.0)
        inWater = submergedCount > 0
        wetRatio = wet
        floating = submergedCount >= 3 && wet >= 0.28 && !input.wrecked && !overturned

        if (!inWater) {
            val decay = exp(-4.0 * dt)
            throttleSmoothed *= decay
            steerSmoothed *= decay
            return StepOutput(false, false, 0.0, outForce, outTorque)
        }

        // 2. 局部速度与车体方位分解
        tmpInvQ.set(rotation).conjugate()
        tmpLocalVel.set(velWorldX.toFloat(), velWorldY.toFloat(), velWorldZ.toFloat()).rotate(tmpInvQ)
        tmpLocalAng.set(angVelWorldX.toFloat(), angVelWorldY.toFloat(), angVelWorldZ.toFloat()).rotate(tmpInvQ)
        tmpFwd.set(0f, 0f, 1f).rotate(rotation).normalize()
        tmpRight.set(-1f, 0f, 0f).rotate(rotation).normalize()
        tmpUp.set(0f, 1f, 0f).rotate(rotation).normalize()

        val canDrive = powered && !input.wrecked && !overturned
        // 贴岸轮的向上摩擦与爬升力矩来自同一接触预算。用本步浮力复核，出水立即撤力。
        val shoreLift = if (floating && canDrive && shoreForceN > 0.0) {
            shoreForceN * (wet / 0.6).coerceAtMost(1.0) * ((1.6 - velWorldY) / 1.2).coerceIn(0.0, 1.0)
        } else 0.0
        fy += shoreLift
        val targetThrottle = if (canDrive) throttleInput.coerceIn(-1.0, 1.0) else 0.0
        val targetSteer = if (canDrive) steerInput.coerceIn(-1.0, 1.0) else 0.0
        throttleSmoothed += (targetThrottle - throttleSmoothed) * (1.0 - exp(-3.5 * dt))
        steerSmoothed += (targetSteer - steerSmoothed) * (1.0 - exp(-5.0 * dt))

        val vxLocal = tmpLocalVel.x.toDouble()
        val vzLocal = tmpLocalVel.z.toDouble()
        val dmgMul = if (input.mainEngineDamaged) 0.72 else 1.0
        val maxWaterSpeed = if (throttleSmoothed >= 0.0) {
            spec.maxForwardSpeedMps * dmgMul
        } else {
            spec.maxBackwardSpeedMps * dmgMul
        }
        val targetFwd = throttleSmoothed * maxWaterSpeed
        val waterGrip = (0.30 + 0.70 * wet)

        // 3. 纵向水上推进与浅滩无缝上岸过渡
        val fwdAccel = if (groundSupported) {
            // 接触水底/河岸坡面时，让位给轮/履带地面抓地驱动，绝不对正在爬岸的车施加反向水刹车；
            // 若车速低于水上航速则叠加适度尾推助爬，同时仅保留温和涉水流体阻力。
            val assist = when {
                canDrive && targetFwd > 0.2 && vzLocal < targetFwd ->
                    ((targetFwd - vzLocal) * 1.15 * waterGrip).coerceIn(0.0, 6.5)
                canDrive && targetFwd < -0.2 && vzLocal > targetFwd ->
                    ((targetFwd - vzLocal) * 1.15 * waterGrip).coerceIn(-5.0, 0.0)
                else -> 0.0
            }
            val wadingDrag = (-vzLocal * 0.45 * wet).coerceIn(-6.0, 6.0)
            assist + wadingDrag
        } else {
            // 深水纯浮游航行：平滑闭环水上推进 + 自由漂浮自然水阻减速
            ((targetFwd - vzLocal) * 2.1 * waterGrip).coerceIn(-14.0, 16.0)
        }

        // 横向水阻力：深水强龙骨抗漂移，浅滩触地时减半避免干扰轮胎/履带陆地转向
        val latGain = if (groundSupported) 1.6 else 3.8
        val latAccel = (-vxLocal * latGain * waterGrip).coerceIn(-18.0, 18.0)

        tmpExtra.set((totalMassKg * latAccel).toFloat(), 0f, (totalMassKg * fwdAccel).toFloat()).rotate(rotation)
        fx += tmpExtra.x.toDouble()
        fy += tmpExtra.y.toDouble()
        fz += tmpExtra.z.toDouble()

        // 4. 水上转向与纵/横水动力稳性阻尼
        val pitchRad = atan2(tmpFwd.y.toDouble(), sqrt((tmpFwd.x * tmpFwd.x + tmpFwd.z * tmpFwd.z).toDouble()))
        val rollRad = atan2(-tmpRight.y.toDouble(), tmpUp.y.toDouble())
        val speedRatio = (abs(vzLocal) / spec.maxForwardSpeedMps.coerceAtLeast(3.0)).coerceIn(0.0, 1.2)

        val alphaY = if (groundSupported) {
            // 触地时仅施加温和水中偏航流体阻尼，由履带差速或前轮转向主导
            (-tmpLocalAng.y.toDouble() * 1.4 * wet).coerceIn(-4.0, 4.0)
        } else {
            // 深水转向：履带车具备零速全额原地差速转向，轮式车支持低速喷水泵转向 + 航速增益
            val steerAuthority = if (spec.tracked) {
                0.88 + 0.12 * speedRatio
            } else {
                0.62 + 0.38 * speedRatio
            }
            val reverseSign = if (vzLocal < -0.8 && throttleSmoothed < -0.05) -1.0 else 1.0
            val targetWy = -steerSmoothed * spec.maxYawRateRadPerS * steerAuthority * reverseSign
            ((targetWy - tmpLocalAng.y.toDouble()) * 4.8 * waterGrip).coerceIn(-6.5, 6.5)
        }

        // 浅滩爬岸时允许车体自然跟随岸坡抬头（不强行按平车头），深水时稳住纵/横姿态防波浪晃动或开炮侧翻
        val attitudeScale = if (groundSupported) 0.25 else 1.0
        // 仅放松贴岸时的俯仰回正，保留角速度阻尼、横滚稳定和深水推进。
        val pitchScale = attitudeScale * (1.0 - 0.85 * (shoreLift / (weightN * 0.15)).coerceIn(0.0, 1.0))
        val desiredPitchRad = if (!groundSupported && !input.wrecked && vzLocal > 0.5) {
            Math.toRadians((3.5 * speedRatio).coerceIn(0.0, 5.0))
        } else {
            0.0
        }
        val alphaX = if (!input.wrecked && !overturned) {
            ((pitchRad - desiredPitchRad) * PITCH_ATTITUDE_STIFFNESS * pitchScale -
                tmpLocalAng.x.toDouble() * PITCH_ATTITUDE_DAMPING * waterGrip)
                .coerceIn(-7.0, 7.0)
        } else {
            (-tmpLocalAng.x.toDouble() * 2.2 * waterGrip).coerceIn(-5.0, 5.0)
        }
        // 右手系绕 +Z：+τ_z 为右倾，车向右倾（rollRad > 0）时必须施加 -τ_z 向左扶正（负反馈）
        val alphaZ = if (!input.wrecked && !overturned) {
            (-rollRad * ROLL_ATTITUDE_STIFFNESS * attitudeScale -
                tmpLocalAng.z.toDouble() * ROLL_ATTITUDE_DAMPING * waterGrip)
                .coerceIn(-10.0, 10.0)
        } else {
            (-tmpLocalAng.z.toDouble() * 2.2 * waterGrip).coerceIn(-5.0, 5.0)
        }

        tmpExtra.set(
            (inertiaX * alphaX).toFloat(),
            (inertiaY * alphaY).toFloat(),
            (inertiaZ * alphaZ).toFloat(),
        ).rotate(rotation)
        tx += tmpExtra.x.toDouble()
        ty += tmpExtra.y.toDouble()
        tz += tmpExtra.z.toDouble()

        if (fx.isFinite() && fy.isFinite() && fz.isFinite()) {
            outForce.set(fx.toFloat(), fy.toFloat(), fz.toFloat())
        }
        if (tx.isFinite() && ty.isFinite() && tz.isFinite()) {
            outTorque.set(tx.toFloat(), ty.toFloat(), tz.toFloat())
        }
        return StepOutput(inWater, floating, wetRatio, outForce, outTorque)
    }

    companion object {
        /**
         * 垂向水阻尼系数。浮力采样点同时用浮力臂把垂向速度引入纵/横摇阻尼，
         * 原先 3.8 叠加上姿态阻尼后接近/超过临界阻尼，回正发闷、像胶水。
         * 下调后保留自然浮沉与轻微回弹，同时仍能较快稳住吃水线。
         */
        private const val VERTICAL_WATER_DAMPING = 1.8

        /** 纵摇（点头/抬头）恢复刚度与角速度阻尼。降低阻尼以恢复欠阻尼回弹。 */
        private const val PITCH_ATTITUDE_STIFFNESS = 15.5
        private const val PITCH_ATTITUDE_DAMPING = 0.2

        /** 横摇（左右倾斜）恢复刚度与角速度阻尼。降低阻尼以恢复欠阻尼回弹。 */
        private const val ROLL_ATTITUDE_STIFFNESS = 19.0
        private const val ROLL_ATTITUDE_DAMPING = 0.3
    }
}
