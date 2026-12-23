package com.atsuishio.superbwarfare.physics.air

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.api.physics.VehiclePhysicsModel
import com.atsuishio.superbwarfare.api.physics.VehiclePhysicsRegistry
import com.atsuishio.superbwarfare.data.vehicle.DefaultVehicleData
import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineInfo
import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineType
import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelInfo
import com.atsuishio.superbwarfare.physics.CollisionPart
import com.atsuishio.superbwarfare.physics.VehiclePhysicsSettings
import com.atsuishio.superbwarfare.physics.VehiclePhysicsUnits
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleDefinitions
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.minecraft.world.phys.Vec3
import org.joml.Matrix3d
import org.joml.Quaternionf
import java.util.Optional
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 纯值输入规范（无 Minecraft Registry 或 Entity 依赖），方便生产逻辑与无服务端单元测试共用统一解析代码。
 */
data class AirResolverSource(
    val vehicleId: String,
    val engineType: EngineType,
    /** 起落架/滑撬轮站，来自既有 `Wheels` 数据。 */
    val wheels: List<WheelInfo> = emptyList(),
    val settings: VehiclePhysicsSettings,
    val authoredMassKg: Float,
    val rawHullParts: List<CollisionPart>,
    val fallbackOriginY: Double = 1.0,
    val hasGear: Boolean = true,
    val gearRotateAngleDeg: Double = 85.0,
    val pitchSpeed: Double = 1.0,
    val yawSpeed: Double = 1.0,
    val rollSpeed: Double = 1.0,
    val liftSpeed: Double = 1.0,
    val speedRate: Double = 1.0,
    val resistance: Double = 1.0,
    val clampPitchDeg: Double = 514.0,
    val clampRollDeg: Double = 514.0,
    val hasStukaSound: Boolean = false,
    val maxBackwardSpeedRate: Double = 0.6,
    val maxUpSpeedRate: Double = 0.5,
    val maxDownSpeedRate: Double = 0.5,
    val floatHeightM: Double = 3.0,
    val rotationInertia: Double = 1.0,
    /** 将 `Wheels.Position` 中的骨骼名解析为载具局部坐标（绑定姿态骨骼 pivot）。 */
    val bonePosition: (String) -> Vec3? = { null },
)

private data class ResolvedAirWheel(val wheel: WheelInfo, val position: Vec3)

/**
 * 空中载具物理参数、起落架站位及机身复合碰撞形状通用解析器。
 *
 * 所有 8 款空中载具均从其现有的 [DefaultVehicleData]、[EngineInfo]、`Wheels` 与
 * `OBB` 几何尺寸直接导出物理参数，不硬编码任何单一机型 ID；若在 `sbw/vehicles/<id>.json`
 * 中声明了 `Physics.Air` 可选覆盖块，则在自动基准之上叠加微调项。
 */
object AirVehicleSpecResolver {
    private const val AIR_DENSITY_KG_PER_M3 = 1.225
    private const val MIN_COLLISION_THICKNESS_M = 0.08
    private val overrideJson = Json { ignoreUnknownKeys = true; isLenient = true }
    private val overrideCache = ConcurrentHashMap<String, Optional<AirPhysicsOverride>>()

    /** 从实体的 [DefaultVehicleData] 解析完整 [AirPhysicsSpec]。 */
    @JvmOverloads
    fun resolve(
        vehicleId: String,
        data: DefaultVehicleData,
        settings: VehiclePhysicsSettings,
        authoredMassKg: Float,
        rawHullParts: List<CollisionPart>,
        fallbackOriginY: Double = 1.0,
        model: VehiclePhysicsModel? = settings.model ?: VehiclePhysicsRegistry.resolveModel(vehicleId, data),
        bonePosition: (String) -> Vec3? = { null },
    ): AirPhysicsSpec? {
        if (model?.isAir != true) return null
        val obj: JsonObject = data.engineInfo
        fun num(key: String, default: Double): Double =
            obj[key]?.jsonPrimitive?.doubleOrNull?.takeIf { it.isFinite() } ?: default
        fun bool(key: String, default: Boolean): Boolean =
            obj[key]?.jsonPrimitive?.booleanOrNull ?: default
        val engine = model.controlEngine(data.engineType)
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
        return resolve(
            AirResolverSource(
                vehicleId = vehicleId,
                engineType = engine,
                wheels = data.wheels,
                settings = settings,
                authoredMassKg = authoredMassKg,
                rawHullParts = rawHullParts,
                fallbackOriginY = fallbackOriginY,
                hasGear = bool("HasGear", true),
                gearRotateAngleDeg = 85.0,
                pitchSpeed = num("PitchSpeed", 1.0),
                yawSpeed = yawSpeed,
                rollSpeed = num("RollSpeed", 1.0),
                rotationInertia = num("RotationInertia", 1.0),
                liftSpeed = num("LiftSpeed", 1.0),
                speedRate = speedRate,
                resistance = num("Resistance", 1.0),
                clampPitchDeg = num("ClampPitch", defaultClamp),
                clampRollDeg = num("ClampRoll", defaultClamp),
                hasStukaSound = bool("HasStukaSound", false),
                maxBackwardSpeedRate = num("MaxBackwardSpeedRate", 0.6),
                maxUpSpeedRate = num("MaxUpSpeedRate", 0.5),
                maxDownSpeedRate = num("MaxDownSpeedRate", 0.5),
                floatHeightM = num("FloatHeight", 3.0),
                bonePosition = bonePosition,
            ),
            model,
        )
    }

