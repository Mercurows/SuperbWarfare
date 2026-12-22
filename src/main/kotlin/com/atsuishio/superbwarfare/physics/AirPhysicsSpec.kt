package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.data.vehicle.DefaultVehicleData
import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineType
import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelInfo
import com.atsuishio.superbwarfare.physics.air.AirPhysicsSpec
import com.atsuishio.superbwarfare.physics.air.AirResolverSource
import com.atsuishio.superbwarfare.physics.air.AirVehicleSpecResolver
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import net.minecraft.world.phys.Vec3
import org.joml.Matrix3d
import org.joml.Vector3d
import kotlin.math.abs
import kotlin.math.max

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

    private val ADMITTED_IDS: Set<String> = setOf(
        AIR_SHEEP_ID,
        KIROV_ID,
        HAPPIEST_GHAST_ID,
        DRONE_ID,
        FPV_DRONE_ID,
        AH_6_ID,
        MI_28_ID,
    )

    private val DRONE_IDS: Set<String> = setOf(
        DRONE_ID,
        FPV_DRONE_ID,
    )

    private val HELICOPTER_IDS: Set<String> = setOf(
        AH_6_ID,
        MI_28_ID,
    )

    const val DEFAULT_AIRFRAME_FRICTION: Float = 0.45f
    const val DEFAULT_GRAVITY_MPS2: Double = 9.81
    private const val MIN_DRONE_MASS_KG: Float = 2.0f

    fun admits(vehicleId: String?): Boolean = vehicleId != null && vehicleId in ADMITTED_IDS

    fun isDrone(vehicleId: String?): Boolean = vehicleId != null && vehicleId in DRONE_IDS

    fun isHelicopter(vehicleId: String?): Boolean = vehicleId != null && vehicleId in HELICOPTER_IDS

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

/**
 * 空中载具原生装配的完整力学计划（纯值不可变对象，脱离世界与实体引用）。
 */
internal data class NativeAirPlan(
    val hull: NativeHullPlan,
    val airSpec: AirPhysicsSpec,
    val totalMassKg: Float,
    val hullMassKg: Float,
    /** 机身 OBB 最低点相对车体 COM 的 Y 偏移（负值，单位 m），用于精确计算飞艇离地净空与雷达高度。 */
    val hullBottomOffsetFromComM: Double,
    val hullHalfExtents: Vector3d,
    val energyCostRate: Double,
    val sprintMultiplier: Double,
    val friction: Float,
) {
    companion object {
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
            val hullMassKg = profile.massKg - mountedMassKg
            if (hullMassKg <= 0f) return null

            val baseHull = NativeHullPlan.fromBindBoxes(hullBoxes, hullMassKg) ?: return null
            val comOff = settings.centerOfMassOffset
            val shiftedMassCenter = Vector3d(baseHull.massCenter).add(comOff.x, comOff.y, comOff.z)
            if (!shiftedMassCenter.x.isFinite() || !shiftedMassCenter.y.isFinite() || !shiftedMassCenter.z.isFinite()) {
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
                    if (shiftedMassCenter.z !in safeMinZ..safeMaxZ) {
                        shiftedMassCenter.z = (minZ + maxZ) * 0.5
                    }
                    val minX = resolvedGearPts.minOf { it.x } * 0.45
                    val maxX = resolvedGearPts.maxOf { it.x } * 0.45
                    shiftedMassCenter.x = shiftedMassCenter.x.coerceIn(minOf(minX, maxX), maxOf(minX, maxX))
                }
            }

            var radius = 0.0
            var minX = Double.POSITIVE_INFINITY
            var maxX = Double.NEGATIVE_INFINITY
            var minY = Double.POSITIVE_INFINITY
            var maxY = Double.NEGATIVE_INFINITY
            var minZ = Double.POSITIVE_INFINITY
            var maxZ = Double.NEGATIVE_INFINITY
            val rotMat = Matrix3d()
            val corner = Vector3d()
            val rawParts = ArrayList<CollisionPart>(baseHull.boxes.size)

            for (box in baseHull.boxes) {
                val reach = box.center.distance(shiftedMassCenter) + box.halfExtents.length()
                if (!reach.isFinite()) return null
                if (reach > radius) radius = reach

                val cx = box.center.x - shiftedMassCenter.x
                val cy = box.center.y - shiftedMassCenter.y
                val cz = box.center.z - shiftedMassCenter.z
                val hx = box.halfExtents.x
                val hy = box.halfExtents.y
                val hz = box.halfExtents.z
                rawParts += CollisionPart(
                    center = Vec3(cx, cy, cz),
                    half = Vec3(hx, hy, hz),
                    rotation = org.joml.Quaternionf(
                        box.rotation.x.toFloat(),
                        box.rotation.y.toFloat(),
                        box.rotation.z.toFloat(),
                        box.rotation.w.toFloat(),
                    ),
                )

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
            if (!radius.isFinite() || radius <= 0.0 || abs(radius) > 128.0) return null
            if (!minX.isFinite() || !minY.isFinite() || !minZ.isFinite()) return null

            val hull = NativeHullPlan(
                boxes = baseHull.boxes,
                massCenter = shiftedMassCenter,
                massKg = hullMassKg,
                boundingRadius = radius,
            )

            val obj = engineInfo
            fun num(key: String, default: Double): Double =
                obj[key]?.jsonPrimitive?.doubleOrNull?.takeIf { it.isFinite() } ?: default

            val engine = engineType
            val defaultClamp = if (engine == EngineType.DRONE) 30.0 else 514.0
            val speedRate = if (engine == EngineType.AIRSHIP) {
                num("MaxForwardSpeedRate", 0.7)
            } else {
                num("SpeedRate", num("Speed", 1.0))
            }
            val yawSpeed = if (engine == EngineType.AIRSHIP) {
                num("SteeringSpeed", 1.0)
            } else {
                num("YawSpeed", 1.0)
            }

            val airSpec = AirVehicleSpecResolver.resolve(
                AirResolverSource(
                    vehicleId = profile.vehicleId,
                    engineType = engine,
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

            val energyCost = num("EnergyCostRate", 0.0).coerceAtLeast(0.0)
            val defaultSprint = if (engine == EngineType.DRONE) 1.5 else 1.0
            val sprintMul = num("SprintMultiply", defaultSprint).coerceAtLeast(1.0)

            return NativeAirPlan(
                hull = hull,
                airSpec = airSpec,
                totalMassKg = profile.massKg,
                hullMassKg = hullMassKg,
                hullBottomOffsetFromComM = minY,
                hullHalfExtents = Vector3d(
                    max(abs(minX), abs(maxX)).coerceAtLeast(0.4),
                    max(abs(minY), abs(maxY)).coerceAtLeast(0.4),
                    max(abs(minZ), abs(maxZ)).coerceAtLeast(0.4),
                ),
                energyCostRate = energyCost,
                sprintMultiplier = sprintMul,
                friction = profile.friction,
            )
        }
    }
}
