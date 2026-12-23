package com.atsuishio.superbwarfare.physics

import org.joml.Quaterniond
import org.joml.Vector3d
import kotlin.math.abs

/**
 * 固定炮台与牵引火炮的准入规则与原生材质硬编码标定。
 *
 * 采用精确白名单覆盖全部 10 款内置固定炮台/防空塔/牵引炮；其余轮式、履带、空中、
 * 舰船、残骸和附加模组载具仍走明确的拒绝路径，直到各自完成原生接入。
 * 除整车质量读取载具数据、角速度/限位与初始指向读取炮塔数据、碰撞盒读取 OBB/模型外，
 * 其余物理标定暂留在本文件；是否接入数据驱动及字段形态留待仓库所有者决定。
 */
internal object StaticTurretPhysicsPolicy {
    const val MK42_ID: String = "superbwarfare:mk_42"
    const val BL132_ID: String = "superbwarfare:bl_132"
    const val MLE1934_ID: String = "superbwarfare:mle_1934"
    const val HPJ11_ID: String = "superbwarfare:hpj_11"
    const val LASER_TOWER_ID: String = "superbwarfare:laser_tower"
    const val ANNIHILATOR_ID: String = "superbwarfare:annihilator"
    const val WAVEFORCE_TOWER_ID: String = "superbwarfare:waveforce_tower"
    const val TOW_ID: String = "superbwarfare:tow"
    const val MORTAR_ID: String = "superbwarfare:mortar"
    const val TYPE63_ID: String = "superbwarfare:type_63"

    const val HULL_BONE: String = "obb_body"
    const val TURRET_BONE: String = "obb_turret"
    const val CRADLE_BONE: String = "obb_barrel"
    const val RECOIL_RENDER_BONE: String = "barrel"

    private val ADMITTED_IDS: Set<String> = setOf(
        MK42_ID,
        BL132_ID,
        MLE1934_ID,
        HPJ11_ID,
        LASER_TOWER_ID,
        ANNIHILATOR_ID,
        WAVEFORCE_TOWER_ID,
        TOW_ID,
        MORTAR_ID,
        TYPE63_ID,
    )

    fun admittedIds(): Set<String> = ADMITTED_IDS

    fun admits(registryId: String?): Boolean = registryId != null && registryId in ADMITTED_IDS

    /** 仅单管滑动后坐火炮启用独立的耳轴—炮管滑台关节；多管交替或无后坐武器走三刚体两关节。 */
    fun hasPhysicalRecoilSlide(registryId: String?): Boolean = registryId == MK42_ID

    fun profileFor(registryId: String?, authoredMassTonnes: Float): StaticTurretPhysicsProfile? {
        if (registryId == null || !admits(registryId)) return null
        if (!authoredMassTonnes.isFinite() || authoredMassTonnes <= 0f) return null
        val massKg = VehiclePhysicsUnits.massKg(authoredMassTonnes)
        return when (registryId) {
            MK42_ID -> StaticTurretPhysicsProfile.mk42(massKg)
            TYPE63_ID -> StaticTurretPhysicsProfile.generic(
                vehicleId = registryId,
                massKg = massKg,
                friction = 0.72f,
            )
            else -> StaticTurretPhysicsProfile.generic(
                vehicleId = registryId,
                massKg = massKg,
            )
        }
    }

    private const val BASE_YAW_TORQUE_PER_KG = 200_000f / 61_400f
    private const val BASE_PITCH_TORQUE_PER_KG = 350_000f / 61_400f
    private const val MK42_YAW_TORQUE_NM = 200_000f
    private const val MK42_PITCH_TORQUE_NM = 350_000f

    const val DEFAULT_TURRET_MASS_FRACTION: Float = 0.08f
    const val DEFAULT_BARREL_ASSEMBLY_MASS_FRACTION: Float = 0.02f