    /**
     * 纯几何与气动规范解析核心；支持内建及任意附属模组的空中载具。
     */
    @JvmOverloads
    fun resolve(
        source: AirResolverSource,
        resolvedModel: VehiclePhysicsModel? = source.settings.model
            ?: VehiclePhysicsRegistry.resolveModel(source.vehicleId)
            ?: when (source.engineType) {
                EngineType.HELICOPTER -> VehiclePhysicsModel.HELICOPTER_MULTIBODY
                EngineType.AIRCRAFT, EngineType.TOM6 -> VehiclePhysicsModel.FIXED_WING_MULTIBODY
                EngineType.DRONE, EngineType.FPV_DRONE -> VehiclePhysicsModel.DRONE_MULTIBODY
                EngineType.AIRSHIP -> VehiclePhysicsModel.AIRSHIP_MULTIBODY
                else -> null
            },
    ): AirPhysicsSpec? {
        val vehicleId = source.vehicleId
        if (resolvedModel == null || !resolvedModel.isAir) return null
        val kind = when (resolvedModel) {
            VehiclePhysicsModel.HELICOPTER_MULTIBODY -> AirCraftKind.HELICOPTER
            VehiclePhysicsModel.FIXED_WING_MULTIBODY -> AirCraftKind.FIXED_WING
            VehiclePhysicsModel.DRONE_MULTIBODY ->
                if (source.engineType == EngineType.FPV_DRONE) AirCraftKind.FPV_DRONE else AirCraftKind.DRONE
            VehiclePhysicsModel.AIRSHIP_MULTIBODY -> AirCraftKind.AIRSHIP
            else -> return null
        }

        val engine = resolvedModel.controlEngine(source.engineType)
        val isDrone = kind == AirCraftKind.DRONE || kind == AirCraftKind.FPV_DRONE
        val isAirship = kind == AirCraftKind.AIRSHIP
        val controlScheme = if (engine == EngineType.TOM6) {
            FlightControlScheme.FOLLOW_LOOK
        } else {
            FlightControlScheme.MANUAL_STICK
        }

        val hasRetractableGear = kind == AirCraftKind.FIXED_WING &&
            engine != EngineType.TOM6 &&
            source.hasGear

        val override = source.settings.air ?: loadOverride(vehicleId)

        // 原始参考原点（与 VehiclePhysics.buildSpec 提取 rawHullParts 所用参考原点严格一致）
        val rawRefFoot = Vec3(0.0, source.fallbackOriginY, 0.0).add(source.settings.centerOfMassOffset)
        // 与既有非 Collision 载具一致：有显式标定参考质心时优先采用，避免退化到 bbHeight / 2
        val overrideRefFoot = override?.referenceComFoot
            ?.takeIf { it.size == 3 && it.all(Double::isFinite) }
            ?.let { Vec3(it[0], it[1], it[2]).add(source.settings.centerOfMassOffset) }
        val rawComFoot = overrideRefFoot ?: rawRefFoot
        val overrideShift = rawComFoot.subtract(rawRefFoot)

        val massKg = if (isDrone) {
            source.authoredMassKg.toDouble().coerceAtLeast(2.0)
        } else {
            source.authoredMassKg.toDouble().coerceAtLeast(1.0)
        }
        // Wheels.Position 支持坐标或骨骼名；统一解析为轮心后，起落架分类、滑撬和重心修正使用轮心向下的触地点。
        val resolvedWheels = source.wheels.mapNotNull { wheel ->
            val position = wheel.resolvePosition(source.bonePosition) ?: return@mapNotNull null
            ResolvedAirWheel(wheel, position)
        }
        if (resolvedWheels.size != source.wheels.size) {
            Mod.LOGGER.warn(
                "Air vehicle {} dropped {} wheel station(s) with unresolved Position bone",
                vehicleId, source.wheels.size - resolvedWheels.size,
            )
        }
        val gearPoints = resolvedWheels.map { resolved ->
            Vec3(resolved.position.x, resolved.position.y - resolved.wheel.radius, resolved.position.z)
        }

        val gearLayout = classifyLandingGear(kind, hasRetractableGear, gearPoints)
        val safeComCorrection = if (isAirship) Vec3.ZERO else computeSafeComCorrection(gearLayout, gearPoints, rawComFoot)
        val comCorrection = overrideShift.add(safeComCorrection)
        val bodyLocalCenter = rawRefFoot.add(comCorrection)
        val shiftedRawParts = if (comCorrection.lengthSqr() > 1.0e-8) {
            source.rawHullParts.map { it.copy(center = it.center.subtract(comCorrection)) }
        } else {
            source.rawHullParts
        }

        val gearStations: List<GearStationSpec>
        val skidFeet: List<SkidSpec>
        when (gearLayout) {
            LandingGearLayout.SKID -> {
                gearStations = emptyList()
                skidFeet = when {
                    isAirship -> emptyList()
                    isDrone && gearPoints.isEmpty() -> buildDroneSkidFeet(bodyLocalCenter)
                    else -> buildSkidFeet(gearPoints, bodyLocalCenter)
                }
            }
            LandingGearLayout.FIXED_WHEEL, LandingGearLayout.RETRACTABLE_WHEEL -> {
                skidFeet = emptyList()
                gearStations = buildWheelStations(resolvedWheels, bodyLocalCenter)
            }
        }

        // 先对固定起落架低垂轮裤做同源裁剪，再估算有效气动/惯量包围尺寸，避免 Ju-87 轮裤异常拉高 extent.y
        val extentParts = if (gearLayout != LandingGearLayout.SKID && gearStations.isNotEmpty()) {
            val singleFallbackBox = shiftedRawParts.size == 1
            val globalClearance = gearStations.minOf {
                it.hubPositionInCom.y - it.radius * 0.35 + it.travelUp * 0.45
            }
            shiftedRawParts.mapNotNull { clipPartAboveGear(it, gearStations, singleFallbackBox, globalClearance) }
                .ifEmpty { shiftedRawParts }
        } else {
            shiftedRawParts
        }

        val geometryBounds = computeChassisExtent(
            extentParts,
            gearStations,
            skidFeet,
            bodyLocalCenter,
        )

        val aero = deriveAeroSpec(
            kind = kind,
            controlScheme = controlScheme,
            massKg = massKg,
            gravity = source.settings.gravity.coerceAtLeast(1.0),
            extent = geometryBounds,
            source = source,
            override = override,
        )

        val gearMassFraction = override?.gearMassFraction ?: when {
            gearLayout == LandingGearLayout.SKID -> 0f
            massKg >= 1000.0 -> 0.045f
            massKg >= 100.0 -> 0.085f
            else -> 0.16f
        }

        return AirPhysicsSpec(
            vehicleId = vehicleId,
            kind = kind,
            gearLayout = gearLayout,
            controlScheme = controlScheme,
            hasGear = hasRetractableGear,
            gearRotateAngleDeg = source.gearRotateAngleDeg,
            gearRetractRatePerS = 0.55,
            gearMassFraction = gearMassFraction,
            gearStations = gearStations,
            skidFeet = skidFeet,
            aero = aero,
            wreckYawRateRadPerS = override?.wreckYawRateRadPerS?.takeIf { it.isFinite() } ?: -0.85,
            wreckRollRateRadPerS = override?.wreckRollRateRadPerS?.takeIf { it.isFinite() } ?: 1.45,
            chassisHalfExtents = geometryBounds,
            bodyLocalCenter = bodyLocalCenter,
            comCorrectionFromRaw = comCorrection,
            airshipFloatHeightM = source.floatHeightM.coerceIn(0.2, 24.0),
            airshipMaxBackwardMps = (10.0 * source.maxBackwardSpeedRate.coerceIn(0.1, 3.0)).coerceIn(2.5, 22.0),
            airshipMaxUpMps = (8.0 * source.maxUpSpeedRate.coerceIn(0.1, 3.0)).coerceIn(1.5, 16.0),
            airshipMaxDownMps = (8.0 * source.maxDownSpeedRate.coerceIn(0.1, 3.0)).coerceIn(1.5, 16.0),
        )
    }

