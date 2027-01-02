package com.atsuishio.superbwarfare.entity.vehicle

import com.atsuishio.superbwarfare.physics.VehiclePhysics

import com.atsuishio.superbwarfare.data.gun.GunProp
import com.atsuishio.superbwarfare.entity.projectile.projectileMassKg
import com.atsuishio.superbwarfare.entity.getValue
import com.atsuishio.superbwarfare.entity.setValue
import com.atsuishio.superbwarfare.entity.vehicle.base.ArtilleryEntity
import com.atsuishio.superbwarfare.init.ModEntities
import com.atsuishio.superbwarfare.init.ModItems
import com.atsuishio.superbwarfare.init.ModTags
import com.atsuishio.superbwarfare.item.misc.ArtilleryIndicatorItem
import com.atsuishio.superbwarfare.item.misc.MonitorItem
import com.atsuishio.superbwarfare.item.projectile.MortarShellItem
import com.atsuishio.superbwarfare.network.message.receive.VehicleShootClientMessage
import com.atsuishio.superbwarfare.tools.*
import com.atsuishio.superbwarfare.tools.FormatTool.format0D
import net.minecraft.ChatFormatting
import net.minecraft.commands.arguments.EntityAnchorArgument
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.syncher.EntityDataAccessor
import net.minecraft.network.syncher.EntityDataSerializers
import net.minecraft.network.syncher.SynchedEntityData
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.sounds.SoundEvents
import net.minecraft.sounds.SoundSource
import net.minecraft.util.Mth
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import net.neoforged.neoforge.items.ItemHandlerHelper
import org.joml.Matrix4d
import org.joml.Vector3d
import kotlin.math.atan2

open class MortarEntity(type: EntityType<MortarEntity>, level: Level) : ArtilleryEntity(type, level) {
    open var shooter: LivingEntity? = null
    var intelligent by INTELLIGENT
    var targetYaw by TARGET_YAW

    override val turretMinPitch: Float
        get() = if (super.turretMinPitch != 0f || super.turretMaxPitch != 0f) super.turretMinPitch else 20f

    override val turretMaxPitch: Float
        get() = if (super.turretMinPitch != 0f || super.turretMaxPitch != 0f) super.turretMaxPitch else 89f

    constructor(level: Level, yRot: Float) : this(ModEntities.MORTAR.get(), level) {
        this.yRot = yRot
        this.entityData.set(TARGET_YAW, yRot)
    }

    constructor(level: Level, entity: Entity) : this(ModEntities.MORTAR.get(), level) {
        this.entityData.set(TARGET_YAW, adjustTurretYawFromVector(entity))
    }

    override fun defineSynchedData(builder: SynchedEntityData.Builder) {
        super.defineSynchedData(builder)
        with(builder) {
            define(INTELLIGENT, false)
            define(TARGET_YAW, 0f)
            define(FIRE_TIME, 0)
            define(NEED_RESET_TARGET, true)
        }
    }

    override fun addAdditionalSaveData(compound: CompoundTag) {
        super.addAdditionalSaveData(compound)
        compound.putFloat("TargetYaw", this.entityData.get(TARGET_YAW))
        compound.putBoolean("Intelligent", this.entityData.get(INTELLIGENT))
    }

    public override fun readAdditionalSaveData(compound: CompoundTag) {
        super.readAdditionalSaveData(compound)
        if (compound.contains("TargetYaw")) {
            this.entityData.set(TARGET_YAW, compound.getFloat("TargetYaw"))
        }
        if (compound.contains("Intelligent")) {
            this.entityData.set(INTELLIGENT, compound.getBoolean("Intelligent"))
        }
    }

    override fun vehicleShoot(living: LivingEntity?, weaponName: String, targetPos: Vec3?) {
        if (this.getItems().first().item !is MortarShellItem) return
        val gunData = getGunData(weaponName) ?: return
        if (entityData.get(FIRE_TIME) != 0) return
        val soundInfo = gunData.get(GunProp.SOUND_INFO)

        this.shooter = living
        this.entityData.set(FIRE_TIME, 25)

        if (!this.level().isClientSide()) {
            this.level().playSound(
                null,
                this.x,
                this.y,
                this.z,
                soundInfo.vehicleReload,
                SoundSource.PLAYERS,
                1f,
                1f
            )
        }

        val level = this.level()
        if (level is ServerLevel) {
            if (soundInfo.fire3P != null) {
                SoundTool.playDistantSound(
                    level,
                    soundInfo.fire3P!!,
                    position(),
                    (0.25f * gunData.get(GunProp.SOUND_RADIUS)).toFloat(),
                    random.nextFloat() * 0.1f + 1,
                    null
                )
            }
            if (soundInfo.fire3PFar != null) {
                SoundTool.playDistantSound(
                    level,
                    soundInfo.fire3PFar!!,
                    position(),
                    gunData.get(GunProp.SOUND_RADIUS).toFloat(),
                    random.nextFloat() * 0.1f + 1,
                    null
                )
            }
            if (shooter != null) {
                // 这里只是开始装填，炮弹要等 FIRE_TIME 归零前的 baseTick 里才真正出膛，
                // 因此只让客户端播放装填动画，不派发开火事件（否则装填时就会错误地产生枪口闪光）。
                // 真实发射的闪光由 MortarShellEntity 加入世界时的发射闪光负责。
                sendPacketToAll(
                    VehicleShootClientMessage(
                        shooter!!.uuid,
                        this.getUUID(),
                        0,
                        weaponName,
                        animationOnly = true,
                        animationName = gunData.get(GunProp.ANIMATIONS).fireName(0)
                    )
                )
            }
        }
    }

