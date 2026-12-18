package com.atsuishio.superbwarfare.physics

import cn.solarmoon.spark_core.physics.articulation.MultiBodyAttachment
import com.jme3.math.Vector3f
import org.joml.Quaternionf
import kotlin.math.asin
import kotlin.math.max
import kotlin.math.min
import kotlin.math.abs

/**
 * 地面载具（履带与轮式多体共享）的非对称油气悬挂阻尼、渐进末端缓冲与坡顶过冲姿态抑制工具。
 *
 * 所有作用均为纯被动耗散（永不注入前向推进能量、平地静置时严格输出零），用于解决：
 * 1. 对称欠阻尼悬挂在高速冲坡压缩后于坡顶反弹“跳板效应”；
 * 2. 撞死刚性 prismaticLimit 产生 10-20 倍静载冲击尖峰把车踢上高空；
 * 3. Minecraft 离散 1 格折角斜坡缺少真实坡顶圆弧过渡导致的过度抬头（30-35°）与失重飞坡。
 */
internal object GroundDynamicsControl {
    private val UNIT_WEIGHT = doubleArrayOf(1.0)

    /** 开始触发附加回弹阻尼的伸展速度死区（m/s），平地静置微振严格不触发。 */
    const val REBOUND_DEADBAND_MPS = 0.04
    /** 速度感应阻尼阀开启下限（m/s）：静止、原地开炮后座与极低速蠕行保持原厂悬挂不加硬。 */
    const val REBOUND_MIN_HORIZ_SPEED_MPS = 2.0
    /** 速度感应阻尼阀达到满额的车速（m/s）。 */
    const val REBOUND_FULL_HORIZ_SPEED_MPS = 5.0
    /** 开始触发渐进压缩油气缓冲的上行程占比。 */
    const val BUMP_STOP_START_FRACTION = 0.78
    /** 开始触发越顶垂向抛射抑制的水平车速阈值（m/s）。 */
    const val CREST_MIN_HORIZ_SPEED_MPS = 4.5
    /** 前轮已越顶卸载后允许的自然垂向速度上限（m/s），超出部分按被动阻尼平顺耗散。 */
    const val CREST_VY_THRESHOLD_MPS = 0.75
    /** 刚脱离地面后仍属于坡顶过渡窗口的时间上限（s）。 */
    const val CREST_AIRBORNE_WINDOW_S = 0.45

    /**
     * 更新单根轮悬架的按需非对称回弹阻尼与渐进末端压缩阻尼行。
     *
     * 关节坐标 `q` 沿车身 +Y 向上（压缩为正 `q > 0`，伸展回弹为负 `q < 0`；
     * `qd < 0` 表示悬架正在向下伸展回弹把车身顶起，`qd > 0` 表示悬架正在受压收缩）。
     * 末端仅叠加纯阻尼（不叠加高刚度硬弹簧以免冲坡脚变硬弹飞），平地静置或正常小幅起伏时
     * 主动 `deactivateRow()`，保持 0.00% 静载误差与原生休眠。
     */
    fun updateAsymmetricSuspensionRow(
        row: MultiBodyAttachment,
        link: Int,
        q: Double,
        qd: Double,
        limitUpM: Double,
        stiffnessNPerM: Double,
        extraReboundDampingNsPerM: Double,
        maxForceN: Double,
        dt: Double,
        horizSpeedMps: Double = REBOUND_FULL_HORIZ_SPEED_MPS,
    ): Boolean {
        val speedWeight = ((horizSpeedMps - REBOUND_MIN_HORIZ_SPEED_MPS) /
            (REBOUND_FULL_HORIZ_SPEED_MPS - REBOUND_MIN_HORIZ_SPEED_MPS)).coerceIn(0.0, 1.0)
        val bumpStart = limitUpM * BUMP_STOP_START_FRACTION
        // 仅在中高速冲坡快撞死硬限位（qd > 0.35 m/s）时介入压缩油气缓冲；低速爬坡/连续缓坡折角绝不顶硬前轮。
        val inBumpZone = speedWeight > 0.0 && limitUpM > 0.02 && q > bumpStart && qd > 0.35
        val rebounding = speedWeight > 0.0 && qd < -REBOUND_DEADBAND_MPS

        if (!inBumpZone && !rebounding) {
            row.deactivateRow()
            return false
        }

        val links = intArrayOf(link)
        val maxImpulse = maxForceN * dt
        if (rebounding) {
            // 速度感应油气回弹阀：原地开炮/静置完全停用，中高速行驶平顺渐入满额回弹阻尼，消除坡顶跳板效应。
            row.updateJointRow(
                links, UNIT_WEIGHT, 0.0, 1.0e-6, extraReboundDampingNsPerM * speedWeight,
                0.0, maxImpulse, 0.0,
            )
        } else {
            // 渐进末端油气压缩阻尼：仅耗散中高速快撞到硬限位时的垂向速度，不叠加高刚度硬弹起
            val depth = q - bumpStart
            val span = (limitUpM - bumpStart).coerceAtLeast(0.02)
            val ratio = (depth / span).coerceIn(0.15, 1.0)
            val bumpDamping = extraReboundDampingNsPerM * 0.70 * ratio * speedWeight
            row.updateJointRow(
                links, UNIT_WEIGHT, 0.0, 1.0e-6, bumpDamping,
                -maxImpulse, 0.0, 0.0,
            )
        }
        return true
    }