    /**
     * 检查默认包围盒几何中心是否落入三/四点起落架或双滑撬支撑多边形安全区内（防止巨大垂尾或尾椎
     * 将外包车体中心拖出主轮/滑撬之外导致地面向后翘头坐地），若越界则沿纵向将其平滑移入
     * 航空静稳定支撑重心位。
     */
    private fun computeSafeComCorrection(
        gearLayout: LandingGearLayout,
        gearPoints: List<Vec3>,
        rawComFoot: Vec3,
    ): Vec3 {
        if (gearPoints.isEmpty()) return Vec3.ZERO
        if (gearLayout == LandingGearLayout.SKID) {
            if (gearPoints.size < 2) return Vec3.ZERO
            val minZ = gearPoints.minOf { it.z }
            val maxZ = gearPoints.maxOf { it.z }
            val spanZ = (maxZ - minZ).coerceAtLeast(0.5)
            val safeMinZ = minZ + spanZ * 0.22
            val safeMaxZ = maxZ - spanZ * 0.22
            val idealZ = (minZ + maxZ) * 0.5
            val minX = gearPoints.minOf { it.x } * 0.45
            val maxX = gearPoints.maxOf { it.x } * 0.45
            val clampedX = rawComFoot.x.coerceIn(min(minX, maxX), max(minX, maxX))
            val targetZ = if (rawComFoot.z in safeMinZ..safeMaxZ) rawComFoot.z else idealZ
            return Vec3(clampedX - rawComFoot.x, 0.0, targetZ - rawComFoot.z)
        }
        if (gearPoints.size < 3) return Vec3.ZERO
        val minZ = gearPoints.minOf { it.z }
        val maxZ = gearPoints.maxOf { it.z }
        val spanZ = maxZ - minZ
        if (spanZ < 0.5) return Vec3.ZERO
        val midZ = (minZ + maxZ) * 0.5
        val frontCount = gearPoints.count { it.z >= midZ }
        val rearCount = gearPoints.count { it.z < midZ }

        val (safeMinZ, safeMaxZ, idealZ) = when {
            // 前三点构型（如 AC-130H、A-10A）：重心应位于主轮稍前方 18% 轮距处
            frontCount == 1 && rearCount >= 2 -> {
                val mainZ = gearPoints.filter { it.z < midZ }.map { it.z }.average()
                val noseZ = gearPoints.first { it.z >= midZ }.z
                val wb = (noseZ - mainZ).coerceAtLeast(0.5)
                Triple(mainZ + wb * 0.14, noseZ - wb * 0.18, mainZ + wb * 0.18)
            }
            // 后三点构型（如 Mi-28、Ju-87）：重心应位于主轮后方 18%～35% 轮距处
            rearCount == 1 && frontCount >= 2 -> {
                val mainZ = gearPoints.filter { it.z >= midZ }.map { it.z }.average()
                val tailZ = gearPoints.first { it.z < midZ }.z
                val wb = (mainZ - tailZ).coerceAtLeast(0.5)
                Triple(tailZ + wb * 0.18, mainZ - wb * 0.14, mainZ - wb * 0.28)
            }
            // 四点宽支撑：留出 15% 内边界
            else -> Triple(minZ + spanZ * 0.15, maxZ - spanZ * 0.15, midZ)
        }

        val minX = gearPoints.minOf { it.x } * 0.65
        val maxX = gearPoints.maxOf { it.x } * 0.65
        val clampedX = rawComFoot.x.coerceIn(min(minX, maxX), max(minX, maxX))
        val targetZ = if (rawComFoot.z in safeMinZ..safeMaxZ) rawComFoot.z else idealZ
        return Vec3(clampedX - rawComFoot.x, 0.0, targetZ - rawComFoot.z)
    }

