package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelSide
import com.atsuishio.superbwarfare.physics.ground.CornerSuspensionDefaults
import com.atsuishio.superbwarfare.physics.ground.GroundSuspensionResolver
import com.atsuishio.superbwarfare.physics.ground.GroundTransmissionConfig
import com.atsuishio.superbwarfare.physics.ground.GroundTransmissionResolver
import com.atsuishio.superbwarfare.physics.ground.ResolvedCornerSuspension
import com.atsuishio.superbwarfare.physics.ground.ResolvedGroundTransmissionSpec
import com.atsuishio.superbwarfare.physics.ground.SuspensionPartConfig
import com.atsuishio.superbwarfare.physics.ground.WheelDrive
import com.atsuishio.superbwarfare.physics.wheeled.SteeringGeometry
import com.atsuishio.superbwarfare.physics.wheeled.WheelPlanPoint
import com.atsuishio.superbwarfare.physics.wheeled.staticWheelLoads
import org.joml.Vector3d
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * 轮式载具的原生 Spark 准入白名单与材质标定。
 *
 * 已覆盖全部内置轮式载具（民用/武装皮卡、LAV-150/LAV-25/LAV-AD、卡车、FH-77BW、轮椅与载具组装台）。
 */
internal object WheeledPhysicsPolicy {
    const val SODAYO_PICK_UP_ID: String = "superbwarfare:sodayo_pick_up"
    const val SODAYO_PICK_UP_HMG_ID: String = "superbwarfare:sodayo_pick_up_hmg"
    const val SODAYO_PICK_UP_ROCKET_ID: String = "superbwarfare:sodayo_pick_up_rocket"
    const val SODAYO_PICK_UP_TOW_ID: String = "superbwarfare:sodayo_pick_up_tow"
    const val LAV_150_ID: String = "superbwarfare:lav_150"
    const val LAV_25_ID: String = "superbwarfare:lav_25"
    const val LAV_AD_ID: String = "superbwarfare:lav_ad"
    const val TRUCK_ID: String = "superbwarfare:truck"
    const val FH_77BW_ID: String = "superbwarfare:fh_77bw"
    const val WHEEL_CHAIR_ID: String = "superbwarfare:wheel_chair"
    const val VEHICLE_ASSEMBLING_TABLE_ID: String = "superbwarfare:vehicle_assembling_table"

    /** 车载主武器站/主炮塔总成占整车质量的比例（偏航座 4% + 俯仰炮械 2%）。 */
    const val MOUNTED_TURRET_MASS_FRACTION: Float = 0.04f
    const val MOUNTED_BARREL_MASS_FRACTION: Float = 0.02f

    /** 车载副炮塔/遥控武器站占整车质量的比例（偏航座 1% + 俯仰枪械 0.5%）。 */
    const val SECONDARY_TURRET_MASS_FRACTION: Float = 0.01f
    const val SECONDARY_BARREL_MASS_FRACTION: Float = 0.005f

    private val ADMITTED_IDS: Set<String> = setOf(
        SODAYO_PICK_UP_ID,
        SODAYO_PICK_UP_HMG_ID,
        SODAYO_PICK_UP_ROCKET_ID,
        SODAYO_PICK_UP_TOW_ID,
        LAV_150_ID,
        LAV_25_ID,
        LAV_AD_ID,
        TRUCK_ID,
        FH_77BW_ID,
        WHEEL_CHAIR_ID,
        VEHICLE_ASSEMBLING_TABLE_ID,
    )

    fun admittedIds(): Set<String> = ADMITTED_IDS

    fun admits(registryId: String?): Boolean = registryId != null && registryId in ADMITTED_IDS

