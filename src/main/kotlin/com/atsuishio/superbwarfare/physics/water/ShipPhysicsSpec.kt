package com.atsuishio.superbwarfare.physics.water

import com.atsuishio.superbwarfare.data.vehicle.DefaultVehicleData
import com.atsuishio.superbwarfare.data.vehicle.subdata.OBBInfo
import com.atsuishio.superbwarfare.physics.CollisionPart
import com.atsuishio.superbwarfare.physics.VehiclePhysicsAllowlist
import com.atsuishio.superbwarfare.physics.VehiclePhysicsSettings
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.max

/**
 * 水面舰艇物理规范（纯值不可变对象，不持有任何 Minecraft 实体或世界引用）。
 */
data class ShipPhysicsSpec(
    val vehicleId: String,
    val massKg: Double,
    val gravity: Double,
    /** 5 个局部浮力采样点（相对 Bullet Base COM）：中心 + 左艏 + 右艏 + 左艉 + 右艉。 */
    val buoyancyPointsLocal: List<Vec3>,
    /** 静水平衡吃水深度（m）：全部 5 点浸没至此深度时总静浮力精确等于船重。 */
    val designDraftM: Double,
    val maxForwardSpeedMps: Double,
    val maxBackwardSpeedMps: Double,
    val maxYawRateRadPerS: Double,
    val bodyPitchRate: Double,
    val bodyRollRate: Double,
    val chassisHalfExtents: Vec3,
    val bodyLocalCenter: Vec3,
)

/**
 * 主线程每 tick 向船舰 60 Hz 物理线程传递的输入与水面高度快照（预分配复用，0 线程竞争）。
 */
internal class ShipControlInput {
    var hasPilot: Boolean = false
    var engineActive: Boolean = false
    var throttleInput: Double = 0.0
    var steerInput: Double = 0.0
    var sprintInput: Boolean = false
    var mainEngineDamaged: Boolean = false
    var wrecked: Boolean = false
    /** 对应 [ShipPhysicsSpec.buoyancyPointsLocal] 每个点处的水面绝对高度 Y（无水为 NaN）。 */
    val waterSurfaceY: DoubleArray = DoubleArray(BUOYANCY_POINT_COUNT) { Double.NaN }

    fun setFrom(src: ShipControlInput) {
        hasPilot = src.hasPilot
        engineActive = src.engineActive
        throttleInput = src.throttleInput
        steerInput = src.steerInput
        sprintInput = src.sprintInput
        mainEngineDamaged = src.mainEngineDamaged
        wrecked = src.wrecked
        System.arraycopy(src.waterSurfaceY, 0, waterSurfaceY, 0, BUOYANCY_POINT_COUNT)
    }

    fun clear() {
        hasPilot = false
        engineActive = false
        throttleInput = 0.0
        steerInput = 0.0
        sprintInput = false
        mainEngineDamaged = false
        wrecked = false
        waterSurfaceY.fill(Double.NaN)
    }

    companion object {
        const val BUOYANCY_POINT_COUNT = 5
    }
}

/** 船舰物理规范解析器：直接由上游 `EngineInfo` 与船体 OBB 几何自动推导 5 点浮筒布局与水动力参数。 */
object ShipPhysicsSpecResolver {
    @JvmOverloads
    fun resolve(
        vehicleId: String,
        data: DefaultVehicleData,
        collisionInfo: OBBInfo?,
        settings: VehiclePhysicsSettings,
        authoredMassKg: Float,
        hullParts: List<CollisionPart>,
        fallbackHalfWidth: Double,
        fallbackHeight: Double,
        admitted: Boolean = settings.model?.isShip ?: VehiclePhysicsAllowlist.isShipRegistered(vehicleId, data),
    ): ShipPhysicsSpec? {
        val obj: JsonObject = data.engineInfo
        fun num(key: String, default: Double): Double =
            obj[key]?.jsonPrimitive?.doubleOrNull?.takeIf { it.isFinite() } ?: default
        return resolve(
            vehicleId = vehicleId,
            collisionInfo = collisionInfo,
            settings = settings,
            authoredMassKg = authoredMassKg,
            hullParts = hullParts,
            fallbackHalfWidth = fallbackHalfWidth,
            fallbackHeight = fallbackHeight,
            maxForwardSpeedRate = num("MaxForwardSpeedRate", 1.4),
            maxBackwardSpeedRate = num("MaxBackwardSpeedRate", 0.8),
            steeringSpeed = num("SteeringSpeed", 0.15),
            bodyPitchRate = num("BodyPitchRate", num("BodyRollRate", 0.8)),
            bodyRollRate = num("BodyRollRate", 0.8),
            admitted = admitted,
        )
    }

