package com.atsuishio.superbwarfare.data.gun.subdata

import com.atsuishio.superbwarfare.data.SingleOrList
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * 载具武器的动画配置。
 *
 * 目前只需要配置开火动画——idle 仍由动画文件里的 `animation.<base>.idle` 自动播放，
 * 开火时按武器名替换对应 idle（与旧逻辑一致）。
 *
 * JSON 示例：
 * ```
 * "Animations": { "Fire": "animation.cannon.fire" }
 * "Animations": { "Fire": ["animation.main.fire", "animation.main.fire.1"] }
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

    /** 第 [index] 个发射序号应播放的开火动画；未配置时返回 null（回退到按武器名推导）。 */
    fun fireName(index: Int): String? {
        val values = fire?.list ?: return null
        values.getOrNull(index)?.let { return it }
        return values.singleOrNull()?.let { if (index > 0) "$it.$index" else it }
    }
}