    data class CrestWrench(
        val forceWorld: Vector3f,
        val torqueWorld: Vector3f,
    ) {
        val isZero: Boolean
            get() = forceWorld.lengthSquared() <= 1.0e-8f && torqueWorld.lengthSquared() <= 1.0e-8f
    }

    /**
     * 生产与测试统一的越顶卸载判断：
     * 仅在前向高速越顶、前轮离地后轮贴地、**且前方已无持续上升坡面**（非连续坡短平台）且出现显著超额向上抛射时触发。
     */
    fun shouldCrestUnload(
        throttle: Double,
        centerSpeedMps: Double,
        velWorldY: Double,
        frontGrounded: Boolean,
        rearGrounded: Boolean,
        supportRise: Double,
        aheadTerrainRise: Double = 0.0,
    ): Boolean {
        if (throttle <= 0.0 || centerSpeedMps <= 7.5) return false
        if (frontGrounded || !rearGrounded || supportRise <= 0.12) return false
        // 前方仍有持续上升地形（例如连续五级坡中的 1 格宽短平台）：绝不误断动力！
        if (aheadTerrainRise > 0.10) return false
        val expectedClimbVy = centerSpeedMps * supportRise.coerceIn(0.0, 0.7071)
        return velWorldY > max(2.0, expectedClimbVy * 0.75)
    }

