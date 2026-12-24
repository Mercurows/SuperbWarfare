package com.atsuishio.superbwarfare.entity.projectile

import com.atsuishio.superbwarfare.config.server.ExplosionConfig
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.init.ModDamageTypes.causeProjectileHitDamage
import com.atsuishio.superbwarfare.init.ModItems
import com.atsuishio.superbwarfare.init.ModMobEffects
import com.atsuishio.superbwarfare.init.ModSounds
import com.atsuishio.superbwarfare.tools.*
import net.minecraft.core.BlockPos
import net.minecraft.nbt.CompoundTag
import net.minecraft.server.level.ServerLevel
import net.minecraft.sounds.SoundEvent
import net.minecraft.world.effect.MobEffectInstance
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.Item
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.SoundType
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.EntityHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import kotlin.math.max

open class CannonShellEntity(type: EntityType<out CannonShellEntity>, level: Level) :
    FastThrowableProjectile(type, level), BasicGeoProjectileEntity {

    private var fireProbability = 0f
    private var fireTime = 0

    enum class Type(val tagName: String) {
        AP("AP"), HE("HE"), CM("CM"), WP("WP")
    }

    private var type: Type? = Type.AP
    private var spreadAmount = 50
    private var spreadAngle = 15

    override fun getDefaultItem(): Item {
        return ModItems.LARGE_SHELL_HE.get()
    }

    fun durability(durability: Int): CannonShellEntity {
        this.durability = durability
        return this
    }

    override fun isColliding(pPos: BlockPos, pState: BlockState): Boolean {
        return true
    }

    override fun canPassThroughFluid() = this.type == Type.AP

    override fun addAdditionalSaveData(compound: CompoundTag) {
        super.addAdditionalSaveData(compound)

        compound.putFloat("FireProbability", this.fireProbability)
        compound.putInt("FireTime", this.fireTime)
        compound.putInt("SpreadAmount", this.spreadAmount)
        compound.putInt("SpreadAngle", this.spreadAngle)

        if (this.type != null) {
            compound.putString("Type", this.type!!.tagName)
        }
    }

    override fun readAdditionalSaveData(compound: CompoundTag) {
        super.readAdditionalSaveData(compound)

        if (compound.contains("FireProbability")) {
            this.fireProbability = compound.getFloat("FireProbability")
        }

        if (compound.contains("FireTime")) {
            this.fireTime = compound.getInt("FireTime")
        }

        if (compound.contains("SpreadAmount")) {
            this.spreadAmount = compound.getInt("SpreadAmount")
        }

        if (compound.contains("SpreadAngle")) {
            this.spreadAngle = compound.getInt("SpreadAngle")
        }

        if (compound.contains("Type")) {
            val type = compound.getString("Type")
            this.type = Type.valueOf(type)
        }
    }

    override fun afterHitBlock(result: BlockHitResult) {
        val level = this.level()
        if (level !is ServerLevel) return
        if (isInSafeTicks()) {
            this.discard()
            return
        }

        if (type == Type.WP && this.owner != null) {
            causeWPEffect(result.location, owner!!)
            causeExplode(result.location)
            this.discard()
        }

        if (type != Type.AP) {
            causeExplode(result.location)
            this.discard()
        } else {
            if (ExplosionConfig.EXPLOSION_DESTROY.get() && ExplosionConfig.EXTRA_EXPLOSION_EFFECT.get() && this.explosionDestroyValue) {
                // AP 微体素连续穿深：沿入射方向按 1/16 格切片扣减穿甲耐久，紧致入孔 + 背面崩落扩口
                val pen = TerrainVoxelDestruction.penetrateArmor(
                    level = level,
                    hitLocation = result.location,
                    direction = deltaMovement,
                    durability = durability,
                    entryRadius = 0.15f,
                    exitRadius = 0.30f,
                    onTraverseBlock = { pos -> ParticleTool.cannonHitParticles(level, Vec3.atCenterOf(pos)) }
                )
                // 按穿过的实际实心厚度与材质硬度衰减剩余耐久、速度与伤害
                durability = pen.remainingDurability
                val retain = pen.speedAndDamageRetention
                deltaMovement = deltaMovement.scale(retain)
                setDamage((damageValue * retain).toFloat())
                setExplosionDamage((explosionDamageValue * retain).toFloat())
                setExplosionRadius((explosionRadiusValue * retain).toFloat())

                // 穿深耗尽或遇不可破坏方块时精确停于盲孔末端引爆
                if (pen.stopped || durability <= 0) {
                    causeExplode(pen.endPosition)
                    discard()
                    return
                }
                // 穿出墙体背面：重设位置到出口，并跳过本 tick 剩余位移，避免略过墙后紧邻目标
                this.setPos(pen.endPosition.x, pen.endPosition.y, pen.endPosition.z)
                this.skipNextPositionAdvance = true
            } else {
                destroyBlock(result)
            }
        }
    }

    override fun afterHitEntity(result: EntityHitResult) {
        val level = this.level()
        if (level !is ServerLevel) return
        if (isInSafeTicks()) {
            this.discard()
            return
        }
        val entity = result.entity
        if (this.owner != null && entity == this.owner!!.vehicle) return

        if (type == Type.WP) {
            causeWPEffect(result.location, owner!!)
        }

        if (entity is VehicleEntity) {
            causeExplode(result.location)
            this.discard()
            return
        }

        if (type == Type.AP) {
            val pos = entity.boundingBox.center
            val resultEntities = TraceTool.getEntitiesAlongVector(level, pos, deltaMovement) { true }
            var resistance = 1.0

            for (rayTraceResultEntity in resultEntities) {
                if (rayTraceResultEntity.entity != null) {
                    resistance *= 0.95
                    val target = rayTraceResultEntity.entity
                    if (rayTraceResultEntity.entity !== entity) {
                        target.forceHurt(
                            causeProjectileHitDamage(this.level().registryAccess(), this, this.owner),
                            (this.damageValue * resistance).toFloat()
                        )
                        if (target is LivingEntity) {
                            target.invulnerableTime = 0
                        }
                        if (target is VehicleEntity) {
                            causeExplode(target.boundingBox.center)
                            this.discard()
                            return
                        }
                    }
                }
            }

            deltaMovement = deltaMovement.scale(resistance)
            this.setDamage((this.damageValue * resistance).toFloat())
        } else {
            causeExplode(result.location)
            this.discard()
        }
    }

    open fun causeWPEffect(pos: Vec3, shooter: Entity) {
        if (this.level() is ServerLevel) {
            val entities = SeekTool.Builder(shooter)
                .withinRange(pos, explosionRadiusValue.toDouble())
                .notItsVehicle()
                .baseFilter()
                .noVehicle()
                .build()

            entities.asSequence()
                .filter { it is LivingEntity && !(it is Player && it.isCreative) }
                .forEach {
                    val dis = pos.distanceTo(it.position())
                    if (!checkNoClip(it, pos)) return@forEach
                    (it as LivingEntity).forceApplyEffect(
                        MobEffectInstance(
                            ModMobEffects.PHOSPHORUS_FIRE.get(),
                            (300 - 30 * dis).toInt(),
                            max(explosionRadiusValue - dis, 0.0).toInt()
                        ), this.owner
                    )
                }
        }
    }

    override fun tick() {
        super.tick()

        shellTrail()

        if ((type == Type.CM || type == Type.WP) && tickCount > 3 && !isInSafeTicks()) {
            // 使用Minecraft内置的光线追踪进行碰撞检测
            val spreadTime = 8
            val hitResult = level().clip(
                ClipContext(
                    position(),
                    position().add(deltaMovement.scale(spreadTime.toDouble())),
                    ClipContext.Block.OUTLINE,
                    ClipContext.Fluid.ANY,
                    this
                )
            )

            if (hitResult.type == HitResult.Type.BLOCK) {
                if (type == Type.CM) {
                    releaseClusterMunitions(owner)
                } else {
                    releaseWp(owner)
                }
            }

            val target = TraceTool.findLookingEntity(this, deltaMovement.scale(spreadTime.toDouble()).length())
            if (target != null && target != this) {
                if (type == Type.CM) {
                    releaseClusterMunitions(owner)
                } else {
                    releaseWp(owner)
                }
            }
        }
    }

    open fun releaseClusterMunitions(shooter: Entity?) {
        val level = this.level()
        if (level is ServerLevel) {
            ParticleTool.spawnMediumExplosionParticles(level, position())
            repeat(spreadAmount) {
                val gunGrenadeEntity = GunGrenadeEntity(
                    shooter, level,
                    6 * damageValue / spreadAmount,
                    5 * explosionDamageValue / spreadAmount,
                    explosionRadiusValue / 2
                )

                gunGrenadeEntity.setPos(position().x, position().y, position().z)
                gunGrenadeEntity.shoot(
                    deltaMovement.x,
                    deltaMovement.y,
                    deltaMovement.z,
                    (random.nextFloat() * 0.2f + 0.4f * deltaMovement.length()).toFloat(),
                    spreadAngle.toFloat()
                )
                level.addFreshEntity(gunGrenadeEntity)
            }
            discard()
        }
    }

    open fun releaseWp(shooter: Entity?) {
        val level = this.level()
        if (level is ServerLevel) {
            ParticleTool.spawnMediumExplosionParticles(level, position())
            repeat(spreadAmount) {
                val whitePhosphorusProjectileEntity = WhitePhosphorusProjectileEntity(shooter, level)

                whitePhosphorusProjectileEntity.setPos(position().x, position().y, position().z)
                whitePhosphorusProjectileEntity.shoot(
                    deltaMovement.x,
                    deltaMovement.y,
                    deltaMovement.z,
                    (random.nextFloat() * 0.02f + 0.3f * deltaMovement.length()).toFloat(),
                    spreadAngle.toFloat()
                )
                level.addFreshEntity(whitePhosphorusProjectileEntity)
            }
            discard()
        }
    }

    override fun discardAfterExplode(): Boolean {
        return true
    }

    override fun forceLoadChunk(): Boolean {
        return true
    }

    override fun getSound(): SoundEvent {
        return ModSounds.SHELL_FLY.get()
    }

    override fun getVolume(): Float {
        return 0.07f
    }

    fun setType(type: Type?) {
        this.type = type
    }

    fun setSpreadAmount(spreadAmount: Int) {
        this.spreadAmount = spreadAmount
    }

    fun setSpreadAngle(spreadAngle: Int) {
        this.spreadAngle = spreadAngle
    }

    override fun getHiddenTicks() = 1

    override fun canSplit(): Boolean = true

    override fun createSplitProjectile(level: Level): FastThrowableProjectile =
        MiniBombEntity(this.owner, level)
}
