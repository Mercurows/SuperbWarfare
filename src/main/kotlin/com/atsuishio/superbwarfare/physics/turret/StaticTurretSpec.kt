package com.atsuishio.superbwarfare.physics.turret

import com.atsuishio.superbwarfare.data.vehicle.DefaultVehicleData
import com.atsuishio.superbwarfare.data.vehicle.subdata.OBBInfo
import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelRole
import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelSide
import com.atsuishio.superbwarfare.physics.CollisionPart
import com.atsuishio.superbwarfare.physics.GroundVehicleLayouts
import com.atsuishio.superbwarfare.physics.VehiclePhysicsSettings
import com.atsuishio.superbwarfare.physics.WheelStationSpec
import com.atsuishio.superbwarfare.tools.OBB
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.max

/**
 * 固定炮台、防空塔与牵引火炮 60 Hz 多体物理规格（覆盖 9 款 Fixed 炮台 + `type_63`）。
 *
 * 底座采用带重力的动态 MultiBody + 强水平防滑与姿态扶正约束：
 * - 稳固支撑在地形方块上并真实阻挡坦克/步兵/飞机碰撞；
 * - 挖掉脚下方块时真实自由落体并稳稳着陆；
 * - 若有上游可动炮塔/炮管 OBB（如 `annihilator` 17 块三联装巨炮、`type_63` 12 联装发射管），
 *   则由 `GunMountAssembly` 挂出可动多体炮塔/炮管；
 * - 对 `type_63` 等带轮牵引火炮，保留上游双尾撑驻锄与车轴 OBB，并为其左右轮挂载自研物理轮。
 */
internal data class StaticTurretSpec(
    val vehicleId: String,
    val massKg: Double,
    val gravity: Double,
    val chassisHalfExtents: Vec3,
    /** 是否为双轮+双尾撑牵引炮（如 type_63），允许玩家蹲推、旋转驻锄并滚动两轮。 */
    val towedTwoWheel: Boolean,
    /** 牵引火炮自研物理轮站点（仅当 towedTwoWheel 为 true 时非空）。 */
    val towedWheels: List<WheelStationSpec>,
    /** 仅同步底座位置而保留实体自有 yRot/xRot 瞄准角（专用于 MortarEntity）。 */
    val preserveEntityAngles: Boolean,
    val groundFriction: Float,
    val horizontalDampingRate: Double,
    val yawDampingRate: Double,
    val uprightStiffness: Double,
    val uprightDamping: Double,
)

internal object StaticTurretSpecResolver {
    fun resolve(
        vehicleId: String,
        data: DefaultVehicleData,
        collision: OBBInfo?,
        settings: VehiclePhysicsSettings,
        authoredMassKg: Float,
        hullParts: List<CollisionPart>,
        fallbackHalf: Vec3,
        fallbackOriginY: Double,
        preserveEntityAngles: Boolean,
    ): StaticTurretSpec = resolve(
        vehicleId = vehicleId,
        obb = data.obb,
        collision = collision,
        settings = settings,
        authoredMassKg = authoredMassKg,
        hullParts = hullParts,
        fallbackHalf = fallbackHalf,
        fallbackOriginY = fallbackOriginY,
        preserveEntityAngles = preserveEntityAngles,
    )

    fun resolve(
        vehicleId: String,
        obb: List<OBBInfo>,
        collision: OBBInfo?,
        settings: VehiclePhysicsSettings,
        authoredMassKg: Float,
        hullParts: List<CollisionPart>,
        fallbackHalf: Vec3,
        fallbackOriginY: Double,
        preserveEntityAngles: Boolean,
    ): StaticTurretSpec {
        val origin = collision?.position ?: Vec3(0.0, fallbackOriginY, 0.0)
        val com = settings.centerOfMassOffset
        val towedWheels = resolveTowedWheels(obb, origin, com)
        val isTowed = towedWheels.size >= 2

        val ext = hullParts.fold(Vec3.ZERO) { acc, part ->
            Vec3(
                max(acc.x, abs(part.center.x) + part.half.x),
                max(acc.y, abs(part.center.y) + part.half.y),
                max(acc.z, abs(part.center.z) + part.half.z),
            )
        }.let {
            if (it == Vec3.ZERO) fallbackHalf else Vec3(
                max(it.x, 0.25),
                max(it.y, 0.25),
                max(it.z, 0.25),
            )
        }

        val massKg = authoredMassKg.toDouble().coerceAtLeast(35.0)
        return StaticTurretSpec(
            vehicleId = vehicleId,
            massKg = massKg,
            gravity = settings.gravity.coerceIn(1.0, 40.0),
            chassisHalfExtents = ext,
            towedTwoWheel = isTowed,
            towedWheels = towedWheels,
            preserveEntityAngles = preserveEntityAngles,
            groundFriction = if (isTowed) 0.72f else 1.8f,
            horizontalDampingRate = if (isTowed) 3.2 else 16.0,
            yawDampingRate = if (isTowed) 4.8 else 18.0,
            uprightStiffness = if (isTowed) 28.0 else 42.0,
            uprightDamping = if (isTowed) 9.5 else 14.0,
        )
    }

    private fun resolveTowedWheels(
        obb: List<OBBInfo>,
        origin: Vec3,
        com: Vec3,
    ): List<WheelStationSpec> = obb.mapIndexedNotNull { index, info ->
        val side = when (info.part) {
            OBB.Part.WHEEL_LEFT -> WheelSide.LEFT
            OBB.Part.WHEEL_RIGHT -> WheelSide.RIGHT
            else -> return@mapIndexedNotNull null
        }
        val (pos, size) = GroundVehicleLayouts.resolveObbBox(info) { null } ?: return@mapIndexedNotNull null
        val radius = size.y.coerceIn(0.08, 1.5)
        val halfWidth = size.x.coerceIn(0.05, 1.0)
        WheelStationSpec(
            index = index,
            side = side,
            role = WheelRole.SUPPORT,
            center = pos.subtract(origin).subtract(com),
            radius = radius,
            halfWidth = halfWidth,
            halfLength = radius,
            steerable = false,
            contactRadius = radius,
        )
    }
}