    /**
     * 计算高速冲坡越顶过渡期的纯被动俯仰阻尼力矩与垂向过冲压制力。
     *
     * 物理原则（含 P6 连续坡与沿坡预期竖直速度修正）：
     * - 当载具前轮仍贴地正常沿斜坡爬升时（`frontGrounded == true`），严禁施加向下压制力；
     * - 当载具前方仍有持续上升坡面（`aheadTerrainRise > 0.10`，如连续五级坡的短平台或刚入坡脚前轮微抬）时，
     *   属于**持续爬坡/短平台过渡**而非最终越顶：仅压制显著超出沿坡预期速度 `v_horiz * effectiveRise` 的失控腾空抛射，
     *   绝不施加 2.4g 误下压砸死车速；
     * - 当载具前轮已越过最终坡顶卸载或全车离坡腾空（`aheadTerrainRise <= 0.10`）时，
     *   按真实坡顶防飞阈值平滑耗散多余向上抛射速度与过高仰角，绝不增加水平速度。
     */
    fun computeCrestDamping(
        massKg: Double,
        gravity: Double,
        baseInertiaX: Double,
        rotation: Quaternionf,
        velWorldX: Double,
        velWorldY: Double,
        velWorldZ: Double,
        angVelWorldX: Double,
        angVelWorldY: Double,
        angVelWorldZ: Double,
        airborneSeconds: Double,
        frontGrounded: Boolean,
        rearGrounded: Boolean,
        onSlope: Boolean,
        overturned: Boolean,
        externalImpulseCooldownS: Double,
        aheadTerrainRise: Double = 0.0,
        supportSlopeRise: Double = 0.0,
    ): CrestWrench? {
        if (overturned || externalImpulseCooldownS > 0.0 || massKg <= 0.0) return null
        val fwd = org.joml.Vector3f(0f, 0f, 1f).rotate(rotation)
        val pitchRad = asin(fwd.y.toDouble().coerceIn(-1.0, 1.0))
        val effectivePitchInertia = max(baseInertiaX, massKg * 0.30)
        // 低速陡坡（如 1:1 45° 台阶）防短轴距载具后空翻被动阻尼：仅在斜坡或单后轴着地翘头（!frontGrounded && rearGrounded）
        // 且仰角已超 34° 时纯阻尼限幅抬头角速度，平地、缓坡（<=27°）与倒车完全不触发。
        if ((onSlope || (!frontGrounded && rearGrounded)) && pitchRad > Math.toRadians(34.0)) {
            val invRotLow = Quaternionf(rotation).conjugate()
            val localAngLow = org.joml.Vector3f(
                angVelWorldX.toFloat(), angVelWorldY.toFloat(), angVelWorldZ.toFloat(),
            ).rotate(invRotLow)
            val lowSpeedNoseUp = (-localAngLow.x.toDouble()).coerceAtLeast(0.0)
            if (forwardHorizSpeedCheck(velWorldX, velWorldZ, fwd) < CREST_MIN_HORIZ_SPEED_MPS) {
                if (lowSpeedNoseUp <= 0.12 && pitchRad <= Math.toRadians(38.0)) return null
                val excessPitch = (pitchRad - Math.toRadians(36.0)).coerceAtLeast(0.0)
                val antiFlipAlpha = (lowSpeedNoseUp * 8.5 + excessPitch * 22.0).coerceIn(0.0, 26.0)
                val worldTorque = org.joml.Vector3f((effectivePitchInertia * antiFlipAlpha).toFloat(), 0f, 0f).rotate(rotation)
                return CrestWrench(Vector3f.ZERO, Vector3f(worldTorque.x, worldTorque.y, worldTorque.z))
            }
        }
        // 仅在前向高速冲坡且存在向上抛射分量时介入，严禁在倒车下坡/自然下落时施加砸头力矩引起尾部弹跳。
        val forwardHorizSpeed = forwardHorizSpeedCheck(velWorldX, velWorldZ, fwd)
        if (forwardHorizSpeed < CREST_MIN_HORIZ_SPEED_MPS || velWorldY <= 0.15) return null

        val crestUnloaded = (!frontGrounded && rearGrounded) ||
            (!frontGrounded && !rearGrounded && airborneSeconds <= CREST_AIRBORNE_WINDOW_S)
        if (!crestUnloaded && !onSlope) return null

        val invRot = Quaternionf(rotation).conjugate()
        val localAng = org.joml.Vector3f(
            angVelWorldX.toFloat(), angVelWorldY.toFloat(), angVelWorldZ.toFloat(),
        ).rotate(invRot)
        val pitchRateRadPerS = localAng.x.toDouble() // 绕 +X（左轴）负值为车头向上仰
        val noseUpRate = (-pitchRateRadPerS).coerceAtLeast(0.0)

        val risingAhead = aheadTerrainRise > 0.10
        var downForceN = 0.0
        var localTorqueX = 0.0
        if (crestUnloaded && risingAhead) {
            // 连续坡短平台/刚撞坡脚：前方仍有上升地形！按沿坡预期竖直速度 `v_horiz * sin(theta)` 留足爬坡竖向速度，
            // 仅在真正全车飞离或竖直速度严重超出沿坡几何需求（> expectedVy + 1.2 m/s）时温和介入，根除中段 2.4g 误下压！
            val effectiveSlope = max(aheadTerrainRise, supportSlopeRise.coerceAtLeast(0.0)).coerceIn(0.0, 0.7071)
            val expectedClimbVy = forwardHorizSpeed * effectiveSlope
            val vyThreshold = if (rearGrounded) expectedClimbVy + 1.25 else expectedClimbVy + 0.65
            if (velWorldY > vyThreshold) {
                val excessVy = velWorldY - vyThreshold
                val speedFactor = ((forwardHorizSpeed - CREST_MIN_HORIZ_SPEED_MPS) / 6.0).coerceIn(0.45, 1.0)
                val targetDownAccel = (excessVy * 6.0 * speedFactor).coerceIn(0.0, gravity * 1.4)
                downForceN = massKg * targetDownAccel
            }
            val pitchAllowanceRad = Math.toRadians(26.0)
            val excessPitch = (pitchRad - pitchAllowanceRad).coerceAtLeast(0.0)
            if (noseUpRate > 0.65 || excessPitch > 0.0) {
                val antiFlipBoost = (pitchRad - Math.toRadians(34.0)).coerceAtLeast(0.0) * 18.0
                val maxAlpha = if (pitchRad > Math.toRadians(34.0)) 24.0 else 8.0
                val dampAlpha = (noseUpRate - 0.55).coerceAtLeast(0.0) * 4.5 + excessPitch * 7.5 + antiFlipBoost
                localTorqueX = effectivePitchInertia * dampAlpha.coerceIn(0.0, maxAlpha)
            }
        } else if (crestUnloaded) {
            // 真正的最终越顶（前方已结束上升）：
            // 1. 压制超出坡顶安全裕度的多余向上抛射速度，保留原有越顶防飞合同；
            val vyThreshold = if (rearGrounded) {
                val blend = ((forwardHorizSpeed - 7.2) / 2.8).coerceIn(0.0, 1.0)
                1.90 - 0.55 * blend
            } else {
                0.40
            }
            if (velWorldY > vyThreshold) {
                val excessVy = velWorldY - vyThreshold
                val speedFactor = ((forwardHorizSpeed - CREST_MIN_HORIZ_SPEED_MPS) / 6.0).coerceIn(0.45, 1.0)
                val gain = if (rearGrounded) 8.5 else 18.0
                val maxDownG = if (rearGrounded) 2.4 else 3.0
                val targetDownAccel = (excessVy * gain * speedFactor).coerceIn(0.0, gravity * maxDownG)
                downForceN = massKg * targetDownAccel
            }
            // 2. 越顶后将过度高仰车头温和阻尼回平
            val pitchAllowanceRad = if (rearGrounded) Math.toRadians(22.0) else Math.toRadians(14.0)
            val excessPitch = (pitchRad - pitchAllowanceRad).coerceAtLeast(0.0)
            val rateThreshold = if (rearGrounded) 0.45 else 0.18
            if (noseUpRate > rateThreshold || excessPitch > 0.0) {
                val dampAlpha = (noseUpRate - rateThreshold * 0.75).coerceAtLeast(0.0) * 5.0 + excessPitch * 8.5
                localTorqueX = effectivePitchInertia * dampAlpha.coerceIn(0.0, 12.0)
            } else if (!rearGrounded && pitchRateRadPerS > 0.35 && pitchRad < -Math.toRadians(10.0)) {
                localTorqueX = -effectivePitchInertia * ((pitchRateRadPerS - 0.35) * 4.0).coerceIn(0.0, 10.0)
            }
        } else if (onSlope && (pitchRad > Math.toRadians(34.0) || (pitchRad > Math.toRadians(25.0) && noseUpRate > 0.55))) {
            // 仍在斜坡上：仅防极端跷头（>25° 且快速继续仰头，或已超 34° 临近后空翻），不压低正常爬坡姿态，绝不施加下压力
            val antiFlip = (pitchRad - Math.toRadians(34.0)).coerceAtLeast(0.0) * 20.0
            val maxAlpha = if (pitchRad > Math.toRadians(34.0)) 24.0 else 6.0
            localTorqueX = effectivePitchInertia * ((noseUpRate - 0.35).coerceAtLeast(0.0) * 4.5 + antiFlip).coerceIn(0.0, maxAlpha)
        }

        if (downForceN <= 1.0e-3 && abs(localTorqueX) <= 1.0e-3) return null
        val worldTorque = org.joml.Vector3f(localTorqueX.toFloat(), 0f, 0f).rotate(rotation)
        return CrestWrench(
            forceWorld = Vector3f(0f, (-downForceN).toFloat(), 0f),
            torqueWorld = Vector3f(worldTorque.x, worldTorque.y, worldTorque.z),
        )
    }

    private fun forwardHorizSpeedCheck(velWorldX: Double, velWorldZ: Double, fwd: org.joml.Vector3f): Double {
        val fhLen = kotlin.math.hypot(fwd.x.toDouble(), fwd.z.toDouble())
        return if (fhLen > 1.0e-4) (velWorldX * fwd.x.toDouble() + velWorldZ * fwd.z.toDouble()) / fhLen else 0.0
    }
}
