package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelSide
import com.atsuishio.superbwarfare.physics.ground.CornerSuspensionDefaults
import com.atsuishio.superbwarfare.physics.ground.GroundSuspensionResolver
import com.atsuishio.superbwarfare.physics.ground.GroundTransmissionResolver
import com.atsuishio.superbwarfare.physics.ground.ResolvedCornerSuspension
import com.atsuishio.superbwarfare.physics.ground.ResolvedGroundTransmissionSpec
import com.atsuishio.superbwarfare.physics.tracked.TrackSideDefinition
import com.atsuishio.superbwarfare.physics.tracked.TrackWheelRole
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleDefinition
import com.atsuishio.superbwarfare.physics.tracked.belt.BeltCircle
import com.atsuishio.superbwarfare.physics.tracked.belt.BeltLoopSpec
import com.atsuishio.superbwarfare.physics.tracked.belt.BeltPoint
import com.atsuishio.superbwarfare.physics.tracked.render.TrackedBeltPath
import com.atsuishio.superbwarfare.physics.wheeled.WheelPlanPoint
import com.atsuishio.superbwarfare.physics.wheeled.staticWheelLoads
import org.joml.Vector3d
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * 履带载具的原生 Spark 准入白名单与高层标定策略。
 *
 * 覆盖全部 8 款内置履带载具（BMP-2、Bradley、光棱坦克、T-90A、M1A2、PLZ-05、ZTZ-99A、YX-100），
 * 统一使用独立负重轮/主动轮/诱导轮多体悬挂、差速与原地中心转向、动画履带渲染及组合式主/副炮塔装配。
 */
internal object TrackedPhysicsPolicy {
    const val BRADLEY_ID: String = "superbwarfare:bradley"
    const val BMP_2_ID: String = "superbwarfare:bmp_2"
    const val PRISM_TANK_ID: String = "superbwarfare:prism_tank"
    const val T_90A_ID: String = "superbwarfare:t_90a"
    const val M_1A_2_ID: String = "superbwarfare:m_1a_2"
    const val PLZ_05_ID: String = "superbwarfare:plz_05"
    const val ZTZ_99A_ID: String = "superbwarfare:ztz_99a"
    const val YX_100_ID: String = "superbwarfare:yx_100"

    const val PRIMARY_TURRET_MASS_FRACTION: Float = 0.12f
    const val PRIMARY_BARREL_MASS_FRACTION: Float = 0.02f
    const val SECONDARY_TURRET_MASS_FRACTION: Float = 0.01f
    const val SECONDARY_BARREL_MASS_FRACTION: Float = 0.005f
    const val MAX_SECONDARY_TURRET_MASS_KG: Float = 350f
    const val MAX_SECONDARY_BARREL_MASS_KG: Float = 150f

    private val ADMITTED_IDS: Set<String> = setOf(
        BRADLEY_ID,
        BMP_2_ID,
        PRISM_TANK_ID,
        T_90A_ID,
        M_1A_2_ID,
        PLZ_05_ID,
        ZTZ_99A_ID,
        YX_100_ID,
    )

    fun admittedIds(): Set<String> = ADMITTED_IDS

    fun admits(registryId: String?): Boolean = registryId != null && registryId in ADMITTED_IDS

    fun profileFor(registryId: String?, authoredMassTonnes: Float): TrackedPhysicsProfile? {
        if (registryId == null || !admits(registryId)) return null
        if (!authoredMassTonnes.isFinite() || authoredMassTonnes <= 0f) return null
        val massKg = VehiclePhysicsUnits.massKg(authoredMassTonnes)
        return TrackedPhysicsProfile(vehicleId = registryId, massKg = massKg)
    }

    /** 计算副炮塔/遥控武器站/近防模块的偏航座与俯仰械质量，避免重型主战坦克上轻型顶置武器站质量过大干扰主炮塔。 */
    fun resolveSecondaryTurretMassesKg(vehicleMassKg: Float): Pair<Float, Float> {
        val tMass = (vehicleMassKg * SECONDARY_TURRET_MASS_FRACTION).coerceIn(20f, MAX_SECONDARY_TURRET_MASS_KG)
        val bMass = (vehicleMassKg * SECONDARY_BARREL_MASS_FRACTION).coerceIn(10f, MAX_SECONDARY_BARREL_MASS_KG)
        return tMass to bMass
    }

