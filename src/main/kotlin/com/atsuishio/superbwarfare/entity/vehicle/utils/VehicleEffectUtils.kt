package com.atsuishio.superbwarfare.entity.vehicle.utils

import com.atsuishio.superbwarfare.client.lighting.VehicleLightingHandler
import com.atsuishio.superbwarfare.client.particle.CannonMuzzleFlareOption
import com.atsuishio.superbwarfare.client.particle.CustomCloudOption
import com.atsuishio.superbwarfare.data.vehicle.subdata.PART_REGEN_FRACTION_PER_TICK
import com.atsuishio.superbwarfare.data.vehicle.subdata.partRepairing
import com.atsuishio.superbwarfare.data.vehicle.subdata.VehicleType
import com.atsuishio.superbwarfare.entity.OBBEntity
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.init.ModParticleTypes
import com.atsuishio.superbwarfare.init.ModSounds
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import com.atsuishio.superbwarfare.tools.OBB.Part.*
import com.atsuishio.superbwarfare.tools.ParticleTool
import com.atsuishio.superbwarfare.tools.OBB
import net.minecraft.core.particles.ParticleOptions
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.sounds.SoundEvents
import net.minecraft.sounds.SoundSource
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3

/**
 * 处理载具特效、粒子、低血量警告等方法的工具类
 */
object VehicleEffectUtils {

    fun airshipWake(vehicle: VehicleEntity) {
        val motion = VehiclePhysics.worldMotion(vehicle)
        if (motion.horizontalDistanceSqr() <= 0.3162) return
        val pos = vehicle.position().add(0.0, VehicleVecUtils.getSubmergedHeight(vehicle) - 0.2, 0.0)
        val speed = motion.length()
        vehicle.addRandomParticle(ParticleTypes.CLOUD, pos, 1f, vehicle.level(), 0f, (2 + 4 * speed).toInt())
        vehicle.addRandomParticle(ParticleTypes.BUBBLE_COLUMN_UP, pos, 1f, vehicle.level(), 0f, (2 + 10 * speed).toInt())
    }

    /**
     * 在载具位置添加随机粒子
     */
    @JvmStatic
    fun addRandomParticle(
        vehicle: VehicleEntity,
        particleOptions: ParticleOptions,
        pos: Vec3,
        randomPos: Float,
        level: Level,
        speed: Float,
        count: Int
    ) {
        val randomX = 2 * (vehicle.getRandom().nextFloat() - 0.5f)
        val randomY = 2 * (vehicle.getRandom().nextFloat() - 0.5f)
        val randomZ = 2 * (vehicle.getRandom().nextFloat() - 0.5f)
        repeat(count) {
            level.addAlwaysVisibleParticle(
                particleOptions,
                true,
                pos.x + randomPos * randomX,
                pos.y + randomPos * randomY,
                pos.z + randomPos * randomZ,
                (randomX * speed).toDouble(),
                (randomY * speed).toDouble(),
                (randomZ * speed).toDouble()
            )
        }
    }

    /**
     * 在载具位置添加随机粒子（指定方向速度）
     */
    @JvmStatic
    fun addRandomParticle(
        vehicle: VehicleEntity,
        particleOptions: ParticleOptions,
        pos: Vec3,
        randomPos: Float,
        level: Level,
        count: Int,
        vec3: Vec3
    ) {
        val randomX = 2 * (vehicle.getRandom().nextFloat() - 0.5f)
        val randomY = 2 * (vehicle.getRandom().nextFloat() - 0.5f)
        val randomZ = 2 * (vehicle.getRandom().nextFloat() - 0.5f)
        repeat(count) {
            level.addAlwaysVisibleParticle(
                particleOptions,
                true,
                pos.x + randomPos * randomX,
                pos.y + randomPos * randomY,
                pos.z + randomPos * randomZ,
                vec3.x,
                vec3.y,
                vec3.z
            )
        }
    }

    /**
     * 默认的部件损坏粒子效果
     */
    @JvmStatic
    fun defaultPartDamageEffect(vehicle: VehicleEntity, pos: Vec3) {
        if (vehicle.level().isClientSide) {
            addRandomParticle(vehicle, ModParticleTypes.FIRE_STAR.get(), pos, 0f, vehicle.level(), 0.25f, 1)
            addRandomParticle(vehicle, ParticleTypes.LARGE_SMOKE, pos, 0.5f, vehicle.level(), 0.001f, 1)
        }
    }

