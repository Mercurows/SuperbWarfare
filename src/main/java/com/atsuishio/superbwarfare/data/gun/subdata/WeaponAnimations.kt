package com.atsuishio.superbwarfare.data.gun.subdata

import com.atsuishio.superbwarfare.data.SingleOrList
import com.atsuishio.superbwarfare.serialization.kserializer.SerializedSoundEvent
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * 载具武器的动画配置。
 *
 * JSON 示例：
 * ```
 * "Animations": {
 *   "Fire": "animation.cannon.fire",
 *   "SwitchIn": "animation.door.open",
 *   "SwitchInTime": 2.0,
 *   "SwitchInSound": "superbwarfare:happiest_ghast_door_open",
 *   "SwitchOut": "animation.door.close",
 *   "SwitchOutTime": 1.5,
 *   "SwitchOutSound": "superbwarfare:happiest_ghast_door_close",
 *   "BlockShootUntilSwitchInDone": true
 * }
 * ```
 */
@Serializable
class WeaponAnimations {
    /**
     * 开火动画。
     *
     * - 写单个动画名时用于 0 号炮管，`index > 0` 的炮管自动拼 `.<index>`（沿用动画文件命名约定）；
     * - 写列表时按发射序号取对应项。
     */
    @JvmField
    @SerialName("Fire")
    var fire: SingleOrList<String>? = null

    /** 切换到该武器时播放的切入动画（淡入后保持末帧）。 */
    @JvmField
    @SerialName("SwitchIn")
    var switchIn: String? = null

    /** 切入动画时长（秒，真实时间、与帧率无关）：淡入时长，同时也是客户端禁止射击的时长。 */
    @JvmField
    @SerialName("SwitchInTime")
    var switchInTime: Float = 0f

    /** 切出该武器时播放的动画（可选；淡入后保持末帧）。 */
    @JvmField
    @SerialName("SwitchOut")
    var switchOut: String? = null

    /** 切出动画时长（秒，真实时间、与帧率无关）：切出动画的淡入、以及该武器切入动画的淡出时长。 */
    @JvmField
    @SerialName("SwitchOutTime")
    var switchOutTime: Float = 0f

    /** 切换到该武器时播放的音效。 */
    @JvmField
    @SerialName("SwitchInSound")
    var switchInSound: SerializedSoundEvent? = null

    /** 切出该武器时播放的音效。 */
    @JvmField
    @SerialName("SwitchOutSound")
    var switchOutSound: SerializedSoundEvent? = null

    /** 切入动画未播放完毕时，是否在客户端禁止玩家射击（默认 true）。 */
    @JvmField
    @SerialName("BlockShootUntilSwitchInDone")
    var blockShootUntilSwitchInDone: Boolean = true

    /** 第 [index] 个发射序号应播放的开火动画；未配置时返回 null（回退到按武器名推导）。 */
    fun fireName(index: Int): String? {
        val values = fire?.list ?: return null
        values.getOrNull(index)?.let { return it }
        return values.singleOrNull()?.let { if (index > 0) "$it.$index" else it }
    }
}