    /**
     * 按整车质量与可动件尺度换算偏航/俯仰伺服的最大力矩（N·m）。
     * Mk42 沿用已标定的 200,000 / 350,000 N·m；其余 50 kg～2,774 t 炮台按质量与力臂等比缩放，
     * 避免小质量迫击炮/陶氏因力矩过大炸飞，也避免巨型炮台因力矩不足无法抬管。
     */
    fun resolveServoTorquesNm(
        profile: StaticTurretPhysicsProfile,
        turretReachM: Double,
        barrelReachM: Double,
    ): Pair<Float, Float> {
        if (profile.vehicleId == MK42_ID) {
            return MK42_YAW_TORQUE_NM to MK42_PITCH_TORQUE_NM
        }
        val baseYaw = maxOf(250f, profile.massKg * BASE_YAW_TORQUE_PER_KG)
        val basePitch = maxOf(400f, profile.massKg * BASE_PITCH_TORQUE_PER_KG)
        val turretScale = (turretReachM.coerceAtLeast(0.0) / 2.5).coerceAtLeast(1.0).toFloat()
        val barrelScale = (barrelReachM.coerceAtLeast(0.0) / 2.5).coerceAtLeast(1.0).toFloat()
        return maxOf(250f, baseYaw * turretScale) to maxOf(400f, basePitch * barrelScale)
    }
}

/**
 * 独立耳轴—炮管后坐滑台的静态参数配置；为 null 时表示三刚体两关节装配（无滑台）。
 */
internal data class StaticTurretRecoilConfig(
    /** 俯仰总成质量中分配给耳轴（非后坐段）的比例，其余归后坐炮管。 */
    val trunnionShareOfPitchAssembly: Float = 0.30f,
    val recoilBone: String = StaticTurretPhysicsPolicy.RECOIL_RENDER_BONE,
    val maxStrokeM: Float = 0.55f,
    val stiffnessNPerM: Float = 360_000f,
    val dampingNsPerM: Float = 38_000f,
) {
    init {
        require(trunnionShareOfPitchAssembly.isFinite() && trunnionShareOfPitchAssembly > 0f && trunnionShareOfPitchAssembly < 1f)
        require(recoilBone.isNotBlank())
        require(maxStrokeM.isFinite() && maxStrokeM > 0f)
        require(stiffnessNPerM.isFinite() && stiffnessNPerM > 0f)
        require(dampingNsPerM.isFinite() && dampingNsPerM >= 0f)
    }
}

/**
 * 某型固定炮台的高层载具级物理规格（仅保留因车型而异的属性）。
 * 阻尼、弹性、休眠阈值与 CCD 等求解器底层参数固定在 [VehicleBody] 内部，不作为车型配置暴露。
 */
internal data class StaticTurretPhysicsProfile(
    val vehicleId: String,
    val massKg: Float,
    val friction: Float = DEFAULT_FRICTION,
    /** 非空时启用四刚体三关节独立后坐滑台。 */
    val recoilConfig: StaticTurretRecoilConfig? = null,
) {
    val turretMassFraction: Float get() = StaticTurretPhysicsPolicy.DEFAULT_TURRET_MASS_FRACTION

    val trunnionMassFraction: Float
        get() = recoilConfig?.let {
            StaticTurretPhysicsPolicy.DEFAULT_BARREL_ASSEMBLY_MASS_FRACTION * it.trunnionShareOfPitchAssembly
        } ?: 0f

    val barrelMassFraction: Float
        get() = StaticTurretPhysicsPolicy.DEFAULT_BARREL_ASSEMBLY_MASS_FRACTION - trunnionMassFraction

    val recoilMaxStrokeM: Float get() = recoilConfig?.maxStrokeM ?: 0f
    val recoilStiffnessNPerM: Float get() = recoilConfig?.stiffnessNPerM ?: 0f
    val recoilDampingNsPerM: Float get() = recoilConfig?.dampingNsPerM ?: 0f

    init {
        require(vehicleId.isNotBlank())
        require(massKg.isFinite() && massKg > 0f)
        require(friction.isFinite() && friction >= 0f)
    }

    companion object {
        const val DEFAULT_FRICTION: Float = 1.2f

        fun mk42(massKg: Float): StaticTurretPhysicsProfile? {
            if (!massKg.isFinite() || massKg <= 0f) return null
            return StaticTurretPhysicsProfile(
                vehicleId = StaticTurretPhysicsPolicy.MK42_ID,
                massKg = massKg,
                friction = DEFAULT_FRICTION,
                recoilConfig = StaticTurretRecoilConfig(),
            )
        }

        /** 其余固定炮台/防空塔/牵引炮的通用三刚体规格。 */
        fun generic(
            vehicleId: String,
            massKg: Float,
            friction: Float = DEFAULT_FRICTION,
        ): StaticTurretPhysicsProfile? {
            if (vehicleId.isBlank() || !massKg.isFinite() || massKg <= 0f) return null
            if (!friction.isFinite() || friction < 0f) return null
            return StaticTurretPhysicsProfile(
                vehicleId = vehicleId,
                massKg = massKg,
                friction = friction,
                recoilConfig = null,
            )
        }
    }
}

