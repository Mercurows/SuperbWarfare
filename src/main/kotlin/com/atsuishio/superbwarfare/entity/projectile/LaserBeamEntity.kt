package com.atsuishio.superbwarfare.entity.projectile

import com.atsuishio.superbwarfare.config.server.ProjectileConfig
import com.atsuishio.superbwarfare.entity.getValue
import com.atsuishio.superbwarfare.entity.mixin.ICustomKnockback
import com.atsuishio.superbwarfare.entity.multipartRoot
import com.atsuishio.superbwarfare.entity.setValue
import com.atsuishio.superbwarfare.init.ModDamageTypes
import com.atsuishio.superbwarfare.network.message.receive.ClientIndicatorMessage
import com.atsuishio.superbwarfare.tools.*
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ClientGamePacketListener
import net.minecraft.network.syncher.EntityDataAccessor
import net.minecraft.network.syncher.EntityDataSerializers
import net.minecraft.network.syncher.SynchedEntityData
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.entity.projectile.Projectile
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import net.minecraftforge.entity.PartEntity
import net.minecraftforge.network.NetworkHooks
import kotlin.math.sqrt

open class LaserBeamEntity(type: EntityType<out LaserBeamEntity>, level: Level) :
    PerkAwareProjectile(type, level) {

    private var damageValue = 0f
    private var blockImpact: BlockHitResult? = null
    private var headShotMultiplier = 1f
    private var fired = false
    var power by POWER
        private set
    var startTime by START_TIME
        private set
    var ownerId by OWNER_ID
        private set
    private var endX by END_X
    private var endY by END_Y
    private var endZ by END_Z
    private var visualLife by LIFE
    var hitBlock by HIT_BLOCK
        private set
    private var widthValue by WIDTH
    var beamColor: Int by COLOR

    /** Full hit diameter in blocks; an omitted value follows the charged visual core. */
    var beamWidth: Double
        get() = if (widthValue < 0) radiusForPower(power.toDouble()) * 2 else widthValue.toDouble()
        set(value) { widthValue = if (value.isFinite()) value.coerceIn(0.0, 32.0).toFloat() else 0f }

    val beamEnd: Vec3 get() = position().add(endX.toDouble(), endY.toDouble(), endZ.toDouble())
    val beamRadius: Double get() = beamWidth * 0.5

    init {
        noPhysics = true
        isNoGravity = true
        noCulling = true
    }

    override fun defineSynchedData() {
        entityData.define(POWER, 1f)
        entityData.define(START_TIME, 0L)
        entityData.define(OWNER_ID, -1)
        entityData.define(END_X, 0f)
        entityData.define(END_Y, 0f)
        entityData.define(END_Z, 0f)
        entityData.define(LIFE, 8)
        entityData.define(HIT_BLOCK, false)
        entityData.define(WIDTH, -1f)
        entityData.define(COLOR, 0xFF0614)
    }

    override fun getAddEntityPacket(): Packet<ClientGamePacketListener> = NetworkHooks.getEntitySpawningPacket(this)
    override fun getDamage() = damageValue
    override fun setDamage(value: Float) {
        damageValue = value.coerceAtLeast(0f)
    }

    override fun getHeadShot() = headShotMultiplier
    override fun setHeadShot(value: Float) {
        headShotMultiplier = value.coerceAtLeast(0f)
    }

    override fun getLife() = visualLife
    override fun setLife(value: Int) {
        visualLife = value.coerceIn(4, 20)
    }

    override fun isPenetrating() = true

    override fun setRGB(rgb: FloatArray) {
        if (rgb.size < 3) return
        fun channel(value: Float) = if (value.isFinite()) (value.coerceIn(0f, 1f) * 255).toInt() else 0
        beamColor = (channel(rgb[0]) shl 16) or (channel(rgb[1]) shl 8) or channel(rgb[2])
    }

    override fun getRGB() = floatArrayOf(
        ((beamColor shr 16) and 255) / 255f, ((beamColor shr 8) and 255) / 255f, (beamColor and 255) / 255f
    )

    @Deprecated("Deprecated in Java")
    override fun isPushedByFluid() = false

    /** Called after the normal gun pipeline has applied damage, perks, position and firing direction. */
    fun prepareShot(range: Double, chargePower: Double) {
        power = chargePower.coerceIn(0.0, 1.0).toFloat()
        startTime = level().gameTime
        ownerId = owner?.id ?: -1
        val direction = deltaMovement.normalize()
        val end = position().add(direction.scale(range.coerceAtLeast(0.0)))
        val hit = level().clip(ClipContext(position(), end, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this))
        var resolvedEnd = hit.location
        blockImpact = hit.takeIf { it.type == HitResult.Type.BLOCK }
        hitBlock = blockImpact != null

        val serverLevel = level() as? ServerLevel
        // 非爆炸型手持/高能激光复用 PROJECTILE_DESTROY_BLOCKS 开关，排除零伤害（如治疗/标记）光束
        if (serverLevel != null &&
            hit.type == HitResult.Type.BLOCK &&
            ProjectileConfig.PROJECTILE_DESTROY_BLOCKS.get() &&
            damageValue > 0f
        ) {
            // 按单发能量预算沿光束路径进行平整烧蚀，若切穿掩体则更新终点，使随后的 fireBeam() 可命中墙后目标
            val budget = TerrainVoxelDestruction.computeBeamEnergyBudget(
                damage = damageValue,
                sustained = false,
                power = power
            )
            val ablation = TerrainVoxelDestruction.ablateBeam(
                level = serverLevel,
                origin = position(),
                maxEnd = end,
                beamRadius = beamRadius.toFloat(),
                energyBudget = budget,
                roughness = 0f
            )
            if (ablation.carved) {
                resolvedEnd = ablation.endPosition
                blockImpact = ablation.stopBlockHit
                hitBlock = ablation.stoppedInSolid
            }
        }

        val offset = resolvedEnd.subtract(position())
        endX = offset.x.toFloat()
        endY = offset.y.toFloat()
        endZ = offset.z.toFloat()
        deltaMovement = Vec3.ZERO
    }

    override fun tick() {
        super.tick()
        if (level().isClientSide) return
        if (!fired) {
            // Mark before dealing damage: piercing and the visual lifetime must never repeat the shot.
            fired = true
            fireBeam()
            blockImpact?.let { dispatchBlockHit(it) }
            blockImpact = null
        }
        if (level().gameTime - startTime >= visualLife) discard()
    }

    open fun canDamage(target: Entity): Boolean {
        val root = target.multipartRoot
        val shooter = owner
        return target.isAlive && root.isAlive && !root.isSpectator && target.canBeHitByProjectile()
                && root !== shooter && root !is Projectile
                && (target is PartEntity<*> || !target.isMultipartEntity)
                && !(root is Player && root.isCreative)
                && !(root is Player && shooter is Player && !shooter.canHarmPlayer(root))
                && !SeekTool.IS_FRIENDLY.test(shooter, root)
                && (shooter == null || !shooter.isPassengerOfSameVehicle(root))
    }

    data class BeamIntersection(val axis: Vec3, val contact: Vec3)

    private fun fireBeam() {
        val start = position()
        val hits = linkedMapOf<Int, BeamTraceResult>()
        val source = ModDamageTypes.causeLaserDamage(level().registryAccess(), this, owner)
        val headshotSource = ModDamageTypes.causeLaserHeadshotDamage(level().registryAccess(), this, owner)
        var headshotHit = false
        BeamCollision.trace(BeamTraceContext(this, owner, start, beamEnd, beamWidth), ::canDamage) { hit ->
            val id = hit.entity.multipartRoot.id
            val previous = hits[id]
            if (previous == null || start.distanceToSqr(hit.axis) < start.distanceToSqr(previous.axis)) hits[id] = hit
        }
        for (hit in hits.values) {
            val target = hit.entity
            val point = hit.axis
            val headshot = hit.headshot
            if (!canDamage(target)) continue
            val damage = getDamage() * if (headshot) getHeadShot() else 1f
            if (!dispatchEntityHit(target, point, damage, headshot)) continue
            val root = target.multipartRoot
            val knockback = if (root is LivingEntity) ICustomKnockback.getInstance(root) else null
            val previousStrength = knockback?.`superbWarfare$getKnockbackStrength`()
            knockback?.`superbWarfare$setKnockbackStrength`(0.0)
            try {
                root.invulnerableTime = 0
                target.invulnerableTime = 0
                val hurt = target.forceHurt(
                    if (headshot) headshotSource else source,
                    getDamage() * if (headshot) getHeadShot() else 1f
                )
                if (hurt) {
                    applyAmmoEffects(root)
                    if (headshot) headshotHit = true
                }
            } finally {
                if (previousStrength != null) knockback.`superbWarfare$setKnockbackStrength`(previousStrength)
            }
        }
        if (headshotHit) (owner as? ServerPlayer)?.sendPacket(ClientIndicatorMessage(1, 5))
    }

    override fun readAdditionalSaveData(tag: CompoundTag) {
        super.readAdditionalSaveData(tag)
        if (tag.contains("Damage")) setDamage(tag.getFloat("Damage"))
        if (tag.contains("HeadShot")) setHeadShot(tag.getFloat("HeadShot"))
        if (tag.contains("Life")) setLife(tag.getInt("Life"))
        if (tag.contains("Power")) power = tag.getFloat("Power").coerceIn(0f, 1f)
        if (tag.contains("StartTime")) startTime = tag.getLong("StartTime")
        if (tag.contains("Fired")) fired = tag.getBoolean("Fired")
        if (tag.contains("EndX")) endX = tag.getFloat("EndX")
        if (tag.contains("EndY")) endY = tag.getFloat("EndY")
        if (tag.contains("EndZ")) endZ = tag.getFloat("EndZ")
        if (tag.contains("HitBlock")) hitBlock = tag.getBoolean("HitBlock")
        if (tag.contains("BeamWidth")) beamWidth = tag.getDouble("BeamWidth")
        if (tag.contains("Color")) beamColor = tag.getInt("Color") and 0xFFFFFF
    }

    override fun addAdditionalSaveData(tag: CompoundTag) {
        super.addAdditionalSaveData(tag)
        tag.putFloat("Damage", getDamage())
        tag.putFloat("HeadShot", getHeadShot())
        tag.putInt("Life", getLife())
        tag.putFloat("Power", power)
        tag.putLong("StartTime", startTime)
        tag.putBoolean("Fired", fired)
        tag.putFloat("EndX", endX)
        tag.putFloat("EndY", endY)
        tag.putFloat("EndZ", endZ)
        tag.putBoolean("HitBlock", hitBlock)
        if (widthValue >= 0) tag.putDouble("BeamWidth", beamWidth)
        tag.putInt("Color", beamColor)
    }

    companion object {
        // Compatibility for projectile and sword-wave callers.
        fun intersectBeam(bounds: AABB, start: Vec3, end: Vec3, radius: Double) =
            BeamCollision.intersectBeam(bounds, start, end, radius)

        fun intersectBeam(obb: OBB, start: Vec3, end: Vec3, radius: Double) =
            BeamCollision.intersectBeam(obb, start, end, radius)

        fun closestPoint(bounds: AABB, point: Vec3) = BeamCollision.closestPoint(bounds, point)

        private fun radiusForPower(power: Double): Double = 0.025 + 0.155 * sqrt(power.coerceIn(0.0, 1.0))

        @JvmField
        val POWER: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(LaserBeamEntity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        val START_TIME: EntityDataAccessor<Long> =
            SynchedEntityData.defineId(LaserBeamEntity::class.java, EntityDataSerializers.LONG)

        @JvmField
        val OWNER_ID: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(LaserBeamEntity::class.java, EntityDataSerializers.INT)

        @JvmField
        val END_X: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(LaserBeamEntity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        val END_Y: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(LaserBeamEntity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        val END_Z: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(LaserBeamEntity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        val LIFE: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(LaserBeamEntity::class.java, EntityDataSerializers.INT)

        @JvmField
        val HIT_BLOCK: EntityDataAccessor<Boolean> =
            SynchedEntityData.defineId(LaserBeamEntity::class.java, EntityDataSerializers.BOOLEAN)

        private val WIDTH = SynchedEntityData.defineId(LaserBeamEntity::class.java, EntityDataSerializers.FLOAT)
        private val COLOR = SynchedEntityData.defineId(LaserBeamEntity::class.java, EntityDataSerializers.INT)
    }
}
