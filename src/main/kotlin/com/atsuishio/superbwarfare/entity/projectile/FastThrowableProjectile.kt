package com.atsuishio.superbwarfare.entity.projectile

import com.atsuishio.superbwarfare.Mod.Companion.queueServerWork
import com.atsuishio.superbwarfare.api.event.ProjectileHitEvent.HitBlock
import com.atsuishio.superbwarfare.api.event.ProjectileHitEvent.HitEntity
import com.atsuishio.superbwarfare.client.lighting.ClientLightingHandler
import com.atsuishio.superbwarfare.client.particle.CustomCloudOption
import com.atsuishio.superbwarfare.client.particle.CustomFlareOption
import com.atsuishio.superbwarfare.compat.sable.SableCompatHandler
import com.atsuishio.superbwarfare.config.server.ExplosionConfig
import com.atsuishio.superbwarfare.config.server.ProjectileConfig
import com.atsuishio.superbwarfare.entity.getValue
import com.atsuishio.superbwarfare.entity.projectile.IAdvancedHitDetection.Companion.rayTraceBlocks
import com.atsuishio.superbwarfare.entity.setValue
import com.atsuishio.superbwarfare.init.ModDamageTypes
import com.atsuishio.superbwarfare.init.ModSounds
import com.atsuishio.superbwarfare.item.weapon.BeastItem.Companion.beastKill
import com.atsuishio.superbwarfare.network.message.receive.ClientIndicatorMessage
import com.atsuishio.superbwarfare.network.message.receive.MissileTrailParticleMessage
import com.atsuishio.superbwarfare.tools.*
import com.atsuishio.superbwarfare.tools.VectorTool.isInLiquid
import com.atsuishio.superbwarfare.world.phys.ExtendedEntityRayTraceResult
import com.atsuishio.superbwarfare.world.saveddata.ProjectileChunkSavedData
import net.minecraft.core.BlockPos
import net.minecraft.core.Holder
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.protocol.game.ClientboundSoundPacket
import net.minecraft.network.syncher.EntityDataAccessor
import net.minecraft.network.syncher.EntityDataSerializers
import net.minecraft.network.syncher.SynchedEntityData
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.sounds.SoundEvent
import net.minecraft.sounds.SoundEvents
import net.minecraft.sounds.SoundSource
import net.minecraft.util.Mth
import net.minecraft.world.effect.MobEffectInstance
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.entity.projectile.ThrowableItemProjectile
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.level.gameevent.GameEvent
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.EntityHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import net.neoforged.neoforge.entity.IEntityWithComplexSpawn
import net.neoforged.neoforge.entity.PartEntity
import java.util.function.Consumer
import java.util.function.Predicate
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