    /** Emit one damage effect per independent part, regardless of its cube count. */
    @JvmStatic
    fun handlePartDamaged(vehicle: VehicleEntity, obbEntity: OBBEntity) {
        if (!vehicle.level().isClientSide) return

        fun center(part: OBB.Part, id: String? = null): Vec3? {
            val result = PartDamageCenter()
            fun matches(turretId: String?) = part != TURRET ||
                (turretId?.takeIf { it.isNotBlank() } ?: vehicle.getTurretId(0)) == id
            if (obbEntity is VehicleEntity) {
                for (info in obbEntity.obb) {
                    if (info.part != part || !matches(info.turretId)) continue
                    result.add(info.getOBBs(), info.mass, if (part == ENGINE) id else null)
                }
            } else {
                val boxes = obbEntity.getOBBs().filter { it.part == part && matches(it.turretId) }
                result.add(boxes, 0.0, if (part == ENGINE) id else null)
            }
            return result.position()
        }

        if (vehicle.leftWheelDamaged) center(WHEEL_LEFT)?.let(vehicle::onLeftWheelDamaged)
        if (vehicle.rightWheelDamaged) center(WHEEL_RIGHT)?.let(vehicle::onRightWheelDamaged)
        if (vehicle.mainEngineDamaged) center(MAIN_ENGINE)?.let(vehicle::onEngine1Damaged)
        if (vehicle.subEngineDamaged) center(SUB_ENGINE)?.let(vehicle::onEngine2Damaged)
        for (turret in vehicle.turrets) {
            if (turret.damaged) center(TURRET, turret.def.id)?.let(vehicle::onTurretDamaged)
        }
        if (!vehicle.engineStates.isEmpty) for (engine in vehicle.computed().engines) {
            if (vehicle.isEngineDamaged(engine.id)) center(ENGINE, engine.id)?.let(vehicle::defaultPartDamageEffect)
        }
    }

    /**
     * 处理载具部件血量
     */
    @JvmStatic
    fun handlePartHealth(vehicle: VehicleEntity) {
        vehicle.tickEngineDamage()
        var forceTurretsDown = false
        if (vehicle.hasTurret() && vehicle.health < 0.05 * vehicle.getMaxHealth()) {
            for (turret in vehicle.turrets) {
                if (turret.maxHealth <= 0f) continue
                turret.health = 0f
                turret.damaged = true
            }
            forceTurretsDown = true
            vehicle.mainEngineHealth = 0f
            vehicle.subEngineHealth = 0f
        }
        if (vehicle.isAerialVehicle && vehicle.health < 0.05 * vehicle.getMaxHealth()) {
            vehicle.mainEngineHealth = 0f
            vehicle.subEngineHealth = 0f
        }

        vehicle.leftWheelDamaged = partRepairing(
            vehicle.leftWheelHealth, vehicle.getLeftWheelMaxHealth(), vehicle.leftWheelDamaged
        )
        vehicle.rightWheelDamaged = partRepairing(
            vehicle.rightWheelHealth, vehicle.getRightWheelMaxHealth(), vehicle.rightWheelDamaged
        )
        vehicle.mainEngineDamaged = partRepairing(
            vehicle.mainEngineHealth, vehicle.getMainEngineMaxHealth(), vehicle.mainEngineDamaged
        )
        vehicle.subEngineDamaged = partRepairing(
            vehicle.subEngineHealth, vehicle.getSubEngineMaxHealth(), vehicle.subEngineDamaged
        )

        if (!vehicle.isWreck) {
            if (!forceTurretsDown) for (turret in vehicle.turrets) {
                if (turret.maxHealth > 0f) {
                    turret.health = kotlin.math.min(
                        turret.health + PART_REGEN_FRACTION_PER_TICK * turret.maxHealth,
                        turret.maxHealth
                    )
                    turret.updateDamageState()
                }
            }
            vehicle.leftWheelHealth = kotlin.math.min(
                vehicle.leftWheelHealth + PART_REGEN_FRACTION_PER_TICK * vehicle.getLeftWheelMaxHealth(),
                vehicle.getLeftWheelMaxHealth()
            )
            vehicle.rightWheelHealth = kotlin.math.min(
                vehicle.rightWheelHealth + PART_REGEN_FRACTION_PER_TICK * vehicle.getRightWheelMaxHealth(),
                vehicle.getRightWheelMaxHealth()
            )
            vehicle.mainEngineHealth = kotlin.math.min(
                vehicle.mainEngineHealth + PART_REGEN_FRACTION_PER_TICK * vehicle.getMainEngineMaxHealth(),
                vehicle.getMainEngineMaxHealth()
            )
            vehicle.subEngineHealth = kotlin.math.min(
                vehicle.subEngineHealth + PART_REGEN_FRACTION_PER_TICK * vehicle.getSubEngineMaxHealth(),
                vehicle.getSubEngineMaxHealth()
            )
        }
    }

