package com.atsuishio.superbwarfare.data.vehicle.subdata

import com.atsuishio.superbwarfare.serialization.kserializer.SerializedResourceLocation
import com.atsuishio.superbwarfare.serialization.kserializer.SerializedVec2
import com.atsuishio.superbwarfare.serialization.kserializer.SerializedVec3
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.minecraft.world.phys.Vec2
import net.minecraft.world.phys.Vec3

/**
 * 一个可独立旋转/独立损伤的炮塔定义。
 *
 * 只在载具数据里描述“结构与状态”，不持有武器。
 * 武器仍然属于座位（SeatInfo.Weapons），通过 ShootPos.Transform 引用
 * `Turret:<Id>` / `Station:<Id>` 来使用炮塔/武器站的朝向。
 */
@Serializable
class TurretInfo {
    @SerialName("Id")
    var id: String = ""

    @SerialName("YawBone")
    var yawBone: String = "turret"

    @SerialName("PitchBone")
    var pitchBone: String = "barrel"

    /** 父炮塔 Id；为空时挂在车体上。填写后本炮塔以父炮塔的 yaw mount 为基准。 */
    @SerialName("Parent")
    var parent: String = ""

    @SerialName("Pivot")
    var pivot: SerializedVec3 = Vec3.ZERO

    /** 炮管安装点（相对 Turret 变换）；main 旧数据可省略，回退旧 BarrelPos */
    @SerialName("BarrelPos")
    var barrelPos: SerializedVec3? = null

    /** 车体/炮塔整体自定义俯仰补偿（旧 TurretCustomPitch） */
    @SerialName("CustomPitch")
    var customPitch: Float = 0f

    /** 独立俯仰轴枢轴（模型单位/数据坐标）；为空时退回 Pivot */
    @SerialName("PitchPivot")
    var pitchPivot: SerializedVec3? = null

    /** [pitchSpeed, yawSpeed]，度/tick */
    @SerialName("TurnSpeed")
    var turnSpeed: SerializedVec2 = Vec2(5f, 5f)

    /** 默认无水平旋转限制（显式 YawRange 仍可覆盖） */
    @SerialName("YawRange")
    var yawRange: SerializedVec2 = Vec2(-Float.MAX_VALUE, Float.MAX_VALUE)

    /** 炮塔双稳：false 时炮塔偏航/俯仰会随车体旋转，不保持世界朝向。 */
    @SerialName("Stabilized")
    var stabilized: Boolean = true

    @SerialName("PitchRange")
    var pitchRange: SerializedVec2 = Vec2(-10f, 30f)

    @SerialName("DefaultPitch")
    var defaultPitch: Float = 0f

    /** [pitch, yaw]（度），以载具 lookAngle 为基准的初始炮管方向；未配置时回退 DefaultPitch */
    @SerialName("DefaultBarrelDirection")
    var defaultBarrelDirection: SerializedVec2? = null

    /** 0 = 不参与独立损伤 */
    @SerialName("MaxHealth")
    var maxHealth: Float = 0f

    /** 是否播放默认转动音效 */
    @SerialName("HasTurnSounds")
    var hasTurnSounds: Boolean = true

    /** 自定义转动音效列表；非空时优先随机播放这些音效 */
    @SerialName("TurnSounds")
    var turnSounds: List<SerializedResourceLocation> = emptyList()

    @SerialName("AutoAim")
    var autoAim: AutoAimInfo = AutoAimInfo()

}

/** 炮塔自动瞄准配置（原武器站 AutoAim 迁移）。 */
@Serializable
class AutoAimInfo {
    @SerialName("Enabled")
    var enabled: Boolean = false

    @SerialName("Range")
    var range: Double = 64.0

    @SerialName("YawSpeed")
    var yawSpeed: Float = 20f

    @SerialName("PitchSpeed")
    var pitchSpeed: Float = 20f

    @SerialName("TargetMode")
    var targetMode: String = "PlayerOrMob"

    @SerialName("Priority")
    var priority: String = "Nearest"

    @SerialName("RequireLineOfSight")
    var requireLineOfSight: Boolean = true
}

