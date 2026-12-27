package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.api.physics.VehiclePhysicsModel
import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelSide
import com.atsuishio.superbwarfare.physics.ground.*
import com.atsuishio.superbwarfare.physics.tracked.TrackSideDefinition
import com.atsuishio.superbwarfare.physics.tracked.TrackWheelRole
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleDefinition
import com.atsuishio.superbwarfare.physics.tracked.belt.BeltCircle
import com.atsuishio.superbwarfare.physics.tracked.belt.BeltLoopSpec
import com.atsuishio.superbwarfare.physics.tracked.belt.BeltPoint
import com.atsuishio.superbwarfare.physics.tracked.render.TrackedBeltPath
import com.atsuishio.superbwarfare.physics.wheeled.WheelPlanPoint
import com.atsuishio.superbwarfare.physics.wheeled.staticWheelLoads
import kotlinx.serialization.json.JsonObject
import org.joml.Vector3d
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sqrt

internal object TrackedPhysicsPolicy : NativePhysicsPolicy<TrackedPhysicsProfile>({ it == VehiclePhysicsModel.TRACK_RUN }) {
    override fun build(
        id: String, massKg: Float, model: VehiclePhysicsModel, settings: VehiclePhysicsSettings,
    ) = TrackedPhysicsProfile(id, massKg, settings.stepHeightM ?: TrackedPhysicsProfile.DEFAULT_STEP_HEIGHT_M)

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
    /** Bind-space centre of the same shoe cube used to measure belt thickness. */
    val templateCenterY: Double? = null,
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
    val driveConfig: GroundDriveConfig,
    val hullFriction: Float,
    val trackFriction: Float,
    val gravity: Double,
    val renderScale: Double,
) {
    val pivotSpeedMps: Double get() = driveConfig.pivotSpeedMps
    val allWheels: List<NativeTrackedWheelPlan> = leftWheels + rightWheels
    val bodyCount: Int get() = 1 + allWheels.size
    val jointCount: Int get() = allWheels.size
    val totalMassKg: Float get() = hull.massKg + allWheels.sumOf { it.massKg.toDouble() }.toFloat()

    companion object {
        private const val DEFAULT_HULL_FRICTION = 0.65f
        private const val DEFAULT_THICKNESS_M = 0.08
        private const val DEFAULT_WIDTH_M = 0.45

        fun build(
            profile: TrackedPhysicsProfile,
            trackedDef: TrackedVehicleDefinition,
            hullBoxes: List<NativeHullBox>,
            leftBones: TrackedSideBoneInputs,
            rightBones: TrackedSideBoneInputs,
            wheelMasses: List<Float>,
            settings: VehiclePhysicsSettings = VehiclePhysicsSettings(),
            engineInfo: JsonObject = JsonObject(emptyMap()),
            additionalMassPoints: List<Pair<Vector3d, Float>> = emptyList(),
        ): NativeTrackedPlan? {
            if (hullBoxes.isEmpty()) return null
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
            if (wheelMasses.size != leftDef.wheels.size + rightDef.wheels.size) return null
            val hullPlan = NativeHullPlan.fromBindBoxes(hullBoxes, settings.hullOffset()) ?: return null
            val sprung = hullPlan.sprungMass(additionalMassPoints) ?: return null
            if (wheelMasses.any { !it.isFinite() || it <= 0f } ||
                !massMatches(totalMassKg, sprung.kg.toFloat() + wheelMasses.sum())) return null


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

            val totalWeightN = sprung.kg * gravity
            // Use one ride frequency for the chassis. Individual springs still follow
            // their actual share of the load, including the turret and the barrel.
            val autoFrequency = 1.9 - 0.1 * ((sprung.kg / supportPoints.size - 1000.0) / 2000.0).coerceIn(0.0, 1.0)
            checkSupport(profile.vehicleId, supportPoints, sprung.center.x, sprung.center.z)
            val supportLoads = staticWheelLoads(supportPoints, totalWeightN, sprung.center.x, sprung.center.z)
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
                masses = wheelMasses.subList(0, leftDef.wheels.size),
                loadByIndex = { idx -> loadByKey[SupportKey(WheelSide.LEFT, idx)] ?: 0.0 },
                trackThicknessM = leftThickness,
                autoFrequency = autoFrequency,
                gravity = gravity,
            ) ?: return null

            val rightWheels = buildSideWheels(
                vehicleId = profile.vehicleId,
                side = WheelSide.RIGHT,
                sideDef = rightDef,
                trackedDef = trackedDef,
                pivots = rightBones.wheelPivots,
                masses = wheelMasses.subList(leftDef.wheels.size, wheelMasses.size),
                loadByIndex = { idx -> loadByKey[SupportKey(WheelSide.RIGHT, idx)] ?: 0.0 },
                trackThicknessM = rightThickness,
                autoFrequency = autoFrequency,
                gravity = gravity,
            ) ?: return null

            val leftVisual = buildSideVisual(trackedDef, leftDef, leftWheels, leftBones, leftThickness)
            val rightVisual = buildSideVisual(trackedDef, rightDef, rightWheels, rightBones, rightThickness)

            val driveConfig = GroundDriveConfig.resolve(
                engineInfo = engineInfo,
                massKg = totalMassKg.toDouble(),
                tracked = true,
                gravity = gravity,
            )

            val hullFriction = settings.friction.takeIf { it.isFinite() && it >= 0f }
                ?.coerceAtMost(2.0f) ?: DEFAULT_HULL_FRICTION
            val trackFriction = settings.trackFriction

            return NativeTrackedPlan(
                hull = hullPlan,
                leftWheels = leftWheels,
                rightWheels = rightWheels,
                leftVisual = leftVisual,
                rightVisual = rightVisual,
                driveConfig = driveConfig,
                hullFriction = hullFriction,
                trackFriction = trackFriction,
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
            autoFrequency: Double,
            gravity: Double,
        ): List<NativeTrackedWheelPlan>? {
            val suspDef = sideDef.suspension
            val freqHz = suspDef.frequency.takeIf { it.isFinite() && it > 0.3 }?.coerceIn(0.6, 5.0) ?: autoFrequency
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
                    val defaultK = (cornerMassKg * omega * omega * GroundSuspensionResolver.BASE_STIFFNESS_SCALE)
                        .coerceIn(2_000.0, 2.0e7)
                    val critC = 2.0 * sqrt(defaultK * cornerMassKg)
                    val defaultSag = (staticLoadN / defaultK).coerceIn(0.015, travelDownM * 0.65)
                    val maxForceN = suspDef.maxForce.takeIf { it.isFinite() && it > staticLoadN * 1.5 }
                        ?: (staticLoadN * 7.5)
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

            // A template authored inside the guide envelope (BMP-2) would pull the
            // whole loop into the wheels. Seat the actual shoe centre on the path.
            val seatNormal = if (seat != null && seat.normal > halfThick &&
                bones.templatePivot != null && bones.templateCenterY?.isFinite() == true
            ) {
                (bones.templatePivot.y - bones.templateCenterY) * kotlin.math.cos(seat.angle)
            } else seat?.normal ?: 0.0

            return NativeTrackedBeltVisualPlan(
                planeX = planeX,
                visibleCount = visibleCount,
                restPitchM = restPitchM,
                templateBone = templateBone,
                thicknessM = thicknessM,
                widthM = widthM,
                seatAlong = seat?.along ?: 0.0,
                seatNormal = seatNormal,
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