    /**
     * 播放低血量粒子效果
     */
    @JvmStatic
    fun playLowHealthParticle(vehicle: VehicleEntity) {
        if (vehicle.level().isClientSide) {
            addRandomParticle(
                vehicle,
                ParticleTypes.LARGE_SMOKE,
                Vec3(vehicle.x, vehicle.y + 0.7f * vehicle.bbHeight, vehicle.z),
                0.35f * vehicle.bbWidth,
                vehicle.level(),
                0.01f,
                1
            )
            addRandomParticle(
                vehicle,
                ParticleTypes.CAMPFIRE_COSY_SMOKE,
                Vec3(vehicle.x, vehicle.y + 0.7f * vehicle.bbHeight, vehicle.z),
                0.35f * vehicle.bbWidth,
                vehicle.level(),
                0.01f,
                1
            )
        }
    }

    /**
     * 获取炮塔燃烧的效果位置
     */
    @JvmStatic
    fun turretBurnEffectPos(vehicle: VehicleEntity, turretId: String = ""): Vec3? {
        val id = turretId.ifBlank { vehicle.getTurretId(0) ?: return null }
        val transform = vehicle.getTurretTransformById(id, 1f)
        val worldPosition = VehicleVecUtils.transformPosition(transform, 0.0, 0.0, 0.0)
        return Vec3(worldPosition.x, worldPosition.y, worldPosition.z)
    }

