package com.atsuishio.superbwarfare.entity.projectile

import com.atsuishio.superbwarfare.config.server.ExplosionConfig
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.init.ModDamageTypes.causeBurnDamage
import com.atsuishio.superbwarfare.init.ModDamageTypes.causeProjectileHitDamage
import com.atsuishio.superbwarfare.init.ModItems
import com.atsuishio.superbwarfare.init.ModSounds
import com.atsuishio.superbwarfare.tools.ParticleTool
import com.atsuishio.superbwarfare.tools.TerrainVoxelDestruction
import com.atsuishio.superbwarfare.tools.TraceTool
import com.atsuishio.superbwarfare.tools.forceHurt
import net.minecraft.core.BlockPos
import net.minecraft.nbt.CompoundTag
import net.minecraft.server.level.ServerLevel
import net.minecraft.sounds.SoundEvent
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.item.Item
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.SoundType
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.EntityHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3

open class MediumRocketEntity : FastThrowableProjectile, BasicGeoProjectileEntity {
    enum class Type {
        AP, HE, CM
    }

    private var type: Type? = Type.AP
    private var fireProbability = 0f
    private var fireTime = 0
    private var spreadAmount = 50
    private var spreadAngle = 15

    constructor(type: EntityType<out MediumRocketEntity>, world: Level) : super(type, world)

    constructor(
        pEntityType: EntityType<out MediumRocketEntity>,
        pX: Double,
        pY: Double,
        pZ: Double,
        pLevel: Level,
        damage: Float,
        radius: Float,
        explosionDamage: Float,
        fireProbability: Float,
        fireTime: Int,
        type: Type?,
        spreadAmount: Int,
        spreadAngle: Int
    ) : super(pEntityType, pX, pY, pZ, pLevel) {
        this.damageValue = damage
        this.explosionRadiusValue = radius
        this.explosionDamageValue = explosionDamage
        this.fireProbability = fireProbability
        this.fireTime = fireTime
        this.type = type
        this.spreadAmount = spreadAmount
        this.spreadAngle = spreadAngle
    }

    // 载具在 shoot 后才写入来源。仅新发射的弹体携带此方向，读档时不重放尾焰。
    private var pendingBackblast: Vec3? = null

    override fun shoot(pX: Double, pY: Double, pZ: Double, pVelocity: Float, pInaccuracy: Float) {
        super.shoot(pX, pY, pZ, pVelocity, pInaccuracy)
        if (level() is ServerLevel && pVelocity > 0f) {
            pendingBackblast = Vec3(pX, pY, pZ).normalize().reverse()
        }
    }

    override fun onAddedToWorld() {
        super.onAddedToWorld()
        val level = level() as? ServerLevel ?: return
        val rear = pendingBackblast ?: return
        pendingBackblast = null
        if (rear == Vec3.ZERO) return

        val launcher = sourceVehicleId?.let { level.getEntity(it) }
        val origin = position()
        val forward = rear.reverse()
        ParticleTool.spawnMediumCannonMuzzleParticles(rear, origin.add(rear.scale(0.5)), level, launcher)
        ParticleTool.spawnMediumCannonMuzzleParticles(rear, origin.add(rear.scale(1.5)), level, launcher)
        ParticleTool.spawnMediumCannonMuzzleParticles(forward, origin.add(forward.scale(1.5)), level, launcher)

        val area = AABB(origin, origin).inflate(0.75).move(rear.scale(2.0)).expandTowards(rear.scale(5.0))
        val damageSource = causeBurnDamage(level.registryAccess(), owner)
        for (target in level.getEntities(this, area) { launcher == null || !it.isPassengerOfSameVehicle(launcher) }) {
            val distance = target.distanceTo(this)
            target.hurt(damageSource, 30f - 2f * distance)
            val force = (4.0 - 0.7 * distance).coerceAtLeast(0.0)
            target.push(force * rear.x, force * rear.y, force * rear.z)
        }
    }

    override fun getDefaultItem(): Item {
        return ModItems.SMALL_ROCKET.get()
    }