    /** 按装甲炮塔/炮械质量与力臂换算旋转伺服力矩上限（N·m）。 */
    fun resolveMountedTurretServoTorquesNm(
        turretMassKg: Float,
        barrelMassKg: Float,
        turretReachM: Double,
        barrelReachM: Double,
    ): Pair<Float, Float> {
        val turretScale = (turretReachM.coerceAtLeast(0.0) / 1.8).coerceAtLeast(1.0).toFloat()
        val barrelScale = (barrelReachM.coerceAtLeast(0.0) / 1.8).coerceAtLeast(1.0).toFloat()
        val yawTorque = maxOf(1_500f, turretMassKg * 120f * turretScale)
        val pitchTorque = maxOf(1_200f, barrelMassKg * 260f * barrelScale)
        return yawTorque to pitchTorque
    }
}

/** 履带载具的高层载具级物理规格。 */
internal data class TrackedPhysicsProfile(
    val vehicleId: String,
    val massKg: Float,
    val stepHeightM: Float = DEFAULT_STEP_HEIGHT_M,
) {
    init {
        require(vehicleId.isNotBlank())
        require(massKg.isFinite() && massKg > 0f)
        require(stepHeightM.isFinite() && stepHeightM >= 0f)
    }

    companion object {
        const val DEFAULT_STEP_HEIGHT_M: Float = 2.05f
    }
}

/** 单个履带轮（主动轮、负重轮或诱导轮）的原生装配规划。 */
internal data class NativeTrackedWheelPlan(
    val index: Int,
    val side: WheelSide,
    val bone: String,
    val name: String,
    val role: TrackWheelRole,
    /** 轮心在载具根坐标系（脚底 y=0，+X 左，+Y 上，+Z 前）中的绑定姿态位置（米）。 */
    val hubLocal: Vector3d,
    /** 模型可见轮半径（米）。 */
    val visualRadiusM: Float,
    /** Bullet 圆柱碰撞半径（含履带板底厚补偿，使静置时车底紧贴 y=0）。 */
    val contactRadiusM: Float,
    val halfWidthM: Float,
    val massKg: Float,
    val staticLoadN: Double,
    /** 仅 `SUPPORT` 负重轮启用弹簧悬挂；主动轮与诱导轮刚性固定在车体上（为 null）。 */
    val suspension: ResolvedCornerSuspension?,
) {
    val isSprung: Boolean get() = role == TrackWheelRole.SUPPORT && suspension != null
}

/** 单侧履带可视化环与链节模板标定（服务端构造一次，供运行期生成 [TrackedSideRenderState]）。 */
internal data class NativeTrackedBeltVisualPlan(
    val planeX: Double,
    val visibleCount: Int,
    val restPitchM: Double,
    val templateBone: String,
    val thicknessM: Double,
    val widthM: Double,
    val seatAlong: Double,
    val seatNormal: Double,
    val seatAngle: Double,
    val beltLengthM: Double,
    val restSagM: Double,
    val maxSagM: Double,
    val crestContactMarginM: Double,
    val anchorOffsetY: List<Double>,
    val anchorOffsetZ: List<Double>,
    val supportYZ: List<Double>,
    val hiddenBones: List<String>,
)

/** 从模型骨骼提取的单侧履带几何与链节模板采样（纯数据，便于单测）。 */
internal data class TrackedSideBoneInputs(
    /** 各轮骨骼在载具根坐标系中的绑定枢轴，按 `sideDef.wheels` 顺序排列。 */
    val wheelPivots: List<Vector3d>,
    /** 链节模板骨骼在载具根坐标系中的绑定枢轴（可空，缺省按轮平均 X 与前主动轮顶部推导）。 */
    val templatePivot: Vector3d? = null,
    /** 链节模板立方体尺寸 `(widthX, thicknessY, pitchZ)`（米，可空）。 */
    val templateSize: Vector3d? = null,
    /** 托带轮顶面在载具根坐标系中的 `(y, z)` 列表（米）。 */
    val returnSupportTopYZ: List<Pair<Double, Double>> = emptyList(),
    /** 需要隐藏的旧履带/占位骨骼名。 */
    val hiddenBones: List<String> = emptyList(),
)