    fun profileFor(registryId: String?, authoredMassTonnes: Float): WheeledPhysicsProfile? {
        if (registryId == null || !admits(registryId)) return null
        if (!authoredMassTonnes.isFinite() || authoredMassTonnes <= 0f) return null
        val massKg = VehiclePhysicsUnits.massKg(authoredMassTonnes)
        return when (registryId) {
            WHEEL_CHAIR_ID, VEHICLE_ASSEMBLING_TABLE_ID -> WheeledPhysicsProfile(
                vehicleId = registryId,
                massKg = massKg,
                stepHeightM = WheeledPhysicsProfile.WHEEL_CHAIR_STEP_HEIGHT_M,
                wheelChair = true,
            )
            else -> WheeledPhysicsProfile.standard(registryId, massKg)
        }
    }

    /**
     * 按车载炮塔/炮械刚体质量与力臂换算旋转伺服最大力矩（N·m）。
     * 与固定炮台不同，车载底盘坐落在弹性悬挂上，力矩按炮塔自身质量缩放既能顶住行驶颠簸与坡道重力，
     * 又能避免炮管碰障时把轻型车体掀翻。
     */
    fun resolveMountedTurretServoTorquesNm(
        turretMassKg: Float,
        barrelMassKg: Float,
        turretReachM: Double,
        barrelReachM: Double,
    ): Pair<Float, Float> {
        val turretScale = (turretReachM.coerceAtLeast(0.0) / 1.5).coerceAtLeast(1.0).toFloat()
        val barrelScale = (barrelReachM.coerceAtLeast(0.0) / 1.5).coerceAtLeast(1.0).toFloat()
        val yawTorque = maxOf(350f, turretMassKg * 45f * turretScale)
        val pitchTorque = maxOf(450f, barrelMassKg * 120f * barrelScale)
        return yawTorque to pitchTorque
    }
}

/**
 * 某型轮式载具的高层载具级物理规格（仅保留载具 JSON 暂无且因车型而异的属性）。
 * 悬挂/转向/轮重比/轮胎摩擦等车辆参数直接从 [VehiclePhysicsSettings] 读取；
 * 阻尼、休眠阈值、CCD、抬升垫侵入上限等求解器底层参数固定在运行时内部，不作为车型配置暴露。
 */
internal data class WheeledPhysicsProfile(
    val vehicleId: String,
    val massKg: Float,
    /** 允许平滑攀爬的最大台阶高度（米）；超出该高度的立面由 `ClimbWall` 水平阻挡。 */
    val stepHeightM: Float = DEFAULT_STEP_HEIGHT_M,
    /** 是否为轮椅类轻型电驱跳跃/自平衡载具。 */
    val wheelChair: Boolean = false,
) {
    init {
        require(vehicleId.isNotBlank())
        require(massKg.isFinite() && massKg > 0f)
        require(stepHeightM.isFinite() && stepHeightM >= 0f)
    }

    companion object {
        const val DEFAULT_STEP_HEIGHT_M: Float = 2.05f
        const val WHEEL_CHAIR_STEP_HEIGHT_M: Float = 1.05f

        fun standard(vehicleId: String, massKg: Float): WheeledPhysicsProfile? {
            if (vehicleId.isBlank() || !massKg.isFinite() || massKg <= 0f) return null
            return WheeledPhysicsProfile(
                vehicleId = vehicleId,
                massKg = massKg,
            )
        }

        fun sodayoPickUp(massKg: Float): WheeledPhysicsProfile? =
            standard(WheeledPhysicsPolicy.SODAYO_PICK_UP_ID, massKg)
    }
}

/** 单个车轮刚体与对应悬挂/转向/驱动关节的不可变规划。 */
internal data class NativeWheelPlan(
    /** 同侧从前向后的序号（0 为最前轮），与渲染器 `wheelL0Turn`/`wheelL1` 约定一致。 */
    val index: Int,
    val side: WheelSide,
    val name: String,
    /** 轮心在载具根坐标系（脚底 y=0）中的绑定姿态位置（米）。 */
    val hubLocal: Vector3d,
    val radiusM: Float,
    val halfWidthM: Float,
    val massKg: Float,
    val steerable: Boolean,
    val driven: Boolean,
    val staticLoadN: Double,
    val suspension: ResolvedCornerSuspension,
)

