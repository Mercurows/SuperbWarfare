package com.atsuishio.superbwarfare.data.vehicle.subdata

import com.atsuishio.superbwarfare.data.StringOrVec3
import com.atsuishio.superbwarfare.serialization.kserializer.SerializedVec2
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.minecraft.world.phys.Vec2

/**
 * 一个座位的视角配置。
 *
 * 位置类字段既可以是骨骼名（字符串），也可以是相对 [transform] 的坐标（`[x, y, z]`）；
 * 方向类字段既可以是骨骼名/方向名（字符串），也可以是坐标偏移。
 */
@Serializable
class CameraPos {
    @SerialName("Transform")
    var transform: String = "Default"

    /** 第一人称/固定视角位置：骨骼名或坐标。 */
    @SerialName("Position")
    var position: StringOrVec3? = null

    /** 瞄准位置：骨骼名或坐标；缺省时使用 [position] / 默认视角。 */
    @SerialName("ZoomPosition")
    var zoomPosition: StringOrVec3? = null

    /** 视角方向：骨骼名、`Bone`（跟随位置骨骼）、方向名或坐标偏移。 */
    @SerialName("Direction")
    var direction: StringOrVec3? = null

    /** 瞄准方向：骨骼名、方向名或坐标偏移。 */
    @SerialName("ZoomDirection")
    var zoomDirection: StringOrVec3? = null

    /** 第三人称位置：骨骼名或坐标；字符串时绑定该骨骼位置。 */
    @SerialName("ThirdPersonPosition")
    var thirdPersonPosition: StringOrVec3? = null

    /** 第三人称方向：骨骼名或方向名；缺省时使用第三人称位置骨骼自身旋转。 */
    @SerialName("ThirdPersonDirection")
    var thirdPersonDirection: StringOrVec3? = null

    @SerialName("HasFirstPersonFreeCamera")
    var hasFirstPersonFreeCamera: Boolean? = null

    @SerialName("HasThirdPersonFreeCamera")
    var hasThirdPersonFreeCamera: Boolean? = null

    @SerialName("UseFixedCameraPos")
    var useFixedCameraPos: Boolean = false

    @SerialName("UseSimulate3P")
    var useSimulate3P: Boolean = false

    @SerialName("Simulate3PPos")
    var simulate3PPos: SerializedVec2 = Vec2(6f, 1f)

    companion object {
        /** [direction] 的特殊值：使用位置骨骼自身的旋转。 */
        const val DIRECTION_BONE = "Bone"
    }
}
