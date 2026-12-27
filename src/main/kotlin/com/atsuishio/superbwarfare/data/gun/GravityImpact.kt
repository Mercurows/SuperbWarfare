package com.atsuishio.superbwarfare.data.gun

import com.atsuishio.superbwarfare.init.ModDamageTypes
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.phys.Vec3
import net.neoforged.neoforge.event.entity.living.LivingFallEvent
import kotlin.math.abs

class GravityImpact(private val config: FireActionInfo.Impact) {
    private var remaining = -1
    private val held get() = remaining < 0
    private var contacts = 0
    private var cooldown = 0
    private var pending = 0f
    private var groundHit = false

    fun release(): Boolean {
        remaining = if (config.enabled) config.trackTicks else 0
        return remaining > 0
    }

    fun advance(): Boolean {
        if (cooldown > 0) cooldown--
        if (!held && remaining > 0) remaining--
        return remaining != 0
    }

    fun confirm() {
        cooldown = config.cooldownTicks
        if (!held) remaining = 0
    }

    fun collision(requested: Vec3, allowed: Vec3): Float {
        if (!config.enabled || remaining == 0) return 0f
        var mask = 0
        var speed = 0.0
        fun axis(value: Double, actual: Double, face: Int) {
            if (abs(value) <= abs(actual) + 1e-6) return
            mask = mask or face
            if (contacts and face == 0) speed = maxOf(speed, abs(value))
        }
        if (config.wall) {
            axis(requested.x, allowed.x, if (requested.x < 0) 1 else 2)
            axis(requested.z, allowed.z, if (requested.z < 0) 4 else 8)
        }
        if (requested.y < 0 && config.ground) axis(requested.y, allowed.y, 16)
        if (requested.y > 0 && config.ceiling) axis(requested.y, allowed.y, 32)
        groundHit = mask and 16 != 0 && contacts and 16 == 0 && speed == -requested.y
        contacts = mask
        if (cooldown > 0 || speed <= config.minSpeed) return 0f
        val damage = config.damageMultiplier * (speed * speed - config.minSpeed * config.minSpeed)
        return minOf(damage, config.maxDamage).toFloat()
    }

    private class Track(val owner: ServerPlayer, val impact: GravityImpact)

    companion object {
        private val tracks = mutableMapOf<LivingEntity, Track>()

        fun acquire(target: LivingEntity, owner: ServerPlayer, config: FireActionInfo.Impact): Boolean {
            if (tracks[target]?.impact?.held == true) return false
            tracks[target] = Track(owner, GravityImpact(config))
            return true
        }

        fun release(target: LivingEntity, released: Boolean) {
            val track = tracks[target] ?: return
            if (!released || !track.impact.release()) tracks.remove(target)
        }

        fun clear() = tracks.clear()

        fun tick() {
            if (tracks.isEmpty()) return
            tracks.entries.removeIf { (entity, track) ->
                !track.impact.advance() || !track.impact.held && (!valid(entity, track.owner) ||
                        entity.onGround() && entity.deltaMovement.horizontalDistanceSqr() < 1e-5 && entity.deltaMovement.y <= 0)
            }
        }

        private fun valid(entity: LivingEntity, owner: ServerPlayer) =
            entity.isAlive && !entity.isRemoved && !entity.isPassenger && owner.isAlive && !owner.isRemoved &&
                    owner.level() === entity.level()

        @JvmStatic
        fun record(entity: LivingEntity, requested: Vec3, allowed: Vec3) {
            val track = tracks[entity] ?: return
            val impact = track.impact
            impact.pending = if (valid(entity, track.owner) && !entity.isInWaterOrBubble && !entity.isInLava) {
                impact.collision(requested, allowed)
            } else 0f
        }

        fun fall(event: LivingFallEvent) {
            val impact = tracks[event.entity]?.impact ?: return
            if (impact.pending <= 0f) return
            if (event.isCanceled || event.damageMultiplier <= 0f) {
                if (impact.groundHit) impact.pending = 0f
                return
            }
            if (impact.groundHit) impact.pending *= event.damageMultiplier.coerceAtMost(1f)
            event.damageMultiplier = 0f
        }

        @JvmStatic
        fun finish(entity: LivingEntity) {
            val track = tracks[entity] ?: return
            val impact = track.impact
            val damage = impact.pending
            if (damage <= 0f) return
            impact.pending = 0f
            impact.confirm()
            if (!impact.held) tracks.remove(entity)
            val owner = track.owner
            entity.hurt(ModDamageTypes.causeGravityDamage(entity.level().registryAccess(), owner, owner), damage)
        }
    }
}