/**
 * 单个轮式载具的原生多体装配规划：1 个车体刚体 + N 个独立车轮刚体 + N 个原生 `New6Dof` 悬挂/转向/滚动关节。
 *
 * 所有刚体质量严格守恒于 [WheeledPhysicsProfile.massKg]。
 * 坐标均采用载具根坐标系（实体脚底原点 y=0，+X 左，+Y 上，+Z 前）。
 */
internal data class NativeWheeledPlan(
    val hull: NativeHullPlan,
    val wheels: List<NativeWheelPlan>,
    val steeringGeometry: SteeringGeometry?,
    val transmissionSpec: ResolvedGroundTransmissionSpec,
    val hullFriction: Float,
    val wheelFriction: Float,
    val maxSteerRad: Float,
    val gravity: Double = 9.81,
    val wheelChair: Boolean = false,
) {
    val bodyCount: Int get() = 1 + wheels.size
    val jointCount: Int get() = wheels.size
    val totalMassKg: Float get() = hull.massKg + wheels.sumOf { it.massKg.toDouble() }.toFloat()

    companion object {
        /**
         * 从纯几何数据与载具 [VehiclePhysicsSettings] 构造轮式载具原生装配计划；
         * 任一必需部件缺失或参数非法时返回 null。
         *
         * @param hullBoxes 车体与发动机等非车轮 OBB 盒体（载具根坐标系）
         * @param wheelStations 经 [GroundVehicleLayouts] 解析出的轮位列表，中心坐标位于 `origin + com` 相对系，
         *        此处会用 [referenceRoot] 还原回载具根坐标系，保证与车体盒体及实体脚底原点完全一致
         * @param referenceRoot 载具根坐标系中的参考质心原点（通常为 `(0, bbHeight/2, 0) + CenterOfMassOffset`）
         */
        fun build(
            profile: WheeledPhysicsProfile,
            hullBoxes: List<NativeHullBox>,
            wheelStations: List<WheelStationSpec>,
            referenceRoot: Vector3d,
            settings: VehiclePhysicsSettings = VehiclePhysicsSettings(),
            defaultMaxForwardSpeedMps: Double = 22.0,
            defaultMaxReverseSpeedMps: Double = 14.0,
            reservedExtraMassKg: Float = 0f,
            additionalMassPoints: List<Pair<Vector3d, Float>> = emptyList(),
        ): NativeWheeledPlan? {
            val gravity = settings.gravity.takeIf { it.isFinite() && it > 0.1 } ?: 9.81
            if (hullBoxes.isEmpty() || wheelStations.size < 4) return null
            if (!referenceRoot.isFinite) return null
            if (!reservedExtraMassKg.isFinite() || reservedExtraMassKg < 0f) return null

            val totalMassKg = profile.massKg
            val wheelMassFraction = settings.wheelMassFraction.takeIf { it.isFinite() }?.coerceIn(0.04f, 0.35f) ?: 0.08f
            val wheelCount = wheelStations.size
            val perWheelMassKg = (totalMassKg * wheelMassFraction) / wheelCount
            val hullMassKg = totalMassKg - perWheelMassKg * wheelCount - reservedExtraMassKg
            if (!(perWheelMassKg > 0f) || !(hullMassKg > 0f)) return null

            val hullFriction = settings.friction.takeIf { it.isFinite() && it >= 0f }?.coerceAtMost(2.5f) ?: 0.7f
            val wheelFriction = settings.wheelTyreFriction.takeIf { it.isFinite() && it > 0f }?.coerceIn(0.4f, 3.0f) ?: 1.18f
            val maxSteerRad = settings.wheelSteeringAngle.takeIf { it.isFinite() && it > 0.05f }
                ?.coerceAtMost((PI * 0.45).toFloat()) ?: 0.65f
            val suspensionFreqHz = settings.wheelSuspensionFrequency.takeIf { it.isFinite() && it > 0.2f }
                ?.toDouble()?.coerceIn(0.5, 6.0) ?: 1.5
            val compressionDampingRatio = settings.wheelSuspensionDampingRatio.takeIf { it.isFinite() && it > 0.1f }
                ?.toDouble()?.coerceIn(0.2, 1.5) ?: 0.65
            val reboundDampingRatio = (compressionDampingRatio * 1.2).coerceAtMost(1.5)
            val travelUpM = settings.suspensionTravelUp.takeIf { it.isFinite() && it > 0.02f }?.toDouble() ?: 0.18
            val travelDownM = settings.suspensionTravelDown.takeIf { it.isFinite() && it > 0.02f }?.toDouble() ?: 0.24

            val rawHull = NativeHullPlan.fromBindBoxes(hullBoxes, hullMassKg) ?: return null
            // 使用载具数据声明的低质心位置（在合理包络内），避免高驾驶室盒体把几何质心拉高导致转弯侧翻。
            val hullCom = if (abs(referenceRoot.x - rawHull.massCenter.x) <= rawHull.boundingRadius &&
                abs(referenceRoot.y - rawHull.massCenter.y) <= rawHull.boundingRadius &&
                abs(referenceRoot.z - rawHull.massCenter.z) <= rawHull.boundingRadius
            ) {
                Vector3d(referenceRoot)
            } else {
                Vector3d(rawHull.massCenter)
            }
            val hullRadius = rawHull.boxes.maxOfOrNull { it.center.distance(hullCom) + it.halfExtents.length() }
                ?.takeIf { it.isFinite() && it > 0.0 } ?: return null
            val hullPlan = rawHull.copy(
                massCenter = hullCom,
                massKg = hullMassKg,
                boundingRadius = hullRadius,
            )

            // 将轮位中心还原回载具根坐标系（GroundVehicleLayouts 中 center = pos - origin - com）。
            val wheelHubsRoot = wheelStations.map { station ->
                Vector3d(
                    station.center.x + referenceRoot.x,
                    station.center.y + referenceRoot.y,
                    station.center.z + referenceRoot.z,
                )
            }
            if (wheelHubsRoot.any { !it.isFinite }) return null

            val planPoints = wheelHubsRoot.map { WheelPlanPoint(it.x, it.z) }
            val steering = SteeringGeometry.of(planPoints)
            val splitZ = steering?.let { (it.frontZ + it.pivotZ) * 0.5 } ?: hullCom.z
            val totalWeightN = totalMassKg.toDouble() * gravity
            // 将车体与车载炮塔等附加部件的水平质心合并后再分配四轮静载，使后斗载炮时后悬挂自然承担附加车重。
            var loadMassSum = hullMassKg.toDouble()
            var loadWeightedX = hullCom.x * hullMassKg.toDouble()
            var loadWeightedZ = hullCom.z * hullMassKg.toDouble()
            for ((point, extraMass) in additionalMassPoints) {
                if (point.isFinite && extraMass.isFinite() && extraMass > 0f) {
                    val m = extraMass.toDouble()
                    loadMassSum += m
                    loadWeightedX += point.x * m
                    loadWeightedZ += point.z * m
                }
            }
            val loadComX = if (loadMassSum > 1.0e-6) loadWeightedX / loadMassSum else hullCom.x
            val loadComZ = if (loadMassSum > 1.0e-6) loadWeightedZ / loadMassSum else hullCom.z
            val staticLoads = staticWheelLoads(planPoints, totalWeightN, loadComX, loadComZ)

            val frontBySide = wheelStations.indices.groupBy { wheelStations[it].side }
                .mapValues { (_, ids) -> ids.maxOf { wheelHubsRoot[it].z } }
            val rearBySide = wheelStations.indices.groupBy { wheelStations[it].side }
                .mapValues { (_, ids) -> ids.minOf { wheelHubsRoot[it].z } }

            val wheels = wheelStations.mapIndexed { idx, station ->
                val hub = wheelHubsRoot[idx]
                val radiusM = station.contactRadius.toFloat()
                val halfWidthM = station.halfWidth.toFloat()
                if (!radiusM.isFinite() || radiusM < 0.08f || !halfWidthM.isFinite() || halfWidthM < 0.03f) {
                    return null
                }
                val isFront = hub.z >= (frontBySide[station.side] ?: Double.POSITIVE_INFINITY) - 0.05
                val isRear = hub.z <= (rearBySide[station.side] ?: Double.NEGATIVE_INFINITY) + 0.05
                val steerable = steering?.steered?.contains(idx) ?: station.steerable
                val driven = settings.wheelDrive.drives(hub.z >= splitZ, station.driven)

                val staticLoadN = staticLoads[idx].coerceAtLeast(5.0)
                val cornerMassKg = staticLoadN / gravity
                val omega = 2.0 * PI * suspensionFreqHz
                val defaultStiffness = (cornerMassKg * omega * omega).coerceIn(200.0, 2.0e7)
                val criticalDamping = 2.0 * sqrt(defaultStiffness * cornerMassKg)
                val defaultStaticSag = (staticLoadN / defaultStiffness).coerceIn(0.02, travelDownM * 0.60)
                val defaults = CornerSuspensionDefaults(
                    stiffnessNPerM = defaultStiffness,
                    compressionDampingNsPerM = criticalDamping * compressionDampingRatio,
                    reboundDampingNsPerM = criticalDamping * reboundDampingRatio,
                    limitUpM = travelUpM,
                    limitDownM = travelDownM,
                    staticSagM = defaultStaticSag,
                    maxForceN = staticLoadN * 5.0,
                )
                val allOverrides = buildList {
                    addAll(settings.suspensionParts)
                    station.suspensionOverride?.let(::add)
                }
                val resolvedSuspension = GroundSuspensionResolver.resolveCorner(
                    vehicleRigid = settings.rigidSuspension || station.rigidSuspension,
                    defaults = defaults,
                    overrides = allOverrides,
                    partName = station.name,
                    wheelSide = station.side,
                    wheelIndex = station.index,
                    isFront = isFront,
                    isRear = isRear,
                    staticLoadN = staticLoadN,
                    gravity = gravity,
                    maxSafeTravelM = (radiusM * 0.85).coerceAtLeast(0.15),
                    partLabel = "${profile.vehicleId}/${station.side.name.lowercase()}_${station.index}",
                )
                NativeWheelPlan(
                    index = station.index,
                    side = station.side,
                    name = "wheel_${station.side.name.lowercase()}_${station.index}",
                    hubLocal = hub,
                    radiusM = radiusM,
                    halfWidthM = halfWidthM,
                    massKg = perWheelMassKg,
                    steerable = steerable,
                    driven = driven,
                    staticLoadN = staticLoadN,
                    suspension = resolvedSuspension,
                )
            }
            if (wheels.none { it.driven }) return null

            val driveRadiusM = wheels.filter { it.driven }.map { it.radiusM.toDouble() }.average()
            val isWheelChair = profile.wheelChair || settings.canJump
            val transmissionSpec = GroundTransmissionResolver.resolve(
                config = settings.transmission,
                vehicleMassKg = totalMassKg.toDouble(),
                driveWheelRadiusM = driveRadiusM,
                isTracked = false,
                isElectricDefault = isWheelChair,
                defaultMaxForwardSpeedMps = defaultMaxForwardSpeedMps,
                defaultMaxReverseSpeedMps = defaultMaxReverseSpeedMps,
                gravity = gravity,
            )

            return NativeWheeledPlan(
                hull = hullPlan,
                wheels = wheels,
                steeringGeometry = steering,
                transmissionSpec = transmissionSpec,
                hullFriction = hullFriction,
                wheelFriction = wheelFriction,
                maxSteerRad = maxSteerRad,
                gravity = gravity,
                wheelChair = isWheelChair,
            )
        }
    }
}
