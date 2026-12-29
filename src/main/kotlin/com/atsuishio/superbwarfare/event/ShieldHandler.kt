package com.atsuishio.superbwarfare.event

import com.atsuishio.superbwarfare.api.event.ShieldHitEvent
import com.atsuishio.superbwarfare.capability.player.PlayerDeployState
import com.atsuishio.superbwarfare.data.gun.GunData
import com.atsuishio.superbwarfare.data.gun.GunProp
import com.atsuishio.superbwarfare.init.ModSounds
import com.atsuishio.superbwarfare.network.message.receive.ClientIndicatorMessage
import com.atsuishio.superbwarfare.tools.DamageTypeTool
import com.atsuishio.superbwarfare.tools.SoundTool
import com.atsuishio.superbwarfare.tools.postEvent
import com.atsuishio.superbwarfare.tools.sendPacketTo
import net.minecraft.server.level.ServerPlayer
import net.minecraft.sounds.SoundEvent
import net.minecraft.sounds.SoundSource
import net.minecraft.tags.DamageTypeTags
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.entity.projectile.Projectile
import net.minecraft.world.phys.Vec3
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent

/**
 * 枪盾的伤害拦截
 */
@EventBusSubscriber
object ShieldHandler {

    private val soundCooldown = HashMap<Int, Long>()
    private const val SOUND_INTERVAL = 4L

    data class AbsorbResult(val absorbed: Float, val broken: Boolean) {
        val blocked: Boolean get() = absorbed > 0f
    }

    @JvmStatic
    fun isBlockableSource(source: DamageSource): Boolean {
        if (source.`is`(DamageTypeTags.IS_EXPLOSION)) return false
        if (source.directEntity is Projectile) return true
        if (DamageTypeTool.isGunDamage(source)) return true
        return false
    }

    private fun shieldRaised(victim: LivingEntity, gun: GunData): Boolean {
        if (gun.zooming.get()) return true
        if (victim !is Player || !DeployedWeaponHandler.isDeployed(victim)) return false
        val uuid = gun.uuid ?: return false
        return PlayerDeployState.getOrDefault(victim).gunUuid == uuid
    }

    @JvmStatic
    fun hasActiveShield(victim: LivingEntity): Boolean {
        val gun = mainHandGun(victim) ?: return false
        if (!shieldRaised(victim, gun)) return false
        return ShieldRuntime.of(gun).any { !it.broken && it.charge > 0.0 }
    }

    @JvmStatic
    fun willCover(victim: LivingEntity, travel: Vec3, from: Vec3): Boolean {
        val gun = mainHandGun(victim) ?: return false
        if (!shieldRaised(victim, gun)) return false
        return ShieldRuntime.of(gun).any {
            !it.broken && it.charge > 0.0 && ShieldRuntime.inCover(victim, it, travel, from)
        }
    }

    @JvmStatic
    fun covering(victim: LivingEntity, travel: Vec3, from: Vec3): List<ShieldRuntime.Instance> {
        val gun = mainHandGun(victim) ?: return emptyList()
        if (!shieldRaised(victim, gun)) return emptyList()
        return ShieldRuntime.of(gun).filter {
            !it.broken && it.charge > 0.0 && ShieldRuntime.inCover(victim, it, travel, from)
        }
    }

    private fun mainHandGun(victim: LivingEntity): GunData? {
        val stack = victim.mainHandItem
        if (stack.isEmpty) return null
        return GunData.from(stack)
    }

    @JvmStatic
    fun deflect(victim: LivingEntity, projectile: Projectile, hitVec: Vec3, damage: Float): Float {
        return settle(
            victim,
            victim.damageSources().thrown(projectile, projectile.owner),
            projectile,
            hitVec,
            ShieldRuntime.travelAt(projectile),
            ShieldRuntime.originAt(projectile),
            damage
        )
    }

    // A partially blocked projectile can raise multiple hurt events (armor-piercing and normal damage).
    // Skip only those synchronous events for this target and direct source.
    private val checkedHit = ThreadLocal<Pair<Entity, Entity?>>()

    internal inline fun afterShieldCheck(target: Entity, direct: Entity?, hit: () -> Unit) {
        if (target !is LivingEntity || target.level().isClientSide) return hit()
        val previous = checkedHit.get()
        checkedHit.set(target to direct)
        try {
            hit()
        } finally {
            if (previous == null) checkedHit.remove() else checkedHit.set(previous)
        }
    }

