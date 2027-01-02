package com.atsuishio.superbwarfare.entity.projectile

import com.atsuishio.superbwarfare.Mod.Companion.loc
import com.atsuishio.superbwarfare.api.event.ProjectileHitEvent.HitBlock
import com.atsuishio.superbwarfare.api.event.ProjectileHitEvent.HitEntity
import com.atsuishio.superbwarfare.client.lighting.ClientLightingHandler
import com.atsuishio.superbwarfare.client.particle.BulletDecalOption
import com.atsuishio.superbwarfare.client.sound.ClientSonicBoomHandler
import com.atsuishio.superbwarfare.config.server.ProjectileConfig
import com.atsuishio.superbwarfare.entity.OBBEntity
import com.atsuishio.superbwarfare.entity.getValue
import com.atsuishio.superbwarfare.entity.living.DPSGeneratorEntity
import com.atsuishio.superbwarfare.entity.living.TargetEntity
import com.atsuishio.superbwarfare.entity.mixin.OBBHitter
import com.atsuishio.superbwarfare.entity.multipartRoot
import com.atsuishio.superbwarfare.entity.projectile.IAdvancedHitDetection.Companion.rayTraceBlocks
import com.atsuishio.superbwarfare.entity.projectile.IAdvancedHitDetection.Companion.rayTraceBlocksWithFluid
import com.atsuishio.superbwarfare.entity.projectile.IBulletProperties.Companion.DEFAULT_B
import com.atsuishio.superbwarfare.entity.projectile.IBulletProperties.Companion.DEFAULT_G
import com.atsuishio.superbwarfare.entity.projectile.IBulletProperties.Companion.DEFAULT_R
import com.atsuishio.superbwarfare.entity.setValue
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.event.ShieldHandler
import com.atsuishio.superbwarfare.event.ShieldRuntime
import com.atsuishio.superbwarfare.init.ModDamageTypes.causeGunFireAbsoluteDamage
import com.atsuishio.superbwarfare.init.ModDamageTypes.causeGunFireDamage
import com.atsuishio.superbwarfare.init.ModDamageTypes.causeGunFireHeadshotAbsoluteDamage
import com.atsuishio.superbwarfare.init.ModDamageTypes.causeGunFireHeadshotDamage
import com.atsuishio.superbwarfare.init.ModEntities
import com.atsuishio.superbwarfare.init.ModParticleTypes
import com.atsuishio.superbwarfare.init.ModSounds
import com.atsuishio.superbwarfare.init.ModTags
import com.atsuishio.superbwarfare.item.weapon.BeastItem.Companion.beastKill
import com.atsuishio.superbwarfare.network.message.receive.ClientIndicatorMessage
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import com.atsuishio.superbwarfare.resource.model.ProjectileModelReloadListener
import com.atsuishio.superbwarfare.tools.*
import com.atsuishio.superbwarfare.tools.VectorTool.isInLiquid
import com.atsuishio.superbwarfare.tools.VectorTool.randomSpreadVec
import com.atsuishio.superbwarfare.world.phys.EntityResult
import com.atsuishio.superbwarfare.world.phys.ExtendedEntityRayTraceResult
import net.minecraft.core.BlockPos
import net.minecraft.core.Holder
import net.minecraft.core.particles.BlockParticleOption
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.protocol.game.ClientboundSoundPacket
import net.minecraft.network.syncher.EntityDataAccessor
import net.minecraft.network.syncher.EntityDataSerializers
import net.minecraft.network.syncher.SynchedEntityData
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.sounds.SoundSource
import net.minecraft.util.Mth
import net.minecraft.world.effect.MobEffectInstance
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.OwnableEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.entity.projectile.Projectile
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.SoundType
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.gameevent.GameEvent
import net.minecraft.world.phys.*
import net.neoforged.neoforge.entity.PartEntity
import net.neoforged.neoforge.event.EventHooks
import java.util.function.Predicate
import java.util.function.Supplier
import kotlin.math.*