    /**
     * 对固定机身碰撞件执行通用遮轮/低垂部裁剪，并将滑撬触地体合并入机身复合形状。
     *
     * 典型生效场景：
     * - 后三点固定起落架的机轮整流罩/裤兜（底部低于轮子停放压缩顶界）会被安全上抬至轮毂之上；
     * - 仅有一块整体地面盒体的超轻型载具会把盒底上抬，给四周起落架轮留出压缩余量；
     * - 滑撬式直升机将触地以下机身微幅抬高留出滑撬高度，并在机腹下方添加两侧长窄平滑滑撬触地几何体。
     */
    fun finalizeAirHullParts(
        parts: List<CollisionPart>,
        spec: AirPhysicsSpec,
    ): List<CollisionPart> {
        val result = ArrayList<CollisionPart>(parts.size + spec.skidFeet.size)
        val shiftedParts = if (spec.comCorrectionFromRaw.lengthSqr() > 1.0e-8) {
            parts.map { it.copy(center = it.center.subtract(spec.comCorrectionFromRaw)) }
        } else {
            parts
        }
        if (spec.gearLayout != LandingGearLayout.SKID && spec.gearStations.isNotEmpty()) {
            val singleFallbackBox = shiftedParts.size == 1
            val globalClearance = spec.gearStations.minOf {
                it.hubPositionInCom.y - it.radius * 0.35 + it.travelUp * 0.45
            }
            for (part in shiftedParts) {
                val clipped = clipPartAboveGear(part, spec.gearStations, singleFallbackBox, globalClearance)
                if (clipped != null) result += clipped
            }
        } else if (spec.gearLayout == LandingGearLayout.SKID && spec.skidFeet.isNotEmpty()) {
            val skidTopY = spec.skidFeet.maxOf { it.centerInCom.y + it.halfExtents.y } + 0.04
            for (part in shiftedParts) {
                val nearlyAxisAligned = abs(part.rotation.w) > 0.99f && abs(part.rotation.x) < 0.1f && abs(part.rotation.z) < 0.1f
                if (nearlyAxisAligned && (part.center.y - part.half.y) < skidTopY) {
                    val origMaxY = part.center.y + part.half.y
                    val rem = origMaxY - skidTopY
                    if (rem >= MIN_COLLISION_THICKNESS_M) {
                        result += part.copy(
                            half = Vec3(part.half.x, rem * 0.5, part.half.z),
                            heightFraction = rem * 0.5 / part.half.y,
                            center = Vec3(part.center.x, skidTopY + rem * 0.5, part.center.z),
                        )
                    }
                } else {
                    result += part
                }
            }
        } else {
            result.addAll(shiftedParts)
        }
        for (skid in spec.skidFeet) {
            result += CollisionPart(
                half = skid.halfExtents,
                center = skid.centerInCom,
            )
        }
        if (result.isEmpty()) {
            // 极端兜底：保证至少有一个正体积盒体参与 Bullet 质心与惯量求解；
            // 若存在轮式起落架（如无显式 OBB 的 TOM-6），同步上抬底面留出减震行程余量。
            val rawFallback = CollisionPart(
                half = Vec3(
                    max(spec.chassisHalfExtents.x, 0.35),
                    max(spec.chassisHalfExtents.y, 0.25),
                    max(spec.chassisHalfExtents.z, 0.45),
                ),
                center = Vec3.ZERO,
            )
            if (spec.gearLayout != LandingGearLayout.SKID && spec.gearStations.isNotEmpty()) {
                val clearance = spec.gearStations.minOf {
                    it.hubPositionInCom.y - it.radius * 0.35 + it.travelUp * 0.45
                }
                result += clipPartAboveGear(rawFallback, spec.gearStations, singleFallbackBox = true, globalClearanceY = clearance)
                    ?: CollisionPart(
                        half = Vec3(rawFallback.half.x, 0.18, rawFallback.half.z),
                        center = Vec3(0.0, clearance + 0.18, 0.0),
                    )
            } else {
                result += rawFallback
            }
        }
        return result
    }