    @SubscribeEvent
    fun onEntityHurt(event: LivingIncomingDamageEvent) {
        val victim = event.entity ?: return
        if (victim.level().isClientSide) return
        if (event.source.entity == victim) return
        if (!isBlockableSource(event.source)) return

        val source = event.source
        val projectile = source.directEntity
        val checked = checkedHit.get()
        if (checked != null && checked.first === victim && checked.second === projectile) return
        val from = ShieldRuntime.originOf(source) ?: return
        val absorbed = settle(
            victim,
            source,
            projectile,
            projectile?.position() ?: from,
            ShieldRuntime.travelOf(source),
            from,
            event.amount
        )
        if (absorbed <= 0f) return

        val amount = event.amount - absorbed
        if (amount <= 0f) {
            event.isCanceled = true
            return
        }

        event.amount = amount.coerceAtLeast(0f)
    }

    private fun settle(
        victim: LivingEntity,
        source: DamageSource,
        projectile: Entity?,
        hitVec: Vec3,
        travel: Vec3,
        from: Vec3,
        damage: Float,
    ): Float {
        if (damage <= 0f) return 0f
        if (victim.level().isClientSide) return 0f
        if (!isBlockableSource(source)) return 0f

        val gun = mainHandGun(victim) ?: return 0f
        if (!shieldRaised(victim, gun)) return 0f

        val shields = covering(victim, travel, from)
        if (shields.isEmpty()) return 0f

        val event = ShieldHitEvent.Deflect(
            victim,
            gun.stack,
            gun,
            shields,
            damage,
            projectile as? Projectile,
            victim,
            hitVec,
            travel
        )
        if (postEvent(event).isCanceled) return 0f

        return absorbs(victim, gun, source, shields, event.damage)?.absorbed ?: 0f
    }

    @JvmStatic
    fun absorbs(
        victim: LivingEntity,
        gun: GunData,
        source: DamageSource,
        shields: List<ShieldRuntime.Instance>,
        damage: Float,
    ): AbsorbResult? {
        if (damage <= 0f) return null
        val shield = shields.firstOrNull() ?: return null

        val now = victim.level().gameTime
        // 穿甲类伤害额外乘 (1 + 穿甲倍率)，非穿甲类就是伤害本身
        val cost = damage * (1.0 + pierceRate(gun, source))
        val broken = cost >= shield.charge
        shield.charge -= cost
        shield.lastHit = now

        if (broken) {
            shield.charge = 0.0
            shield.brokenAt = now
            shield.info.breakSound?.let { playSound(victim, it, now, true) }
        } else {
            shield.info.blockSound?.let { playSound(victim, it, now, false) }
        }

        val shooter = source.entity as? ServerPlayer
        if (shooter != null) {
            if (broken) {
                SoundTool.playLocalSound(shooter, ModSounds.SHIELD_BREAK.get())
            } else {
                SoundTool.playLocalSound(shooter, ModSounds.HIT_SHIELD.get())
            }
            sendPacketTo(shooter, ClientIndicatorMessage(0, 5))
            sendPacketTo(shooter, ClientIndicatorMessage(3, 5))
        }

        // 破盾那一发按 BreakOverflow 决定放过多少，默认 0 = 全额穿透
        val absorbed = if (broken) {
            damage * (shield.info.breakOverflow.coerceIn(0.0, 100.0) / 100.0)
        } else {
            damage * shield.info.resistRate()
        }.toFloat()

        return AbsorbResult(absorbed, broken)
    }

    @JvmStatic
    fun pierceRate(gun: GunData, source: DamageSource): Double = if (DamageTypeTool.isArmorPiercingDamage(source)) {
        gun.get(GunProp.BYPASSES_ARMOR).coerceAtLeast(0.0)
    } else {
        0.0
    }

    private fun playSound(victim: LivingEntity, sound: SoundEvent, now: Long, force: Boolean) {
        if (!force) {
            val next = soundCooldown[victim.id] ?: 0L
            if (now < next) return
            soundCooldown[victim.id] = now + SOUND_INTERVAL
        }

        victim.level().playSound(
            null,
            victim.x,
            victim.y + victim.bbHeight * 0.5,
            victim.z,
            sound,
            SoundSource.PLAYERS,
            1f,
            1f
        )
    }
}