/** 独立耳轴与滑台计划；仅在四刚体后坐滑台装配中存在。 */
internal data class NativeRecoilSlidePlan(
    val trunnion: NativeHullPlan,
    val recoilBone: String,
    val maxStrokeM: Float,
    val stiffnessNPerM: Float,
    val dampingNsPerM: Float,
)

/**
 * 固定炮台原生装配的静态计划：车体、偏航炮塔、俯仰炮管（及可选独立耳轴），
 * 偏航、俯仰（及可选后坐滑台）关节的枢轴/限位，以及原生旋转伺服参数。
 *
 * 所有刚体的质量按显式比例拆分，总和与 [StaticTurretPhysicsProfile.massKg] 守恒。
 * 坐标均为载具数据/OBB 坐标系中的绑定姿态位置。
 */
internal data class NativeTurretMountPlan(
    val hull: NativeHullPlan,
    val turret: NativeHullPlan,
    val barrel: NativeHullPlan,
    val yawPivot: Vector3d,
    val pitchPivot: Vector3d,
    /** null 表示连续偏航，没有机械端限位。 */
    val yawLowerRad: Float?,
    val yawUpperRad: Float?,
    val pitchLowerRad: Float,
    val pitchUpperRad: Float,
    val initialYawRad: Float,
    val initialPitchRad: Float,
    val yawMaxRateRadPerS: Float,
    val pitchMaxRateRadPerS: Float,
    val yawMaxTorqueNm: Float,
    val pitchMaxTorqueNm: Float,
    val recoil: NativeRecoilSlidePlan? = null,
    /** 无人控制时是否保持伺服自锁；false 时关闭旋转电机，改由关节自带粘性阻尼约束自由摆动。 */
    val unmannedLock: Boolean = true,
    /** 无人自由摆动时偏航关节的粘性阻尼系数（N·m·s/rad）。 */
    val freeYawDampingNmsPerRad: Float = 0f,
    /** 无人自由摆动时俯仰关节的粘性阻尼系数（N·m·s/rad）。 */
    val freePitchDampingNmsPerRad: Float = 0f,
) {
    val trunnion: NativeHullPlan? get() = recoil?.trunnion
    val pitchBody: NativeHullPlan get() = recoil?.trunnion ?: barrel
    val hasRecoilSlide: Boolean get() = recoil != null
    val bodyCount: Int get() = if (recoil != null) 4 else 3
    val jointCount: Int get() = if (recoil != null) 3 else 2
    val recoilBone: String get() = recoil?.recoilBone ?: ""
    val recoilMaxStrokeM: Float get() = recoil?.maxStrokeM ?: 0f
    val recoilStiffnessNPerM: Float get() = recoil?.stiffnessNPerM ?: 0f
    val recoilDampingNsPerM: Float get() = recoil?.dampingNsPerM ?: 0f
    val totalMassKg: Float
        get() = hull.massKg + turret.massKg + (recoil?.trunnion?.massKg ?: 0f) + barrel.massKg
    val allBoxes: List<NativeHullBox>
        get() = buildList {
            addAll(hull.boxes)
            addAll(turret.boxes)
            recoil?.trunnion?.boxes?.let(::addAll)
            addAll(barrel.boxes)
        }

    companion object {
        /**
         * 由三组（无滑台）或四组（带独立耳轴滑台）绑定盒体与模型派生的枢轴创建计划。
         * 任何一个必需部件缺失、退化或参数非有限都返回 null，由调用方走既有拒绝路径。
         */
        fun fromBindBoxes(
            hullBoxes: List<NativeHullBox>,
            turretBoxes: List<NativeHullBox>,
            trunnionBoxes: List<NativeHullBox>? = null,
            barrelBoxes: List<NativeHullBox>,
            totalMassKg: Float,
            yawPivot: Vector3d,
            pitchPivot: Vector3d,
            yawRangeDeg: Pair<Float, Float>?,
            pitchRangeDeg: Pair<Float, Float>,
            initialYawDeg: Float,
            initialPitchDeg: Float,
            yawTurnDegPerTick: Float,
            pitchTurnDegPerTick: Float,
            yawMaxTorqueNm: Float,
            pitchMaxTorqueNm: Float,
            turretMassFraction: Float = 0.08f,
            trunnionMassFraction: Float = if (trunnionBoxes != null) 0.006f else 0f,
            barrelMassFraction: Float = if (trunnionBoxes != null) 0.014f else 0.02f,
            recoilBone: String = StaticTurretPhysicsPolicy.RECOIL_RENDER_BONE,
            recoilMaxStrokeM: Float = 0.55f,
            recoilStiffnessNPerM: Float = 360_000f,
            recoilDampingNsPerM: Float = 38_000f,
            unmannedLock: Boolean = true,
        ): NativeTurretMountPlan? {
            if (!totalMassKg.isFinite() || totalMassKg <= 0f) return null
            if (!yawPivot.isFinite || !pitchPivot.isFinite) return null
            if (!initialYawDeg.isFinite() || !initialPitchDeg.isFinite()) return null
            if (yawTurnDegPerTick <= 0f || pitchTurnDegPerTick <= 0f ||
                !yawTurnDegPerTick.isFinite() || !pitchTurnDegPerTick.isFinite()
            ) return null
            if (yawMaxTorqueNm <= 0f || pitchMaxTorqueNm <= 0f ||
                !yawMaxTorqueNm.isFinite() || !pitchMaxTorqueNm.isFinite()
            ) return null
            val hasSlide = trunnionBoxes != null
            if (!(turretMassFraction > 0f) || !(barrelMassFraction > 0f) ||
                !turretMassFraction.isFinite() || !trunnionMassFraction.isFinite() || !barrelMassFraction.isFinite()
            ) return null
            if (hasSlide) {
                if (!(trunnionMassFraction > 0f)) return null
                if (recoilBone.isBlank() || !recoilMaxStrokeM.isFinite() || recoilMaxStrokeM <= 0f ||
                    !recoilStiffnessNPerM.isFinite() || recoilStiffnessNPerM <= 0f ||
                    !recoilDampingNsPerM.isFinite() || recoilDampingNsPerM < 0f
                ) return null
            } else if (trunnionMassFraction != 0f) {
                return null
            }
            if (turretMassFraction + trunnionMassFraction + barrelMassFraction >= 1f) return null
            if (pitchRangeDeg.first > pitchRangeDeg.second ||
                !pitchRangeDeg.first.isFinite() || !pitchRangeDeg.second.isFinite()
            ) return null

            // 先以质量 1 生成只保留可用盒体的布局，再按显式比例把总质量分给各刚体。
            val hullShape = NativeHullPlan.fromBindBoxes(hullBoxes, 1f) ?: return null
            val turretShape = NativeHullPlan.fromBindBoxes(turretBoxes, 1f) ?: return null
            val trunnionShape = if (hasSlide) {
                NativeHullPlan.fromBindBoxes(trunnionBoxes!!, 1f) ?: return null
            } else null
            val barrelShape = NativeHullPlan.fromBindBoxes(barrelBoxes, 1f) ?: return null

            val turretMassKg = totalMassKg * turretMassFraction
            val trunnionMassKg = if (hasSlide) totalMassKg * trunnionMassFraction else 0f
            val barrelMassKg = totalMassKg * barrelMassFraction
            val hullMassKg = totalMassKg - turretMassKg - trunnionMassKg - barrelMassKg
            if (!(turretMassKg > 0f) || !(barrelMassKg > 0f) || !(hullMassKg > 0f)) return null
            if (hasSlide && !(trunnionMassKg > 0f)) return null

            val yawLower: Float?
            val yawUpper: Float?
            if (yawRangeDeg == null) {
                yawLower = null
                yawUpper = null
            } else {
                val lo = yawRangeDeg.first
                val hi = yawRangeDeg.second
                if (!lo.isFinite() || !hi.isFinite() || lo > hi) return null
                yawLower = Math.toRadians(lo.toDouble()).toFloat()
                yawUpper = Math.toRadians(hi.toDouble()).toFloat()
            }
            val pitchLower = Math.toRadians(pitchRangeDeg.first.toDouble()).toFloat()
            val pitchUpper = Math.toRadians(pitchRangeDeg.second.toDouble()).toFloat()
            val clampedInitialPitch = Math.toRadians(initialPitchDeg.toDouble()).toFloat()
                .coerceIn(pitchLower, pitchUpper)
            val rawInitialYaw = Math.toRadians(initialYawDeg.toDouble()).toFloat()
            val clampedInitialYaw = if (yawLower != null && yawUpper != null) {
                rawInitialYaw.coerceIn(yawLower, yawUpper)
            } else {
                rawInitialYaw
            }

            val recoilPlan = if (trunnionShape != null) {
                NativeRecoilSlidePlan(
                    trunnion = trunnionShape.copy(massKg = trunnionMassKg),
                    recoilBone = recoilBone,
                    maxStrokeM = recoilMaxStrokeM,
                    stiffnessNPerM = recoilStiffnessNPerM,
                    dampingNsPerM = recoilDampingNsPerM,
                )
            } else null

            val resolvedTurret = turretShape.copy(massKg = turretMassKg)
            val rawBarrel = barrelShape.copy(massKg = barrelMassKg)
            val resolvedBarrel = if (!unmannedLock && recoilPlan == null) {
                balancePartAtPivot(rawBarrel, pitchPivot)
            } else {
                rawBarrel
            }
            val (freeYawDamping, freePitchDamping) = if (unmannedLock) {
                0f to 0f
            } else {
                computeFreeJointDampingNmsPerRad(resolvedTurret, resolvedBarrel, yawPivot, pitchPivot)
            }

            return NativeTurretMountPlan(
                hull = hullShape.copy(massKg = hullMassKg),
                turret = resolvedTurret,
                barrel = resolvedBarrel,
                yawPivot = yawPivot,
                pitchPivot = pitchPivot,
                yawLowerRad = yawLower,
                yawUpperRad = yawUpper,
                pitchLowerRad = pitchLower,
                pitchUpperRad = pitchUpper,
                initialYawRad = clampedInitialYaw,
                initialPitchRad = clampedInitialPitch,
                // 数据 TurnSpeed 的单位是度/游戏 tick。
                yawMaxRateRadPerS = Math.toRadians(yawTurnDegPerTick.toDouble() * 20.0).toFloat(),
                pitchMaxRateRadPerS = Math.toRadians(pitchTurnDegPerTick.toDouble() * 20.0).toFloat(),
                yawMaxTorqueNm = yawMaxTorqueNm,
                pitchMaxTorqueNm = pitchMaxTorqueNm,
                recoil = recoilPlan,
                unmannedLock = unmannedLock,
                freeYawDampingNmsPerRad = freeYawDamping,
                freePitchDampingNmsPerRad = freePitchDamping,
            )
        }

        /**
         * 由已经确定质量与质心的车体、偏航炮塔、俯仰炮管（及可选耳轴滑台）直接拼装炮塔挂载计划，
         * 供轮式/履带等带行走机构的复合载具复用，使车体质心与总质量严格闭环。
         */
        fun fromResolvedParts(
            hull: NativeHullPlan,
            turret: NativeHullPlan,
            barrel: NativeHullPlan,
            yawPivot: Vector3d,
            pitchPivot: Vector3d,
            yawRangeDeg: Pair<Float, Float>?,
            pitchRangeDeg: Pair<Float, Float>,
            initialYawDeg: Float,
            initialPitchDeg: Float,
            yawTurnDegPerTick: Float,
            pitchTurnDegPerTick: Float,
            yawMaxTorqueNm: Float,
            pitchMaxTorqueNm: Float,
            recoil: NativeRecoilSlidePlan? = null,
            unmannedLock: Boolean = true,
        ): NativeTurretMountPlan? {
            if (!yawPivot.isFinite || !pitchPivot.isFinite) return null
            if (!initialYawDeg.isFinite() || !initialPitchDeg.isFinite()) return null
            if (yawTurnDegPerTick <= 0f || pitchTurnDegPerTick <= 0f ||
                !yawTurnDegPerTick.isFinite() || !pitchTurnDegPerTick.isFinite()
            ) return null
            if (yawMaxTorqueNm <= 0f || pitchMaxTorqueNm <= 0f ||
                !yawMaxTorqueNm.isFinite() || !pitchMaxTorqueNm.isFinite()
            ) return null
            if (pitchRangeDeg.first > pitchRangeDeg.second ||
                !pitchRangeDeg.first.isFinite() || !pitchRangeDeg.second.isFinite()
            ) return null

            val yawLower: Float?
            val yawUpper: Float?
            if (yawRangeDeg == null) {
                yawLower = null
                yawUpper = null
            } else {
                val lo = yawRangeDeg.first
                val hi = yawRangeDeg.second
                if (!lo.isFinite() || !hi.isFinite() || lo > hi) return null
                yawLower = Math.toRadians(lo.toDouble()).toFloat()
                yawUpper = Math.toRadians(hi.toDouble()).toFloat()
            }
            val pitchLower = Math.toRadians(pitchRangeDeg.first.toDouble()).toFloat()
            val pitchUpper = Math.toRadians(pitchRangeDeg.second.toDouble()).toFloat()
            val clampedInitialPitch = Math.toRadians(initialPitchDeg.toDouble()).toFloat()
                .coerceIn(pitchLower, pitchUpper)
            val rawInitialYaw = Math.toRadians(initialYawDeg.toDouble()).toFloat()
            val clampedInitialYaw = if (yawLower != null && yawUpper != null) {
                rawInitialYaw.coerceIn(yawLower, yawUpper)
            } else {
                rawInitialYaw
            }

            val resolvedBarrel = if (!unmannedLock && recoil == null) {
                balancePartAtPivot(barrel, pitchPivot)
            } else {
                barrel
            }
            val (freeYawDamping, freePitchDamping) = if (unmannedLock) {
                0f to 0f
            } else {
                computeFreeJointDampingNmsPerRad(turret, resolvedBarrel, yawPivot, pitchPivot)
            }

            return NativeTurretMountPlan(
                hull = hull,
                turret = turret,
                barrel = resolvedBarrel,
                yawPivot = yawPivot,
                pitchPivot = pitchPivot,
                yawLowerRad = yawLower,
                yawUpperRad = yawUpper,
                pitchLowerRad = pitchLower,
                pitchUpperRad = pitchUpper,
                initialYawRad = clampedInitialYaw,
                initialPitchRad = clampedInitialPitch,
                yawMaxRateRadPerS = Math.toRadians(yawTurnDegPerTick.toDouble() * 20.0).toFloat(),
                pitchMaxRateRadPerS = Math.toRadians(pitchTurnDegPerTick.toDouble() * 20.0).toFloat(),
                yawMaxTorqueNm = yawMaxTorqueNm,
                pitchMaxTorqueNm = pitchMaxTorqueNm,
                recoil = recoil,
                unmannedLock = unmannedLock,
                freeYawDampingNmsPerRad = freeYawDamping,
                freePitchDampingNmsPerRad = freePitchDamping,
            )
        }

        private const val FREE_YAW_DECAY_PER_S = 0.40
        private const val FREE_PITCH_DECAY_PER_S = 0.65
        private const val MIN_FREE_JOINT_DAMPING = 0.2f

        /**
         * 将无自锁俯仰炮械的刚体质心配平到耳轴枢轴处，保留全部真实碰撞盒几何与转动惯量，
         * 避免枪身碰撞盒高出立柱枢轴时在平地静止状态下像倒摆一样自行翘起顶死仰角限位。
         */
        internal fun balancePartAtPivot(part: NativeHullPlan, pivot: Vector3d): NativeHullPlan {
            val balancedCom = Vector3d(pivot)
            val radius = part.boxes.maxOfOrNull { it.center.distance(balancedCom) + it.halfExtents.length() }
                ?.takeIf { it.isFinite() && it > 0.0 } ?: part.boundingRadius
            return part.copy(massCenter = balancedCom, boundingRadius = radius)
        }

        /**
         * 按偏航/俯仰部件围绕枢轴的等效转动惯量自动标定无人自由态的关节粘性阻尼系数（N·m·s/rad）。
         */
        internal fun computeFreeJointDampingNmsPerRad(
            turret: NativeHullPlan,
            barrel: NativeHullPlan,
            yawPivot: Vector3d,
            pitchPivot: Vector3d,
        ): Pair<Float, Float> {
            fun axisInertia(part: NativeHullPlan, pivot: Vector3d, aboutX: Boolean): Double {
                val volumes = part.boxes.map { 8.0 * it.halfExtents.x * it.halfExtents.y * it.halfExtents.z }
                val totalVol = volumes.sum()
                if (!(totalVol > 0.0) || !totalVol.isFinite()) return 1.0
                var inertia = 0.0
                for (i in part.boxes.indices) {
                    val box = part.boxes[i]
                    val m = part.massKg.toDouble() * (volumes[i] / totalVol)
                    val hx = box.halfExtents.x
                    val hy = box.halfExtents.y
                    val hz = box.halfExtents.z
                    val dx = box.center.x - pivot.x
                    val dy = box.center.y - pivot.y
                    val dz = box.center.z - pivot.z
                    inertia += if (aboutX) {
                        m * ((hy * hy + hz * hz) / 3.0 + dy * dy + dz * dz)
                    } else {
                        m * ((hx * hx + hz * hz) / 3.0 + dx * dx + dz * dz)
                    }
                }
                return inertia.coerceAtLeast(0.2)
            }
            val yawInertia = axisInertia(turret, yawPivot, aboutX = false) +
                axisInertia(barrel, yawPivot, aboutX = false)
            val pitchInertia = axisInertia(barrel, pitchPivot, aboutX = true)
            val yawDamping = (yawInertia * FREE_YAW_DECAY_PER_S).toFloat().coerceAtLeast(MIN_FREE_JOINT_DAMPING)
            val pitchDamping = (pitchInertia * FREE_PITCH_DECAY_PER_S).toFloat().coerceAtLeast(MIN_FREE_JOINT_DAMPING)
            return yawDamping to pitchDamping
        }
    }
}