    private fun clipPartAboveGear(
        part: CollisionPart,
        stations: List<GearStationSpec>,
        singleFallbackBox: Boolean,
        globalClearanceY: Double,
    ): CollisionPart? {
        val rot = Matrix3d().set(
            org.joml.Quaterniond(
                part.rotation.x.toDouble(),
                part.rotation.y.toDouble(),
                part.rotation.z.toDouble(),
                part.rotation.w.toDouble(),
            ),
        )
        val aabbHalfX = abs(rot.m00) * part.half.x + abs(rot.m10) * part.half.y + abs(rot.m20) * part.half.z
        val aabbHalfY = abs(rot.m01) * part.half.x + abs(rot.m11) * part.half.y + abs(rot.m21) * part.half.z
        val aabbHalfZ = abs(rot.m02) * part.half.x + abs(rot.m12) * part.half.y + abs(rot.m22) * part.half.z

        // 0°/90°/180°/270° 轴对齐旋转盒（如 KV-16 旋转 90° 的起落架纵梁）与未旋转盒等价，均参与遮轮裁剪；
        // 真正斜向安装的部件（如斜垂尾、机身侧斜板）若主体位于高空则保留原旋转盒，仅当整块埋入轮域底部时剔除。
        val axisAligned90 = maxOf(abs(rot.m00), abs(rot.m10), abs(rot.m20)) > 0.99 &&
            maxOf(abs(rot.m01), abs(rot.m11), abs(rot.m21)) > 0.99 &&
            maxOf(abs(rot.m02), abs(rot.m12), abs(rot.m22)) > 0.99

        var requiredMinY = if (singleFallbackBox) globalClearanceY else Double.NEGATIVE_INFINITY
        for (st in stations) {
            val dx = abs(part.center.x - st.hubPositionInCom.x)
            val dz = abs(part.center.z - st.hubPositionInCom.z)
            if (dx <= aabbHalfX + st.halfWidth + 0.12 && dz <= aabbHalfZ + st.radius + 0.12) {
                val clearance = st.hubPositionInCom.y - st.radius * 0.25 + st.travelUp
                requiredMinY = max(requiredMinY, clearance)
            }
        }
        if (!requiredMinY.isFinite()) return part

        val origMinY = part.center.y - aabbHalfY
        val origMaxY = part.center.y + aabbHalfY
        if (origMinY >= requiredMinY) return part

        val remainingHeight = origMaxY - requiredMinY
        if (remainingHeight < MIN_COLLISION_THICKNESS_M) return null
        if (!axisAligned90) return part

        val newHalfY = remainingHeight * 0.5
        val newCenterY = requiredMinY + newHalfY
        return part.copy(
            half = Vec3(aabbHalfX, newHalfY, aabbHalfZ),
            heightFraction = if (aabbHalfY > 1.0e-6) newHalfY / aabbHalfY else 1.0,
            center = Vec3(part.center.x, newCenterY, part.center.z),
            rotation = Quaternionf(),
        )
    }

    private fun classifyLandingGear(
        kind: AirCraftKind,
        hasRetractableGear: Boolean,
        gearPoints: List<Vec3>,
    ): LandingGearLayout {
        if (kind == AirCraftKind.DRONE || kind == AirCraftKind.FPV_DRONE || kind == AirCraftKind.AIRSHIP) {
            return LandingGearLayout.SKID
        }
        if (gearPoints.isEmpty()) {
            return if (kind == AirCraftKind.HELICOPTER) LandingGearLayout.SKID else LandingGearLayout.FIXED_WHEEL
        }
        if (kind == AirCraftKind.HELICOPTER && gearPoints.size >= 4) {
            val ySpread = (gearPoints.maxOf { it.y } - gearPoints.minOf { it.y })
            val leftPts = gearPoints.count { it.x > 0.2 }
            val rightPts = gearPoints.count { it.x < -0.2 }
            if (ySpread < 0.15 && leftPts >= 2 && rightPts >= 2) {
                return LandingGearLayout.SKID
            }
        }
        return if (hasRetractableGear) LandingGearLayout.RETRACTABLE_WHEEL else LandingGearLayout.FIXED_WHEEL
    }

    /** 为无起落架点的小型四旋翼生成紧凑对称的底部滑撬脚架。 */
    private fun buildDroneSkidFeet(comFoot: Vec3): List<SkidSpec> {
        val halfH = 0.035
        val halfW = 0.045
        val halfZ = 0.20
        val lateral = 0.22
        return listOf(lateral, -lateral).map { x ->
            SkidSpec(
                centerInCom = Vec3(x, halfH, 0.0).subtract(comFoot),
                halfExtents = Vec3(halfW, halfH, halfZ),
            )
        }
    }

    private fun buildSkidFeet(gearPoints: List<Vec3>, comFoot: Vec3): List<SkidSpec> {
        val left = gearPoints.filter { it.x >= 0.0 }
        val right = gearPoints.filter { it.x < 0.0 }
        val halfH = 0.06
        val halfW = 0.075
        val marginZ = 0.18
        val out = ArrayList<SkidSpec>(2)
        for (group in listOf(left, right)) {
            if (group.isEmpty()) continue
            val avgX = group.map { it.x }.average()
            val minY = group.minOf { it.y }
            val minZ = group.minOf { it.z } - marginZ
            val maxZ = group.maxOf { it.z } + marginZ
            val halfZ = ((maxZ - minZ) * 0.5).coerceAtLeast(0.45)
            val centerZ = (maxZ + minZ) * 0.5
            val centerFoot = Vec3(avgX, minY + halfH, centerZ)
            out += SkidSpec(
                centerInCom = centerFoot.subtract(comFoot),
                halfExtents = Vec3(halfW, halfH, halfZ),
            )
        }
        return out
    }

