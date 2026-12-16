package com.atsuishio.superbwarfare.physics.air

import com.atsuishio.superbwarfare.physics.VehiclePoseGuard
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * 空中载具碰撞与迫降严重度分级（支持 D4=A 机腹滑行迫降及水上迫降）。
 */
internal enum class AirImpactSeverity {
    NONE,
    BELLY_SLIDE,
    HARD_LANDING,
    CATASTROPHIC_CRASH,
}

internal data class AirImpactOutcome(
    val severity: AirImpactSeverity,
    val damageAmount: Float,
    val cooldownTicks: Int,
    val spawnScrapeSparks: Boolean,
    val capBelowWreckDiscard: Boolean,
)

/**
 * 纯无状态空中载具碰撞与水上迫降评估器，不直接依赖 Minecraft `Entity` 或 `Level`，便于 100% 单元测试。
 */
internal object AirImpactClassifier {
    /** An absent tick means this body has never entered water. */
    fun canApplyDitching(tick: Int, previous: Int?): Boolean =
        previous == null || tick - previous >= 4

    private const val GROUND_NORMAL_MIN_Y = 0.45
    private const val UPRIGHT_SLIDE_MIN_Y = 0.55

    private const val SKID_SAFE_IMPACT_MPS = 5.5
    private const val BELLY_SLIDE_START_MPS = 2.8
    private const val BELLY_SLIDE_MAX_SAFE_MPS = 12.5
    private const val DEFAULT_SAFE_IMPACT_MPS = 6.0
    private const val INVERTED_SAFE_IMPACT_MPS = 3.2
    private const val CATASTROPHIC_IMPACT_MPS = 21.0

    fun classifyHullImpact(
        kind: AirCraftKind,
        gearLayout: LandingGearLayout,
        effectiveImpactMps: Double,
        closingSpeedMps: Double,
        contactNormalY: Double,
        chassisUpY: Double,
        gearDeploy: Double,
        maxHealth: Float,
        currentHealth: Float,
        isWreck: Boolean,
        sympatheticDetonated: Boolean,
    ): AirImpactOutcome {
        val safeMaxHealth = maxHealth.coerceAtLeast(1f)
        // 若载具已进入濒毁螺旋状态但尚未触地殉爆，绝不再对其叠加过量碰撞伤害（避免绕过 VehicleEntity.sympatheticDetonated）
        if (isWreck) {
            return AirImpactOutcome(
                severity = AirImpactSeverity.NONE,
                damageAmount = 0f,
                cooldownTicks = 4,
                spawnScrapeSparks = closingSpeedMps > 2.0,
                capBelowWreckDiscard = !sympatheticDetonated,
            )
        }

        val impact = max(0.0, effectiveImpactMps)
        val closing = max(0.0, closingSpeedMps)
        val isGroundContact = contactNormalY >= GROUND_NORMAL_MIN_Y
        val isUpright = chassisUpY >= UPRIGHT_SLIDE_MIN_Y
        val isInvertedOrExtreme = chassisUpY < VehiclePoseGuard.OVERTURN_ENTER_UP_Y

        // 1. 滑撬式直升机、四旋翼无人机与浮空飞艇：正常低速碰触/接地不扣血
        val skidSafe = when (kind) {
            AirCraftKind.AIRSHIP -> 9.0
            AirCraftKind.DRONE, AirCraftKind.FPV_DRONE -> 7.5
            else -> SKID_SAFE_IMPACT_MPS
        }
        if ((gearLayout == LandingGearLayout.SKID && isGroundContact && isUpright && impact <= skidSafe) ||
            (kind == AirCraftKind.AIRSHIP && impact <= skidSafe)
        ) {
            return AirImpactOutcome(
                severity = AirImpactSeverity.NONE,
                damageAmount = 0f,
                cooldownTicks = 0,
                spawnScrapeSparks = false,
                capBelowWreckDiscard = true,
            )
        }

        // 2. D4=A 未放起落架低倾角/低速机腹滑行迫降（仅正立姿态+大致水平地面+中等以内冲击速度）
        val gearRetractedOrMissing = gearLayout == LandingGearLayout.FIXED_WHEEL ||
            (gearLayout == LandingGearLayout.RETRACTABLE_WHEEL && gearDeploy < 0.35)
        if (kind == AirCraftKind.FIXED_WING &&
            gearLayout == LandingGearLayout.RETRACTABLE_WHEEL &&
            gearRetractedOrMissing &&
            isGroundContact &&
            isUpright &&
            impact in BELLY_SLIDE_START_MPS..BELLY_SLIDE_MAX_SAFE_MPS
        ) {
            val ratio = ((impact - BELLY_SLIDE_START_MPS) / (BELLY_SLIDE_MAX_SAFE_MPS - BELLY_SLIDE_START_MPS))
                .coerceIn(0.0, 1.0)
            // 渐进磨损：单次最多扣除约 1.8%~5.5% 最大生命，保留足够时间拖行停下而不是直接秒爆
            val rawScrape = (safeMaxHealth * (0.018 + 0.037 * ratio)).toFloat()
            val clamped = capBeforeWreck(rawScrape, currentHealth, safeMaxHealth, allowIntoWreck = false)
            return AirImpactOutcome(
                severity = AirImpactSeverity.BELLY_SLIDE,
                damageAmount = clamped,
                cooldownTicks = 8,
                spawnScrapeSparks = true,
                capBelowWreckDiscard = true,
            )
        }

        // 3. 普通外壳砸碰阈值检查（正立相对耐摔，翻覆/机背撞地阈值显著降低）
        val threshold = when {
            isInvertedOrExtreme -> INVERTED_SAFE_IMPACT_MPS
            gearLayout == LandingGearLayout.SKID && isGroundContact -> SKID_SAFE_IMPACT_MPS
            else -> DEFAULT_SAFE_IMPACT_MPS
        }
        if (impact <= threshold) {
            return AirImpactOutcome(
                severity = AirImpactSeverity.NONE,
                damageAmount = 0f,
                cooldownTicks = 0,
                spawnScrapeSparks = isGroundContact && closing > 3.5 && gearRetractedOrMissing,
                capBelowWreckDiscard = true,
            )
        }

        // 4. 灾难性撞击 vs 硬着陆重损
        val catastrophic = impact >= CATASTROPHIC_IMPACT_MPS ||
            (isInvertedOrExtreme && impact >= CATASTROPHIC_IMPACT_MPS * 0.58)
        return if (catastrophic) {
            val raw = ((impact - threshold).pow(2) * 0.42).toFloat()
            val maxAllowed = max(safeMaxHealth * 0.95f, raw)
            // 允许重创并把载具推进 isWreck，但始终保护至少留存一点虚血防止直接丢弃跳爆
            val clamped = capBeforeWreck(maxAllowed, currentHealth, safeMaxHealth, allowIntoWreck = true)
            AirImpactOutcome(
                severity = AirImpactSeverity.CATASTROPHIC_CRASH,
                damageAmount = clamped,
                cooldownTicks = 12,
                spawnScrapeSparks = true,
                capBelowWreckDiscard = true,
            )
        } else {
            val raw = ((impact - threshold).pow(2) * 0.28).toFloat()
            val capped = min(raw, safeMaxHealth * 0.35f)
            val clamped = capBeforeWreck(capped, currentHealth, safeMaxHealth, allowIntoWreck = false)
            AirImpactOutcome(
                severity = AirImpactSeverity.HARD_LANDING,
                damageAmount = clamped,
                cooldownTicks = 10,
                spawnScrapeSparks = true,
                capBelowWreckDiscard = true,
            )
        }
    }

