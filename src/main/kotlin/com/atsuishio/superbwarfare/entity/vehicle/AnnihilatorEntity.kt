package com.atsuishio.superbwarfare.entity.vehicle

import net.neoforged.neoforge.items.ItemHandlerHelper

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.data.gun.GunData
import com.atsuishio.superbwarfare.data.gun.GunProp
import com.atsuishio.superbwarfare.data.gun.melee.ProjectileMarker
import com.atsuishio.superbwarfare.data.gun.melee.normalizeProjectileMarker
import com.atsuishio.superbwarfare.entity.vehicle.base.ArtilleryEntity
import com.atsuishio.superbwarfare.init.ModItems
import com.atsuishio.superbwarfare.init.ModTags
import com.atsuishio.superbwarfare.item.misc.firingParameters
import net.minecraft.server.level.ServerLevel
import net.minecraft.sounds.SoundSource
import net.minecraft.util.Mth
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import org.joml.Math

open class AnnihilatorEntity(type: EntityType<out AnnihilatorEntity>, world: Level) : ArtilleryEntity(type, world) {
    init {
        this.noCulling = true
    }

    override fun usePlayerEyeForArtilleryRangefinder(): Boolean = true

    override fun onCrowbarInteract(
        stack: ItemStack,
        player: Player,
        hand: InteractionHand
    ): InteractionResult? {
        if (!player.isShiftKeyDown) {
            if (!this.level().isClientSide && chargeProgress >= 1) {
                vehicleShoot(player, "Main", null)
            }
            return InteractionResult.sidedSuccess(this.level().isClientSide)
        } else {
            if (this.passengers.isNotEmpty()) return null
            if (this.isWreck) {
                return InteractionResult.PASS
            } else {
                if (!this.level().isClientSide) {
                    for (item in this.getRetrieveItems()) {
                        ItemHandlerHelper.giveItemToPlayer(player, item)
                    }
                    this.remove(RemovalReason.DISCARDED)
                    this.discard()
                }
                return InteractionResult.sidedSuccess(this.level().isClientSide)
            }
        }
        return super.interact(player, hand)
    }

    fun setTarget(stack: ItemStack) {
        if (this.isWreck) return
        val parameters = stack.firingParameters
        val pos = parameters.pos
        targetPos = pos
    }

    override fun baseTick() {
        super.baseTick()
        if (this.isWreck) return
        val weaponName = "Main"
        val data = getGunData(weaponName)
        if (data != null) {
            val projectileInfo = data.get(GunProp.PROJECTILE)
            val projectileType = projectileInfo.getId()
            // 与载具自动控制组件一致：数据里写的是 `"@ray"`，
            // 必须去掉 `@` 才能和引擎标记比较，否则充能永远停在 0。
            val projectileTypeStr = projectileType.normalizeProjectileMarker()
            val rpm = Math.ceil(20f / (vehicleWeaponRpm(weaponName).toFloat() / 60)).toInt()

            if (projectileTypeStr == ProjectileMarker.RAY && chargeProgress < 1 && energy >= data.get(GunProp.AMMO_COST_PER_SHOOT)) {
                val chargeSpeed = 1f / rpm
                chargeProgress = Mth.clamp(chargeProgress + chargeSpeed, 0f, 1f)
            }
        }
    }

    // The common artillery smoke effect is not used by this model.
    override fun beforeShoot(living: LivingEntity?, weaponName: String?) = Unit

    override fun afterShoot(gunData: GunData?, shootVec: Vec3) {
        if (gunData == null || level() !is ServerLevel) return
        chargeProgress = 0f
        gunData.shakePlayers(this)
        val reloadTime = (1200 / vehicleWeaponRpm("Main").coerceAtLeast(1)).toInt()
        Mod.queueServerWork((reloadTime - 20).coerceAtLeast(0)) {
            if (isAlive && !isWreck) level().playSound(null, onPos, gunData.get(GunProp.SOUND_INFO).vehicleReload,
                SoundSource.PLAYERS, 1f, 1f)
        }
    }

    override fun canShoot(living: LivingEntity?): Boolean {
        val gunData = getGunData(getSeatIndex(living))
        return gunData != null && gunData.canShoot(ammoSupplier) && this.canConsume(gunData.get(GunProp.AMMO_COST_PER_SHOOT)) && !isWreck
    }
}
