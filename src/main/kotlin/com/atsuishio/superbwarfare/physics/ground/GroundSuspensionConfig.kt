package com.atsuishio.superbwarfare.physics.ground

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelSide
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 单个（或一组）地面载具悬挂部位的 JSON 调参配置。
 *
 * 可用于：
 * - 任意地面载具（轮式或履带）的 `Physics.SuspensionParts` 数组；
 * - 轮式载具 `Wheels[*].Suspension` 内联配置。
 *
 * **硬性悬挂锁定规则**：
 * 当整车声明 `Physics.RigidSuspension = true`（如轮椅、便携装配台等无弹性避震载具）
 * 或单个部位声明 `Rigid = true` 时，该悬挂视为不可调整的硬性悬挂；
 * 任何针对硬度、频率、阻尼、行程或预载的调参字段都会被明确拒绝/忽略并输出日志警告。
 */
@Serializable
data class SuspensionPartConfig(
    /**
     * 目标部位名称选择器（可选，大小写不敏感）：
     * - 精确骨骼名：如 `"wheelL1"`、`"wheelR3"`（履带负重轮）；
     * - 轮位语义名：如 `"left_0"`、`"right_2"`；
     * - 轴组通配名：`"front"`（前轴/最前负重轮）、`"rear"`（后轴/最后负重轮）、`"middle"`（中间负重轮）、
     *   `"left"`（左侧全部）、`"right"`（右侧全部）、`"all"`（全车全部可调悬挂）。
     */
    @SerialName("Target")
    val target: String? = null,

    /** 左右侧过滤器（可选，配合 [index] 或 [indices] 精准定位单个或多个车轮/负重轮）。 */
    @SerialName("Side")
    val side: WheelSide? = null,

    /** 单侧序号过滤器（从车头向车尾 `0, 1, 2...`）。 */
    @SerialName("Index")
    val index: Int? = null,

    /** 单侧多个序号过滤器（例如 `[0, 1]` 表示前两对轮）。 */
    @SerialName("Indices")
    val indices: List<Int>? = null,

    /** 是否将该部位单独锁定为硬性悬挂；为 true 时不允许调整该部位的硬度/阻尼/行程。 */
    @SerialName("Rigid")
    val rigid: Boolean = false,

    /** 直接指定弹簧硬度/刚度（N/m）；设置后优先于 [frequency] 与 [stiffnessMultiplier]。 */
    @SerialName("Stiffness")
    val stiffnessNPerM: Double? = null,

    /** 相对该部位默认刚度的硬度倍率（如 `1.25` 表示加硬 25%，`0.8` 表示变软 20%）。 */
    @SerialName("StiffnessMultiplier")
    val stiffnessMultiplier: Double? = null,

    /** 弹簧固有频率（Hz，越大越硬；仅在未直接指定 [stiffnessNPerM] 时生效）。 */
    @SerialName("Frequency")
    val frequencyHz: Double? = null,

    /** 直接指定对称阻尼系数（N·s/m，同时覆盖压缩与回弹阻尼）。 */
    @SerialName("Damping")
    val dampingNsPerM: Double? = null,

    /** 直接指定压缩阻尼系数（N·s/m）。 */
    @SerialName("CompressionDamping")
    val compressionDampingNsPerM: Double? = null,

    /** 直接指定回弹阻尼系数（N·s/m）。 */
    @SerialName("ReboundDamping")
    val reboundDampingNsPerM: Double? = null,

    /** 无量纲对称临界阻尼比（同时作用于压缩与回弹；`1.0` 为临界阻尼）。 */
    @SerialName("DampingRatio")
    val dampingRatio: Double? = null,

    /** 无量纲压缩临界阻尼比。 */
    @SerialName("CompressionDampingRatio")
    val compressionDampingRatio: Double? = null,

    /** 无量纲回弹临界阻尼比。 */
    @SerialName("ReboundDampingRatio")
    val reboundDampingRatio: Double? = null,

    /** 相对该部位默认阻尼的阻尼倍率（同时缩放压缩与回弹阻尼）。 */
    @SerialName("DampingMultiplier")
    val dampingMultiplier: Double? = null,

    /** 向上压缩行程上限（m）。 */
    @SerialName("TravelUp")
    val travelUpM: Double? = null,

    /** 向下伸展行程上限（m）。 */
    @SerialName("TravelDown")
    val travelDownM: Double? = null,

    /** 单部位最大支撑力上限（N）。 */
    @SerialName("MaxForce")
    val maxForceN: Double? = null,

    /** 静平衡预载偏移（m，正值顶高该轮对应车身，负值压低）。 */
    @SerialName("Preload")
    val preloadM: Double? = null,
) {
    /** 是否包含任意试图调整弹簧硬度、阻尼、行程、支撑力或预载的字段。 */
    fun hasTuningParameters(): Boolean =
        stiffnessNPerM != null ||
            stiffnessMultiplier != null ||
            frequencyHz != null ||
            dampingNsPerM != null ||
            compressionDampingNsPerM != null ||
            reboundDampingNsPerM != null ||
            dampingRatio != null ||
            compressionDampingRatio != null ||
            reboundDampingRatio != null ||
            dampingMultiplier != null ||
            travelUpM != null ||
            travelDownM != null ||
            maxForceN != null ||
            preloadM != null

    /** 判断本规则是否匹配指定的悬挂部位。 */
    fun matches(
        partName: String?,
        wheelSide: WheelSide,
        wheelIndex: Int,
        isFront: Boolean,
        isRear: Boolean,
    ): Boolean {
        if (side != null && side != wheelSide) return false
        if (index != null && index != wheelIndex) return false
        if (indices != null && wheelIndex !in indices) return false
        val t = target?.trim()?.takeIf { it.isNotEmpty() } ?: return true
        val semanticId = "${wheelSide.name.lowercase()}_$wheelIndex"
        return when (t.lowercase()) {
            "all", "*" -> true
            "left" -> wheelSide == WheelSide.LEFT
            "right" -> wheelSide == WheelSide.RIGHT
            "front" -> isFront
            "rear" -> isRear
            "middle" -> !isFront && !isRear
            semanticId -> true
            else -> partName != null && partName.equals(t, ignoreCase = true)
        }
    }
}