    private fun buildWheelStations(
        wheels: List<ResolvedAirWheel>,
        comFoot: Vec3,
    ): List<GearStationSpec> {
        if (wheels.isEmpty()) return emptyList()
        val minZ = wheels.minOf { it.position.z }
        val maxZ = wheels.maxOf { it.position.z }
        val midZ = (minZ + maxZ) * 0.5
        val spanZ = (maxZ - minZ).coerceAtLeast(0.5)

        val frontCount = wheels.count { it.position.z >= midZ }
        val rearCount = wheels.count { it.position.z < midZ }

        return wheels.mapIndexed { idx, resolved ->
            val wheel = resolved.wheel
            val z = resolved.position.z
            val isFrontCenterSingle = frontCount == 1 && z >= midZ
            val isRearCenterSingle = rearCount == 1 && z < midZ
            val role = when {
                isFrontCenterSingle -> GearWheelRole.NOSE
                isRearCenterSingle -> GearWheelRole.TAIL
                z > midZ + 0.15 * spanZ -> GearWheelRole.NOSE
                else -> GearWheelRole.MAIN
            }
            val radius = wheel.radius
            val halfWidth = wheel.width
            val travelUp = (radius * 0.65).coerceIn(0.06, 0.45)
            val travelDown = (radius * 0.45).coerceIn(0.05, 0.28)
            val steerable = role == GearWheelRole.NOSE || role == GearWheelRole.TAIL
            val braked = role == GearWheelRole.MAIN

            GearStationSpec(
                index = idx,
                hubPositionInCom = resolved.position.subtract(comFoot),
                radius = radius,
                halfWidth = halfWidth,
                role = role,
                steerable = steerable,
                braked = braked,
                travelUp = travelUp,
                travelDown = travelDown,
            )
        }
    }

    private fun computeChassisExtent(
        parts: List<CollisionPart>,
        stations: List<GearStationSpec>,
        skids: List<SkidSpec>,
        comFoot: Vec3,
    ): Vec3 {
        var maxX = 1.0
        var maxY = 1.0
        var maxZ = 1.0
        if (parts.isNotEmpty()) {
            maxX = parts.maxOf { abs(it.center.x) + it.half.x }
            maxY = parts.maxOf { abs(it.center.y) + it.half.y }
            maxZ = parts.maxOf { abs(it.center.z) + it.half.z }
        }
        for (st in stations) {
            maxX = max(maxX, abs(st.hubPositionInCom.x) + st.halfWidth)
            maxY = max(maxY, abs(st.hubPositionInCom.y) + st.radius)
            maxZ = max(maxZ, abs(st.hubPositionInCom.z) + st.radius)
        }
        for (skid in skids) {
            maxX = max(maxX, abs(skid.centerInCom.x) + skid.halfExtents.x)
            maxY = max(maxY, abs(skid.centerInCom.y) + skid.halfExtents.y)
            maxZ = max(maxZ, abs(skid.centerInCom.z) + skid.halfExtents.z)
        }
        return Vec3(
            max(maxX, 0.4),
            max(maxY, 0.35),
            max(maxZ, max(0.5, abs(comFoot.z) + 0.3)),
        )
    }