    fun adjustTurretYawFromVector(entity: Entity): Float {
        if (isWreck) return 0f
        val turret = turretRuntime("main")?: return 0f

        val targetVec = entity.lookAngle.multiply(1.0, 0.0, 1.0).normalize()

        val mount = getTurretMountTransformById(turret.def.id, 1f)
        mount.setTranslation(0.0, 0.0, 0.0)
        val local = Matrix4d(mount).invert().transformDirection(
            Vector3d(targetVec.x, targetVec.y, targetVec.z)
        )
        val targetYaw = Math.toDegrees(atan2(local.x, local.z)).toFloat()

        return targetYaw
    }

    override fun interact(player: Player, hand: InteractionHand): InteractionResult {
        val result = super.interact(player, hand)
        if (result != InteractionResult.PASS) return result

        val stack = player.mainHandItem
        val mainHandItem = stack.item

        if (mainHandItem is ArtilleryIndicatorItem && this.entityData.get(INTELLIGENT)) {
            return mainHandItem.bind(stack, player, this)
        }

        if (mainHandItem is MonitorItem && !this.entityData.get(INTELLIGENT)) {
            entityData.set(INTELLIGENT, true)
            if (player is ServerPlayer) {
                player.level()
                    .playSound(null, player.onPos, SoundEvents.ARROW_HIT_PLAYER, SoundSource.PLAYERS, 0.5f, 1f)
            }
            if (!player.isCreative) {
                stack.shrink(1)
            }
            return InteractionResult.SUCCESS
        }

        if (stack.`is`(ModTags.Items.TOOLS_CROWBAR)) {
            if (this.getItems()
                    .first().item is MortarShellItem && this.entityData.get(FIRE_TIME) == 0 && level() is ServerLevel
            ) {
                vehicleShoot(player, "Main", targetPos.center)
            }
            return InteractionResult.SUCCESS
        }

        if (mainHandItem is MortarShellItem && !player.isShiftKeyDown && this.entityData.get(FIRE_TIME) == 0
            && this.getItems().first().isEmpty
        ) {
            this.getItems()[0] = stack.copyWithCount(1)
            if (!player.isCreative) {
                stack.shrink(1)
            }
            vehicleShoot(player, "Main", targetPos.center)
            entityData.set(NEED_RESET_TARGET, false)
            return InteractionResult.SUCCESS
        }

        if (player.mainHandItem.item === ModItems.FIRING_PARAMETERS.get()) {
            setTarget(player.mainHandItem, player, "Main")
        }
        if (player.offhandItem.item === ModItems.FIRING_PARAMETERS.get()) {
            setTarget(player.offhandItem, player, "Main")
        }

        if (player.isShiftKeyDown) {
            lockTurret = true
            targetYaw = adjustTurretYawFromVector(player)
        }

        return InteractionResult.FAIL
    }

