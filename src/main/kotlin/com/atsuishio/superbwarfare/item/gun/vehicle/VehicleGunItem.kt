package com.atsuishio.superbwarfare.item.gun.vehicle

import cn.solarmoon.spark_core.api.terrain.TerrainVoxelDamage
import com.atsuishio.superbwarfare.data.PMC
import com.atsuishio.superbwarfare.data.gun.DefaultGunData
import com.atsuishio.superbwarfare.data.gun.GunData
import com.atsuishio.superbwarfare.data.gun.GunProp
import com.atsuishio.superbwarfare.data.gun.ShootParameters
import com.atsuishio.superbwarfare.config.server.ExplosionConfig
import com.atsuishio.superbwarfare.entity.mixin.OBBHitter
import com.atsuishio.superbwarfare.entity.projectile.BeamTraceResult
import com.atsuishio.superbwarfare.entity.projectile.DestroyableProjectile
import com.atsuishio.superbwarfare.entity.projectile.FastThrowableProjectile
import com.atsuishio.superbwarfare.world.phys.EntityResult
import com.atsuishio.superbwarfare.entity.vehicle.base.arcImpact
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.init.RegistryName
import com.atsuishio.superbwarfare.item.gun.GunItem
import net.minecraft.world.entity.projectile.Projectile
import net.minecraft.ChatFormatting
import net.minecraft.network.chat.Component
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.world.entity.Entity
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.TooltipFlag
import net.minecraft.world.level.Level
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.EntityHitResult
import net.minecraft.world.phys.Vec3
import net.minecraftforge.common.capabilities.ForgeCapabilities
import net.minecraftforge.common.util.LazyOptional
import net.minecraftforge.energy.IEnergyStorage

@RegistryName("vehicle_gun")
open class VehicleGunItem : GunItem(Properties()) {
    override fun modifyProperty(modifier: PMC<GunData, DefaultGunData>) {
        if (modifier[GunProp.AUTO_RELOAD] == null) {
            modifier[GunProp.AUTO_RELOAD] = true
        }
        if (modifier[GunProp.SHOOT_SHAKE] == null) {
            modifier[GunProp.SHOOT_SHAKE] = Vec3(5.0, 6.0, 9.0)
        }
    }

    override fun init(data: GunData) {}

    override fun isInitialized(data: GunData) = true

    override fun enableShootTimer() = true

    override fun canShoot(data: GunData, shooter: Entity?): Boolean {
        if (shooter !is VehicleEntity) return false

        return data.get(GunProp.PROJECTILE_AMOUNT) > 0
                && !data.overHeat.get()
                && data.get(GunProp.HEAT_PER_SHOOT) <= (100 + data.get(GunProp.HEAT_PER_SHOOT) - data.heat.get())
                && !data.reloading()
                && (data.get(GunProp.BOLT_ACTION_TIME) <= 0 || !data.bolt.needed.get())
                // Clients only have the replicated inventory count; the server owns the actual supply.
                && (if (shooter.level().isClientSide) shooter.getAmmo(data) >= data.primaryAmmoCostPerShoot()
                    else data.hasEnoughPrimaryAmmoToShoot(shooter))
                && data.selectedAmmoConsumer().hasEnoughExtraAmmo(data, shooter)
    }

    override fun getEnergyProvider(data: GunData, ammoSupplier: Entity?): LazyOptional<IEnergyStorage> {
        return ammoSupplier?.getCapability(ForgeCapabilities.ENERGY, null) ?: super.getEnergyProvider(data, null)
    }

    override fun appendHoverText(
        stack: ItemStack,
        level: Level?,
        list: MutableList<Component>,
        flag: TooltipFlag
    ) {
        list.add(Component.translatable("des.superbwarfare.vehicle_gun").withStyle(ChatFormatting.RED))
    }

    override fun onProjectileCreated(parameters: ShootParameters, entity: Entity) {
        super.onProjectileCreated(parameters, entity)
        if (entity is FastThrowableProjectile) {
            entity.sourceVehicleId = (parameters.ammoSupplier as? VehicleEntity)?.uuid
        }
    }

    override fun shootRay(parameters: ShootParameters): Boolean {
        val source = parameters.ammoSupplier as? VehicleEntity ?: return super.shootRay(parameters)
        return source.vehicleRays.start(parameters) { shot, hit ->
            val level = shot.level
            val data = shot.data
            val actor = shot.shooter ?: source
            val pos = hit.location
            val target = (hit as? EntityHitResult)?.entity
            if (hit is BeamTraceResult && hit.entity.isAlive) {
                hit.box?.let { box ->
                    val state = OBBHitter.getInstance(source)
                    state.`sbw$setCurrentHitPart`(box.part)
                    state.`sbw$setCurrentHitTurretId`(box.turretId)
                }
                val result = EntityResult(hit.entity, pos, hit.headshot, hit.legShot)
                onRayHitEntity(actor, level, data, result, shot.shootPosition, shot.shootDirection)
            } else if (hit is BlockHitResult) {
                onRayHitBlock(actor, level, null, data, shot.shootDirection, hit, pos)
            }

            val radius = data.get(GunProp.EXPLOSION_RADIUS).toFloat()
            when (val impact = data.get(GunProp.RAY).bounded().impact) {
                "Blast" -> {
                    if (radius > 0) source.createCustomExplosion()
                        .damage(data.get(GunProp.EXPLOSION_DAMAGE).toFloat()).radius(radius)
                        .penetrationRatio(data.get(GunProp.EXPLOSION_PENETRATION_RATIO).toFloat())
                        .attacker(actor).position(pos).explode()
                    // 若该方块已被光束烧蚀出微体素空洞，则跳过兜底整块破坏，保留微体素切口细节
                    if (hit is BlockHitResult && ExplosionConfig.EXPLOSION_DESTROY.get() &&
                        ExplosionConfig.EXTRA_EXPLOSION_EFFECT.get() &&
                        !TerrainVoxelDamage.hasDamage(level, hit.blockPos) &&
                        level.getBlockState(hit.blockPos).getDestroySpeed(level, hit.blockPos) >= 0f) {
                        level.destroyBlock(hit.blockPos, true)
                    }
                }
                "Static", "Arc" -> {
                    val arc = radius > 0 && impact == "Arc"
                    if (arc) source.arcImpact(pos, data, actor)
                    if (impact == "Static" && target != null) target.remainingFireTicks = 40
                    level.sendParticles(ParticleTypes.END_ROD, pos.x, pos.y, pos.z, if (arc) 24 else 4, 0.0, 0.0, 0.0, 0.1)
                    level.sendParticles(ParticleTypes.LAVA, pos.x, pos.y, pos.z, if (arc) 8 else 2, 0.0, 0.0, 0.0, 0.2)
                    if (target is Projectile && target !is DestroyableProjectile) {
                        source.createCustomExplosion().damage(5f).radius(1f).keepBlock().attacker(actor).position(pos).explode()
                        target.discard()
                    }
                }
            }
        }
    }

    override fun playFireSounds(data: GunData, shooter: Entity?, zoom: Boolean) {
    }
}