    private fun deriveAeroSpec(
        kind: AirCraftKind,
        controlScheme: FlightControlScheme,
        massKg: Double,
        gravity: Double,
        extent: Vec3,
        source: AirResolverSource,
        override: AirPhysicsOverride?,
    ): AirCraftAeroSpec {
        val wingSpan = override?.wingSpanM?.takeIf { it.isFinite() && it > 0.0 }
            ?: (extent.x * 2.0).coerceAtLeast(1.0)
        val length = (extent.z * 2.0).coerceAtLeast(1.2)
        val weightN = massKg * gravity

        val pitchSpeedMul = source.pitchSpeed.coerceIn(0.1, 3.0)
        val yawSpeedMul = source.yawSpeed.coerceIn(0.1, 3.0)
        val rollSpeedMul = source.rollSpeed.coerceIn(0.1, 3.0)
        val liftSpeedMul = source.liftSpeed.coerceIn(0.1, 3.0)
        val speedRate = source.speedRate.coerceIn(0.1, 3.0)
        val resistanceMul = source.resistance.coerceIn(0.2, 3.0)

        val clampPitchDeg = source.clampPitchDeg.let { if (it > 360.0) 0.0 else it.coerceIn(10.0, 88.0) }
        val clampRollDeg = source.clampRollDeg.let { if (it > 360.0) 0.0 else it.coerceIn(10.0, 88.0) }

        val defaultMaxSpeed = when {
            controlScheme == FlightControlScheme.FOLLOW_LOOK -> 28.0
            kind == AirCraftKind.AIRSHIP -> (12.0 * speedRate).coerceIn(4.0, 26.0)
            kind == AirCraftKind.DRONE -> (18.0 * speedRate).coerceIn(10.0, 32.0)
            kind == AirCraftKind.FPV_DRONE -> (36.0 * speedRate).coerceIn(22.0, 62.0)
            kind == AirCraftKind.HELICOPTER -> (42.0 * speedRate).coerceIn(24.0, 68.0)
            else -> (52.0 * speedRate + 20.0 * min(wingSpan / 10.0, 1.5)).coerceIn(32.0, 115.0)
        }
        val maxSpeed = override?.maxSpeedMps?.takeIf { it.isFinite() && it > 0.0 } ?: defaultMaxSpeed
        val cruiseSpeed = override?.cruiseSpeedMps?.takeIf { it.isFinite() && it > 0.0 } ?: (maxSpeed * 0.62)

        // 推算合理翼载荷使得所有尺寸固定翼（含高密度小翼展双翼机 KV-16 / TOM-6）的失速与离地速度均显著低于其最大平飞空速
        val autoStallSpeed = min(cruiseSpeed * 0.56, 10.5 + 16.0 * (massKg / (massKg + 4500.0)).pow(0.55))
            .coerceIn(7.5, 30.0)
        val clMax = override?.clMax ?: if (controlScheme == FlightControlScheme.FOLLOW_LOOK) 1.65 else 1.45
        val clZero = override?.clZero ?: 0.24
        val derivedWingArea = (weightN / (0.5 * AIR_DENSITY_KG_PER_M3 * autoStallSpeed * autoStallSpeed * clMax))
            .coerceAtLeast(max(1.2, wingSpan * 0.65))
        val wingArea = override?.wingAreaM2 ?: derivedWingArea
        val meanChord = (wingArea / wingSpan).coerceAtLeast(0.35)

        val maxThrust = override?.maxThrustN ?: if (kind == AirCraftKind.FIXED_WING) {
            val baseTWR = if (controlScheme == FlightControlScheme.FOLLOW_LOOK) 0.95 else (0.55 + 0.45 * speedRate)
            weightN * baseTWR
        } else {
            weightN * 0.25
        }

        val rotorMaxThrust = override?.rotorMaxThrustN ?: when (kind) {
            AirCraftKind.DRONE -> weightN * (2.4 + 0.6 * liftSpeedMul)
            AirCraftKind.FPV_DRONE -> weightN * (3.2 + 0.8 * liftSpeedMul)
            else -> weightN * (1.75 + 0.55 * liftSpeedMul)
        }
        val rotorRadius = when (kind) {
            AirCraftKind.DRONE, AirCraftKind.FPV_DRONE -> 0.28
            AirCraftKind.AIRSHIP -> (max(wingSpan, length) * 0.25).coerceIn(0.6, 8.0)
            AirCraftKind.HELICOPTER -> (max(wingSpan, length) * 0.52).coerceIn(2.2, 11.0)
            AirCraftKind.FIXED_WING -> (wingSpan * 0.52).coerceIn(0.8, 9.0)
        }

        val areaX = (extent.y * extent.z * 2.4).coerceAtLeast(0.5)
        val areaY = (wingArea * 1.15).coerceAtLeast(0.8)
        val areaZ = (extent.x * extent.y * 1.8).coerceAtLeast(0.35)

        // Level flight at full dry throttle requires lift ≈ weight and drag ≈ thrust.
        // At the design speed, reserve the induced part of the drag before solving for Cd0.
        val inducedDragFactor = 0.055
        val referencePressure = 0.5 * AIR_DENSITY_KG_PER_M3 * maxSpeed * maxSpeed
        val pressureArea = referencePressure * wingArea
        val levelCl = weightN / pressureArea
        val cleanCd = maxThrust / pressureArea - inducedDragFactor * levelCl * levelCl
        val cd0 = override?.cd0 ?: if (kind != AirCraftKind.FIXED_WING) 0.048 else max(0.01 * resistanceMul, cleanCd)

        val dragArea = when (kind) {
            AirCraftKind.DRONE -> Vec3(0.085, 0.14, 0.085)
            AirCraftKind.FPV_DRONE -> Vec3(0.042, 0.085, 0.036)
            AirCraftKind.AIRSHIP -> Vec3(0.55 * areaX, 0.9 * areaY, 0.35 * areaZ)
            AirCraftKind.HELICOPTER -> {
                // At a 32° nose-down level pass gravity requires body-Z drag of W sin(32°).
                // Body-Y drag must also leave enough collective to carry W cos(32°).
                val tilt = Math.toRadians(32.0)
                val forward = maxSpeed * cos(tilt)
                val normal = maxSpeed * sin(tilt)
                val axialDragN = weightN * sin(tilt) - massKg * HelicopterDynamics.FORWARD_DAMPING_PER_S * forward
                val axialArea = max(0.0, axialDragN) / (0.5 * AIR_DENSITY_KG_PER_M3 * forward * forward)
                val normalArea = 0.65 * weightN / (0.5 * AIR_DENSITY_KG_PER_M3 * normal * normal)
                val authoredDragFloor = (override?.cd0 ?: 0.0) * max(wingArea, areaZ) * 0.5
                Vec3(0.55 * areaX, min(1.05 * areaY, normalArea / 1.15), max(axialArea, authoredDragFloor))
            }
            AirCraftKind.FIXED_WING -> Vec3(0.55 * areaX, 1.05 * areaY, cd0 * wingArea.coerceAtLeast(areaZ))
        }

        val oleoFreq = override?.oleoFrequencyHz ?: when {
            massKg >= 10000.0 -> 2.1
            massKg >= 1000.0 -> 2.6
            else -> 3.4
        }

        return AirCraftAeroSpec(
            wingAreaM2 = wingArea,
            wingSpanM = wingSpan,
            meanChordM = meanChord,
            liftSlopePerRad = 4.9,
            stallAngleDeg = override?.stallAngleDeg ?: 17.5,
            clMax = clMax,
            clZero = clZero,
            cd0 = cd0,
            inducedDragFactor = inducedDragFactor,
            postStallClMax = 0.92,
            postStallCdMax = 1.45,
            maxThrustN = maxThrust,
            fbwPitchGain = 1.0,
            fbwYawGain = 1.0,
            fbwRollGain = 1.0,
            fbwMaxPitchRateDegPerS = override?.maxPitchRateDegPerS?.takeIf { it.isFinite() && it > 0.0 }
                ?: when (kind) {
                    AirCraftKind.AIRSHIP -> 35.0
                    AirCraftKind.DRONE -> 130.0
                    AirCraftKind.FPV_DRONE -> 240.0
                    AirCraftKind.HELICOPTER -> 72.0
                    AirCraftKind.FIXED_WING -> 95.0
                } * pitchSpeedMul,
            fbwMaxYawRateDegPerS = when (kind) {
                AirCraftKind.AIRSHIP -> 38.0
                AirCraftKind.DRONE -> 140.0
                AirCraftKind.FPV_DRONE -> 185.0
                AirCraftKind.HELICOPTER -> 85.0
                AirCraftKind.FIXED_WING -> 58.0
            } * yawSpeedMul,
            fbwMaxRollRateDegPerS = when (kind) {
                AirCraftKind.AIRSHIP -> 35.0
                AirCraftKind.DRONE -> 130.0
                AirCraftKind.FPV_DRONE -> 300.0
                AirCraftKind.HELICOPTER -> 88.0
                AirCraftKind.FIXED_WING -> 155.0
            } * rollSpeedMul,
            clampPitchDeg = clampPitchDeg,
            clampRollDeg = clampRollDeg,
            maxSpeedMps = maxSpeed,
            cruiseSpeedMps = cruiseSpeed,
            maneuverSpeedMps = override?.maneuverSpeedMps?.takeIf { it > 0.0 && it < maxSpeed }
                ?: min(cruiseSpeed, 0.95 * maxSpeed),
            highSpeedPitchFraction = override?.highSpeedPitchFraction?.takeIf { it in 0.0..1.0 } ?: 0.46,
            rotorRadiusM = rotorRadius,
            rotorMaxThrustN = rotorMaxThrust,
            rotorSpinUpTauSec = 1.45,
            rotorResponseScale = if (kind == AirCraftKind.HELICOPTER) {
                helicopterResponseScale(massKg, source.rotationInertia)
            } else 1.0,
            rotorAutorotationGlideRatio = 3.6,
            pitchSpeedMul = pitchSpeedMul,
            yawSpeedMul = yawSpeedMul,
            rollSpeedMul = rollSpeedMul,
            liftSpeedMul = liftSpeedMul,
            speedRate = speedRate,
            resistanceMul = resistanceMul,
            hasStukaSound = source.hasStukaSound,
            fuselageDragCoeff = dragArea,
            weathervaneYawGain = if (kind == AirCraftKind.HELICOPTER) 0.42 else 0.78,
            angularDampingPerS = if (kind == AirCraftKind.HELICOPTER) {
                Vec3(2.4, 2.2, 2.8)
            } else {
                Vec3(1.6, 1.4, 1.9)
            },
            staticStabilityPitch = if (controlScheme == FlightControlScheme.FOLLOW_LOOK) 1.4 else 2.2,
            staticStabilityYaw = if (controlScheme == FlightControlScheme.FOLLOW_LOOK) 1.5 else 2.4,
            dihedralRollEffect = 0.35,
            oleoFrequencyHz = oleoFreq,
            oleoDampingCompression = 0.42,
            oleoDampingRebound = 0.92,
        )
    }