@Suppress("unused")
open class ProjectileEntity(entityType: EntityType<out ProjectileEntity>, level: Level) : Projectile(entityType, level),
    IBulletProperties, IAdvancedHitDetection, IFastMotionSync {
    open val modelInstance = ProjectileModelReloadListener.getModel(MODEL)?.createInstance()

    // ===== IBulletProperties 属性（使用 getter/setter 方法） =====
    protected var damageValue = 1f
    protected var allyHealRatioValue = 0f
    protected var headShotValue = 1f
    protected var legShotValue = 0.5f
    protected var beastValue = false
    protected var isZoomValue: Boolean = false
    protected var explosionDamageValue = 0.0f
    protected var explosionRadiusValue by EXPLOSION_RADIUS
    protected var explosionPenetrationRatioValue: Float = CustomExplosion.DEFAULT_PENETRATION_RATIO
    protected var fireLevelValue = 0
    protected var dragonBreathValue = false
    protected var knockbackValue = 0.05f
    protected var velocityValue = 20f
    protected var forceKnockbackValue = false
    protected var lifeValue = 40
    protected var noHitTicksValue = 0
    protected var safeTicksValue = 0

    // 子弹的穿甲比例
    protected var bypassArmorRateValue = 0.0f

    // 是否能穿墙
    protected var penetratingValue: Boolean = false

    internal var aimAssist: Int = 0

    private val entityHitMargin: Double
        get() {
            val divisor = if (aimAssist > 0) 100.0 else 200.0
            return bbWidth.toDouble() * aimAssist / divisor
        }

    // 水下的动量系数
    protected var underwaterMotionScaleValue = 0.75f

    // 爆炸是否造成破坏
    protected var explosionDestroyValue = true

    override fun getDamage(): Float = damageValue
    override fun setDamage(value: Float) {
        damageValue = value
    }

    override fun getAllyHealRatio(): Float = allyHealRatioValue
    override fun setAllyHealRatio(value: Float) {
        allyHealRatioValue = if (value.isFinite()) value.coerceAtLeast(0f) else 0f
    }

    override fun getHeadShot(): Float = headShotValue
    override fun setHeadShot(value: Float) {
        headShotValue = value
    }

    override fun getLegShot(): Float = legShotValue
    override fun setLegShot(value: Float) {
        legShotValue = value
    }

    override fun isBeast(): Boolean = beastValue
    override fun setBeast(value: Boolean) {
        beastValue = value
    }

    override fun isZoom(): Boolean = isZoomValue
    override fun setZoom(value: Boolean) {
        isZoomValue = value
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

    override fun getFireLevel(): Int = fireLevelValue
    override fun setFireLevel(value: Int) {
        fireLevelValue = value
    }

    override fun isDragonBreath(): Boolean = dragonBreathValue
    override fun setDragonBreath(value: Boolean) {
        dragonBreathValue = value
    }

    override fun getKnockback(): Float = knockbackValue
    override fun setKnockback(value: Float) {
        knockbackValue = value
    }

    override fun getVelocity(): Float = velocityValue
    override fun setVelocity(value: Float) {
        velocityValue = value
    }

    override fun isForceKnockback(): Boolean = forceKnockbackValue
    override fun setForceKnockback(value: Boolean) {
        forceKnockbackValue = value
    }

    override fun getLife(): Int = lifeValue
    override fun setLife(value: Int) {
        lifeValue = value
    }

    override fun getNoHitTicks(): Int = noHitTicksValue
    override fun setNoHitTicks(value: Int) {
        noHitTicksValue = value
    }

    override fun getSafeTicks(): Int = safeTicksValue
    override fun setSafeTicks(value: Int) {
        safeTicksValue = value
    }

    override fun getBypassArmorRate(): Float = bypassArmorRateValue
    override fun setBypassArmorRate(value: Float) {
        bypassArmorRateValue = value
    }

    override fun isPenetrating(): Boolean = penetratingValue
    override fun setPenetrating(value: Boolean) {
        penetratingValue = value
    }

    override fun getUnderwaterMotionScale(): Float = underwaterMotionScaleValue
    override fun setUnderwaterMotionScale(value: Float) {
        underwaterMotionScaleValue = value
    }

    override fun hasExplosionDestroy(): Boolean = explosionDestroyValue
    override fun setExplosionDestroy(value: Boolean) {
        explosionDestroyValue = value
    }

    // 子弹造成的状态效果
    private val mobEffects = ArrayList<Supplier<MobEffectInstance>>()

    // 发射子弹的武器ID
    var gunItemId: String? = null
        private set

    // 重力（非接口属性，保留私有）
    private var gravity = 0.05f

    // 上次在枪盾上溅火花的 gameTime
    private var lastShieldSpark = 0L

    private var homingRange = 0.0
    private var homingTurn = 0.0
    private var homingCone = 0.0
    private var homingTarget: Entity? = null
    val homingTrail: java.util.ArrayDeque<Vec3> by lazy { java.util.ArrayDeque<Vec3>() }

    fun hasHoming(): Boolean = entityData.get(HOMING)

    /** JS configures the projectile once; guidance stays with the bullet after weapon switches. */
    fun setHoming(range: Double, turnDegrees: Double, coneDegrees: Double) {
        if (!range.isFinite() || !turnDegrees.isFinite() || !coneDegrees.isFinite()) return
        homingRange = range.coerceIn(0.0, 128.0)
        homingTurn = Math.toRadians(turnDegrees.coerceIn(0.0, 45.0))
        homingCone = Math.toRadians(coneDegrees.coerceIn(0.0, 85.0))
        entityData.set(HOMING, homingRange > 0.0 && homingTurn > 0.0)
        homingTarget = null
    }

    private fun guideHoming() {
        if (!hasHoming() || level().isClientSide) return
        val shooter = owner ?: return
        val speed = deltaMovement.length()
        if (speed < 1.0e-5) return
        val direction = deltaMovement.scale(1.0 / speed)
        fun valid(target: Entity, acquiring: Boolean): Boolean {
            if (target === shooter || target.isRemoved || target.level() !== level()) return false
            if (target !is LivingEntity && target !is VehicleEntity) return false
            if (!target.isPickable || !SeekTool.BASIC_FILTER.test(target) || SeekTool.IS_INVULNERABLE.test(target)) return false
            if (SeekTool.IS_FRIENDLY.test(shooter, target) || SeekTool.IS_OWNER.test(shooter, target)
                || shooter.isPassengerOfSameVehicle(target)) return false
            if (shooter is Player && target is Player && !shooter.canHarmPlayer(target)) return false
            val offset = target.boundingBox.center.subtract(position())
            val range = if (acquiring) homingRange else homingRange * 1.5
            if (offset.lengthSqr() > range * range || offset.lengthSqr() < 1.0e-8) return false
            val minDot = if (acquiring) cos(homingCone) else 0.0
            if (direction.dot(offset.normalize()) < minDot) return false
            return level().clip(ClipContext(position(), target.boundingBox.center,
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this)).type == HitResult.Type.MISS
        }
        if (homingTarget?.let { valid(it, false) } != true) homingTarget = null
        if (homingTarget == null && tickCount % 2 == 1) {
            // Prefer the target closest to the current flight direction; distance breaks ties.
            homingTarget = level().getEntities(this, boundingBox.inflate(homingRange)) { valid(it, true) }
                .minWithOrNull(compareBy<Entity> {
                    -direction.dot(it.boundingBox.center.subtract(position()).normalize())
                }.thenBy { distanceToSqr(it) })
        }
        val target = homingTarget ?: return
        // Same lead calculation as guided missiles, without their acceleration or chunk loading.
        val desired = RangeTool.calculateFiringSolution(position(), target.boundingBox.center,
            VehiclePhysics.worldMotion(target), speed, gravity.toDouble()).normalize()
        if (!desired.x.isFinite() || !desired.y.isFinite() || !desired.z.isFinite()) return
        val angle = acos(direction.dot(desired).coerceIn(-1.0, 1.0))
        if (angle < 1.0e-6) return
        val step = minOf(angle, homingTurn)
        val tangent = desired.subtract(direction.scale(direction.dot(desired))).normalize()
        if (tangent.lengthSqr() < 1.0e-8) return
        deltaMovement = direction.scale(cos(step)).add(tangent.scale(sin(step))).normalize().scale(speed)
    }

    override fun addAdditionalSaveData(tag: CompoundTag) {
        super.addAdditionalSaveData(tag)
        if (hasHoming()) {
            tag.putDouble("HomingRange", homingRange)
            tag.putDouble("HomingTurn", Math.toDegrees(homingTurn))
            tag.putDouble("HomingCone", Math.toDegrees(homingCone))
        }
        if (this.noHitTicksValue > 0) {
            tag.putInt("NoHitTicks", this.noHitTicksValue)
        }
        if (this.safeTicksValue > 0) {
            tag.putInt("SafeTicks", this.safeTicksValue)
        }
    }

    override fun readAdditionalSaveData(tag: CompoundTag) {
        super.readAdditionalSaveData(tag)
        setHoming(tag.getDouble("HomingRange"), tag.getDouble("HomingTurn"), tag.getDouble("HomingCone"))
        if (tag.contains("NoHitTicks")) {
            this.noHitTicksValue = tag.getInt("NoHitTicks")
        }
        if (tag.contains("SafeTicks")) {
            this.safeTicksValue = tag.getInt("SafeTicks")
        }
    }

    init {
        this.noCulling = true
    }

    constructor(level: Level) : this(ModEntities.PROJECTILE.get(), level)

    /**
     * From TaC-Z
     */
    override fun getHitResult(entity: Entity, startVec: Vec3, endVec: Vec3): EntityResult? {
        val margin = entityHitMargin
        var hitPos: Vec3? = null
        if (entity is OBBEntity && !entity.enableAABB()) {
            val coarsePadding = max(0.5, margin + 0.25)
            val coarseBox = entity.boundingBox.inflate(coarsePadding)
            if (!coarseBox.contains(startVec) && coarseBox.clip(startVec, endVec).isEmpty) {
                return null
            }
            val boxes = entity.getOBBs()
            if (boxes.isEmpty()) return null
            val start = startVec.toVector3d()
            val end = endVec.toVector3d()
            var bestDistSqr = Double.POSITIVE_INFINITY
            var bestPart: OBB.Part? = null
            for (obb in boxes) {
                val bounds = if (margin < 0.0) {
                    val extents = obb.extents
                    if (minOf(extents.x, extents.y, extents.z) <= -margin) continue
                    obb.inflate(margin)
                } else obb
                val hitVec3d = bounds.clip(start, end).orElse(null) ?: continue
                val dx = hitVec3d.x - startVec.x
                val dy = hitVec3d.y - startVec.y
                val dz = hitVec3d.z - startVec.z
                val distSqr = dx * dx + dy * dy + dz * dz
                if (distSqr < bestDistSqr) {
                    bestDistSqr = distSqr
                    hitPos = hitVec3d.toVec3()
                    bestPart = obb.part
                }
            }
            if (hitPos != null && bestPart != null) {
                reportPartHit(bestPart, hitPos)
            }
            if (hitPos == null && margin > 0.0) {
                var closestDistance = Double.POSITIVE_INFINITY
                var closestPart: OBB.Part? = null
                for (obb in boxes) {
                    if (obb.inflate(margin).clip(start, end).isEmpty) continue
                    val hit = LaserBeamEntity.intersectBeam(obb, startVec, endVec, margin) ?: continue
                    val distance = startVec.distanceToSqr(hit.axis)
                    if (distance >= closestDistance || !canReachAssistedHit(hit)) continue
                    closestDistance = distance
                    closestPart = obb.part
                    hitPos = hit.axis
                }
                if (hitPos != null && closestPart != null) {
                    reportPartHit(closestPart, hitPos)
                    return EntityResult(entity, hitPos, headshot = false, legShot = false)
                }
            }
        } else {
            var boundingBox = HitboxHelper.getCompensatedBoundingBox(entity, this.owner)

            if (this.isBeast()) {
                boundingBox = boundingBox.inflate(3.0)
            }
            if (margin < 0.0) {
                if (minOf(boundingBox.xsize, boundingBox.ysize, boundingBox.zsize) <= -2.0 * margin) return null
                boundingBox = boundingBox.inflate(margin)
            }
            hitPos = boundingBox.clip(startVec, endVec).orElse(null)
            if (hitPos == null && margin > 0.0) {
                val searchBounds = AABB(startVec, endVec).inflate(margin + 1e-7)
                if (searchBounds.intersects(boundingBox)) {
                    val hit = LaserBeamEntity.intersectBeam(boundingBox, startVec, endVec, margin)
                    if (hit != null && canReachAssistedHit(hit)) {
                        return EntityResult(entity, hit.axis, headshot = false, legShot = false)
                    }
                }
            }
        }

        if (hitPos == null) {
            return null
        }
        val hitBoxPos = hitPos.subtract(entity.position())
        var headshot = false
        var legShot = false
        val eyeHeight = entity.eyeHeight
        val bodyHeight = entity.bbHeight
        if ((eyeHeight - 0.25) < hitBoxPos.y && hitBoxPos.y < (eyeHeight + 0.3) && entity is LivingEntity) {
            headshot = true
        }
        if (hitBoxPos.y < (0.33 * bodyHeight) && entity is LivingEntity) {
            legShot = true
        }

        return EntityResult(entity, hitPos, headshot, legShot)
    }

    private fun reportPartHit(part: OBB.Part, pos: Vec3) {
        val level = this.level()
        if (level is ServerLevel) {
            level.playSound(null, BlockPos.containing(pos), ModSounds.HIT.get(), SoundSource.PLAYERS, 1f, 1f)
            ParticleTool.sendParticle(
                level, ModParticleTypes.FIRE_STAR.get(), pos.x, pos.y, pos.z, 2, 0.0, 0.0, 0.0, 0.2, false
            )
            ParticleTool.sendParticle(
                level, ParticleTypes.SMOKE, pos.x, pos.y, pos.z, 2, 0.0, 0.0, 0.0, 0.01, false
            )
        }

        OBBHitter.getInstance(this).`sbw$setCurrentHitPart`(part)
    }

    private fun canReachAssistedHit(hit: LaserBeamEntity.BeamIntersection): Boolean {
        if (isPenetrating() || isBeast() || hit.axis.distanceToSqr(hit.contact) < 1e-10) return true
        val context = ClipContext(hit.axis, hit.contact, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this)
        return rayTraceBlocks(level(), context, blockIgnorePredicate()).type == HitResult.Type.MISS
    }

    private fun blockIgnorePredicate(): Predicate<BlockState> = when {
        isPenetrating() || isBeast() -> Predicate { true }
        ProjectileConfig.PROJECTILE_DESTROY_BLOCKS.get() ->
            IGNORE_LIST.and(Predicate { !it.`is`(ModTags.Blocks.BULLET_CAN_DESTROY) })
        else -> IGNORE_LIST
    }

    override fun defineSynchedData(builder: SynchedEntityData.Builder) {
        with(builder) {
            define(COLOR_R, DEFAULT_R)
            define(COLOR_G, DEFAULT_G)
            define(COLOR_B, DEFAULT_B)
            define(HOMING, false)

            // Synced to client so onRemovedFromWorld() can read the correct radius
            // for the explosion flash — without this the client always sees 0f
            define(EXPLOSION_RADIUS, 0f)
        }
    }

    override fun tick() {
        super.tick()
        guideHoming()
        if (level().isClientSide && hasHoming()) {
            homingTrail.addFirst(position())
            while (homingTrail.size > 6) homingTrail.removeLast()
        }
        this.updateHeading()

        val vec = this.deltaMovement

        val level = this.level()
        if (!level.isClientSide()) {
            if (this.tickCount > this.getNoHitTicks()) {
                val startVec = this.position()
                var endVec = startVec.add(this.deltaMovement)
                val (blockHitResult, fluidResult) =
                    rayTraceBlocksWithFluid(
                        level,
                        ClipContext(startVec, endVec, ClipContext.Block.COLLIDER, ClipContext.Fluid.ANY, this),
                        blockIgnorePredicate()
                    )
                var result: HitResult? = blockHitResult

                if (result != null && result.type != HitResult.Type.MISS) {
                    endVec = result.getLocation()
                }

                val searchRadius = entityHitMargin
                val entityResults = if (searchRadius > 0.0) {
                    findEntitiesOnPath(startVec, endVec, searchRadius, includeCompensatedPlayers = true)
                } else {
                    findEntitiesOnPath(startVec, endVec)
                }
                if (this.owner != null) {
                    entityResults.sortBy { it.hitVec.distanceTo(this.owner!!.position()) }
                }

                for (entityResult in entityResults) {
                    val hit = ExtendedEntityRayTraceResult(entityResult)
                    val resEntity = hit.entity
                    val shooter = owner
                    val canDamage = resEntity !is Player || shooter !is Player || shooter.canHarmPlayer(resEntity)
                    result = hit.takeIf { canDamage }

                    // A protected teammate can still receive healing, subject to the same impact hook.
                    if (canDamage || allyHealingTarget(entityResult) != null) {
                        if (EventHooks.onProjectileImpact(this, hit)) continue
                        if (tryHealAlly(entityResult)) return
                        if (canDamage) onHit(hit)
                    }

                    if (!this.isBeast()) {
                        this.bypassArmorRateValue -= 0.2f
                        if (this.bypassArmorRateValue < 0.8f) {
                            if (result != null && !(resEntity is TargetEntity && resEntity.getEntityData()
                                    .get(TargetEntity.DOWN_TIME) > 0)
                                && !(resEntity is DPSGeneratorEntity && resEntity.getEntityData()
                                    .get(DPSGeneratorEntity.DOWN_TIME) > 0)
                            ) {
                                break
                            }
                        }
                    }
                }
                if (entityResults.isEmpty() && result != null) {
                    this.onHit(result)
                }

                this.onHitWater(fluidResult.getLocation(), fluidResult)
            }
            this.setPos(this.x + vec.x, this.y + vec.y, this.z + vec.z)

        } else {
            this.setPosRaw(this.x + vec.x, this.y + vec.y, this.z + vec.z)
            ClientLightingHandler.handleProjectileTick(this)
            // 纯客户端：子弹掠过玩家时播放破空音效，服务端不参与
            ClientSonicBoomHandler.handleProjectileTick(this)
        }

        this.deltaMovement = this.deltaMovement.add(0.0, -this.gravity.toDouble(), 0.0)

        if (this.tickCount > lifeValue) {
            this.discard()
        }

        if (fireLevelValue > 0 && dragonBreathValue && level is ServerLevel) {
            val randomPos = this.tickCount * 0.08 * (Math.random() - 0.5)
            ParticleTool.sendParticle(
                level,
                ParticleTypes.FLAME,
                (this.xo + this.x) / 2 + randomPos,
                (this.yo + this.y) / 2 + randomPos,
                (this.zo + this.z) / 2 + randomPos,
                0,
                this.deltaMovement.x,
                this.deltaMovement.y,
                this.deltaMovement.z,
                max(this.deltaMovement.length() - 1.1 * this.tickCount, 0.2),
                true
            )
        }

        if (level is ServerLevel) {
            if (isInLiquid(level, position())) {
                this.deltaMovement =
                    this.deltaMovement.scale(this.underwaterMotionScaleValue.toDouble().coerceIn(0.0, 1.0))
            }
            if (this.isInWater) {
                val l = deltaMovement.length()
                var i = 0.0
                while (i < l) {
                    val startPos = Vec3(this.xo, this.yo, this.zo)
                    val pos = startPos.add(deltaMovement.normalize().scale(i))
                    ParticleTool.sendParticle(
                        level, ParticleTypes.BUBBLE_COLUMN_UP, pos.x, pos.y, pos.z,
                        1, 0.0, 0.0, 0.0, 0.001, true
                    )
                    i++
                }
            }
        }

        this.syncMotion()
    }

    override fun onHit(result: HitResult) {
        if (result is BlockHitResult) {
            val level = this.level()
            if (result.type == HitResult.Type.MISS) {
                return
            }
            val resultPos = result.blockPos
            val state = result.impactState(level)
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

            level.gameEvent(
                GameEvent.PROJECTILE_LAND,
                hitVec,
                GameEvent.Context.of(this, state)
            )

            this.onHitBlock(result)

            if (fireLevelValue > 0 && level is ServerLevel) {
                ParticleTool.sendParticle(
                    level, ParticleTypes.LAVA, hitVec.x, hitVec.y, hitVec.z,
                    3, 0.0, 0.0, 0.0, 0.5, true
                )
            }
        }

        if (result is EntityHitResult) {
            val entity = result.entity
            if (entity == this.owner) {
                return
            }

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

    protected fun onHitWater(location: Vec3, result: BlockHitResult) {
        val level = this.level()
        if (level is ServerLevel) {
            WaterSplashUtil.handleFluidImpact(
                level = level,
                projectile = this,
                location = location,
                result = result,
                damage = this.damageValue,
                discardOnWater = false
            )
        }
    }

    override fun onHitBlock(result: BlockHitResult) {
        val level = this.level()
        val pos = result.blockPos
        val face = result.direction
        val state = result.impactState(level)
        val location = result.location

        if (postEvent(HitBlock(pos, state, face, this.owner, this, location)).isCanceled) return

        result.storageHit(level)?.let { state.onProjectileHit(level, state, it, this) }

        if (level is ServerLevel) {
            if (this.explosionDamageValue > 0 && this.tickCount > this.getSafeTicks()) {
                CustomExplosion.Builder(this)
                    .attacker(this.owner)
                    .damage(this.explosionDamageValue)
                    .radius(this.explosionRadiusValue)
                    .position(location)
                    .beast(this.isBeast())
                    .destroyBlock(this.explosionDestroyValue)
                    .explode()
            }

            val vx = face.stepX.toDouble()
            val vy = face.stepY.toDouble()
            val vz = face.stepZ.toDouble()
            val dir = Vec3(vx, vy, vz)

            if (this.isBeast()) {
                ParticleTool.sendParticle(
                    level, ParticleTypes.END_ROD,
                    location.x, location.y, location.z,
                    15, 0.1, 0.1, 0.1, 0.05, true
                )
            } else {
                var red = this.entityData.get(COLOR_R)
                var green = this.entityData.get(COLOR_G)
                var blue = this.entityData.get(COLOR_B)
                if (red == DEFAULT_R && green == DEFAULT_G && blue == DEFAULT_B) {
                    red = 0.9f
                    green = 0f
                    blue = 0f
                }

                val bulletDecalOption = BulletDecalOption(result.direction, result.blockPos, red, green, blue)
                ParticleTool.sendParticle(
                    level, bulletDecalOption,
                    location.x, location.y, location.z,
                    1, 0.0, 0.0, 0.0, 0.0, true
                )
                summonVectorParticle(level, state, location, dir)
            }
            level.playSound(
                null,
                BlockPos(location.x.toInt(), location.y.toInt(), location.z.toInt()),
                ModSounds.LAND.get(),
                SoundSource.BLOCKS,
                1f, 1f
            )

            this.discard()
        }
    }

    open fun summonVectorParticle(serverLevel: ServerLevel, state: BlockState, pos: Vec3, dir: Vec3) {
        val particleData = BlockParticleOption(ParticleTypes.BLOCK, state)
        for (i in 0..6) {
            val vec3 = randomVec(dir, 40.0)
            ParticleTool.sendParticle(
                serverLevel,
                particleData,
                pos.x + 0.05 * i * dir.x,
                pos.y + 0.05 * i * dir.y,
                pos.z + 0.05 * i * dir.z,
                0,
                vec3.x,
                vec3.y,
                vec3.z,
                10.0,
                true
            )
        }
        for (i in 0..2) {
            val vec3 = randomVec(dir, 20.0)
            ParticleTool.sendParticle(
                serverLevel,
                ParticleTypes.SMOKE,
                pos.x,
                pos.y,
                pos.z,
                0,
                vec3.x,
                vec3.y,
                vec3.z,
                0.05,
                true
            )
        }
        val blockPos = BlockPos.containing(pos)
        val soundType = state.getSoundType(serverLevel, blockPos, null)
        if (soundType === SoundType.METAL || soundType === SoundType.ANVIL || soundType === SoundType.CHAIN || soundType === SoundType.COPPER || soundType === SoundType.NETHERITE_BLOCK) {
            serverLevel.playSound(null, pos.x, pos.y, pos.z, ModSounds.HIT.get(), SoundSource.BLOCKS, 2f, 1f)
            for (i in 0..2) {
                val vec3 = randomVec(dir, 80.0)
                ParticleTool.sendParticle(
                    serverLevel,
                    ModParticleTypes.FIRE_STAR.get(),
                    pos.x,
                    pos.y,
                    pos.z,
                    0,
                    vec3.x,
                    vec3.y,
                    vec3.z,
                    0.2 + 0.1 * Math.random(),
                    true
                )
            }
        }
    }

    fun randomVec(vec3: Vec3, spread: Double): Vec3 =
        randomSpreadVec(this.random, vec3, spread)

    private fun damageAtCurrentSpeed(): Float =
        damageValue * (deltaMovement.length() / velocityValue).coerceIn(0.0, 1.0).toFloat()

    private fun allyHealingTarget(hit: EntityResult): LivingEntity? {
        if (isRemoved || allyHealRatioValue <= 0f) return null
        val shooter = owner ?: return null
        val target = hit.entity.multipartRoot as? LivingEntity ?: return null
        if (!target.isAlive || target === shooter || (shooter is Player && target.hasIndirectPassenger(shooter))) return null
        val attacker = (shooter as? OwnableEntity)?.owner as? ServerPlayer ?: shooter as? LivingEntity ?: return null
        return target.takeIf { it !== attacker && it.isAlliedTo(attacker) }
    }

    open fun tryHealAlly(hit: EntityResult): Boolean {
        val target = allyHealingTarget(hit) ?: return false

        val hitMultiplier = when {
            hit.headshot -> headShotValue
            hit.legShot -> legShotValue
            else -> 1f
        }
        val healing = damageAtCurrentSpeed() * hitMultiplier * allyHealRatioValue
        if (healing.isFinite() && healing > 0f) target.heal(healing)
        discard()
        return true
    }

    override fun onHitEntity(result: EntityHitResult) {
        if (result !is ExtendedEntityRayTraceResult) return

        var entity = result.entity ?: return

        if (postEvent(HitEntity(this.owner, this, result)).isCanceled) return
        applyVehicleImpact(result)

        if (entity is PartEntity<*>) {
            entity = entity.getParent()
        }

        if (entity is LivingEntity) {
            entity.level().playSound(
                null,
                entity.onPos,
                ModSounds.MELEE_HIT.get(),
                SoundSource.PLAYERS,
                1f,
                (2 * Math.random() - 1).toFloat() * 0.1f + 1.0f
            )

            if (isBeast()) {
                beastKill(this.owner, entity)
                return
            }

            hitShield(entity, result.location)
        }

        this.damageValue = damageAtCurrentSpeed()

        this.damageValue -= shieldAbsorb(entity, result.location, this.damageValue)
        if (this.damageValue <= 0f) {
            this.afterShieldBlock(result)
            return
        }

        ShieldHandler.afterShieldCheck(entity, this) { applyRemainingHit(entity, result) }
    }

    open fun applyRemainingHit(entity: Entity, result: ExtendedEntityRayTraceResult) {
        val shooter = this.owner
        if (result.headshot) {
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
            performOnHit(entity, this.damageValue, true, this.knockbackValue.toDouble())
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

            if (result.legShot) {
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
                this.damageValue *= this.legShotValue
            }

            performOnHit(entity, this.damageValue, false, this.knockbackValue.toDouble())
        }

        if (!this.mobEffects.isEmpty() && entity is LivingEntity) {
            for (instance in this.mobEffects) {
                entity.forceApplyEffect(instance.get(), shooter)
            }
        }

        this.afterHitEntity(result)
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
        if (this.tickCount <= this.getSafeTicks()) return
        if (this.explosionDamageValue > 0) {
            CustomExplosion.Builder(this)
                .attacker(this.owner)
                .damage(this.explosionDamageValue)
                .radius(this.explosionRadiusValue)
                .position(location)
                .beast(this.isBeast())
                .destroyBlock(this.explosionDestroyValue)
                .explode()
        }
    }

    open fun shoot(living: LivingEntity?, vecX: Double, vecY: Double, vecZ: Double, velocity: Float, spread: Float) {
        val vec3 = Vec3(vecX, vecY, vecZ).normalize()
            .add(
                this.random.triangle(0.0, 0.0172275 * spread.toDouble()),
                this.random.triangle(0.0, 0.0172275 * spread.toDouble()),
                this.random.triangle(0.0, 0.0172275 * spread.toDouble())
            ).scale(velocity.toDouble())
        this.deltaMovement = vec3
        val d0 = vec3.horizontalDistance()
        this.yRot = (Mth.atan2(vec3.x, vec3.z) * (180f / PI.toFloat()).toDouble()).toFloat()
        this.xRot = (Mth.atan2(vec3.y, d0) * (180f / PI.toFloat()).toDouble()).toFloat()
        this.yRotO = this.yRot
        this.xRotO = this.xRot
    }

    open fun updateHeading() {
        val horizontalDistance = this.deltaMovement.horizontalDistance()
        this.yRot = (Mth.atan2(
            this.deltaMovement.x(),
            this.deltaMovement.z()
        ) * (180.0 / PI)).toFloat()
        this.xRot = (Mth.atan2(this.deltaMovement.y(), horizontalDistance) * (180.0 / PI)).toFloat()
        this.yRotO = this.yRot
        this.xRotO = this.xRot
    }

    private fun hitShield(target: LivingEntity, pos: Vec3) {
        val travel = ShieldRuntime.travelAt(this)
        if (travel.lengthSqr() < 1.0E-6) return
        if (!ShieldHandler.willCover(target, travel, ShieldRuntime.originAt(this))) return

        val level = this.level() as? ServerLevel ?: return
        val now = level.gameTime
        if (now - lastShieldSpark < SHIELD_SPARK_INTERVAL) return
        lastShieldSpark = now

        ParticleTool.sendParticle(
            level, ModParticleTypes.FIRE_STAR.get(), pos.x, pos.y, pos.z,
            3, 0.0, 0.0, 0.0, 0.2, false
        )
        level.playSound(null, BlockPos.containing(pos), ModSounds.STEEL_PIPE_HIT.get(), SoundSource.PLAYERS, 1f, 1.2f)
    }

    override fun performDamage(entity: Entity, damage: Float, isHeadshot: Boolean) {
        val rate = this.bypassArmorRateValue.coerceIn(0f, 1f)

        val normalDamage = damage * (1 - rate).coerceIn(0f, 1f)
        val absoluteDamage = damage * rate.coerceIn(0f, 1f)

        entity.invulnerableTime = 0

        val headShotModifier = if (isHeadshot) this.headShotValue else 1f
        // 先造成穿甲伤害
        if (absoluteDamage > 0) {
            entity.forceHurt(
                if (isHeadshot)
                    causeGunFireHeadshotAbsoluteDamage(this.level().registryAccess(), this, this.owner)
                else
                    causeGunFireAbsoluteDamage(this.level().registryAccess(), this, this.owner),
                absoluteDamage * headShotModifier
            )
            entity.invulnerableTime = 0

            // 大于1的穿甲对载具造成额外伤害
            if (entity is VehicleEntity && this.bypassArmorRateValue > 1) {
                entity.hurt(
                    causeGunFireAbsoluteDamage(this.level().registryAccess(), this, this.owner),
                    absoluteDamage * (this.bypassArmorRateValue - 1) * 0.5f
                )
            }
        }
        if (normalDamage > 0) {
            entity.forceHurt(
                if (isHeadshot)
                    causeGunFireHeadshotDamage(this.level().registryAccess(), this, this.owner)
                else
                    causeGunFireDamage(this.level().registryAccess(), this, this.owner),
                normalDamage * headShotModifier
            )
            entity.invulnerableTime = 0
        }
    }

    override fun onAddedToLevel() {
        super.onAddedToLevel()
        if (level().isClientSide) {
            ClientLightingHandler.handleProjectileAdded(this)
        }
    }

    /**
     * Builders
     */
    fun shooter(shooter: Entity?): ProjectileEntity {
        this.owner = shooter
        return this
    }

    fun damage(damage: Float): ProjectileEntity {
        this.damageValue = damage
        return this
    }

    fun velocity(velocity: Float): ProjectileEntity {
        this.velocityValue = velocity
        return this
    }

    fun headShot(headShot: Float): ProjectileEntity {
        this.headShotValue = headShot
        return this
    }

    fun legShot(legShot: Float): ProjectileEntity {
        this.legShotValue = legShot
        return this
    }

    fun beast(): ProjectileEntity {
        this.beastValue = true
        return this
    }

    fun fireBullet(fireLevel: Int, dragonBreath: Boolean): ProjectileEntity {
        this.fireLevelValue = fireLevel
        this.dragonBreathValue = dragonBreath
        return this
    }

    fun zoom(zoom: Boolean): ProjectileEntity {
        this.isZoomValue = zoom
        return this
    }

    fun bypassArmorRate(bypassArmorRate: Float): ProjectileEntity {
        this.bypassArmorRateValue = bypassArmorRate
        return this
    }

    fun effect(mobEffectInstances: List<Supplier<MobEffectInstance>>): ProjectileEntity {
        this.mobEffects.addAll(mobEffectInstances)
        return this
    }

    // ===== IBulletProperties 复合方法 =====

    override fun setRGB(rgb: FloatArray) {
        this.entityData.set(COLOR_R, rgb[0])
        this.entityData.set(COLOR_G, rgb[1])
        this.entityData.set(COLOR_B, rgb[2])
    }

    override fun getRGB(): FloatArray = floatArrayOf(
        this.entityData.get(COLOR_R),
        this.entityData.get(COLOR_G),
        this.entityData.get(COLOR_B)
    )

    override fun setEffects(effects: List<MobEffectInstance>) {
        this.mobEffects.addAll(effects.map { Supplier { it } })
    }

    override fun setCustomGravity(gravity: Float) {
        this.gravity = gravity
    }

    override fun onRemovedFromLevel() {
        super.onRemovedFromLevel()
        if (level().isClientSide) {
            ClientLightingHandler.handleProjectileRemoved(this)
            // 纯客户端：子弹在服务端打中东西就地消失时，客户端没走完最后一段位移，这里补判定
            ClientSonicBoomHandler.handleProjectileRemoved(this)
        }
    }

    // ===== Builder methods (return ProjectileEntity for chaining) =====
    fun setFireBullet(fireLevel: Int, dragonBreath: Boolean) {
        this.fireLevelValue = fireLevel
        this.dragonBreathValue = dragonBreath
    }

    fun knockback(knockback: Float): ProjectileEntity {
        this.knockbackValue = knockback
        return this
    }

    fun forceKnockback(): ProjectileEntity {
        this.forceKnockbackValue = true
        return this
    }

    fun setGunItemId(stack: ItemStack): ProjectileEntity {
        this.gunItemId = stack.descriptionId
        return this
    }

    fun setGunItemId(id: String?): ProjectileEntity {
        this.gunItemId = id
        return this
    }

    companion object {
        private val HOMING: EntityDataAccessor<Boolean> =
            SynchedEntityData.defineId(ProjectileEntity::class.java, EntityDataSerializers.BOOLEAN)

        val MODEL = loc("models/bedrock/projectile/projectile.geo.json")

        /** 枪盾火花的节流间隔（tick） */
        private const val SHIELD_SPARK_INTERVAL = 4L

        @JvmField
        val PROJECTILE_TARGETS_FAST =
            Predicate { input: Entity? ->
                input != null && input.isPickable && !input.isSpectator && input.isAlive
            }

        @JvmField
        val COLOR_R: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(ProjectileEntity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        val COLOR_G: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(ProjectileEntity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        val COLOR_B: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(ProjectileEntity::class.java, EntityDataSerializers.FLOAT)

        /**
         * Synced explosion radius — read by the client in {@code onRemovedFromWorld()}
         * to determine the explosion flash intensity.
         * Non-explosive projectiles keep the default value of 0f.
         */
        @JvmField
        val EXPLOSION_RADIUS: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(ProjectileEntity::class.java, EntityDataSerializers.FLOAT)

        private val IGNORE_LIST = Predicate { input: BlockState ->
            input.`is`(ModTags.Blocks.BULLET_IGNORE) &&
                    !(input.`is`(Blocks.IRON_DOOR) || input.`is`(Blocks.IRON_TRAPDOOR))
        }
    }
}
