package com.atsuishio.superbwarfare.perk.damage

import com.atsuishio.superbwarfare.data.PMC
import com.atsuishio.superbwarfare.data.gun.DefaultGunData
import com.atsuishio.superbwarfare.data.gun.GunData
import com.atsuishio.superbwarfare.data.gun.GunProp
import com.atsuishio.superbwarfare.init.ModTags
import com.atsuishio.superbwarfare.perk.Perk
import com.atsuishio.superbwarfare.perk.PerkInstance
import net.minecraft.nbt.CompoundTag
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.entity.Entity

object FairMeans : Perk("fair_means", Type.DAMAGE) {

    private const val FLAG = "FairMeans"
    private const val SWING_TICK = "FairMeansSwingTick"

    override fun modifyProperty(modifier: PMC<GunData, DefaultGunData>) {
        val tag = modifier.data.perk.getTag(this) ?: return
        val level = modifier.data.perk.getLevel(this)
        val multiplier = if (tag.getBoolean(FLAG)) 1.5 + 0.225 * level else 0.2 + 0.04 * level
        modifier[GunProp.DAMAGE] *= multiplier
        modifier[GunProp.MELEE_DAMAGE] *= multiplier
    }

    override fun onHurtEntity(
        damage: Float,
        data: GunData,
        instance: PerkInstance,
        target: Entity,
        source: DamageSource
    ) {
        val tag = data.perk.getTag(this) ?: return
        val projectileType = if (data.get(GunProp.BYPASSES_ARMOR) > 0) {
            ModTags.DamageTypes.PROJECTILE_ABSOLUTE
        } else {
            ModTags.DamageTypes.PROJECTILE
        }
        if (source.`is`(projectileType)) advance(tag, data)
    }

    override fun onMeleeAttack(
        data: GunData,
        instance: PerkInstance,
        target: Entity,
        source: DamageSource
    ) {
        val tag = data.perk.getTag(this) ?: return
        val tick = target.level().gameTime.toInt()
        if (tag.contains(SWING_TICK) && tag.getInt(SWING_TICK) == tick) return
        tag.putInt(SWING_TICK, tick)
        advance(tag, data)
    }

    private fun advance(tag: CompoundTag, data: GunData) {
        tag.putBoolean(FLAG, !tag.getBoolean(FLAG))
        data.invalidateProperties()
    }
}