    /**
     * 低血量警告：生成烟雾粒子、火焰粒子、播放音效
     */
    @JvmStatic
    fun lowHealthWarning(vehicle: VehicleEntity) {
        // Dynamic lighting for burning and wreck effects — runs for ALL vehicles
        // regardless of hasLowHealthWarning (particles/sounds are separate from light)
        if (vehicle.level().isClientSide) {
            VehicleLightingHandler.handleVehicleFireLight(vehicle)
        }
        if (!vehicle.data().compute().hasLowHealthWarning) return
        if (vehicle.health <= 0.4 * vehicle.getMaxHealth()) {
            addRandomParticle(
                vehicle,
                ParticleTypes.LARGE_SMOKE,
                Vec3(vehicle.x, vehicle.y + 0.7f * vehicle.bbHeight, vehicle.z),
                0.35f * vehicle.bbWidth,
                vehicle.level(),
                0.01f,
                1
            )
        }

        if (vehicle.health <= 0.25 * vehicle.getMaxHealth()) {
            playLowHealthParticle(vehicle)
        }
        if (vehicle.health <= 0.15 * vehicle.getMaxHealth()) {
            playLowHealthParticle(vehicle)
        }

        if (vehicle.health <= 0.1 * vehicle.getMaxHealth()) {
            val random = 2 * (vehicle.getRandom().nextFloat() - 0.5f)
            if (vehicle.level().isClientSide) {
                addRandomParticle(
                    vehicle,
                    ParticleTypes.LARGE_SMOKE,
                    Vec3(vehicle.x, vehicle.y + 0.7f * vehicle.bbHeight, vehicle.z),
                    0.35f * vehicle.bbWidth,
                    vehicle.level(),
                    0.01f,
                    2
                )
                addRandomParticle(
                    vehicle,
                    ParticleTypes.CAMPFIRE_COSY_SMOKE,
                    Vec3(vehicle.x, vehicle.y + 0.7f * vehicle.bbHeight, vehicle.z),
                    0.35f * vehicle.bbWidth,
                    vehicle.level(),
                    0.01f,
                    2
                )
                addRandomParticle(
                    vehicle,
                    CustomCloudOption(
                        1f,
                        0.1f,
                        0f,
                        (240 + 40 * random).toInt(),
                        2.5f + 0.5f * random,
                        -0.07f,
                        cooldown = true,
                        light = true
                    ),
                    Vec3(vehicle.x, vehicle.y + 0.85f * vehicle.bbHeight, vehicle.z),
                    0.35f * vehicle.bbWidth,
                    vehicle.level(),
                    0.01f,
                    1
                )
                addRandomParticle(
                    vehicle,
                    CustomCloudOption(
                        1f,
                        0.35f,
                        0f,
                        (80 + 40 * random).toInt(),
                        1.5f + 0.5f * random,
                        -0.07f,
                        cooldown = false,
                        light = true
                    ),
                    Vec3(vehicle.x, vehicle.y + 0.85f * vehicle.bbHeight, vehicle.z),
                    0.3f * vehicle.bbWidth,
                    vehicle.level(),
                    0.01f,
                    1
                )
            }

            val burnableTurrets = vehicle.turrets.filter { it.def.canBurn }
            if (vehicle.health < 0.05 * vehicle.getMaxHealth() && !vehicle.sympatheticDetonated) {
                if (!vehicle.level().isClientSide) {
                    for (turret in burnableTurrets) {
                        if (!turret.burned) {
                            turret.burned = true
                            turret.burnTimer = 400
                        }
                    }
                } else {
                    for (turret in burnableTurrets) {
                        if (!turret.burned || turret.burnTimer <= 0) continue
                        val pos = turretBurnEffectPos(vehicle, turret.def.id) ?: continue
                        val dir = vehicle.getUpVec(1f)
                        ParticleTool.spawnDirectionalParticles(
                            (12 + 10 * random).toInt(),
                            0.05 * random.toDouble(),
                            vehicle.level(),
                            CannonMuzzleFlareOption(1f, 0.97f, 0.97f, 4, 0.5f, 1, 0.3f),
                            dir,
                            pos,
                            4.5 + random
                        )
                        ParticleTool.spawnDirectionalParticles(
                            (4 + 4 * random).toInt(),
                            0.8 * random.toDouble(),
                            vehicle.level(),
                            ModParticleTypes.FIRE_STAR.get(),
                            dir,
                            pos,
                            0.4 + random
                        )
                        ParticleTool.spawnDirectionalParticles(
                            (4 + 4 * random).toInt(),
                            0.8 * random.toDouble(),
                            vehicle.level(),
                            ParticleTypes.LAVA,
                            dir,
                            pos,
                            0.4 + random
                        )
                        ParticleTool.spawnDirectionalParticles(
                            (4 + 4 * random).toInt(),
                            0.8 * random.toDouble(),
                            vehicle.level(),
                            ParticleTypes.FLAME,
                            dir,
                            pos,
                            0.4 + random
                        )
                        if (turret.burnTimer == 400) {
                            vehicle.level().playSound(
                                null, pos.x, pos.y, pos.z,
                                ModSounds.TURRET_BURN_START.get(), SoundSource.BLOCKS,
                                4f, 1f + 0.05f * random
                            )
                        }
                        if (turret.burnTimer % 5 == 0) {
                            vehicle.level().playSound(
                                null, pos.x, pos.y, pos.z,
                                ModSounds.TURRET_BURN.get(), SoundSource.BLOCKS,
                                1.5f, 1f + 0.05f * random
                            )
                        }
                    }
                }
            } else if (vehicle.health > 0.05 * vehicle.getMaxHealth()) {
                if (!vehicle.level().isClientSide) {
                    for (turret in burnableTurrets) {
                        turret.burned = false
                        turret.burnTimer = 0
                    }
                }
            }

            if (vehicle.tickCount % 15 == 0) {
                vehicle.level().playSound(null, vehicle.onPos, SoundEvents.FIRE_AMBIENT, SoundSource.PLAYERS, 1f, 1f)
            }
        }

        if (vehicle.health > 0 && vehicle.health < 0.1f * vehicle.getMaxHealth() && vehicle.tickCount % 13 == 0) {
            vehicle.level().playSound(null, vehicle.onPos, ModSounds.NO_HEALTH.get(), SoundSource.PLAYERS, 1f, 1f)
        } else if (vehicle.health >= 0.1f && vehicle.health < 0.4f * vehicle.getMaxHealth() && vehicle.tickCount % 10 == 0) {
            vehicle.level().playSound(null, vehicle.onPos, ModSounds.LOW_HEALTH.get(), SoundSource.PLAYERS, 1f, 1f)
        }
    }
}
