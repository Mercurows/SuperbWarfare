package com.atsuishio.superbwarfare.data.vehicle.subdata

import com.atsuishio.superbwarfare.serialization.kserializer.BoneNameSerializer
import com.atsuishio.superbwarfare.serialization.kserializer.SerializedVec2
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.minecraft.world.phys.Vec2

/**
 * 一个座位的视角配置。
 *
 * Position / ZoomPosition 仅接受主模型骨骼名；空值或不可用骨骼回退到乘客视角。
 * 方向类字段仅接受骨骼名/命名方向字符串，第三人称位置仅接受骨骼名；均不支持坐标。
 */
@Serializable
class CameraPos {
    /** 第一人称位置骨骼；不配置时保留乘客眼位 / 模拟第三人称。 */
    @SerialName("Position")
    @Serializable(with = BoneNameSerializer::class)
    var position: String = ""

    /** 瞄准位置骨骼；缺省或不可用时使用 [position] / 默认视角。 */
    @SerialName("ZoomPosition")
    @Serializable(with = BoneNameSerializer::class)
    var zoomPosition: String = ""

    /** 视角方向：骨骼名、`Bone`（跟随位置骨骼）或命名方向。 */
    @SerialName("Direction")
    @Serializable(with = BoneNameSerializer::class)
    var direction: String = ""

    /** 瞄准方向：骨骼名或命名方向；缺省时使用 [direction]。 */
    @SerialName("ZoomDirection")
    @Serializable(with = BoneNameSerializer::class)
    var zoomDirection: String = ""

    /** 第三人称位置骨骼。 */
    @SerialName("ThirdPersonPosition")
    @Serializable(with = BoneNameSerializer::class)
    var thirdPersonPosition: String = ""

    /** 第三人称方向：骨骼名或命名方向；缺省时使用第三人称位置骨骼自身旋转。 */
    @SerialName("ThirdPersonDirection")
    @Serializable(with = BoneNameSerializer::class)
    var thirdPersonDirection: String = ""

    @SerialName("HasFirstPersonFreeCamera")
    var hasFirstPersonFreeCamera: Boolean? = null

    @SerialName("HasThirdPersonFreeCamera")
    var hasThirdPersonFreeCamera: Boolean? = null

    @SerialName("UseSimulate3P")
    var useSimulate3P: Boolean = false

    @SerialName("Simulate3PPos")
    var simulate3PPos: SerializedVec2 = Vec2(6f, 1f)

    /** 当前模式的位置候选；允许只配置瞄准点，缺失瞄准骨骼时再尝试普通骨骼。 */
    fun positionBones(zoom: Boolean): List<String> =
        (if (zoom) listOf(zoomPosition, position) else listOf(position))
            .map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    fun hasBonePosition(): Boolean = position.isNotBlank() || zoomPosition.isNotBlank() || thirdPersonPosition.isNotBlank()

    companion object {
        /** [direction] 的特殊值：使用位置骨骼自身的旋转。 */
        const val DIRECTION_BONE = "Bone"

        /** 武器相机逐项覆盖座位相机；空位置继承，模拟第三人称仍由座位决定。 */
        @JvmStatic
        fun merge(base: CameraPos?, override: CameraPos?): CameraPos? {
            if (override == null) return base
            if (base == null) return override
            return CameraPos().apply {
                position = override.position.takeIf { it.isNotBlank() } ?: base.position
                zoomPosition = override.zoomPosition.takeIf { it.isNotBlank() } ?: base.zoomPosition
                direction = override.direction.takeIf { it.isNotBlank() && it.trim() != DIRECTION_BONE } ?: base.direction
                zoomDirection = override.zoomDirection.takeIf { it.isNotBlank() } ?: base.zoomDirection
                thirdPersonPosition = override.thirdPersonPosition.takeIf { it.isNotBlank() } ?: base.thirdPersonPosition
                thirdPersonDirection = override.thirdPersonDirection.takeIf { it.isNotBlank() } ?: base.thirdPersonDirection
                hasFirstPersonFreeCamera = override.hasFirstPersonFreeCamera ?: base.hasFirstPersonFreeCamera
                hasThirdPersonFreeCamera = override.hasThirdPersonFreeCamera ?: base.hasThirdPersonFreeCamera
                useSimulate3P = base.useSimulate3P
                simulate3PPos = base.simulate3PPos
            }
        }
    }
}