    fun durability(durability: Int): MediumRocketEntity {
        this.durability = durability
        return this
    }

    override fun isColliding(pPos: BlockPos, pState: BlockState): Boolean {
        return true
    }

    override fun addAdditionalSaveData(compound: CompoundTag) {
        super.addAdditionalSaveData(compound)
        compound.putFloat("FireProbability", this.fireProbability)
        compound.putInt("FireTime", this.fireTime)
    }

    override fun readAdditionalSaveData(compound: CompoundTag) {
        super.readAdditionalSaveData(compound)
        if (compound.contains("FireProbability")) {
            this.fireProbability = compound.getFloat("FireProbability")
        }

        if (compound.contains("FireTime")) {
            this.fireTime = compound.getInt("FireTime")
        }
    }

    override fun afterHitBlock(result: BlockHitResult) {
        val level = this.level()
        if (level !is ServerLevel) return
        if (isInSafeTicks()) {
            this.discard()
            return
        }

        if (type != Type.AP) {
            causeExplode(result.location)
            this.discard()
        } else {
            if (ExplosionConfig.EXPLOSION_DESTROY.get() && ExplosionConfig.EXTRA_EXPLOSION_EFFECT.get() && this.explosionDestroyValue) {
                // AP 火箭微体素连续穿深：孔径略大于主炮穿甲弹，同样支持紧致入孔 + 背面扩口与块内盲孔截停
                val pen = TerrainVoxelDestruction.penetrateArmor(
                    level = level,
                    hitLocation = result.location,
                    direction = deltaMovement,
                    durability = durability,
                    entryRadius = 0.18f,
                    exitRadius = 0.34f,
                    onTraverseBlock = { pos -> ParticleTool.cannonHitParticles(level, Vec3.atCenterOf(pos)) }
                )
                // 按实际穿透的实心厚度衰减速度、直击伤害与装药威力
                durability = pen.remainingDurability
                val retain = pen.speedAndDamageRetention
                deltaMovement = deltaMovement.scale(retain)
                setDamage((damageValue * retain).toFloat())
                setExplosionDamage((explosionDamageValue * retain).toFloat())
                setExplosionRadius((explosionRadiusValue * retain).toFloat())

                // 穿甲耐久耗尽或遇不可破坏方块时在停滞点引爆
                if (pen.stopped || durability <= 0) {
                    causeExplode(pen.endPosition)
                    discard()
                    return
                }
                // 穿出墙体后重设至背面出口，本 tick 不再叠加原位移，确保能命中墙后紧邻目标
                this.setPos(pen.endPosition.x, pen.endPosition.y, pen.endPosition.z)
                this.skipNextPositionAdvance = true
            } else {
                destroyBlock(result)
            }
        }
    }

    override fun onHitEntity(result: EntityHitResult) {
        if (tickCount < 2) return
        super.onHitEntity(result)
    }

    override fun afterHitEntity(result: EntityHitResult) {
        val level = this.level()
        if (level !is ServerLevel) return
        if (isInSafeTicks()) {
            this.discard()
            return
        }

        val entity = result.entity
        val owner = this.owner
        if (owner != null && entity == owner.vehicle) return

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
                            causeProjectileHitDamage(level.registryAccess(), this, owner),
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
        }
    }

    override fun tick() {
        super.tick()
        largeTrail()

        if (type == Type.CM && !isInSafeTicks()) {
            // 使用Minecraft内置的光线追踪进行碰撞检测
            val hitResult = level().clip(
                ClipContext(
                    position(),
                    position().add(deltaMovement.scale(8.0)),
                    ClipContext.Block.OUTLINE,
                    ClipContext.Fluid.ANY,
                    this
                )
            )

            if (hitResult.type == HitResult.Type.BLOCK) {
                releaseClusterMunitions(owner)
            }
        }
    }

    override fun discardAfterExplode(): Boolean {
        return true
    }

    override fun forceLoadChunk(): Boolean {
        return true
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

    override fun getSound(): SoundEvent {
        return ModSounds.ROCKET_FLY.get()
    }

    override fun getVolume(): Float {
        return 0.7f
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
}
