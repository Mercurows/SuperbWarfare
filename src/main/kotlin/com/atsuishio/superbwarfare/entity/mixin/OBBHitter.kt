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

    /** 当前净空和重量加权是否达到完全禁锢阈值（无固定延时）。 */
    fun `sbw$isPinned`(): Boolean

    companion object {
        @JvmStatic
        fun getInstance(entity: Entity): OBBHitter {
            return entity as OBBHitter
        }
    }
}