/**
 * 履带载具的原生多体装配规划：1 个车体刚体 + 左右两侧全部轮体刚体 + 对应 `New6Dof` 悬挂/滚动关节。
 * 所有刚体质量严格守恒于 [TrackedPhysicsProfile.massKg]。
 */
internal data class NativeTrackedPlan(
    val hull: NativeHullPlan,
    val leftWheels: List<NativeTrackedWheelPlan>,
    val rightWheels: List<NativeTrackedWheelPlan>,
    val leftVisual: NativeTrackedBeltVisualPlan,
    val rightVisual: NativeTrackedBeltVisualPlan,
    val transmissionSpec: ResolvedGroundTransmissionSpec,
    val hullFriction: Float,
    val trackFriction: Float,
    val pivotSpeedMps: Double,
    val gravity: Double,
    val renderScale: Double,
) {
    val allWheels: List<NativeTrackedWheelPlan> = leftWheels + rightWheels
    val bodyCount: Int get() = 1 + allWheels.size
    val jointCount: Int get() = allWheels.size
    val totalMassKg: Float get() = hull.massKg + allWheels.sumOf { it.massKg.toDouble() }.toFloat()

    companion object {
        private const val MAX_WHEEL_MASS_SHARE = 0.28f
        private const val DEFAULT_TRACK_FRICTION = 1.15f
        private const val DEFAULT_HULL_FRICTION = 0.65f
        private const val DEFAULT_THICKNESS_M = 0.08
        private const val DEFAULT_WIDTH_M = 0.45

        fun build(
            profile: TrackedPhysicsProfile,
            trackedDef: TrackedVehicleDefinition,
            hullBoxes: List<NativeHullBox>,
            leftBones: TrackedSideBoneInputs,
            rightBones: TrackedSideBoneInputs,
            referenceRoot: Vector3d,
            settings: VehiclePhysicsSettings = VehiclePhysicsSettings(),
            reservedExtraMassKg: Float = 0f,
            additionalMassPoints: List<Pair<Vector3d, Float>> = emptyList(),
        ): NativeTrackedPlan? {
            if (hullBoxes.isEmpty() || !referenceRoot.isFinite) return null
            if (!reservedExtraMassKg.isFinite() || reservedExtraMassKg < 0f) return null
            val gravity = settings.gravity.takeIf { it.isFinite() && it > 0.1 } ?: 9.81
            val renderScale = trackedDef.renderScale.takeIf { it.isFinite() && it > 0.05 } ?: 1.0

            val leftDef = trackedDef.left
            val rightDef = trackedDef.right
            if (leftDef.wheels.size < 3 || rightDef.wheels.size < 3) return null
            if (leftBones.wheelPivots.size != leftDef.wheels.size || rightBones.wheelPivots.size != rightDef.wheels.size) {
                return null
            }
            if (leftBones.wheelPivots.any { !it.isFinite } || rightBones.wheelPivots.any { !it.isFinite }) return null

            val totalMassKg = profile.massKg
            val rawWheelMasses = (leftDef.wheels + rightDef.wheels).map { w ->
                w.mass.takeIf { it.isFinite() && it > 1.0 } ?: 120.0
            }
            val rawWheelSum = rawWheelMasses.sum()
            val maxAllowedWheelMass = ((totalMassKg - reservedExtraMassKg) * MAX_WHEEL_MASS_SHARE).toDouble()
                .coerceAtLeast(rawWheelMasses.size * 10.0)
            val wheelMassScale = if (rawWheelSum > maxAllowedWheelMass && rawWheelSum > 0.0) {
                maxAllowedWheelMass / rawWheelSum
            } else 1.0
            val scaledWheelMasses = rawWheelMasses.map { (it * wheelMassScale).toFloat() }
            val totalWheelMassKg = scaledWheelMasses.sum()
            val hullMassKg = totalMassKg - totalWheelMassKg - reservedExtraMassKg
            if (!(hullMassKg > 0f)) return null

            val rawHull = NativeHullPlan.fromBindBoxes(hullBoxes, hullMassKg) ?: return null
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
            val hullPlan = rawHull.copy(massCenter = hullCom, massKg = hullMassKg, boundingRadius = hullRadius)

            // 合并车体与所有炮塔/炮管质心，按平面静力平衡分摊到左右全部负重轮。
            var loadMassSum = hullMassKg.toDouble()
            var loadWeightedX = hullCom.x * hullMassKg.toDouble()
            var loadWeightedZ = hullCom.z * hullMassKg.toDouble()
            for ((pt, m) in additionalMassPoints) {
                if (pt.isFinite && m.isFinite() && m > 0f) {
                    val md = m.toDouble()
                    loadMassSum += md
                    loadWeightedX += pt.x * md
                    loadWeightedZ += pt.z * md
                }
            }
            val loadComX = if (loadMassSum > 1.0e-6) loadWeightedX / loadMassSum else hullCom.x
            val loadComZ = if (loadMassSum > 1.0e-6) loadWeightedZ / loadMassSum else hullCom.z

            data class SupportKey(val side: WheelSide, val idx: Int)
            val supportKeys = ArrayList<SupportKey>()
            val supportPoints = ArrayList<WheelPlanPoint>()
            for (i in leftDef.wheels.indices) {
                if (leftDef.wheels[i].role == TrackWheelRole.SUPPORT) {
                    supportKeys += SupportKey(WheelSide.LEFT, i)
                    val p = leftBones.wheelPivots[i]
                    supportPoints += WheelPlanPoint(p.x, p.z)
                }
            }
            for (i in rightDef.wheels.indices) {
                if (rightDef.wheels[i].role == TrackWheelRole.SUPPORT) {
                    supportKeys += SupportKey(WheelSide.RIGHT, i)
                    val p = rightBones.wheelPivots[i]
                    supportPoints += WheelPlanPoint(p.x, p.z)
                }
            }
            if (supportKeys.size < 4) return null

            val totalWeightN = totalMassKg.toDouble() * gravity
            val supportLoads = staticWheelLoads(supportPoints, totalWeightN, loadComX, loadComZ)
            val loadByKey = HashMap<SupportKey, Double>(supportKeys.size)
            for (k in supportKeys.indices) {
                loadByKey[supportKeys[k]] = supportLoads[k].coerceAtLeast(100.0)
            }

            val leftThickness = resolveThicknessM(trackedDef, leftBones)
            val rightThickness = resolveThicknessM(trackedDef, rightBones)

            val leftWheels = buildSideWheels(
                vehicleId = profile.vehicleId,
                side = WheelSide.LEFT,
                sideDef = leftDef,
                trackedDef = trackedDef,
                pivots = leftBones.wheelPivots,
                masses = scaledWheelMasses.subList(0, leftDef.wheels.size),
                loadByIndex = { idx -> loadByKey[SupportKey(WheelSide.LEFT, idx)] ?: 0.0 },
                trackThicknessM = leftThickness,
                gravity = gravity,
            ) ?: return null

            val rightWheels = buildSideWheels(
                vehicleId = profile.vehicleId,
                side = WheelSide.RIGHT,
                sideDef = rightDef,
                trackedDef = trackedDef,
                pivots = rightBones.wheelPivots,
                masses = scaledWheelMasses.subList(leftDef.wheels.size, scaledWheelMasses.size),
                loadByIndex = { idx -> loadByKey[SupportKey(WheelSide.RIGHT, idx)] ?: 0.0 },
                trackThicknessM = rightThickness,
                gravity = gravity,
            ) ?: return null

            val leftVisual = buildSideVisual(trackedDef, leftDef, leftWheels, leftBones, leftThickness)
            val rightVisual = buildSideVisual(trackedDef, rightDef, rightWheels, rightBones, rightThickness)

            val driveWheelRadiusM = (leftWheels + rightWheels)
                .filter { it.role == TrackWheelRole.SUPPORT }
                .map { it.contactRadiusM.toDouble() }
                .average()
                .takeIf { it.isFinite() && it > 0.1 } ?: 0.42

            val maxFwdDefault = trackedDef.drivetrain.maxSpeed.takeIf { it.isFinite() && it > 2.0 } ?: 18.0
            val transmissionSpec = GroundTransmissionResolver.resolve(
                config = settings.transmission,
                vehicleMassKg = totalMassKg.toDouble(),
                driveWheelRadiusM = driveWheelRadiusM,
                isTracked = true,
                defaultMaxForwardSpeedMps = maxFwdDefault,
                defaultMaxReverseSpeedMps = (maxFwdDefault * 0.65).coerceAtLeast(8.0),
                gravity = gravity,
            )

            val hullFriction = settings.friction.takeIf { it.isFinite() && it >= 0f }
                ?.coerceAtMost(2.0f) ?: DEFAULT_HULL_FRICTION
            val trackFriction = DEFAULT_TRACK_FRICTION
            val pivotSpeedMps = (settings.transmission?.pivotSpeedMps?.takeIf { it.isFinite() && it > 0.5 }
                ?: trackedDef.drivetrain.pivotSpeedMps?.takeIf { it.isFinite() && it > 0.5 }
                ?: 4.2).coerceIn(2.0, 9.0)

            return NativeTrackedPlan(
                hull = hullPlan,
                leftWheels = leftWheels,
                rightWheels = rightWheels,
                leftVisual = leftVisual,
                rightVisual = rightVisual,
                transmissionSpec = transmissionSpec,
                hullFriction = hullFriction,
                trackFriction = trackFriction,
                pivotSpeedMps = pivotSpeedMps,
                gravity = gravity,
                renderScale = renderScale,
            )
        }

        private fun resolveThicknessM(trackedDef: TrackedVehicleDefinition, bones: TrackedSideBoneInputs): Double {
            val fromCube = bones.templateSize?.y?.takeIf { it.isFinite() && it in 0.02..0.40 }
            if (fromCube != null) return fromCube
            val fromPinInset = (trackedDef.track.pinInset * 2.0).takeIf { it.isFinite() && it in 0.02..0.40 }
            return fromPinInset ?: DEFAULT_THICKNESS_M
        }

        private fun buildSideWheels(
            vehicleId: String,
            side: WheelSide,
            sideDef: TrackSideDefinition,
            trackedDef: TrackedVehicleDefinition,
            pivots: List<Vector3d>,
            masses: List<Float>,
            loadByIndex: (Int) -> Double,
            trackThicknessM: Double,
            gravity: Double,
        ): List<NativeTrackedWheelPlan>? {
            val suspDef = sideDef.suspension
            val freqHz = suspDef.frequency.takeIf { it.isFinite() && it > 0.3 }?.coerceIn(0.6, 5.0) ?: 1.9
            val compRatio = suspDef.compressionDampingRatio.takeIf { it.isFinite() && it > 0.1 }
                ?.coerceIn(0.25, 1.5) ?: 0.65
            val rebRatio = suspDef.reboundDampingRatio.takeIf { it.isFinite() && it > 0.1 }
                ?.coerceIn(0.25, 1.5) ?: 0.50
            val travelUpM = suspDef.travelUp.takeIf { it.isFinite() && it > 0.02 } ?: 0.16
            val travelDownM = suspDef.travelDown.takeIf { it.isFinite() && it > 0.02 } ?: 0.20
            val contactHalfWidthOverride = trackedDef.track.animatedBelt?.contactHalfWidthM
                ?.takeIf { it.isFinite() && it > 0.05 }

            // 履带板底厚补偿：履带外表面在轮缘外侧完整板厚处，取绑定态负重轮底到 y=0 的间隙与履带厚的较小值，使静置时车底紧贴地面且不埋入。
            val supportBottomGap = sideDef.wheels.indices
                .filter { sideDef.wheels[it].role == TrackWheelRole.SUPPORT }
                .minOfOrNull { idx -> pivots[idx].y - sideDef.wheels[idx].radius }
                ?.takeIf { it.isFinite() && it > 0.005 }
            val padThicknessM = if (supportBottomGap != null) {
                minOf(trackThicknessM, supportBottomGap).coerceAtLeast(0.01)
            } else {
                trackThicknessM.coerceAtMost(0.12)
            }

            val out = ArrayList<NativeTrackedWheelPlan>(sideDef.wheels.size)
            for (idx in sideDef.wheels.indices) {
                val wDef = sideDef.wheels[idx]
                val pivot = pivots[idx]
                val visualR = wDef.radius.takeIf { it.isFinite() && it > 0.05 }?.toFloat() ?: return null
                val contactR = (visualR + padThicknessM.toFloat()).coerceAtLeast(0.08f)
                val halfW = (contactHalfWidthOverride ?: wDef.halfWidth.takeIf { it.isFinite() && it > 0.04 } ?: 0.20).toFloat()
                val massKg = masses[idx]
                val isSupport = wDef.role == TrackWheelRole.SUPPORT
                val staticLoadN = if (isSupport) loadByIndex(idx).coerceAtLeast(100.0) else 0.0

                val resolvedSusp = if (isSupport) {
                    val cornerMassKg = staticLoadN / gravity
                    val omega = 2.0 * PI * freqHz
                    val defaultK = (cornerMassKg * omega * omega).coerceIn(2_000.0, 2.0e7)
                    val critC = 2.0 * sqrt(defaultK * cornerMassKg)
                    val defaultSag = (staticLoadN / defaultK).coerceIn(0.015, travelDownM * 0.65)
                    val maxForceN = suspDef.maxForce.takeIf { it.isFinite() && it > staticLoadN * 1.5 }
                        ?: (staticLoadN * 5.0)
                    val defaults = CornerSuspensionDefaults(
                        stiffnessNPerM = defaultK,
                        compressionDampingNsPerM = critC * compRatio,
                        reboundDampingNsPerM = critC * rebRatio,
                        limitUpM = travelUpM,
                        limitDownM = travelDownM,
                        staticSagM = defaultSag,
                        maxForceN = maxForceN,
                    )
                    GroundSuspensionResolver.resolveCorner(
                        vehicleRigid = false,
                        defaults = defaults,
                        overrides = emptyList(),
                        partName = wDef.bone,
                        wheelSide = side,
                        wheelIndex = idx,
                        isFront = idx == 1,
                        isRear = idx == sideDef.wheels.lastIndex - 1,
                        staticLoadN = staticLoadN,
                        gravity = gravity,
                        maxSafeTravelM = (contactR * 0.85).coerceAtLeast(0.14),
                        partLabel = "$vehicleId/${side.name.lowercase()}_$idx",
                    )
                } else null

                out += NativeTrackedWheelPlan(
                    index = idx,
                    side = side,
                    bone = wDef.bone,
                    name = "track_${side.name.lowercase()}_$idx",
                    role = wDef.role,
                    hubLocal = Vector3d(pivot),
                    visualRadiusM = visualR,
                    contactRadiusM = contactR,
                    halfWidthM = halfW,
                    massKg = massKg,
                    staticLoadN = staticLoadN,
                    suspension = resolvedSusp,
                )
            }
            return out
        }

        private fun buildSideVisual(
            trackedDef: TrackedVehicleDefinition,
            sideDef: TrackSideDefinition,
            wheels: List<NativeTrackedWheelPlan>,
            bones: TrackedSideBoneInputs,
            thicknessM: Double,
        ): NativeTrackedBeltVisualPlan {
            val halfThick = thicknessM * 0.5
            val planeX = bones.templatePivot?.x?.takeIf { it.isFinite() }
                ?: wheels.map { it.hubLocal.x }.average()
            val widthM = bones.templateSize?.x?.takeIf { it.isFinite() && it > 0.05 }
                ?: (trackedDef.track.animatedBelt?.contactHalfWidthM?.times(2.0)?.takeIf { it.isFinite() && it > 0.05 })
                ?: DEFAULT_WIDTH_M
            val templateBone = sideDef.linkTemplateBone.ifBlank { "" }
            val animatedDef = trackedDef.track.animatedBelt
            val restSagM = animatedDef?.restSagM?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.03
            val maxSagM = animatedDef?.maxSagM?.takeIf { it.isFinite() && it >= restSagM } ?: maxOf(restSagM, 0.14)
            val crestMarginM = animatedDef?.crestContactMarginM?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.002

            val guides = wheels.filter { !it.isSprung }
            val roads = wheels.filter { it.isSprung }.sortedByDescending { it.hubLocal.z }
            val anchorOffsetY = roads.map { -(it.visualRadiusM.toDouble() + halfThick) }
            val anchorOffsetZ = List(roads.size) { 0.0 }
            val supportYZ = bones.returnSupportTopYZ.flatMap { (y, z) -> listOf(y + halfThick, z) }

            val frontGuide = guides.maxByOrNull { it.hubLocal.z }
            val rearGuide = guides.minByOrNull { it.hubLocal.z }
            val linkCountAuthored = trackedDef.track.linkCount.takeIf { it > 0 } ?: 0
            val restPitchAuthored = trackedDef.track.pitch.takeIf { it.isFinite() && it > 0.02 } ?: 0.25

            val loopSpec = if (frontGuide != null && rearGuide != null &&
                frontGuide.hubLocal.z > rearGuide.hubLocal.z && roads.size >= 2
            ) {
                val anchors = roads.indices.map { i ->
                    BeltPoint(roads[i].hubLocal.y + anchorOffsetY[i], roads[i].hubLocal.z + anchorOffsetZ[i])
                }
                val supports = bones.returnSupportTopYZ.map { (y, z) -> BeltPoint(y + halfThick, z) }
                val countForSpec = if (linkCountAuthored > 0) linkCountAuthored else 50
                runCatching {
                    BeltLoopSpec(
                        frontGuide = BeltCircle(
                            BeltPoint(frontGuide.hubLocal.y, frontGuide.hubLocal.z),
                            frontGuide.visualRadiusM.toDouble() + halfThick,
                        ),
                        rearGuide = BeltCircle(
                            BeltPoint(rearGuide.hubLocal.y, rearGuide.hubLocal.z),
                            rearGuide.visualRadiusM.toDouble() + halfThick,
                        ),
                        anchors = anchors,
                        anchorWrapRadius = roads.first().visualRadiusM.toDouble() + halfThick,
                        supports = supports,
                        linkCount = countForSpec,
                        restSagM = restSagM,
                        maxSagM = maxSagM,
                    )
                }.getOrNull()
            } else null

            val envelopePath = TrackedBeltPath.solve(
                wheels.map { TrackedBeltPath.Wheel(it.hubLocal.y, it.hubLocal.z, it.visualRadiusM.toDouble(), true) },
                thicknessM,
            )
            val beltLengthM = loopSpec?.beltLength ?: envelopePath?.length ?: (restPitchAuthored * maxOf(linkCountAuthored, 40))
            val visibleCount = if (linkCountAuthored > 0) {
                linkCountAuthored
            } else {
                TrackedBeltPath.visibleCount(beltLengthM, restPitchAuthored)
            }
            val restPitchM = if (visibleCount > 0) beltLengthM / visibleCount else restPitchAuthored

            val seat = if (envelopePath != null && bones.templatePivot != null) {
                TrackedBeltPath.calibrate(
                    path = envelopePath,
                    pivotY = bones.templatePivot.y,
                    pivotZ = bones.templatePivot.z,
                    forwardY = 0.0,
                    forwardZ = 1.0,
                )
            } else null

            return NativeTrackedBeltVisualPlan(
                planeX = planeX,
                visibleCount = visibleCount,
                restPitchM = restPitchM,
                templateBone = templateBone,
                thicknessM = thicknessM,
                widthM = widthM,
                seatAlong = seat?.along ?: 0.0,
                seatNormal = seat?.normal ?: 0.0,
                seatAngle = seat?.angle ?: 0.0,
                beltLengthM = beltLengthM,
                restSagM = restSagM,
                maxSagM = maxSagM,
                crestContactMarginM = crestMarginM,
                anchorOffsetY = anchorOffsetY,
                anchorOffsetZ = anchorOffsetZ,
                supportYZ = supportYZ,
                hiddenBones = bones.hiddenBones,
            )
        }
    }
}
