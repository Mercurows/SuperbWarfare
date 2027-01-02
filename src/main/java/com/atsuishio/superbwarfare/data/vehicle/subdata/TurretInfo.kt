package com.atsuishio.superbwarfare.data.vehicle.subdata

import com.atsuishio.superbwarfare.serialization.kserializer.SerializedResourceLocation
import com.atsuishio.superbwarfare.serialization.kserializer.SerializedVec2
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.minecraft.world.phys.Vec2

/**
 * 载具 JSON 可通过 `StabilizerType` 显式指定炮塔稳像仪等级。
 * - [NONE]：无稳像，炮塔方位与高低均绑定车体局部系，车身转弯与颠簸直接传导；
 * - [VERTICAL]：单向垂直稳像，高低机在物理限速内补偿车体纵倾，方位机随车体转动；
 * - [TWO_PLANE]：双向稳像，方位与高低机均在物理限速与限力矩内跟踪世界惯性系目标。
 */
@Serializable
enum class StabilizerType {
    @SerialName("None")
    NONE,

    @SerialName("Vertical")
    VERTICAL,

    @SerialName("TwoPlane")
    TWO_PLANE,
}

/**
 * 一个可独立旋转/独立损伤的炮塔定义。
 *
 * 只在载具数据里描述“结构与状态”，不持有武器。
 * 武器仍然属于座位（SeatInfo.Weapons），其发射骨骼通过模型父级关联最近的炮塔。
 * 显式射向也可使用 `Turret:<Id>` / `Barrel:<Id>`；不再需要额外的发射变换字段。
 *
 * 炮塔几何（yaw 枢轴、炮管安装点、安装俯仰/横滚）全部由 `YawBone`/`PitchBone`
 * 的模型绑定骨骼推导，数据里不再提供坐标字段。
 */
@Serializable
class TurretInfo {
    @SerialName("Id")
    var id: String = ""

    @SerialName("YawBone")
    var yawBone: String = "turret"

    @SerialName("PitchBone")
    var pitchBone: String = "barrel"

    /** 炮管骨骼是否参与物理碰撞；未指定时跟随服务端配置。 */
    @SerialName("PhysicalCollision")
    var physicalCollision: Boolean? = null

    /** 是否让偏航、俯仰电机的转动反作用传给挂载体。独立于炮管碰撞和开火后坐。 */
    @SerialName("RotationReaction")
    var rotationReaction: Boolean = false

    /** 父炮塔 Id；为空时挂在车体上。填写后本炮塔以父炮塔的 yaw mount 为基准。 */
    @SerialName("Parent")
    var parent: String = ""

    @SerialName("Body")
    var body: String = ""

    /** [pitchSpeed, yawSpeed]，度/tick */
    @SerialName("TurnSpeed")
    var turnSpeed: SerializedVec2 = Vec2(5f, 5f)

    /** 炮塔本体水平旋转（yaw）限位，以 `DefaultBarrelDirection.y` 为基准；默认不限。 */
    @SerialName("TurretYawRange")
    var turretYawRange: SerializedVec2 = Vec2(-Float.MAX_VALUE, Float.MAX_VALUE)

    /** 是否允许在载具濒毁时独立起火。默认关闭，仅地面装甲主炮塔开启。 */
    @SerialName("CanBurn")
    var canBurn: Boolean = false

    /** 炮塔双稳：false 时炮塔偏航/俯仰会随车体旋转，不保持世界朝向（向后兼容旧字段）。 */
    @SerialName("Stabilized")
    var stabilized: Boolean = true

    /** 显式稳像仪分级（None / Vertical / TwoPlane）；未配置时按载具时代与 [stabilized] 自动分级。 */
    @SerialName("StabilizerType")
    var stabilizerType: StabilizerType? = null

    /**
     * 无人控制时是否由蜗轮齿圈/行军锁自锁（保持伺服锁定）。
     * - `true`（默认）：正经炮塔、遥控武器站与手摇蜗轮架，无人时保持伺服锁定；
     * - `false`：手操枪架、球座射击孔等无自锁机构，无人时关闭旋转电机，仅靠关节阻尼约束自由摆动。
     */
    @SerialName("UnmannedLock")
    var unmannedLock: Boolean = true

    /** 炮管俯仰（pitch）限位，`[min, max]` 为仰角范围。 */
    @SerialName("BarrelPitchRange")
    var barrelPitchRange: SerializedVec2 = Vec2(-10f, 30f)

    /** 炮塔运行时的初始炮管方向 `[pitch, yaw]`（度，负 pitch = 抬头）。 */
    @SerialName("DefaultBarrelDirection")
    var defaultBarrelDirection: SerializedVec2? = null

    /** 该炮塔独立的最大血量；每个炮塔单独配置，未设置或非正值时不可损毁。 */
    @SerialName("MaxHealth")
    var maxHealth: Float = 0f

    /** 是否播放默认转动音效 */
    @SerialName("HasTurnSounds")
    var hasTurnSounds: Boolean = true

    /** 自定义转动音效列表；非空时优先随机播放这些音效 */
    @SerialName("TurnSounds")
    var turnSounds: List<SerializedResourceLocation> = emptyList()
    
}