/** 载具局部坐标系下各刚体在初始关节角（含非零初始俯仰/偏航）时的质心位置与局部旋转。 */
internal data class InitialPartPose(
    val centerLocal: Vector3d,
    val rotationLocal: Quaterniond,
)

internal data class InitialTurretMountPoses(
    val hull: InitialPartPose,
    val turret: InitialPartPose,
    val trunnion: InitialPartPose?,
    val barrel: InitialPartPose,
)

/**
 * 将绑定姿态下的炮塔、耳轴和炮管绕各自关节枢轴旋转到初始偏航/俯仰角，
 * 确保迫击炮（默认仰角 -70°）等非零初角炮台在首步就落在关节限位内，不产生初始限位弹跳。
 *
 * 若为炮塔叠炮塔/遥控武器站，传入父炮塔的绑定质心 [parentBindCenter] 与初始位姿 [parentInitialPose]，
 * 子炮塔所有部件会先相对父炮塔转动，再叠加到父炮塔的初始旋转和位置上。
 */
internal fun computeInitialTurretMountPoses(
    mount: NativeTurretMountPlan,
    parentBindCenter: Vector3d? = null,
    parentInitialPose: InitialPartPose? = null,
): InitialTurretMountPoses {
    val qYaw = Quaterniond().rotateY(mount.initialYawRad.toDouble())
    val qPitch = Quaterniond().rotateX(mount.initialPitchRad.toDouble())
    val qBarrel = Quaterniond(qYaw).mul(qPitch).normalize()

    val turretOffset = Vector3d(mount.turret.massCenter).sub(mount.yawPivot)
    val turretCenter = Vector3d(mount.yawPivot).add(qYaw.transform(turretOffset))

    val pitchPivotOffset = Vector3d(mount.pitchPivot).sub(mount.yawPivot)
    val pitchPivotAfterYaw = Vector3d(mount.yawPivot).add(qYaw.transform(pitchPivotOffset))

    val trunnionPose = mount.recoil?.trunnion?.let { trunnion ->
        val offset = Vector3d(trunnion.massCenter).sub(mount.pitchPivot)
        InitialPartPose(
            centerLocal = Vector3d(pitchPivotAfterYaw).add(qBarrel.transform(offset)),
            rotationLocal = Quaterniond(qBarrel),
        )
    }

    val barrelOffset = Vector3d(mount.barrel.massCenter).sub(mount.pitchPivot)
    val barrelCenter = Vector3d(pitchPivotAfterYaw).add(qBarrel.transform(barrelOffset))

    fun composeWithParent(pose: InitialPartPose): InitialPartPose {
        if (parentBindCenter == null || parentInitialPose == null) return pose
        val rel = Vector3d(pose.centerLocal).sub(parentBindCenter)
        val composedCenter = Vector3d(parentInitialPose.centerLocal).add(parentInitialPose.rotationLocal.transform(rel))
        val composedRot = Quaterniond(parentInitialPose.rotationLocal).mul(pose.rotationLocal).normalize()
        return InitialPartPose(composedCenter, composedRot)
    }

    return InitialTurretMountPoses(
        hull = InitialPartPose(Vector3d(mount.hull.massCenter), Quaterniond()),
        turret = composeWithParent(InitialPartPose(turretCenter, qYaw)),
        trunnion = trunnionPose?.let(::composeWithParent),
        barrel = composeWithParent(InitialPartPose(barrelCenter, qBarrel)),
    )
}

