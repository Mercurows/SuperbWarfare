package com.atsuishio.superbwarfare.perk

import com.atsuishio.superbwarfare.data.PMC
import com.atsuishio.superbwarfare.data.PropertyModifier
import com.atsuishio.superbwarfare.data.gun.DamageReduce
import com.atsuishio.superbwarfare.data.gun.DefaultGunData
import com.atsuishio.superbwarfare.data.gun.GunData
import com.atsuishio.superbwarfare.data.gun.melee.MeleeDamageModifiers
import com.atsuishio.superbwarfare.data.gun.melee.MeleeProjectileLauncher
import com.atsuishio.superbwarfare.init.ModItems
import com.atsuishio.superbwarfare.init.ModPerks
import com.atsuishio.superbwarfare.item.misc.PerkItem
import net.minecraft.ChatFormatting
import net.minecraft.resources.ResourceKey
import net.minecraft.resources.ResourceLocation
import net.minecraft.tags.TagKey
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.item.Item
import net.neoforged.neoforge.registries.DeferredHolder
import java.util.*

open class Perk(val descriptionId: String, val type: Type) : PropertyModifier<GunData, DefaultGunData> {
    val name: String = descriptionId.split("_")
        .filter { it.isNotEmpty() }
        .joinToString("") { word -> word.replaceFirstChar { it.uppercase(Locale.ROOT) } }

    /** Normalized RGB channels of the ammo effect. Treat the returned array as read-only. */
    open val ammoRgb: FloatArray? get() = null

    open val launchesMeleeProjectile: Boolean get() = false

    open fun onMeleeLaunch(instance: PerkInstance, launcher: MeleeProjectileLauncher) {}

    open fun addMeleeProjectileEffects(instance: PerkInstance, projectile: Entity) {}

    // 默认不进行修改
    override fun modifyProperty(modifier: PMC<GunData, DefaultGunData>) {}

    fun getItem(): DeferredHolder<Item, out Item> {
        val result = ModItems.PERKS.getEntries().filter {
            val item = it.get()
            if (item is PerkItem) {
                return@filter item.perk == this
            }
            return@filter false
        }.firstOrNull()

        return result ?: throw IllegalStateException("Perk " + this.name + " not found")
    }

    /**
     * 在背包中每Tick触发
     */
    open fun tick(data: GunData, instance: PerkInstance, entity: Entity?) {}

    /** Returns the player's remaining XP after this perk handles a positive XP change. */
    open fun onPlayerXpGain(amount: Int, data: GunData, instance: PerkInstance): Int = amount

    /**
     * 服务端每真正打出一发后触发（见 [com.atsuishio.superbwarfare.item.gun.GunItem.afterShoot]）。
     *
     * 和 [tick] 的区别：这里只在开枪那一刻触发，适合做"每发叠层"类 perk；
     * 参数里的 entity 是射手，可能是 null（例如载具/发射器）。
     */
    open fun afterShoot(data: GunData, instance: PerkInstance, shooter: Entity?) {}

    open fun preReload(data: GunData, instance: PerkInstance, entity: Entity?) {}

    open fun postReload(data: GunData, instance: PerkInstance, entity: Entity?) {}

    open fun onKill(data: GunData, instance: PerkInstance, target: Entity, source: DamageSource) {}

    open fun onHurtEntity(damage: Float, data: GunData, instance: PerkInstance, target: Entity, source: DamageSource) {}

    open fun onHit(attacker: LivingEntity, data: GunData, instance: PerkInstance, target: Entity) {}

    open fun getModifiedCustomRPM(rpm: Int, data: GunData, instance: PerkInstance): Int {
        return rpm
    }

    /**
     * 在切换物品时触发
     */
    open fun onChangeSlot(data: GunData, instance: PerkInstance, living: Entity?) {}

    open fun getModifiedDamage(
        damage: Float,
        data: GunData,
        instance: PerkInstance,
        target: Entity,
        source: DamageSource
    ): Float {
        return damage
    }