    private fun loadOverride(vehicleId: String): AirPhysicsOverride? {
        VehiclePhysicsRegistry.vehicleData(vehicleId)?.let { return it.physics.air }
        val namespace = vehicleId.substringBefore(':', Mod.MODID).ifBlank { Mod.MODID }
        val path = vehicleId.substringAfter(':')
        val cacheKey = "$namespace:$path"
        overrideCache[cacheKey]?.let { return it.orElse(null) }
        val resourcePath = TrackedVehicleDefinitions.definitionPath(cacheKey)
        val parsed = try {
            TrackedVehicleDefinitions.resolveResource(resourcePath)?.let { text ->
                val root = overrideJson.parseToJsonElement(text).jsonObject
                val airObj = root["Physics"]?.jsonObject?.get("Air") ?: return@let null
                overrideJson.decodeFromJsonElement(AirPhysicsOverride.serializer(), airObj)
            }
        } catch (error: Exception) {
            Mod.LOGGER.warn("Failed to parse Physics.Air in {} for {}: {}", resourcePath, vehicleId, error.message)
            null
        }
        overrideCache[cacheKey] = Optional.ofNullable(parsed)
        return parsed
    }

    /** 清理已缓存的空中覆写，供 `/reload` 与附属模组热重载使用。 */
    fun invalidate(vehicleId: String? = null) {
        if (vehicleId == null) {
            overrideCache.clear()
        } else {
            val namespace = vehicleId.substringBefore(':', Mod.MODID).ifBlank { Mod.MODID }
            val path = vehicleId.substringAfter(':')
            overrideCache.remove("$namespace:$path")
        }
    }

    /** 辅助将重量单位转 kg（与 VehiclePhysicsUnits 保持一致）。 */
    fun massKg(authoredTons: Float): Float = VehiclePhysicsUnits.massKg(authoredTons)
}
