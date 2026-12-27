package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.data.vehicle.DefaultVehicleData
import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineType
import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelInfo
import com.atsuishio.superbwarfare.physics.air.AirPhysicsSpec
import com.atsuishio.superbwarfare.physics.air.AirResolverSource
import com.atsuishio.superbwarfare.physics.air.AirVehicleSpecResolver
import com.atsuishio.superbwarfare.physics.air.GearWheelRole
import com.atsuishio.superbwarfare.physics.air.LandingGearLayout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import net.minecraft.world.phys.Vec3
import org.joml.Matrix3d
import org.joml.Quaterniond
import org.joml.Quaternionf
import org.joml.Vector3d
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 内置空中载具的原生 Spark 物理准入白名单与高层标定策略。
 */
internal object AirPhysicsPolicy {
    const val AIR_SHEEP_ID: String = "superbwarfare:air_sheep"
    const val KIROV_ID: String = "superbwarfare:kirov"
    const val HAPPIEST_GHAST_ID: String = "superbwarfare:happiest_ghast"
    const val DRONE_ID: String = "superbwarfare:drone"
    const val FPV_DRONE_ID: String = "superbwarfare:fpv_drone"
    const val AH_6_ID: String = "superbwarfare:ah_6"
    const val MI_28_ID: String = "superbwarfare:mi_28"
    const val TOM_6_ID: String = "superbwarfare:tom_6"
    const val KV_16_ID: String = "superbwarfare:kv_16"
    const val JU_87_ID: String = "superbwarfare:ju_87"
    const val A_10A_ID: String = "superbwarfare:a_10a"
    const val AC_130H_ID: String = "superbwarfare:ac_130h"

    private val ADMITTED_IDS: Set<String> = setOf(
        AIR_SHEEP_ID,
        KIROV_ID,
        HAPPIEST_GHAST_ID,
        DRONE_ID,
        FPV_DRONE_ID,
        AH_6_ID,
        MI_28_ID,
        TOM_6_ID,
        KV_16_ID,
        JU_87_ID,
        A_10A_ID,
        AC_130H_ID,
    )

    private val DRONE_IDS: Set<String> = setOf(
        DRONE_ID,
        FPV_DRONE_ID,
    )

    private val HELICOPTER_IDS: Set<String> = setOf(
        AH_6_ID,
        MI_28_ID,
    )

    private val FIXED_WING_IDS: Set<String> = setOf(
        TOM_6_ID,
        KV_16_ID,
        JU_87_ID,
        A_10A_ID,
        AC_130H_ID,
    )

    const val DEFAULT_AIRFRAME_FRICTION: Float = 0.45f
    const val DEFAULT_GRAVITY_MPS2: Double = 9.81
    private const val MIN_DRONE_MASS_KG: Float = 2.0f

    fun admits(vehicleId: String?): Boolean = vehicleId != null && vehicleId in ADMITTED_IDS

    fun isDrone(vehicleId: String?): Boolean = vehicleId != null && vehicleId in DRONE_IDS

    fun isHelicopter(vehicleId: String?): Boolean = vehicleId != null && vehicleId in HELICOPTER_IDS

    fun isFixedWing(vehicleId: String?): Boolean = vehicleId != null && vehicleId in FIXED_WING_IDS

    fun profileFor(vehicleId: String?, authoredMassTonnes: Float): AirPhysicsProfile? {
        if (vehicleId == null || !admits(vehicleId)) return null
        val rawMassKg = authoredMassTonnes * 1000f
        if (!rawMassKg.isFinite() || rawMassKg <= 0f) return null
        val massKg = if (vehicleId in DRONE_IDS) max(rawMassKg, MIN_DRONE_MASS_KG) else rawMassKg
        return AirPhysicsProfile(
            vehicleId = vehicleId,
            massKg = massKg,
        )
    }
}

/** 某型空中载具的高层载具级物理规格。 */
internal data class AirPhysicsProfile(
    val vehicleId: String,
    val massKg: Float,
    val friction: Float = AirPhysicsPolicy.DEFAULT_AIRFRAME_FRICTION,
) {
    init {
        require(vehicleId.isNotBlank())
        require(massKg.isFinite() && massKg > 0f)
        require(friction.isFinite() && friction >= 0f)
    }
}

/** 固定翼单个起落架缓冲机轮的原生装配计划（全为机身质心局部系量）。 */
internal data class NativeGearWheelPlan(
    val index: Int,
    val role: GearWheelRole,
    /** 机轮轮心相对机身最终 COM 的位置（m）。 */
    val hubInHullCom: Vector3d,
    val radiusM: Float,
    val halfWidthM: Float,
    val massKg: Float,
    val staticLoadN: Float,
    val travelUpM: Float,
    val travelDownM: Float,
    val springStiffnessNPerM: Float,
    val springDampingNsPerM: Float,
    val equilibriumOffsetM: Float,
    val steerable: Boolean,
    val braked: Boolean,
)