/** 单部位默认（未覆写前）悬挂基准参数。 */
data class CornerSuspensionDefaults(
    val stiffnessNPerM: Double,
    val compressionDampingNsPerM: Double,
    val reboundDampingNsPerM: Double,
    val limitUpM: Double,
    val limitDownM: Double,
    val staticSagM: Double,
    val maxForceN: Double,
)

/** 单个悬挂部位解析后的最终物理参数（轮式与履带通用）。 */
data class ResolvedCornerSuspension(
    /** 该部位是否为硬性悬挂（为 true 时禁止调参且使用刚性锁死参数）。 */
    val rigid: Boolean,
    /** 是否可接受配置调参（等价于 `!rigid`）。 */
    val adjustable: Boolean,
    /** 解析过程中是否拦截并拒绝了非法施加在硬性悬挂上的调参配置。 */
    val rejectedTuningOnRigid: Boolean,
    val stiffnessNPerM: Double,
    /** 主弹性关节使用的基础阻尼（N·s/m，压缩向基准）。 */
    val baseDampingNsPerM: Double,
    /** 回弹向超出基础阻尼的附加非对称阻尼（N·s/m，>= 0）。 */
    val extraReboundDampingNsPerM: Double,
    val compressionDampingNsPerM: Double,
    val reboundDampingNsPerM: Double,
    val limitUpM: Double,
    val limitDownM: Double,
    /** 无载弹簧静平衡点坐标（相对安装基准 `q = 0`，通常为 `-staticSagM + preloadM`）。 */
    val restPositionM: Double,
    val maxForceN: Double,
)

/**
 * 统一解析并校验轮式与履带载具的逐部位悬挂配置，同时强制执行“硬性悬挂不可调整”规则。
 */
object GroundSuspensionResolver {
    // Apply before computing critical damping and sag, leaving absolute part overrides intact.
    internal const val BASE_STIFFNESS_SCALE = 1.32

    /** 硬性悬挂允许的极小数值柔度行程（m），仅用于 Bullet PGS 数值稳定，视觉与手感等效刚性无避震。 */
    const val RIGID_TRAVEL_LIMIT_M = 0.008
    /** 硬性悬挂等效静沉（m）。 */
    const val RIGID_STATIC_SAG_M = 0.004
    /** 硬性悬挂临界阻尼比（过阻尼，杜绝任何弹簧回弹振荡）。 */
    const val RIGID_DAMPING_RATIO = 1.15
    /** 硬性悬挂最大支撑力相对静载倍率。 */
    const val RIGID_MAX_FORCE_LOAD_MULTIPLE = 6.0

