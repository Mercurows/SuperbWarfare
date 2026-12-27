package com.atsuishio.superbwarfare.api.physics

import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineType
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.jetbrains.annotations.ApiStatus

/**
 * 载具多体物理动力学模型分类。
 *
 * 附属模组既可在载具数据包 `data/<modid>/sbw/vehicles/<id>.json` 的 `Physics.Model` 字段中直接声明，
 * 也可通过 [VehiclePhysicsRegistry] 或 [com.atsuishio.superbwarfare.api.event.RegisterVehiclePhysicsEvent] 以代码方式注册。
 * 若未显式声明，物理系统将根据载具 `EngineType` 与配置自动推导合适模型。
 */
@ApiStatus.AvailableSince("0.8.10")
@Serializable
enum class VehiclePhysicsModel {
    /** 轮式独立悬挂与驱动模型（含轮椅及四点接地的便携轮式设备）。 */
    @SerialName("Wheeled")
    WHEEL_JOINT,

    /** 履带式多体负重轮与动画履带模型（需在 `Physics.Tracked` 中提供履带规格）。 */
    @SerialName("Tracked")
    TRACK_RUN,

    /** 直升机旋翼多体飞行模型。 */
    @SerialName("Helicopter")
    HELICOPTER_MULTIBODY,

    /** 固定翼/超轻型机多体气动飞行模型。 */
    @SerialName("FixedWing")
    FIXED_WING_MULTIBODY,

    /** 自稳多旋翼无人机 / FPV 穿越机多体飞行模型。 */
    @SerialName("Drone")
    DRONE_MULTIBODY,

    /** 浮空飞艇多体浮力飞行模型。 */
    @SerialName("Airship")
    AIRSHIP_MULTIBODY,

    /** 水面舰艇多体浮力与推进模型。 */
    @SerialName("Ship")
    SHIP_MULTIBODY,

    /** 固定炮台、防空塔与牵引火炮多体模型。 */
    @SerialName("StaticTurret")
    STATIC_TURRET,

    /** 显式禁用 Spark/Bullet 多体物理，回退至原版载具运动逻辑。 */
    @SerialName("None")
    NONE;

    val isGround: Boolean
        get() = this == WHEEL_JOINT || this == TRACK_RUN

    val isAir: Boolean
        get() = this == HELICOPTER_MULTIBODY ||
            this == FIXED_WING_MULTIBODY ||
            this == DRONE_MULTIBODY ||
            this == AIRSHIP_MULTIBODY

    val isShip: Boolean
        get() = this == SHIP_MULTIBODY

    val isStaticTurret: Boolean
        get() = this == STATIC_TURRET

    val isEnabled: Boolean
        get() = this != NONE

    /** Keep compatible control variants when a model is selected independently of EngineType. */
    internal fun controlEngine(authored: EngineType): EngineType = when (this) {
        WHEEL_JOINT -> if (authored == EngineType.WHEELCHAIR) authored else EngineType.WHEEL
        TRACK_RUN -> EngineType.TRACK
        HELICOPTER_MULTIBODY -> EngineType.HELICOPTER
        FIXED_WING_MULTIBODY -> if (authored == EngineType.TOM6) authored else EngineType.AIRCRAFT
        DRONE_MULTIBODY -> if (authored == EngineType.FPV_DRONE) authored else EngineType.DRONE
        AIRSHIP_MULTIBODY -> EngineType.AIRSHIP
        SHIP_MULTIBODY -> EngineType.SHIP
        STATIC_TURRET, NONE -> authored
    }
}
