package com.atsuishio.superbwarfare.data.vehicle.subdata

import com.atsuishio.superbwarfare.serialization.kserializer.SerializedResourceLocation
import com.atsuishio.superbwarfare.serialization.kserializer.SerializedVec2
import com.atsuishio.superbwarfare.serialization.kserializer.SerializedVec3
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.minecraft.world.phys.Vec2
import net.minecraft.world.phys.Vec3

/**
 * 武器站：炮塔/车体上的瞄准与挂载节点。
 *
 * 武器站本身不拥有武器；武器属于座位，通过 ShootPos.Transform 引用
 * `Station:<Id>` 来使用这里的朝向。一个武器站可以是空的，也可以同时被
 * 多个座位武器引用。
 */
@Serializable
class WeaponStationInfo {
    @SerialName("Id")
    var id: String = ""

    /** 必填：父炮塔 Id。武器站必须挂在炮塔下，车体固定武器应使用零限位炮塔或旧 Vehicle 变换。 */
    @SerialName("Turret")
    var turret: String = ""

    @SerialName("Bone")
    var bone: String = ""

    @SerialName("Pivot")
    var pivot: SerializedVec3 = Vec3.ZERO

    @SerialName("LocalYaw")
    var localYaw: Float = 0f

    @SerialName("LocalPitch")
    var localPitch: Float = 0f

    /** 炮管相对 station 枢轴的安装偏移（多武器站用） */
    @SerialName("BarrelPos")
    var barrelPos: SerializedVec3 = Vec3.ZERO

    /** 可选独立偏航骨骼；为空则继承父炮塔/固定 */
    @SerialName("YawBone")
    var yawBone: String? = null

    /** 可选独立俯仰骨骼；为空则继承父炮塔/固定 */
    @SerialName("PitchBone")
    var pitchBone: String? = null

    @SerialName("TurnSpeed")
    var turnSpeed: SerializedVec2 = Vec2(5f, 5f)

    /** 默认无水平旋转限制（显式 YawRange 仍可覆盖） */
    @SerialName("YawRange")
    var yawRange: SerializedVec2 = Vec2(-Float.MAX_VALUE, Float.MAX_VALUE)

    @SerialName("PitchRange")
    var pitchRange: SerializedVec2 = Vec2(-10f, 30f)

    @SerialName("DefaultYaw")
    var defaultYaw: Float = 0f

    @SerialName("DefaultPitch")
    var defaultPitch: Float = 0f

    @SerialName("AutoAim")
    var autoAim: AutoAimInfo = AutoAimInfo()

    /** 是否播放默认转动音效 */
    @SerialName("HasTurnSounds")
    var hasTurnSounds: Boolean = true

    /** 自定义转动音效列表；非空时优先随机播放这些音效 */
    @SerialName("TurnSounds")
    var turnSounds: List<SerializedResourceLocation> = emptyList()
}

/** 单个武器站独立的自动瞄准/目标选择配置 */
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