abstract class FastThrowableProjectile : ThrowableItemProjectile, IFastMotionSync, IEntityWithComplexSpawn,
    IBulletProperties, IAdvancedHitDetection {
    protected var damageValue: Float = 0f
    protected var explosionDamageValue: Float = 0f
    protected var explosionRadiusValue: Float = 0f
    protected var explosionPenetrationRatioValue: Float = CustomExplosion.DEFAULT_PENETRATION_RATIO
    protected var headShotValue = 1f
    protected var legShotValue = 1f
    protected var velocityValue = 4f
    protected var gravityValue: Float = 0.05f
    protected var lifeValue: Int = 400
    protected var durability: Int = 50
    protected var firstHit: Boolean = true
    protected var beastValue = false
    protected var penetratingValue: Boolean = false
    protected val effectsValue: MutableSet<MobEffectInstance> = hashSetOf()
    protected var underwaterMotionScaleValue = 0.75f
    protected var explosionDestroyValue = true
    protected var projectileSplitCountValue = 0
    protected var projectileSplitAmountValue = DEFAULT_SPLIT_AMOUNT
    protected var noHitTicksValue: Int = 0
    protected var safeTicksValue: Int = 0

    override fun getDamage(): Float = damageValue
    override fun setDamage(value: Float) {
        damageValue = value
    }

    override fun getExplosionDamage(): Float = explosionDamageValue
    override fun setExplosionDamage(value: Float) {
        explosionDamageValue = value
    }

    override fun getExplosionRadius(): Float = explosionRadiusValue
    override fun setExplosionRadius(value: Float) {
        explosionRadiusValue = value
    }

    override fun getExplosionPenetrationRatio(): Float = explosionPenetrationRatioValue
    override fun setExplosionPenetrationRatio(value: Float) {
        explosionPenetrationRatioValue = value.coerceIn(0f, CustomExplosion.MAX_PENETRATION_RATIO)
    }

    override fun getLife(): Int = lifeValue
    override fun setLife(value: Int) {
        lifeValue = value
    }

    override fun getVelocity(): Float = velocityValue
    override fun setVelocity(value: Float) {
        velocityValue = value
    }

    override fun isBeast(): Boolean = beastValue
    override fun setBeast(value: Boolean) {
        beastValue = value
    }

    override fun isPenetrating(): Boolean = penetratingValue
    override fun setPenetrating(value: Boolean) {
        penetratingValue = value
    }

    override fun getHeadShot(): Float = headShotValue
    override fun setHeadShot(value: Float) {
        headShotValue = value
    }

    override fun getLegShot(): Float = legShotValue
    override fun setLegShot(value: Float) {
        legShotValue = value
    }

    override fun getEffects(): Set<MobEffectInstance> = effectsValue
    override fun setEffects(effects: List<MobEffectInstance>) {
        this.effectsValue.addAll(effects)
    }

    override fun getUnderwaterMotionScale(): Float = underwaterMotionScaleValue
    override fun setUnderwaterMotionScale(value: Float) {
        underwaterMotionScaleValue = value
    }

    override fun hasExplosionDestroy(): Boolean = explosionDestroyValue
    override fun setExplosionDestroy(value: Boolean) {
        explosionDestroyValue = value
    }

    override fun getProjectileSplitCount(): Int = projectileSplitCountValue
    override fun setProjectileSplitCount(value: Int) {
        projectileSplitCountValue = value
    }

    override fun getProjectileSplitAmount(): Int = projectileSplitAmountValue
    override fun setProjectileSplitAmount(value: Int) {
        projectileSplitAmountValue = value
    }

    override fun getNoHitTicks(): Int = noHitTicksValue
    override fun setNoHitTicks(value: Int) {
        noHitTicksValue = value
    }

    override fun getSafeTicks(): Int = safeTicksValue
    override fun setSafeTicks(value: Int) {
        safeTicksValue = value
    }

    private var isFastMoving = false

    var exploded: Boolean = false

    constructor(entityType: EntityType<out ThrowableItemProjectile>, level: Level) : super(entityType, level)

    constructor(
        entityType: EntityType<out ThrowableItemProjectile>,
        x: Double,
        y: Double,
        z: Double,
        level: Level
    ) : super(entityType, level) {
        this.setPos(x, y, z)
    }

    constructor(entityType: EntityType<out ThrowableItemProjectile>, shooter: Entity?, level: Level) :
            super(entityType, level) {
        this.owner = shooter
        if (shooter != null) {
            this.setPos(shooter.x, shooter.eyeY - 0.1, shooter.z)
        }
    }

    init {
        this.noCulling = true
    }

    // 自动化时 owner 是车外玩家或 null，不能靠 owner.vehicle 判断来源。
    internal var sourceVehicleId: java.util.UUID? = null

    override fun readAdditionalSaveData(compound: CompoundTag) {
        super.readAdditionalSaveData(compound)
        sourceVehicleId = if (compound.hasUUID("SourceVehicle")) compound.getUUID("SourceVehicle") else null
        if (compound.contains("Damage")) {
            this.damageValue = compound.getFloat("Damage")
        }
        if (compound.contains("ExplosionDamage")) {
            this.explosionDamageValue = compound.getFloat("ExplosionDamage")
        }
        if (compound.contains("Radius")) {
            this.explosionRadiusValue = compound.getFloat("Radius")
        }
        if (compound.contains("ExplosionPenetrationRatio")) {
            this.explosionPenetrationRatioValue = compound.getFloat("ExplosionPenetrationRatio")
        }
        if (compound.contains("Durability")) {
            this.durability = compound.getInt("Durability")
        }
        if (compound.contains("Life")) {
            this.lifeValue = compound.getInt("Life")
        }
        if (compound.contains("SyncedTick")) {
            this.syncedTick = compound.getInt("SyncedTick")
        }
        if (compound.contains("UnderwaterMotionScale")) {
            this.underwaterMotionScaleValue = compound.getFloat("UnderwaterMotionScale")
        }
        if (compound.contains("ExplosionDestroy")) {
            this.explosionDestroyValue = compound.getBoolean("ExplosionDestroy")
        }
        if (compound.contains("ProjectileSplitCount")) {
            this.projectileSplitCountValue = compound.getInt("ProjectileSplitCount")
        }
        if (compound.contains("ProjectileSplitAmount")) {
            this.projectileSplitAmountValue = compound.getInt("ProjectileSplitAmount")
        }
        if (compound.contains("NoHitTicks")) {
            this.noHitTicksValue = compound.getInt("NoHitTicks")
        }
        if (compound.contains("SafeTicks")) {
            this.safeTicksValue = compound.getInt("SafeTicks")
        }

        val listTag = compound.getList("CustomPotionEffects", 10)
        for (i in listTag.indices) {
            val compoundTag = listTag.getCompound(i)
            val instance = MobEffectInstance.load(compoundTag)
            if (instance != null) {
                this.effectsValue.add(instance)
            }
        }
    }

    override fun addAdditionalSaveData(compound: CompoundTag) {
        super.addAdditionalSaveData(compound)
        sourceVehicleId?.let { compound.putUUID("SourceVehicle", it) }

        if (this.damageValue > 0) {
            compound.putFloat("Damage", this.damageValue)
        }
        if (this.explosionDamageValue > 0) {
            compound.putFloat("ExplosionDamage", this.explosionDamageValue)
        }
        if (this.explosionRadiusValue > 0) {
            compound.putFloat("Radius", this.explosionRadiusValue)
        }
        if (this.explosionPenetrationRatioValue != CustomExplosion.DEFAULT_PENETRATION_RATIO) {
            compound.putFloat("ExplosionPenetrationRatio", this.explosionPenetrationRatioValue)
        }
        if (this.durability > 0) {
            compound.putInt("Durability", this.durability)
        }
        if (this.lifeValue > 0) {
            compound.putInt("Life", this.lifeValue)
        }

        compound.putInt("SyncedTick", syncedTick)

        if (this.underwaterMotionScaleValue > 0) {
            compound.putFloat("UnderwaterMotionScale", this.underwaterMotionScaleValue)
        }
        compound.putBoolean("ExplosionDestroy", this.explosionDestroyValue)

        if (this.projectileSplitCountValue > 0) {
            compound.putInt("ProjectileSplitCount", this.projectileSplitCountValue)
        }
        if (this.projectileSplitAmountValue > 0) {
            compound.putInt("ProjectileSplitAmount", this.projectileSplitAmountValue)
        }
        if (this.noHitTicksValue > 0) {
            compound.putInt("NoHitTicks", this.noHitTicksValue)
        }
        if (this.safeTicksValue > 0) {
            compound.putInt("SafeTicks", this.safeTicksValue)
        }

        if (!this.effectsValue.isEmpty()) {
            val list = ListTag()
            for (instance in this.effectsValue) {
                list.add(instance.save())
            }
            compound.put("CustomPotionEffects", list)
        }
    }

    override fun tick() {
        super.baseTick()
        if (!level().isClientSide) syncedTick++

        val level = this.level()

        if (level.isClientSide) {
            ClientLightingHandler.handleProjectileTick(this)
        }

        if (!level.isClientSide() && this.tickCount > this.getNoHitTicks() && this.y.toInt() in level.minBuildHeight..level.maxBuildHeight) {
            val startVec = this.position()
            val fullEndVec = startVec.add(this.deltaMovement)

            // 1. 查找最近的方块碰撞点（含Sable物理结构）
            val blockHit = (
                if (SableCompatHandler.hasMod())
                    SableCompatHandler.rayTraceBlocksWithSable(
                        level,
                        ClipContext(
                            startVec, fullEndVec, ClipContext.Block.COLLIDER,
                            if (this.canPassThroughFluid()) ClipContext.Fluid.NONE else ClipContext.Fluid.ANY,
                            this
                        ),
                        if (this.isPenetrating()) Predicate { true } else Predicate { false }
                    )
                else
                    rayTraceBlocks(
                        level,
                        ClipContext(
                            startVec, fullEndVec, ClipContext.Block.COLLIDER,
                            if (this.canPassThroughFluid()) ClipContext.Fluid.NONE else ClipContext.Fluid.ANY,
                            this
                        ),
                        if (this.isPenetrating()) Predicate { true } else Predicate { false }
                    )
            ).takeIf { it.type != HitResult.Type.MISS }

            // 2. 在路径上查找实体（仅在方块碰撞点之前）
            val searchEnd = blockHit?.location ?: fullEndVec
            val entityResults = findEntitiesOnPath(startVec, searchEnd)

            // 3. 找出最近的单一命中目标（方块或实体，取距离最近者，与原版行为一致）
            var closestHit: HitResult? = blockHit
            var closestDist = blockHit?.let { startVec.distanceToSqr(it.location) } ?: Double.MAX_VALUE

            for (entityResult in entityResults) {
                val entity = entityResult.entity
                val shooter = this.owner
                // 跳过无法伤害的玩家
                if (entity is Player && shooter is Player && !shooter.canHarmPlayer(entity)) continue
                if (entity == shooter || entity == shooter?.vehicle) continue

                val dist = startVec.distanceToSqr(entityResult.hitVec)
                if (dist < closestDist) {
                    closestDist = dist
                    closestHit = ExtendedEntityRayTraceResult(entityResult)
                }
            }

            // 4. 仅对最近的命中目标调用一次 onHit（与原版 ThrowableProjectile 一致）
            if (closestHit != null) {
                this.onHit(closestHit)
            }
        }

        projectileMove(level)

        // 同步动量与位置到客户端
        this.syncMotion()

        if (this.tickCount > lifeValue) {
            if (explosionRadiusValue > 0) {
                causeExplode(position())
            }
            this.discard()
        }

        if (!this.isFastMoving && this.isFastMoving() && this.level().isClientSide) {
            playFlySound.accept(this)
            playNearFlySound.accept(this)
        }
        this.isFastMoving = this.isFastMoving()

        updateManualTickRegistration()

        if (level is ServerLevel &&
            forceLoadChunk() &&
            ProjectileConfig.PROJECTILE_CHUNK_LOADING.get() &&
            this.y <= level.maxBuildHeight
        ) {
            val currentChunkPos = this.chunkPosition()
            val nextChunkPos = ChunkPos(BlockPos.containing(position().add(deltaMovement)))
            val nextNextChunkPos = ChunkPos(BlockPos.containing(position().add(deltaMovement.scale(2.0))))
            ProjectileChunkSavedData.queueForceLoad(level, currentChunkPos)
            if (nextChunkPos != currentChunkPos) {
                ProjectileChunkSavedData.queueForceLoad(level, nextChunkPos)
            }
            if (nextNextChunkPos != nextChunkPos) {
                ProjectileChunkSavedData.queueForceLoad(level, nextNextChunkPos)
            }
        }
    }

    open fun isInSafeTicks(): Boolean = this.tickCount <= this.getSafeTicks()

    open fun projectileMove(level: Level) {
        // 客户端位置由 ClientMotionSyncMessage 每 tick 同步，不再自行推算

        val vec = this.deltaMovement
        val posX = this.x + vec.x
        val posY = this.y + vec.y
        val posZ = this.z + vec.z
        // 更新朝向（在 deltaMovement 可能被 onHit/反弹 修改之后）
        this.updateRotation()

        // 5. 对当前 deltaMovement（已包含反弹等修改）施加摩擦力和重力
        val friction = if (this.isInWater) 0.8 else 1.0
        this.deltaMovement = vec.scale(friction)

        this.deltaMovement = this.deltaMovement.add(0.0, -this.getCustomGravity().toDouble(), 0.0)

        this.setPos(posX, posY, posZ)

        if (level is ServerLevel && this.canPassThroughFluid() && isInLiquid(level, position())) {
            this.deltaMovement = this.deltaMovement.scale(this.underwaterMotionScaleValue.toDouble().coerceIn(0.0, 1.0))
        }
    }

    open fun canPassThroughFluid(): Boolean {
        return false
    }

    override fun updateRotation() {
        val vec3 = this.deltaMovement
        val d0 = vec3.horizontalDistance()
        this.xRot = lerpRotation(
            this.xRotO,
            -(Mth.atan2(vec3.y, d0) * (180f / Math.PI.toFloat()).toDouble()).toFloat()
        )
        this.yRot = lerpRotation(
            this.yRotO,
            -(Mth.atan2(vec3.x, vec3.z) * (180f / Math.PI.toFloat()).toDouble()).toFloat()
        )
    }

    public override fun onHit(result: HitResult) {
        if (result is BlockHitResult) {
            val level = this.level()
            if (result.type == HitResult.Type.MISS) {
                return
            }
            val resultPos = result.blockPos
            val state = level.getBlockState(resultPos)
            val event = state.block.getSoundType(state, level, resultPos, this).breakSound

            val hitVec = result.location
            level.playSound(
                null,
                hitVec.x,
                hitVec.y,
                hitVec.z,
                event,
                SoundSource.AMBIENT,
                1f,
                1f
            )

            this.level().gameEvent(
                GameEvent.PROJECTILE_LAND,
                hitVec,
                GameEvent.Context.of(this, state)
            )

            this.onHitBlock(result)
        }

        if (result is ExtendedEntityRayTraceResult) {
            val entity = result.entity

            if (this.owner is Player) {
                if (entity.hasIndirectPassenger(this.owner!!)) {
                    return
                }
            }

            this.level().gameEvent(
                GameEvent.PROJECTILE_LAND,
                result.location,
                GameEvent.Context.of(this, null)
            )

            this.onHitEntity(result)
        }
    }

    public override fun onHitEntity(result: EntityHitResult) {
        if (result !is ExtendedEntityRayTraceResult) return

        var entity = result.entity ?: return
        val headshot = result.headshot
        val legShot = result.legShot

        if (postEvent(HitEntity(this.owner, this, result)).isCanceled) return

        if (entity is PartEntity<*>) {
            entity = entity.getParent()
        }

        if (entity is LivingEntity) {
            if (isBeast()) {
                beastKill(this.owner, entity)
                return
            }
        }

        this.damageValue -= shieldAbsorb(entity, result.location, this.damageValue)
        if (this.damageValue <= 0f) {
            this.afterShieldBlock(result)
            return
        }

        val shooter = this.owner
        if (headshot) {
            if (shooter is ServerPlayer) {
                val holder = Holder.direct(ModSounds.HEADSHOT.get())
                sendPacketTo(
                    shooter, ClientboundSoundPacket(
                        holder,
                        SoundSource.PLAYERS,
                        shooter.x,
                        shooter.y,
                        shooter.z,
                        1f,
                        1f,
                        shooter.level().random.nextLong()
                    )
                )
                sendPacketTo(shooter, ClientIndicatorMessage(1, 5))
            }
            performOnHit(entity, this.damageValue, true, this.getKnockback().toDouble())
        } else {
            if (shooter is ServerPlayer) {
                val holder = Holder.direct(ModSounds.INDICATION.get())
                sendPacketTo(
                    shooter, ClientboundSoundPacket(
                        holder,
                        SoundSource.PLAYERS,
                        shooter.x,
                        shooter.y,
                        shooter.z,
                        1f,
                        1f,
                        shooter.level().random.nextLong()
                    )
                )
                sendPacketTo(shooter, ClientIndicatorMessage(0, 5))
            }

            if (legShot) {
                if (entity is LivingEntity) {
                    if (entity is Player && entity.isCreative) {
                        return
                    }
                    if (!entity.level().isClientSide()) {
                        entity.forceApplyEffect(
                            MobEffectInstance(
                                MobEffects.MOVEMENT_SLOWDOWN,
                                20,
                                2,
                                false,
                                false
                            )
                        )
                    }
                }
                this.damageValue *= this.getLegShot()
            }

            performOnHit(entity, this.damageValue, false, this.getKnockback().toDouble())
        }

        this.afterHitEntity(result)
    }

    public override fun onHitBlock(result: BlockHitResult) {
        val level = this.level()
        val pos = result.blockPos
        val face = result.direction
        val state = level.getBlockState(pos)
        val location = result.location
        if (postEvent(HitBlock(pos, state, face, this.owner, this, location)).isCanceled) return
        state.onProjectileHit(level, state, result, this)

        this.afterHitBlock(result)
    }

    open fun afterHitEntity(result: EntityHitResult) {
        this.causeImpact(result.location)
        this.discard()
    }

    open fun afterShieldBlock(result: EntityHitResult) {
        this.causeImpact(result.location)
        this.discard()
    }

    private fun causeImpact(location: Vec3) {
        if (this.explosionDamageValue > 0) {
            this.causeExplode(location, DEFAULT_SPLIT_AXIS)
            this.causeRangedEffects(location)
        }
    }

    open fun afterHitBlock(result: BlockHitResult) {
        if (this.explosionDamageValue > 0) {
            this.causeExplode(result.location, surfaceNormal(result))
            this.causeRangedEffects(result.location)
        }
        this.discard()
    }

    override fun performDamage(
        entity: Entity,
        damage: Float,
        isHeadshot: Boolean
    ) {
        entity.invulnerableTime = 0

        val headShotModifier = if (isHeadshot) this.getHeadShot() else 1f
        if (damage > 0) {
            entity.forceHurt(
                if (isHeadshot)
                    ModDamageTypes.causeProjectileHitHeadshotDamage(this.level().registryAccess(), this, this.owner)
                else
                    ModDamageTypes.causeProjectileHitDamage(this.level().registryAccess(), this, this.owner),
                damage * headShotModifier
            )
            entity.invulnerableTime = 0
        }
    }

    open fun destroyBlock(blockHitResult: BlockHitResult) {
        val resultPos = blockHitResult.blockPos
        val hardness = this.level().getBlockState(resultPos).block.defaultDestroyTime()
        if (hardness != -1f) {
            if (firstHit) {
                causeExplode(blockHitResult.location, surfaceNormal(blockHitResult))
                firstHit = false
                queueServerWork(3) { this.discard() }
            }
            if (ExplosionConfig.EXPLOSION_DESTROY.get() && ExplosionConfig.EXTRA_EXPLOSION_EFFECT.get() && this.explosionDestroyValue) {
                this.level().destroyBlock(resultPos, true)
            }
        } else {
            causeExplode(blockHitResult.location, surfaceNormal(blockHitResult))
            this.discard()
        }
    }

    protected fun surfaceNormal(result: BlockHitResult): Vec3 = Vec3.atLowerCornerOf(result.direction.normal)

    open fun buildExplosion(vec3: Vec3): CustomExplosion.Builder {
        return CustomExplosion.Builder(this)
            .attacker(this.owner)
            .damage(explosionDamageValue)
            .radius(explosionRadiusValue)
            .position(vec3)
            .beast(this.isBeast())
            .destroyBlock(explosionDestroyValue)
    }

    open fun causeRangedEffects(vec3: Vec3) {
        if (isInSafeTicks()) return
        if (this.owner == null) return
        if (this.level() is ServerLevel) {
            val entities = SeekTool.Builder(this.owner!!)
                .withinRange(vec3, explosionRadiusValue.toDouble())
                .notItsVehicle()
                .baseFilter()
                .noVehicle()
                .build()

            entities.asSequence()
                .filter { it is LivingEntity && !(it is Player && it.isCreative) }
                .forEach { entity ->
                    val dis = vec3.distanceTo(entity.position())
                    if (!checkNoClip(entity, vec3)) return@forEach

                    this.getEffects().forEach {
                        val instance = MobEffectInstance(
                            it.effect,
                            (it.duration * (dis / explosionRadiusValue)).toInt(),
                            it.amplifier,
                            it.isAmbient,
                            it.isVisible,
                            it.showIcon()
                        )
                        (entity as LivingEntity).forceApplyEffect(instance, this.owner)
                    }
                }
        }
    }

    @JvmOverloads
    open fun causeExplode(vec3: Vec3, splitNormal: Vec3? = null) {
        if (isInSafeTicks()) return
        if (!exploded) {
            exploded = true
            buildExplosion(vec3).explode()
            splitProjectiles(vec3, splitNormal)
        }

        if (discardAfterExplode()) {
            this.discard()
        }
    }

    open fun canSplit(): Boolean = false

    open fun createSplitProjectile(level: Level): FastThrowableProjectile? = null

    @JvmOverloads
    open fun splitProjectiles(pos: Vec3, splitNormal: Vec3? = null) {
        if (!canSplit() || this.level().isClientSide) return

        val count = getProjectileSplitCount().coerceIn(0, MAX_SPLIT_COUNT)
        if (count <= 0) return

        val level = this.level()
        val amount = getProjectileSplitAmount().coerceIn(0, MAX_SPLIT_AMOUNT)
        if (amount <= 0) return

        val (axis, sideA, sideB) = splitBasis(splitNormal)
        val fanOffset = random.nextDouble() * 2 * Math.PI
        val spawnPos = pos.add(axis.scale(SPLIT_SPAWN_OFFSET))

        repeat(amount) { index ->
            val child = createSplitProjectile(level) ?: return

            child.owner = this.owner
            child.sourceVehicleId = sourceVehicleId
            child.setPos(spawnPos.x, spawnPos.y + child.bbHeight / 2, spawnPos.z)
            child.setDamage(getDamage() * SPLIT_INHERIT_RATE)
            child.setExplosionDamage(getExplosionDamage() * SPLIT_INHERIT_RATE)
            child.setExplosionRadius(getExplosionRadius() * SPLIT_INHERIT_RATE)
            child.setExplosionPenetrationRatio(getExplosionPenetrationRatio())
            child.setLife(getLife())
            child.setExplosionDestroy(hasExplosionDestroy())
            child.setBeast(isBeast())

            val gravity = this.getCustomGravity()
            if (gravity != 0f) {
                child.setCustomGravity(gravity)
            }
            child.setEffects(getEffects().toList())
            child.setProjectileSplitCount(count - 1)
            child.setProjectileSplitAmount(getProjectileSplitAmount() - 1)

            val angle = fanOffset + index * (2 * Math.PI / amount) + (random.nextDouble() - 0.5) * SPLIT_ANGLE_NOISE
            val spread = SPLIT_SPREAD * (0.6 + 0.8 * random.nextDouble())
            val direction = axis
                .add(sideA.scale(cos(angle) * spread))
                .add(sideB.scale(sin(angle) * spread))
                .normalize()
            child.shoot(direction.x, direction.y, direction.z, splitSpeed(getExplosionRadius()), 0f)

            level.addFreshEntity(child)
        }
    }

    open fun splitBasis(splitNormal: Vec3? = null): Triple<Vec3, Vec3, Vec3> {
        val axis = splitNormal?.takeIf { it.lengthSqr() > 1.0E-6 }?.normalize() ?: DEFAULT_SPLIT_AXIS
        val reference = if (abs(axis.y) > 0.99) Vec3(1.0, 0.0, 0.0) else Vec3(0.0, 1.0, 0.0)
        val sideA = axis.cross(reference).normalize()
        return Triple(axis, sideA, axis.cross(sideA).normalize())
    }

    open fun splitSpeed(radius: Float): Float {
        val gravity = getCustomGravity().toDouble()
        if (radius <= 0f || gravity <= 0.0) return MIN_SPLIT_SPEED
        return sqrt(radius.toDouble() * gravity).toFloat() * 1.25f
    }

    open fun discardAfterExplode(): Boolean {
        return false
    }

    override fun isFastMoving(): Boolean {
        return this.deltaMovement.length() >= 0.5
    }

    override fun writeSpawnData(buffer: RegistryFriendlyByteBuf) {
        val motion = this.deltaMovement
        buffer.writeFloat(motion.x.toFloat())
        buffer.writeFloat(motion.y.toFloat())
        buffer.writeFloat(motion.z.toFloat())
        // Sync explosion radius so the client can emit a flash in onRemovedFromWorld().
        // Without this the client always has explosionRadiusValue = 0f.
        buffer.writeFloat(explosionRadiusValue)
    }

    override fun readSpawnData(additionalData: RegistryFriendlyByteBuf) {
        this.setDeltaMovement(
            additionalData.readFloat().toDouble(),
            additionalData.readFloat().toDouble(),
            additionalData.readFloat().toDouble()
        )
        // Must match the write order in writeSpawnData()
        this.explosionRadiusValue = additionalData.readFloat()
    }

    open fun getSound(): SoundEvent = SoundEvents.EMPTY

    open fun getVolume(): Float = 0.5f

    override fun isAlwaysTicking(): Boolean {
        return !this.level().isClientSide && forceLoadChunk()
    }

    open fun forceLoadChunk(): Boolean {
        return false
    }

    private fun updateManualTickRegistration() {
        if (!forceLoadChunk()) return

        val level = this.level()
        if (level !is ServerLevel || !ProjectileConfig.PROJECTILE_CHUNK_LOADING.get()) {
            unregisterForManualTick(this)
            return
        }

        if (this.y > level.maxBuildHeight) {
            registerForManualTick(this)
        } else {
            unregisterForManualTick(this)
        }
    }

    override fun shouldRenderAtSqrDistance(pDistance: Double): Boolean {
        return true
    }

    override fun setCustomGravity(gravity: Float) {
        this.gravityValue = gravity
    }

    override fun getCustomGravity(): Float {
        return this.gravityValue
    }

    open fun hugeMissileTrail() {
        val level = this.level()
        if (level is ServerLevel && this.y.toInt() in level.minBuildHeight..level.maxBuildHeight * 2) {
            MissileTrailParticleMessage.sendToNearbyPlayers(
                level,
                x, y, z,
                bbHeight.toDouble(),
                deltaMovement.x, deltaMovement.y, deltaMovement.z
            )
        }
    }

    open fun largeTrail() {
        val level = this.level()
        if (level.isClientSide && tickCount > 2 && this.y.toInt() in level.minBuildHeight..level.maxBuildHeight * 2) {
            val l = deltaMovement.length()
            var i = 0.0
            while (i < l) {
                val startPos = Vec3(xo, yo + bbHeight / 2, zo)
                val pos = startPos.add(deltaMovement.normalize().scale(-i))
                val random = 2 * (this.random.nextFloat() - 0.5f)
                level.addParticle(
                    CustomFlareOption(
                        0.5f,
                        0.43f,
                        0.36f,
                        160,
                        0.93f,
                        (10 + 8 * random).toInt(),
                        0.03f,
                        size = 0.75f
                    ), pos.x + random * 0.2, pos.y + random * 0.2, pos.z + random * 0.2, 0.0, 0.0, 0.0
                )
                i += 2
            }
        }
    }

    open fun mediumTrail() {
        val level = this.level()
        if (level.isClientSide && tickCount > 2 && this.y.toInt() in level.minBuildHeight..level.maxBuildHeight * 2) {
            val l = deltaMovement.length()
            var i = 0.0
            while (i < l) {
                val startPos = Vec3(xo, yo + bbHeight / 2, zo)
                val pos = startPos.add(deltaMovement.normalize().scale(-i))
                val random = 2 * (this.random.nextFloat() - 0.5f)
                level.addParticle(
                    CustomFlareOption(
                        0.5f,
                        0.43f,
                        0.36f,
                        160,
                        0.93f,
                        (10 + 8 * random).toInt(),
                        0.03f,
                        size = 0.4f
                    ), pos.x + random * 0.125, pos.y + random * 0.125, pos.z + random * 0.125, 0.0, 0.0, 0.0
                )
                i += 1.5
            }
        }
    }

    open fun shellTrail() {
        val level = this.level()
        if (level.isClientSide && tickCount > 2 && this.y.toInt() in level.minBuildHeight..level.maxBuildHeight * 2) {
            val l = deltaMovement.length()
            var i = 0.0
            while (i < l) {
                val startPos = Vec3(xo, yo + bbHeight / 2, zo)
                val pos = startPos.add(deltaMovement.normalize().scale(-i))
                val random = this.random.nextFloat()
                level().addParticle(
                    CustomCloudOption(
                        0.6f,
                        0.58f,
                        0.57f,
                        (120 + 40 * random).toInt(),
                        1.5f + 0.5f * random,
                        0f,
                        cooldown = false,
                        light = false
                    ), pos.x + 0.25f * random, pos.y + 0.25f * random, pos.z + 0.25f * random, 0.0, 0.0, 0.0
                )
                i += 2.0
            }
        }
    }

    open fun smallTrail() {
        val level = this.level()
        if (level.isClientSide && tickCount > 2 && this.y.toInt() in level.minBuildHeight..level.maxBuildHeight * 2) {
            val l = deltaMovement.length()
            var i = 0.0
            while (i < l) {
                val startPos = Vec3(xo, yo + bbHeight / 2, zo)
                val pos = startPos.add(deltaMovement.normalize().scale(-i))
                val random = 2 * (this.random.nextFloat() - 0.5f)
                level.addParticle(
                    CustomFlareOption(
                        0.5f,
                        0.43f,
                        0.36f,
                        80,
                        0.9f,
                        (10 + 8 * random).toInt(),
                        0.01f,
                        size = 0.25f
                    ), pos.x + random * 0.1, pos.y + random * 0.1, pos.z + random * 0.1, 0.0, 0.0, 0.0
                )
                i += 1
            }
        }
    }

    fun checkNoClip(target: Entity, pos: Vec3): Boolean {
        return this.level().clip(
            ClipContext(
                pos, target.boundingBox.center,
                ClipContext.Block.COLLIDER, ClipContext.Fluid.ANY, this
            )
        ).type != HitResult.Type.BLOCK
    }

    override fun shoot(pX: Double, pY: Double, pZ: Double, pVelocity: Float, pInaccuracy: Float) {
        val vec3 = (Vec3(pX, pY, pZ)).normalize().add(
            this.random.triangle(0.0, 0.0172275 * pInaccuracy.toDouble()),
            this.random.triangle(0.0, 0.0172275 * pInaccuracy.toDouble()),
            this.random.triangle(0.0, 0.0172275 * pInaccuracy.toDouble())
        ).scale(pVelocity.toDouble())
        this.deltaMovement = vec3
        val d0 = vec3.horizontalDistance()
        this.yRot = (-Mth.atan2(vec3.x, vec3.z) * (180f / Math.PI.toFloat()).toDouble()).toFloat()
        this.xRot = (-Mth.atan2(vec3.y, d0) * (180f / Math.PI.toFloat()).toDouble()).toFloat()
        this.yRotO = this.yRot
        this.xRotO = this.xRot
    }

    override fun onAddedToLevel() {
        super.onAddedToLevel()
        if (level().isClientSide) {
            ClientLightingHandler.handleProjectileAdded(this)
        } else if (forceLoadChunk()) {
            updateManualTickRegistration()
        }
    }

    override fun onRemovedFromLevel() {
        super.onRemovedFromLevel()
        if (level().isClientSide) {
            ClientLightingHandler.handleProjectileRemoved(this)
        } else if (forceLoadChunk()) {
            unregisterForManualTick(this)
        }
    }

    companion object {
        @JvmField
        val SYNCED_TICK: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(FastThrowableProjectile::class.java, EntityDataSerializers.INT)

        /** 不写 `ProjectileSplitAmount` 时的分裂产物个数 */
        const val DEFAULT_SPLIT_AMOUNT: Int = 4

        /** 分裂产物的伤害、爆炸伤害与爆炸半径相对上一级的比例 */
        private const val SPLIT_INHERIT_RATE = 0.5f

        /** 算不出有效初速度（重力为 0 或爆炸半径为 0）时的兜底 */
        private const val MIN_SPLIT_SPEED = 0.3f

        /** 没有命中面法线时的分裂中轴（命中实体、自爆、到寿）：默认朝正上方散开 */
        private val DEFAULT_SPLIT_AXIS: Vec3 = Vec3(0.0, 1.0, 0.0)

        /** 分裂产物沿中轴外移的距离：避免生成在方块内部、落地即引爆 */
        private const val SPLIT_SPAWN_OFFSET = 0.4

        /** 垂直平面上的偏移量相对中轴的大小，越大分得越开 */
        private const val SPLIT_SPREAD = 0.6

        /** 分裂方向的角度噪声（弧度），实际会在均分角附近摆动这么多 */
        private const val SPLIT_ANGLE_NOISE = 0.6

        /** 单次分裂的产物个数上限 */
        private const val MAX_SPLIT_AMOUNT = 10

        /** 分裂次数上限：产物是按个数成倍增长的，层级太深会瞬间堆出成百上千个实体 */
        private const val MAX_SPLIT_COUNT = 3

        var playFlySound: Consumer<FastThrowableProjectile> = Consumer { }
        var playNearFlySound: Consumer<FastThrowableProjectile> = Consumer { }

        // ─────────────────────────────────────────────────────────────
        //  手动 tick 注册表（服务端）
        //
        //  背景：isAlwaysTicking() 只能防止弹体在未加载区块中被移除，但不能
        //  阻止 vanilla 的 stopTicking（弹体仍会被移出 entityTickList 而冻结，
        //  且 always-ticking 实体不会再被 updateChunkStatus 重新加入 tick 列表）。
        //  因此这里在服务端维护一个注册表，由 FastProjectileManualTicker 在
        //  每 tick 末尾检测：若弹体 tickCount 没有推进（原版系统不再 tick 它），
        //  就手动调用 tick() 推进其飞行——这样即使不加载沿途区块也不会冻结。
        // ─────────────────────────────────────────────────────────────
        private val manualTickSet: MutableSet<FastThrowableProjectile> =
            java.util.concurrent.ConcurrentHashMap.newKeySet()
        private val lastTickCounts: MutableMap<Int, Int> =
            java.util.concurrent.ConcurrentHashMap()

        private fun registerForManualTick(projectile: FastThrowableProjectile) {
            if (manualTickSet.add(projectile)) {
                lastTickCounts[projectile.id] = projectile.tickCount
            }
        }

        private fun unregisterForManualTick(projectile: FastThrowableProjectile) {
            manualTickSet.remove(projectile)
            lastTickCounts.remove(projectile.id)
        }

        internal fun manualTickRegistered(): MutableSet<FastThrowableProjectile> = manualTickSet
        internal fun unregisterForManualTickInternal(projectile: FastThrowableProjectile) {
            unregisterForManualTick(projectile)
        }

        internal fun lastManualTickCount(id: Int): Int? = lastTickCounts[id]
        internal fun setLastManualTickCount(id: Int, value: Int) {
            if (lastTickCounts.containsKey(id)) {
                lastTickCounts[id] = value
            }
        }
    }

    /** 独立于原版 tickCount 的计时器，每 tick +1，通过 EntityData 持久化同步 */
    open var syncedTick by SYNCED_TICK

    override fun defineSynchedData(builder: SynchedEntityData.Builder) {
        super.defineSynchedData(builder)
        builder.define(SYNCED_TICK, 0)
    }
}
