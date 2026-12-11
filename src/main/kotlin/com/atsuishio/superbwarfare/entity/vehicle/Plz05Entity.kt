package com.atsuishio.superbwarfare.entity.vehicle

import com.atsuishio.superbwarfare.client.animation.AnimationPlayType
import com.atsuishio.superbwarfare.entity.vehicle.base.SpArtilleryEntity
import com.atsuishio.superbwarfare.tools.ParticleTool
import com.atsuishio.superbwarfare.tools.angleTo
import com.atsuishio.superbwarfare.tools.toVec3
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.level.Level

open class Plz05Entity(type: EntityType<Plz05Entity>, world: Level) : SpArtilleryEntity(type, world) {
    private var wasLockTurret = false

    override fun baseTick() {
        super.baseTick()

        if (getNthEntity(turretControllerSeatFor(0)) == null) {
            if (deltaMovement.horizontalDistanceSqr() > 0.007) {
                shootVec = getShootVec(this, 1f).toVector3f()
                if (shootVec.toVec3().angleTo(getShootVec("Main", 1f)) < 0.1) {
                    lockTurret = true
                }
            }
        } else {
            lockTurret = false
        }

        if (level().isClientSide) {
            val ctx = anim?.context ?: return
            if (lockTurret && !wasLockTurret) {
                ctx.playAnimation(
                    "animation.plz_05.lock_turret", AnimationPlayType.LOOP,
                    fadeInTicks = 40
                )
            } else if (!lockTurret && wasLockTurret) {
                ctx.stopAnimation(
                    "animation.plz_05.lock_turret",
                    fadeOutTicks = 80
                )
            }
            wasLockTurret = lockTurret
        }
    }

    override fun beforeShoot(living: LivingEntity?, weaponName: String?) {
        val level = living?.level()
        if (level is ServerLevel && weaponName == "Main") {
            ParticleTool.spawnBigCannonMuzzleParticles(getShootVec("Main", 1f), getShootPos("Main", 1f), level, this)
        }
    }
}
