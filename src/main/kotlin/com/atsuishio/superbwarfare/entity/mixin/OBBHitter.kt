package com.atsuishio.superbwarfare.entity.mixin

import com.atsuishio.superbwarfare.tools.OBB
import net.minecraft.world.entity.Entity

@Suppress("FunctionName")
interface OBBHitter {
    /**
     * 获取当前命中部分
     */
    fun `sbw$getCurrentHitPart`(): OBB.Part?

    /**
     * 设置当前命中部分
     */
    fun `sbw$setCurrentHitPart`(part: OBB.Part)

    fun `sbw$getCurrentHitTurretId`(): String?

    fun `sbw$setCurrentHitTurretId`(turretId: String?)

    /**
     * 被载具压住时冻结移动若干 tick，防止实体被 OBB 推挤出去、无法持续受到碾压伤害。
     */
    fun `sbw$pinForTicks`(ticks: Int)

    /** 当前是否处于被压住（冻结移动）状态。 */
    fun `sbw$isPinned`(): Boolean

    companion object {
        @JvmStatic
        fun getInstance(entity: Entity): OBBHitter {
            return entity as OBBHitter
        }
    }
}