/**
 * Mk42 的 `obb_barrel` 绑定盒同时涵盖俯仰摇架和管身：把纵向尺寸较短的耳轴段留给
 * 俯仰刚体，其余较长的管身盒全部归后坐炮管。资产仍只有该骨骼与两个盒，不要求修改模型。
 * 输入不足两个盒时返回 null，由装配直接拒绝。
 */
internal fun splitBarrelAssemblyBoxes(
    boxes: List<NativeHullBox>,
): Pair<List<NativeHullBox>, List<NativeHullBox>>? {
    if (boxes.size < 2) return null
    var trunnionIndex = 0
    for (i in 1 until boxes.size) {
        if (boxes[i].halfExtents.z < boxes[trunnionIndex].halfExtents.z) trunnionIndex = i
    }
    val trunnion = boxes[trunnionIndex]
    val barrel = boxes.filterIndexed { index, _ -> index != trunnionIndex }
    if (barrel.isEmpty()) return null
    return listOf(trunnion) to barrel
}

/**
 * 载具根/OBB 坐标系中一个已建模的碰撞盒，已换算为方块单位。它是纯数据，
 * 因此无需启动 Minecraft 或加载原生 Bullet 也能测试复合形状布局。
 */
internal data class NativeHullBox(
    val center: Vector3d,
    val halfExtents: Vector3d,
    val rotation: Quaterniond,
) {
    init {
        require(center.isFinite && halfExtents.isFinite && rotation.isFinite)
        require(rotation.lengthSquared() > 1.0e-12)
        require(halfExtents.x > 0.0 && halfExtents.y > 0.0 && halfExtents.z > 0.0)
    }
}