    override fun onCrowbarInteract(
        stack: ItemStack,
        player: Player,
        hand: InteractionHand
    ): InteractionResult? {
        if (!player.isShiftKeyDown) {
            if (this.getItems()[0].item is MortarShellItem && this.entityData.get(FIRE_TIME) == 0 && level() is ServerLevel) {
                vehicleShoot(player, "Main", targetPos.center)
            }
            return InteractionResult.SUCCESS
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
    }

    override fun getRetrieveItems(): MutableList<ItemStack> {
        val list = mutableListOf<ItemStack>()

        list.add(ItemStack(ModItems.MORTAR_DEPLOYER.get()))
        if (entityData.get(INTELLIGENT)) {
            list.add(ItemStack(ModItems.MONITOR.get()))
        }

        if (getItems().first() != ItemStack.EMPTY) {
            list.add(getItems().first())
        }

        return list
    }

    override fun baseTick() {
        super.baseTick()
        if (entityData.get(FIRE_TIME) > 0) {
            entityData.set(FIRE_TIME, entityData.get(FIRE_TIME) - 1)
        }

        if (entityData.get(FIRE_TIME) == 5 && this.getItems().first().item is MortarShellItem) {
            val level = this.level()
            val gunData = getGunData("Main")
            if (level is ServerLevel && gunData != null) {

                val shootVec = getShootVec("Main", 1f)
                val shootPos = getShootPos("Main", 1f)

                val entityToSpawn = MortarShellItem.createShell(
                    shooter,
                    level,
                    this.getItems().first(),
                    getProjectileGravity("Main"),
                    gunData.get(GunProp.DAMAGE).toFloat(),
                    gunData.get(GunProp.EXPLOSION_DAMAGE).toFloat(),
                    gunData.get(GunProp.EXPLOSION_RADIUS).toFloat()
                )
                entityToSpawn.setPos(shootPos.x, shootPos.y, shootPos.z)
                entityToSpawn.shoot(
                    shootVec.x,
                    shootVec.y,
                    shootVec.z,
                    getProjectileVelocity("Main"),
                    getProjectileSpread("Main")
                )
                entityToSpawn.setLife(gunData.get(GunProp.PROJECTILE_LIFE))
                gunData.get(GunProp.PROJECTILE_MASS)?.let { entityToSpawn.projectileMassKg = it }
                entityToSpawn.setNoHitTicks(gunData.get(GunProp.NO_HIT_TICKS))
                entityToSpawn.setSafeTicks(gunData.get(GunProp.SAFE_TICKS))
                level.addFreshEntity(entityToSpawn)

                ParticleTool.spawnMediumCannonMuzzleParticles(
                    shootVec,
                    Vec3(shootPos.x, shootPos.y, shootPos.z),
                    level,
                    this
                )

                this.clearContent()

                if (this.entityData.get(INTELLIGENT) && entityData.get(NEED_RESET_TARGET)) {
                    this.resetTarget("Main")
                }

                entityData.set(NEED_RESET_TARGET, true)

                gunData.shakePlayers(this)
            }
        }

        if (!VehiclePhysics.isManaged(this)) {
            var f = 0.98f
            if (this.onGround()) {
                val pos = this.blockPosBelowThatAffectsMyMovement
                f = this.level().getBlockState(pos).getFriction(this.level(), pos, this) * 0.98f
            }

            this.deltaMovement = this.deltaMovement.multiply(f.toDouble(), 0.98, f.toDouble())
            if (this.onGround()) {
                this.deltaMovement = this.deltaMovement.multiply(1.0, -0.9, 1.0)
            }
        }

        turn()
    }

    fun turn() {
        if (isWreck) return
        if (!lockTurret) return
        val turret = turretRuntime("main")?: return
        val diffY = Mth.wrapDegrees(targetYaw - turret.yaw)
        if (!level().isClientSide && VehiclePhysics.usesPhysicalTurret(this)) {
            if (kotlin.math.abs(diffY) > 0.05f) {
                val holdPitch = if (turret.servoTargetActive) turret.servoTargetPitch else turret.pitch
                aimPhysicalTurret(turret, targetYaw, holdPitch, null)
            }
            return
        }
        val ySpeed = turret.yawSpeed

        val (yawLow, yawHigh) = turretYawRangeFor(turret)
        turret.yaw = Mth.clamp(turret.yaw + Mth.clamp(0.25f * diffY, -ySpeed, ySpeed), yawLow, yawHigh)
    }

    override fun destroy() {
        val level = this.level()
        if (level is ServerLevel) {
            val x = this.x
            val y = this.y
            val z = this.z
            level.explode(null, x, y, z, 0f, Level.ExplosionInteraction.NONE)
            val mortar = ItemEntity(level, x, (y + 1), z, ItemStack(ModItems.MORTAR_DEPLOYER.get()))
            mortar.setPickUpDelay(10)
            level.addFreshEntity(mortar)
            if (entityData.get(INTELLIGENT)) {
                val monitor = ItemEntity(level, x, (y + 1), z, ItemStack(ModItems.MONITOR.get()))
                monitor.setPickUpDelay(10)
                level.addFreshEntity(monitor)
            }
        }
        super.destroy()
        discard()
    }

    override var maxStackSize = 1

    override fun setChanged() {
        super.setChanged()
        if (!entityData.get(INTELLIGENT)) {
            vehicleShoot(null, "Main", targetPos.center)
        }
    }

    override fun getPickResult(): ItemStack? {
        return ItemStack(ModItems.MORTAR_DEPLOYER.get())
    }

    override fun canPlaceItem(slot: Int, stack: ItemStack): Boolean {
        return super.canPlaceItem(slot, stack) && this.entityData.get(FIRE_TIME) == 0 && stack.item is MortarShellItem
    }

    override fun canBind(): Boolean {
        return this.entityData.get(INTELLIGENT)
    }

    override fun showMortarInfoOverlay(): Boolean = true

    companion object {
        @JvmField
        val FIRE_TIME: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(MortarEntity::class.java, EntityDataSerializers.INT)

        @JvmField
        val TARGET_YAW: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(MortarEntity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        val INTELLIGENT: EntityDataAccessor<Boolean> =
            SynchedEntityData.defineId(MortarEntity::class.java, EntityDataSerializers.BOOLEAN)

        @JvmField
        val NEED_RESET_TARGET: EntityDataAccessor<Boolean> =
            SynchedEntityData.defineId(MortarEntity::class.java, EntityDataSerializers.BOOLEAN)
    }
}