    open fun modifyProjectile(data: GunData, instance: PerkInstance, entity: Entity) {}

    /** Modifies this melee hit before the on-hit callbacks run. */
    open fun getModifiedMeleeDamage(
        damage: Float,
        data: GunData,
        instance: PerkInstance,
        target: Entity,
        source: DamageSource
    ): Float = damage

    /** Adjusts base action damage and the damage multiplier before any direct targets are hit. */
    open fun modifyMeleeActionDamage(
        data: GunData,
        instance: PerkInstance,
        modifiers: MeleeDamageModifiers,
        heavy: Boolean,
        chargeStrike: Boolean,
    ) {}

    /** Runs once per target that accepted damage from the direct melee attack. */
    open fun onDirectMeleeHit(
        data: GunData,
        instance: PerkInstance,
        damage: Double,
        heavy: Boolean,
        chargeStrike: Boolean,
    ) {}

    /**
     * 用于处理武器伤害衰减比率
     *
     * 未覆盖时回落到 [DamageReduce.getDamageRate]，即 `Type` 的预设值——
     * 直接读 `rate` 会让所有只写了 `Type` 的枪（绝大多数）衰减率变成 0。
     */
    open fun getModifiedDamageReduceRate(reduce: DamageReduce?): Double {
        return reduce?.getDamageRate() ?: 0.0
    }

    /**
     * 用于处理武器伤害衰减最小距离
     *
     * 未覆盖时回落到 [DamageReduce.getDamageMinDistance]，理由同上。
     */
    open fun getModifiedDamageReduceMinDistance(reduce: DamageReduce?): Double {
        return reduce?.getDamageMinDistance() ?: 0.0
    }

    /**
     * 用于处理武器近战攻击后的逻辑（命中实体时触发）
     */
    open fun onMeleeAttack(data: GunData, instance: PerkInstance, target: Entity, source: DamageSource) {}

    /**
     * LivingDamageEvent.Post at LOWEST: accepted health damage plus consumed absorption hearts.
     * Runs after armor, absorption and health damage have been applied; canceled hits do not trigger it.
     */
    open fun onMeleeDamage(
        damage: Float,
        data: GunData,
        instance: PerkInstance,
        target: Entity,
        source: DamageSource,
    ) {}

    /**
     * 用于处理武器按下近战键的逻辑（无论是否命中实体都会触发）
     */
    open fun onMeleeSwing(data: GunData, instance: PerkInstance, entity: Entity?) {}

    private val perkKey = ResourceKey.create(ModPerks.PERK_KEY, ResourceLocation.parse(this.descriptionId))

    /**
     * [onMeleeAttack] 的带上下文版本：本段动作 + 来源（主武器 / 副武器槽位）。
     *
     * 与旧签名的关系：**旧方法仍然会被调用**（保持所有既有覆写与 JS 脚本可用），
     * 这个版本在旧方法**之前**调用，只给需要上下文的 perk 覆写。
     * 上下文由 [MeleeAttackContext] 在同 tick 传递，见那里的说明。
     */
    open fun onMeleeAttack(
        data: GunData,
        instance: PerkInstance,
        target: Entity,
        source: DamageSource,
        context: MeleeAttackContext.Entry?,
    ) {
    }

    /**
     * [onMeleeSwing] 的带上下文版本：本段动作 + 来源。
     *
     * 同样地，旧签名仍然会被调用。
     */
    open fun onMeleeSwing(
        data: GunData,
        instance: PerkInstance,
        entity: Entity?,
        context: MeleeAttackContext.Entry?,
    ) {
    }

    open fun `is`(tag: TagKey<Perk>): Boolean {
        return ModPerks.PERK_REGISTRY.getHolder(perkKey).map { it.`is`(tag) }.orElseGet { false }
    }

    enum class Type(val typeName: String, val color: ChatFormatting) {
        AMMO("Ammo", ChatFormatting.YELLOW),
        FUNCTIONAL("Functional", ChatFormatting.GREEN),
        DAMAGE("Damage", ChatFormatting.RED);
    }
}