/**
 * 原生壳体复合形状的不可变局部布局。
 *
 * Bullet 将刚体的变换原点视为质心，因此原生原点保持在壳体各盒体的体积加权质心，
 * 而非 Minecraft 实体的脚点。子盒体以 [massCenter] 重新居中；发布/读取位姿时
 * 再应用固定的刚体↔根原点偏移。
 */
internal data class NativeHullPlan(
    val boxes: List<NativeHullBox>,
    val massCenter: Vector3d,
    val massKg: Float,
    /** 围绕 [massCenter] 的保守包围半径，用于地形预热。 */
    val boundingRadius: Double,
) {
    companion object {
        private const val MIN_EXTENT = 1.0e-3

        fun fromBindBoxes(boxes: List<NativeHullBox>, massKg: Float): NativeHullPlan? {
            if (boxes.isEmpty() || !massKg.isFinite() || massKg <= 0f) return null
            val usable = boxes.filter {
                it.halfExtents.x > MIN_EXTENT && it.halfExtents.y > MIN_EXTENT && it.halfExtents.z > MIN_EXTENT
            }
            if (usable.isEmpty()) return null

            var totalVolume = 0.0
            var cx = 0.0
            var cy = 0.0
            var cz = 0.0
            for (box in usable) {
                val h = box.halfExtents
                val volume = 8.0 * h.x * h.y * h.z
                totalVolume += volume
                cx += volume * box.center.x
                cy += volume * box.center.y
                cz += volume * box.center.z
            }
            if (!totalVolume.isFinite() || totalVolume <= 0.0) return null
            val center = Vector3d(cx / totalVolume, cy / totalVolume, cz / totalVolume)
            if (!center.isFinite) return null

            var radius = 0.0
            for (box in usable) {
                val reach = box.center.distance(center) + box.halfExtents.length()
                if (!reach.isFinite()) return null
                if (reach > radius) radius = reach
            }
            if (!radius.isFinite() || radius <= 0.0 || abs(radius) > 128.0) return null
            return NativeHullPlan(
                boxes = usable,
                massCenter = center,
                massKg = massKg,
                boundingRadius = radius,
            )
        }
    }
}