    /**
     * 解析单个悬挂部位的最终物理参数。
     *
     * @param vehicleRigid 整车是否为硬性悬挂（如 `Physics.RigidSuspension = true` 或轮椅）
     * @param partLabel 用于日志告警的人类可读部位名称（如 `superbwarfare:wheel_chair/left_0`）
     */
    @JvmStatic
    fun resolveCorner(
        vehicleRigid: Boolean,
        defaults: CornerSuspensionDefaults,
        overrides: List<SuspensionPartConfig>,
        partName: String?,
        wheelSide: WheelSide,
        wheelIndex: Int,
        isFront: Boolean,
        isRear: Boolean,
        staticLoadN: Double,
        gravity: Double,
        maxSafeTravelM: Double,
        partLabel: String = "${wheelSide.name.lowercase()}_$wheelIndex",
        logWarnings: Boolean = true,
    ): ResolvedCornerSuspension {
        val matched = overrides.filter { it.matches(partName, wheelSide, wheelIndex, isFront, isRear) }
        val partRigid = vehicleRigid || matched.any { it.rigid }
        val attemptedTuning = matched.any { it.hasTuningParameters() }

        if (partRigid) {
            if (attemptedTuning && logWarnings) {
                Mod.LOGGER.warn(
                    "[vehicle-suspension] 拒绝修改硬性悬挂部位 {} 的阻尼/硬度参数：硬性悬挂不允许调整",
                    partLabel,
                )
            }
            val safeLoad = staticLoadN.coerceAtLeast(10.0)
            val cornerMassKg = (safeLoad / gravity.coerceAtLeast(0.1)).coerceAtLeast(0.5)
            // 按极短静沉计算超高刚度与过阻尼，形成零弹跳刚性支撑，且受 60 Hz 隐式弹簧数值稳定范围约束
            val rigidStiffness = (safeLoad / RIGID_STATIC_SAG_M).coerceIn(2_000.0, 2.0e7)
            val rigidDamping = 2.0 * RIGID_DAMPING_RATIO * sqrt(rigidStiffness * cornerMassKg)
            val rigidMaxForce = max(defaults.maxForceN, safeLoad * RIGID_MAX_FORCE_LOAD_MULTIPLE)
            return ResolvedCornerSuspension(
                rigid = true,
                adjustable = false,
                rejectedTuningOnRigid = attemptedTuning,
                stiffnessNPerM = rigidStiffness,
                baseDampingNsPerM = rigidDamping,
                extraReboundDampingNsPerM = 0.0,
                compressionDampingNsPerM = rigidDamping,
                reboundDampingNsPerM = rigidDamping,
                limitUpM = RIGID_TRAVEL_LIMIT_M,
                limitDownM = RIGID_TRAVEL_LIMIT_M,
                restPositionM = -RIGID_STATIC_SAG_M,
                maxForceN = rigidMaxForce,
            )
        }

        val safeLoad = staticLoadN.coerceAtLeast(1.0)
        val cornerMassKg = (safeLoad / gravity.coerceAtLeast(0.1)).coerceAtLeast(0.5)
        val safeTravelCap = maxSafeTravelM.coerceAtLeast(0.04)

        var stiffness = defaults.stiffnessNPerM.coerceAtLeast(100.0)
        var compDamping = defaults.compressionDampingNsPerM.coerceAtLeast(10.0)
        var rebDamping = defaults.reboundDampingNsPerM.coerceAtLeast(10.0)
        var limitUp = defaults.limitUpM.coerceIn(0.02, safeTravelCap)
        var limitDown = defaults.limitDownM.coerceIn(0.02, safeTravelCap)
        var maxForce = defaults.maxForceN.coerceAtLeast(safeLoad * 1.5)
        var preload = 0.0
        var explicitDampingSet = false
        var compRatioOverride: Double? = null
        var rebRatioOverride: Double? = null

        for (rule in matched) {
            rule.travelUpM?.takeIf { it.isFinite() && it > 0.0 }?.let {
                limitUp = it.coerceIn(0.02, safeTravelCap)
            }
            rule.travelDownM?.takeIf { it.isFinite() && it > 0.0 }?.let {
                limitDown = it.coerceIn(0.02, safeTravelCap)
            }
            rule.maxForceN?.takeIf { it.isFinite() && it > 0.0 }?.let {
                maxForce = max(it, safeLoad * 1.2)
            }
            rule.preloadM?.takeIf { it.isFinite() }?.let {
                preload = it.coerceIn(-limitDown * 0.6, limitUp * 0.6)
            }

            // 硬度优先级：Stiffness > Frequency > StiffnessMultiplier
            val prevStiffness = stiffness
            when {
                rule.stiffnessNPerM != null && rule.stiffnessNPerM.isFinite() && rule.stiffnessNPerM > 0.0 -> {
                    stiffness = rule.stiffnessNPerM.coerceIn(200.0, 5.0e7)
                }
                rule.frequencyHz != null && rule.frequencyHz.isFinite() && rule.frequencyHz > 0.0 -> {
                    val f = rule.frequencyHz.coerceIn(0.4, 8.0)
                    val omega = 2.0 * PI * f
                    stiffness = (cornerMassKg * omega * omega).coerceIn(200.0, 5.0e7)
                }
            }
            rule.stiffnessMultiplier?.takeIf { it.isFinite() && it > 0.0 }?.let { mult ->
                stiffness = (stiffness * mult.coerceIn(0.15, 6.0)).coerceIn(200.0, 5.0e7)
            }

            // 若刚度改变但未显式指定绝对阻尼系数，按临界阻尼缩放保持原有阻尼比语义稳定
            if (!explicitDampingSet && stiffness != prevStiffness && prevStiffness > 0.0) {
                val scale = sqrt(stiffness / prevStiffness)
                compDamping *= scale
                rebDamping *= scale
            }

            val criticalDamping = 2.0 * sqrt(stiffness * cornerMassKg)
            rule.dampingRatio?.takeIf { it.isFinite() && it > 0.0 }?.let { ratio ->
                val clamped = ratio.coerceIn(0.08, 3.0)
                compRatioOverride = clamped
                rebRatioOverride = clamped
                compDamping = clamped * criticalDamping
                rebDamping = clamped * criticalDamping
                explicitDampingSet = false
            }
            rule.compressionDampingRatio?.takeIf { it.isFinite() && it > 0.0 }?.let { ratio ->
                val clamped = ratio.coerceIn(0.08, 3.0)
                compRatioOverride = clamped
                compDamping = clamped * criticalDamping
                explicitDampingSet = false
            }
            rule.reboundDampingRatio?.takeIf { it.isFinite() && it > 0.0 }?.let { ratio ->
                val clamped = ratio.coerceIn(0.08, 3.0)
                rebRatioOverride = clamped
                rebDamping = clamped * criticalDamping
                explicitDampingSet = false
            }
            rule.dampingNsPerM?.takeIf { it.isFinite() && it > 0.0 }?.let { c ->
                compDamping = c.coerceIn(10.0, 5.0e6)
                rebDamping = c.coerceIn(10.0, 5.0e6)
                explicitDampingSet = true
            }
            rule.compressionDampingNsPerM?.takeIf { it.isFinite() && it > 0.0 }?.let { c ->
                compDamping = c.coerceIn(10.0, 5.0e6)
                explicitDampingSet = true
            }
            rule.reboundDampingNsPerM?.takeIf { it.isFinite() && it > 0.0 }?.let { c ->
                rebDamping = c.coerceIn(10.0, 5.0e6)
                explicitDampingSet = true
            }
            rule.dampingMultiplier?.takeIf { it.isFinite() && it > 0.0 }?.let { mult ->
                val m = mult.coerceIn(0.1, 6.0)
                compDamping = (compDamping * m).coerceIn(10.0, 5.0e6)
                rebDamping = (rebDamping * m).coerceIn(10.0, 5.0e6)
            }
        }

        // 若最终存在按阻尼比覆盖且后续规则又调整了刚度，再按最终临界阻尼校准一次
        if (!explicitDampingSet && (compRatioOverride != null || rebRatioOverride != null)) {
            val finalCritical = 2.0 * sqrt(stiffness * cornerMassKg)
            if (matched.last().dampingMultiplier == null) {
                compRatioOverride?.let { compDamping = it * finalCritical }
                rebRatioOverride?.let { rebDamping = it * finalCritical }
            }
        }

        // 静沉由该轮静载与最终刚度严格得出，并受向下行程安全比例约束，保证静置时不撞限位
        val sagM = min(safeLoad / stiffness, limitDown * 0.65).coerceAtLeast(0.005)
        val restPosM = (-sagM + preload).coerceIn(-limitDown * 0.85, limitUp * 0.5)
        val baseDamping = min(compDamping, rebDamping)
        val extraRebound = (rebDamping - compDamping).coerceAtLeast(0.0)

        return ResolvedCornerSuspension(
            rigid = false,
            adjustable = true,
            rejectedTuningOnRigid = false,
            stiffnessNPerM = stiffness,
            baseDampingNsPerM = if (compDamping <= rebDamping) compDamping else 0.5 * (compDamping + rebDamping),
            extraReboundDampingNsPerM = extraRebound,
            compressionDampingNsPerM = compDamping,
            reboundDampingNsPerM = rebDamping,
            limitUpM = limitUp,
            limitDownM = limitDown,
            restPositionM = restPosM,
            maxForceN = maxForce,
        )
    }

    /**
     * 校验某套配置是否存在试图调整硬性悬挂的违规项；返回人类可读问题列表（空列表代表通过）。
     */
    @JvmStatic
    fun validateRigidLocks(
        vehicleRigid: Boolean,
        suspensionParts: List<SuspensionPartConfig>,
    ): List<String> {
        val issues = ArrayList<String>()
        for ((index, rule) in suspensionParts.withIndex()) {
            val label = rule.target ?: listOfNotNull(rule.side?.name, rule.index?.toString()).joinToString("_").ifEmpty { "#$index" }
            if ((vehicleRigid || rule.rigid) && rule.hasTuningParameters()) {
                issues += "悬挂部位 '$label' 为硬性悬挂（rigid），不允许配置硬度/阻尼/行程调参"
            }
        }
        return issues
    }
}