/**
 * 空中载具原生装配的完整力学计划（纯值不可变对象，脱离世界与实体引用）。
 */
internal data class NativeAirPlan(
    val hull: NativeHullPlan,
    val airSpec: AirPhysicsSpec,
    val totalMassKg: Float,
    val hullMassKg: Float,
    val gearWheels: List<NativeGearWheelPlan>,
    /** 机身 OBB 最低点相对车体 COM 的 Y 偏移（负值，单位 m），用于精确计算飞艇离地净空与雷达高度。 */
    val hullBottomOffsetFromComM: Double,
    val hullHalfExtents: Vector3d,
    val energyCostRate: Double,
    val sprintMultiplier: Double,
    val powerIncrement: Double,
    val powerDecrement: Double,
    val friction: Float,
) {
    companion object {
        private const val OLEO_DAMPING_RATIO: Double = 0.45
        private const val MIN_GEAR_WHEEL_MASS_KG: Float = 0.5f
        private const val MIN_PER_WHEEL_MASS_FRACTION: Float = 0.025f
        private const val MAX_GEAR_MASS_FRACTION: Float = 0.18f
        // Bullet 60 Hz 弹簧-阻尼稳定性上限：c * dt / m_wheel <= 1.2，避免轻轮/小轮出现周期性阻尼放大振荡。
        private const val MAX_WHEEL_DAMPING_PER_KG: Double = 72.0

        fun build(
            profile: AirPhysicsProfile,
            data: DefaultVehicleData,
            hullBoxes: List<NativeHullBox>,
            fallbackHalfWidth: Double,
            fallbackHeight: Double,
            mountedMassKg: Float = 0f,
            bonePosition: (String) -> Vec3? = { null },
        ): NativeAirPlan? = build(
            profile = profile,
            engineType = data.engineType,
            engineInfo = data.engineInfo,
            wheels = data.wheels,
            settings = data.physics,
            hullBoxes = hullBoxes,
            fallbackHalfWidth = fallbackHalfWidth,
            fallbackHeight = fallbackHeight,
            mountedMassKg = mountedMassKg,
            bonePosition = bonePosition,
        )

        fun build(
            profile: AirPhysicsProfile,
            engineType: EngineType,
            engineInfo: JsonObject,
            wheels: List<WheelInfo> = emptyList(),
            settings: VehiclePhysicsSettings = VehiclePhysicsSettings(),
            hullBoxes: List<NativeHullBox>,
            fallbackHalfWidth: Double,
            fallbackHeight: Double,
            mountedMassKg: Float = 0f,
            bonePosition: (String) -> Vec3? = { null },
        ): NativeAirPlan? {
            if (!profile.massKg.isFinite() || profile.massKg <= 0f) return null
            if (!mountedMassKg.isFinite() || mountedMassKg < 0f || mountedMassKg >= profile.massKg) return null
            val availableMassKg = profile.massKg - mountedMassKg
            if (availableMassKg <= 0f) return null

            val baseHull = NativeHullPlan.fromBindBoxes(hullBoxes, availableMassKg) ?: return null
            val comOff = settings.centerOfMassOffset
            val isFixedWingEngine = engineType == EngineType.AIRCRAFT || engineType == EngineType.TOM6

            // 固定翼按 AirVehicleSpecResolver 的基准原点（0, fallbackOriginY, 0）+ comOff 构造原始碰撞件，
            // 让 ReferenceComFoot、computeSafeComCorrection 与遮轮裁剪与既有标定严格对齐。
            val rawRefFoot = if (isFixedWingEngine) {
                Vector3d(comOff.x, fallbackHeight * 0.5 + comOff.y, comOff.z)
            } else {
                Vector3d(baseHull.massCenter).add(comOff.x, comOff.y, comOff.z)
            }
            if (!rawRefFoot.x.isFinite() || !rawRefFoot.y.isFinite() || !rawRefFoot.z.isFinite()) {
                return null
            }

            // 滑撬/支撑点直升机（如 AH-6）：若尾梁将体积质心拖出双滑撬支撑区间，将其拉回滑撬安全区防止停机向后坐地。
            if (engineType == EngineType.HELICOPTER && wheels.size >= 2) {
                val resolvedGearPts = wheels.mapNotNull { it.resolvePosition(bonePosition) }
                if (resolvedGearPts.size >= 2) {
                    val minZ = resolvedGearPts.minOf { it.z }
                    val maxZ = resolvedGearPts.maxOf { it.z }
                    val spanZ = (maxZ - minZ).coerceAtLeast(0.5)
                    val safeMinZ = minZ + spanZ * 0.22
                    val safeMaxZ = maxZ - spanZ * 0.22
                    if (rawRefFoot.z !in safeMinZ..safeMaxZ) {
                        rawRefFoot.z = (minZ + maxZ) * 0.5
                    }
                    val minX = resolvedGearPts.minOf { it.x } * 0.45
                    val maxX = resolvedGearPts.maxOf { it.x } * 0.45
                    rawRefFoot.x = rawRefFoot.x.coerceIn(minOf(minX, maxX), maxOf(minX, maxX))
                }
            }

            val rawParts = baseHull.boxes.map { box ->
                CollisionPart(
                    center = Vec3(
                        box.center.x - rawRefFoot.x,
                        box.center.y - rawRefFoot.y,
                        box.center.z - rawRefFoot.z,
                    ),
                    half = Vec3(box.halfExtents.x, box.halfExtents.y, box.halfExtents.z),
                    rotation = Quaternionf(
                        box.rotation.x.toFloat(),
                        box.rotation.y.toFloat(),
                        box.rotation.z.toFloat(),
                        box.rotation.w.toFloat(),
                    ),
                )
            }

            val obj = engineInfo
            fun num(key: String, default: Double): Double =
                obj[key]?.jsonPrimitive?.doubleOrNull?.takeIf { it.isFinite() } ?: default

            val defaultClamp = if (engineType == EngineType.DRONE) 30.0 else 514.0
            val speedRate = if (engineType == EngineType.AIRSHIP) {
                num("MaxForwardSpeedRate", 0.7)
            } else {
                num("SpeedRate", num("Speed", 1.0))
            }
            val yawSpeed = if (engineType == EngineType.AIRSHIP) {
                num("SteeringSpeed", 1.0)
            } else {
                num("YawSpeed", 1.0)
            }

            val airSpec = AirVehicleSpecResolver.resolve(
                AirResolverSource(
                    vehicleId = profile.vehicleId,
                    engineType = engineType,
                    wheels = wheels,
                    settings = settings,
                    authoredMassKg = profile.massKg,
                    rawHullParts = rawParts,
                    fallbackOriginY = fallbackHeight * 0.5,
                    hasGear = obj["HasGear"]?.jsonPrimitive?.content?.toBooleanStrictOrNull() ?: true,
                    gearRotateAngleDeg = num("GearRotateAngle", 85.0),
                    pitchSpeed = num("PitchSpeed", 1.0),
                    yawSpeed = yawSpeed,
                    rollSpeed = num("RollSpeed", 1.0),
                    liftSpeed = num("LiftSpeed", 1.0),
                    speedRate = speedRate,
                    resistance = num("Resistance", 1.0),
                    clampPitchDeg = num("ClampPitch", defaultClamp),
                    clampRollDeg = num("ClampRoll", defaultClamp),
                    hasStukaSound = obj["HasStukaSound"]?.jsonPrimitive?.content?.toBooleanStrictOrNull() ?: false,
                    maxBackwardSpeedRate = abs(num("MaxBackwardSpeedRate", 0.6)),
                    maxUpSpeedRate = num("MaxUpSpeedRate", 0.5),
                    maxDownSpeedRate = num("MaxDownSpeedRate", 0.5),
                    floatHeightM = num("FloatHeight", 3.0),
                    rotationInertia = num("RotationInertia", 1.0),
                    bonePosition = bonePosition,
                ),
            ) ?: return null

            val hasWheeledGear = airSpec.gearLayout != LandingGearLayout.SKID && airSpec.gearStations.isNotEmpty()
            val finalMassCenter: Vector3d
            val finalBoxes: List<NativeHullBox>
            val hullMassKg: Float
            val gearPlans: List<NativeGearWheelPlan>

            if (hasWheeledGear) {
                finalMassCenter = Vector3d(
                    airSpec.bodyLocalCenter.x,
                    airSpec.bodyLocalCenter.y,
                    airSpec.bodyLocalCenter.z,
                )
                val finalizedParts = AirVehicleSpecResolver.finalizeAirHullParts(rawParts, airSpec)
                finalBoxes = finalizedParts.map { part ->
                    val q = Quaterniond(
                        part.rotation.x.toDouble(),
                        part.rotation.y.toDouble(),
                        part.rotation.z.toDouble(),
                        part.rotation.w.toDouble(),
                    )
                    if (q.lengthSquared() < 1.0e-8) q.identity() else q.normalize()
                    NativeHullBox(
                        center = Vector3d(
                            finalMassCenter.x + part.center.x,
                            finalMassCenter.y + part.center.y,
                            finalMassCenter.z + part.center.z,
                        ),
                        halfExtents = Vector3d(part.half.x, part.half.y, part.half.z),
                        rotation = q,
                    )
                }

                val stationCount = airSpec.gearStations.size
                // 单轮下限取机身可用质量的 2.5%（总起落架质量上限 18%），避免 20t~60t 重型机在 Bullet PGS 下
                // 出现 60:1~128:1 的悬殊刚体质量比导致小轮滑移震荡，同时严格保持整机总质量守恒。
                val minTotalGearForStability = (availableMassKg * MIN_PER_WHEEL_MASS_FRACTION * stationCount)
                    .coerceAtMost(availableMassKg * MAX_GEAR_MASS_FRACTION)
                val rawGearTotalKg = max(availableMassKg * airSpec.gearMassFraction, minTotalGearForStability).coerceIn(
                    MIN_GEAR_WHEEL_MASS_KG * stationCount,
                    availableMassKg * 0.25f,
                )
                val perWheelMassKg = (rawGearTotalKg / stationCount.toFloat()).coerceAtLeast(MIN_GEAR_WHEEL_MASS_KG)
                val totalGearMassKg = perWheelMassKg * stationCount.toFloat()
                hullMassKg = (availableMassKg - totalGearMassKg).coerceAtLeast(availableMassKg * 0.5f)
                val gravity = settings.gravity.takeIf { it.isFinite() && it > 0.1 }
                    ?: AirPhysicsPolicy.DEFAULT_GRAVITY_MPS2
                gearPlans = buildGearWheelPlans(
                    airSpec = airSpec,
                    totalMassKg = profile.massKg,
                    perWheelMassKg = perWheelMassKg,
                    gravity = gravity,
                )
            } else {
                finalMassCenter = rawRefFoot
                finalBoxes = baseHull.boxes
                hullMassKg = availableMassKg
                gearPlans = emptyList()
            }

            if (finalBoxes.isEmpty()) return null

            var radius = 0.0
            var minX = Double.POSITIVE_INFINITY
            var maxX = Double.NEGATIVE_INFINITY
            var minY = Double.POSITIVE_INFINITY
            var maxY = Double.NEGATIVE_INFINITY
            var minZ = Double.POSITIVE_INFINITY
            var maxZ = Double.NEGATIVE_INFINITY
            val rotMat = Matrix3d()
            val corner = Vector3d()

            for (box in finalBoxes) {
                val reach = box.center.distance(finalMassCenter) + box.halfExtents.length()
                if (!reach.isFinite()) return null
                if (reach > radius) radius = reach

                val cx = box.center.x - finalMassCenter.x
                val cy = box.center.y - finalMassCenter.y
                val cz = box.center.z - finalMassCenter.z
                val hx = box.halfExtents.x
                val hy = box.halfExtents.y
                val hz = box.halfExtents.z
                rotMat.set(box.rotation)
                for (sx in -1..1 step 2) {
                    for (sy in -1..1 step 2) {
                        for (sz in -1..1 step 2) {
                            corner.set(sx * hx, sy * hy, sz * hz).mul(rotMat)
                            val px = cx + corner.x
                            val py = cy + corner.y
                            val pz = cz + corner.z
                            if (px < minX) minX = px
                            if (px > maxX) maxX = px
                            if (py < minY) minY = py
                            if (py > maxY) maxY = py
                            if (pz < minZ) minZ = pz
                            if (pz > maxZ) maxZ = pz
                        }
                    }
                }
            }
            for (gw in gearPlans) {
                val reach = gw.hubInHullCom.length() + gw.radiusM.toDouble()
                if (reach > radius) radius = reach
                val wheelBottom = gw.hubInHullCom.y - gw.radiusM.toDouble()
                if (wheelBottom < minY) minY = wheelBottom
            }
            if (!radius.isFinite() || radius <= 0.0 || abs(radius) > 128.0) return null
            if (!minX.isFinite() || !minY.isFinite() || !minZ.isFinite()) return null

            val hull = NativeHullPlan(
                boxes = finalBoxes,
                massCenter = finalMassCenter,
                massKg = hullMassKg,
                boundingRadius = radius,
            )

            val energyCost = num("EnergyCostRate", 0.0).coerceAtLeast(0.0)
            val defaultSprint = if (engineType == EngineType.DRONE) 1.5 else 1.0
            val sprintMul = num("SprintMultiply", defaultSprint).coerceAtLeast(1.0)
            val powerInc = num("Increment", 1.0).coerceIn(0.1, 4.0)
            val powerDec = num("Decrement", 1.0).coerceIn(0.1, 4.0)

            return NativeAirPlan(
                hull = hull,
                airSpec = airSpec,
                totalMassKg = profile.massKg,
                hullMassKg = hullMassKg,
                gearWheels = gearPlans,
                hullBottomOffsetFromComM = minY,
                hullHalfExtents = Vector3d(
                    max(abs(minX), abs(maxX)).coerceAtLeast(0.4),
                    max(abs(minY), abs(maxY)).coerceAtLeast(0.4),
                    max(abs(minZ), abs(maxZ)).coerceAtLeast(0.4),
                ),
                energyCostRate = energyCost,
                sprintMultiplier = sprintMul,
                powerIncrement = powerInc,
                powerDecrement = powerDec,
                friction = profile.friction,
            )
        }

        /** 按前后起落架相对质心纵臂静态分配轮荷，并按机身油气支柱固有频率标定弹簧刚度与临界阻尼。 */
        private fun buildGearWheelPlans(
            airSpec: AirPhysicsSpec,
            totalMassKg: Float,
            perWheelMassKg: Float,
            gravity: Double,
        ): List<NativeGearWheelPlan> {
            val stations = airSpec.gearStations
            if (stations.isEmpty()) return emptyList()
            val totalWeightN = totalMassKg.toDouble() * gravity
            val frontStations = stations.filter { it.hubPositionInCom.z >= 0.0 }
            val rearStations = stations.filter { it.hubPositionInCom.z < 0.0 }

            val loadByIndex = DoubleArray(stations.size) { totalWeightN / stations.size }
            if (frontStations.isNotEmpty() && rearStations.isNotEmpty()) {
                val zFront = frontStations.map { it.hubPositionInCom.z }.average()
                val zRear = rearStations.map { it.hubPositionInCom.z }.average()
                val wheelbase = (zFront - zRear).coerceAtLeast(0.25)
                val frontShare = ((-zRear) / wheelbase).coerceIn(0.12, 0.88)
                val rearShare = 1.0 - frontShare
                val perFront = totalWeightN * frontShare / frontStations.size
                val perRear = totalWeightN * rearShare / rearStations.size
                for (st in frontStations) loadByIndex[st.index] = perFront
                for (st in rearStations) loadByIndex[st.index] = perRear
            }

            val omega = 2.0 * PI * airSpec.aero.oleoFrequencyHz.coerceIn(1.6, 4.2)
            return stations.map { st ->
                val staticLoadN = loadByIndex[st.index].coerceAtLeast(totalWeightN * 0.06)
                val sprungMassKg = (staticLoadN / gravity).coerceAtLeast(0.5)
                val travelUp = st.travelUp.toFloat().coerceIn(0.05f, 0.45f)
                val travelDown = st.travelDown.toFloat().coerceIn(0.04f, 0.30f)
                // 使静态下沉量落在上行程的 ~40%~50%，保留落地压缩吸能余量，同时受 60 Hz 轮体质量稳定性上限约束。
                val naturalK = sprungMassKg * omega * omega
                val sagFloorK = staticLoadN / max(0.035, travelUp * 0.50)
                val stiffness = max(naturalK, sagFloorK)
                val rawDamping = 2.0 * OLEO_DAMPING_RATIO * sqrt(stiffness * sprungMassKg)
                val damping = rawDamping.coerceAtMost(perWheelMassKg.toDouble() * MAX_WHEEL_DAMPING_PER_KG)
                val eqOffset = -(staticLoadN / stiffness).coerceIn(0.0, min(travelUp * 0.55, travelDown * 0.80))

                NativeGearWheelPlan(
                    index = st.index,
                    role = st.role,
                    hubInHullCom = Vector3d(st.hubPositionInCom.x, st.hubPositionInCom.y, st.hubPositionInCom.z),
                    radiusM = st.radius.toFloat().coerceAtLeast(0.08f),
                    halfWidthM = st.halfWidth.toFloat().coerceAtLeast(0.04f),
                    massKg = perWheelMassKg,
                    staticLoadN = staticLoadN.toFloat(),
                    travelUpM = travelUp,
                    travelDownM = travelDown,
                    springStiffnessNPerM = stiffness.toFloat(),
                    springDampingNsPerM = damping.toFloat(),
                    equilibriumOffsetM = eqOffset.toFloat(),
                    steerable = st.steerable,
                    braked = st.braked,
                )
            }
        }
    }
}