    /**
     * 水面迫降渐进伤害与流体减速判定（物理每 4 tick 调用一次，约 0.2 s）。
     */
    fun classifyFluidDitching(
        speedMps: Double,
        maxHealth: Float,
        currentHealth: Float,
        isWreck: Boolean,
        sympatheticDetonated: Boolean,
    ): AirImpactOutcome {
        if (isWreck) {
            return AirImpactOutcome(
                severity = AirImpactSeverity.NONE,
                damageAmount = 0f,
                cooldownTicks = 4,
                spawnScrapeSparks = false,
                capBelowWreckDiscard = !sympatheticDetonated,
            )
        }
        val safeMax = maxHealth.coerceAtLeast(1f)
        val speed = max(0.0, speedMps)
        if (speed <= 7.5) {
            // 极低速水上滑迫：仅按固定微小进水损伤缓慢浸泡，绝不瞬间炸机
            val damage = capBeforeWreck((safeMax * 0.015f).coerceAtLeast(0.5f), currentHealth, safeMax, allowIntoWreck = false)
            return AirImpactOutcome(
                severity = AirImpactSeverity.BELLY_SLIDE,
                damageAmount = damage,
                cooldownTicks = 10,
                spawnScrapeSparks = false,
                capBelowWreckDiscard = true,
            )
        }
        val excess = speed - 7.5
        val raw = (excess * excess * 0.22).toFloat().coerceAtMost(safeMax * 0.30f)
        val severity = if (speed > 26.0) AirImpactSeverity.CATASTROPHIC_CRASH else AirImpactSeverity.HARD_LANDING
        val damage = capBeforeWreck(raw, currentHealth, safeMax, allowIntoWreck = speed > 26.0)
        return AirImpactOutcome(
            severity = severity,
            damageAmount = damage,
            cooldownTicks = 8,
            spawnScrapeSparks = false,
            capBelowWreckDiscard = true,
        )
    }

    private fun capBeforeWreck(
        rawDamage: Float,
        currentHealth: Float,
        maxHealth: Float,
        allowIntoWreck: Boolean,
    ): Float {
        if (rawDamage <= 0f) return 0f
        if (!allowIntoWreck) {
            // 允许压低血量直至接近重伤，但不越过 0 直接进 wreck（除非本来血已几乎归零则打穿进入 wreck）
            if (currentHealth > maxHealth * 0.08f) {
                val maxSafe = (currentHealth - maxHealth * 0.04f).coerceAtLeast(0f)
                return min(rawDamage, maxSafe)
            }
        }
        // 即使允许进入 wreck，也保留在 (-0.5 * maxHealth) 之上，确保下一 tick 的触地殉爆能够触发
        val wreckFloor = -maxHealth * 0.5f
        val maxSafe = (currentHealth - wreckFloor).coerceAtLeast(0f)
        return min(rawDamage, maxSafe)
    }
}