    fun resolve(
        vehicleId: String,
        collisionInfo: OBBInfo?,
        settings: VehiclePhysicsSettings,
        authoredMassKg: Float,
        hullParts: List<CollisionPart>,
        fallbackHalfWidth: Double = 1.0,
        fallbackHeight: Double = 1.0,
        maxForwardSpeedRate: Double = 1.4,
        maxBackwardSpeedRate: Double = 0.8,
        steeringSpeed: Double = 0.15,
        bodyPitchRate: Double = 0.8,
        bodyRollRate: Double = 0.8,
        admitted: Boolean = settings.model?.isShip ?: VehiclePhysicsAllowlist.isShipRegistered(vehicleId),
    ): ShipPhysicsSpec? {
        if (!admitted) return null
        val comFoot = (collisionInfo?.position ?: Vec3(0.0, fallbackHeight * 0.5, 0.0))
            .add(settings.centerOfMassOffset)

        val maxX = hullParts.maxOfOrNull { abs(it.center.x) + it.half.x }
            ?: collisionInfo?.size?.x
            ?: fallbackHalfWidth
        val maxY = hullParts.maxOfOrNull { abs(it.center.y) + it.half.y }
            ?: collisionInfo?.size?.y
            ?: (fallbackHeight * 0.5)
        val maxZ = hullParts.maxOfOrNull { abs(it.center.z) + it.half.z }
            ?: collisionInfo?.size?.z
            ?: fallbackHalfWidth

        val minLocalY = hullParts.minOfOrNull { it.center.y - it.half.y } ?: -maxY
        val minLocalZ = hullParts.minOfOrNull { it.center.z - it.half.z } ?: -maxZ
        val maxLocalZ = hullParts.maxOfOrNull { it.center.z + it.half.z } ?: maxZ
        val centerZ = (minLocalZ + maxLocalZ) * 0.5
        val halfSpanZ = ((maxLocalZ - minLocalZ) * 0.5).coerceAtLeast(0.4)
        val halfSpanX = maxX.coerceAtLeast(0.4)

        // 浮力采样点布置在船底吃水龙骨平面，对称覆盖中心与四隅以提供自然的纵/横稳性恢复力矩
        // 横向臂长取 0.85 * halfSpanX，提高几何初稳心高（GM）以抗急转与侧浪倾覆
        val keelY = minLocalY + 0.05
        val bx = halfSpanX * 0.85
        val bzFront = centerZ + halfSpanZ * 0.75
        val bzRear = centerZ - halfSpanZ * 0.75
        val points = listOf(
            Vec3(0.0, keelY, centerZ),
            Vec3(bx, keelY, bzFront),
            Vec3(-bx, keelY, bzFront),
            Vec3(bx, keelY, bzRear),
            Vec3(-bx, keelY, bzRear),
        )

        val hullHeight = (maxY * 2.0).coerceAtLeast(0.5)
        val designDraft = (hullHeight * 0.28).coerceIn(0.18, 0.75)

        return ShipPhysicsSpec(
            vehicleId = vehicleId,
            massKg = authoredMassKg.toDouble().coerceAtLeast(25.0),
            gravity = settings.gravity.coerceAtLeast(1.0),
            buoyancyPointsLocal = points,
            designDraftM = designDraft,
            maxForwardSpeedMps = (14.5 * maxForwardSpeedRate.coerceIn(0.2, 3.0)).coerceIn(4.0, 38.0),
            maxBackwardSpeedMps = (9.0 * maxBackwardSpeedRate.coerceIn(0.2, 3.0)).coerceIn(2.5, 22.0),
            maxYawRateRadPerS = Math.toRadians((58.0 * (steeringSpeed / 0.15).coerceIn(0.3, 3.0)).coerceIn(20.0, 140.0)),
            bodyPitchRate = bodyPitchRate.coerceIn(0.0, 2.5),
            bodyRollRate = bodyRollRate.coerceIn(0.0, 2.5),
            chassisHalfExtents = Vec3(max(maxX, 0.4), max(maxY, 0.25), max(maxZ, 0.6)),
            bodyLocalCenter = comFoot,
        )
    }
}
