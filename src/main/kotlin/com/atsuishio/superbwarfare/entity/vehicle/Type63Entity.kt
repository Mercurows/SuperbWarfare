package com.atsuishio.superbwarfare.entity.vehicle

import com.atsuishio.superbwarfare.data.gun.GunProp
import com.atsuishio.superbwarfare.entity.projectile.MediumRocketEntity
import com.atsuishio.superbwarfare.entity.projectile.projectileMassKg
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleVecUtils.calculateAngle
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleVecUtils.getSubmergedHeight
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleVecUtils.getXRotFromVector
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleVecUtils.getYRotFromVector
import com.atsuishio.superbwarfare.init.ModEntities
import com.atsuishio.superbwarfare.init.ModSerializers
import com.atsuishio.superbwarfare.init.ModSounds
import com.atsuishio.superbwarfare.init.ModTags
import com.atsuishio.superbwarfare.item.projectile.MediumRocketItem
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import com.atsuishio.superbwarfare.physics.VehiclePhysicsUnits
import com.atsuishio.superbwarfare.tools.OBB
import com.atsuishio.superbwarfare.tools.OBB.Companion.getLookingObb
import com.atsuishio.superbwarfare.tools.OBB.Companion.vector3dToVec3
import it.unimi.dsi.fastutil.ints.IntArrayList
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.syncher.EntityDataAccessor
import net.minecraft.network.syncher.EntityDataSerializers
import net.minecraft.network.syncher.SynchedEntityData
import net.minecraft.server.level.ServerLevel
import net.minecraft.sounds.SoundSource
import net.minecraft.util.Mth
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import org.joml.Math
import kotlin.math.abs

open class Type63Entity(type: EntityType<Type63Entity>, level: Level) : VehicleEntity(type, level) {

    private val allInteractives: List<OBB>
        get() = getOBBs().filter { it.part == OBB.Part.INTERACTIVE }

    val barrelObbs: List<OBB>
        get() = allInteractives.take(12)

    val pitchController: OBB get() = allInteractives[12]
    val yawController: OBB get() = allInteractives[13]
    val hoe1: OBB get() = allInteractives[14]
    val hoe2: OBB get() = allInteractives[15]

    private val handwheel = HandwheelControl()
    private var interactionTick: Double = 0.0
    var cooldown: Int = 0
    internal val handwheelYaw get() = entityData.get(TARGET_YAW)
    internal val handwheelPitch get() = entityData.get(TARGET_PITCH)

    override fun playerTouch(pPlayer: Player) {
        if (this.position().distanceTo(pPlayer.position()) > 1.4
            || pPlayer === this.getFirstPassenger()
            || pPlayer.position().y > position().y
            || !pPlayer.isShiftKeyDown
        ) return
        if (!this.level().isClientSide && pPlayer.y < this.y + this.bbHeight
            && pPlayer.y + pPlayer.bbHeight > this.y
        ) {
            val entitySize = (pPlayer.bbWidth * pPlayer.bbHeight).toDouble()
            val thisSize = (this.bbWidth * this.bbHeight).toDouble()
            val f = Math.min(entitySize / thisSize, 2.0)
            val pushVec = Vec3(
                pPlayer.position().vectorTo(this.position()).toVector3f()
            ).scale(0.5 * f * pPlayer.deltaMovement.length())
            if (VehiclePhysics.isManaged(this)) {
                val massKg = VehiclePhysicsUnits.massKg(this.mass).toDouble()
                VehiclePhysics.impulse(this, Vec3(pushVec.x, 0.0, pushVec.z).scale(22.0 * massKg))
            } else {
                this.deltaMovement = this.deltaMovement.add(pushVec)
                this.yRot = pPlayer.getYHeadRot()
            }
        }
    }

    override fun defineSynchedData(builder: SynchedEntityData.Builder) {
        super.defineSynchedData(builder)
        val list = IntArrayList()
        repeat(this.getContainerSize()) {
            list.add(-1)
        }

        with(builder) {
            define(TARGET_PITCH, 0f)
            define(TARGET_YAW, 0f)
            define(BODY_YAW, 0f)
            define(SHOOT_PITCH, 0f)
            define(SHOOT_YAW, 0f)
            define(LOADED_AMMO, list)
        }
    }

    override fun addAdditionalSaveData(compound: CompoundTag) {
        super.addAdditionalSaveData(compound)
        compound.putFloat("Pitch", handwheelPitch)
        compound.putFloat("Yaw", handwheelYaw)
    }

    public override fun readAdditionalSaveData(compound: CompoundTag) {
        super.readAdditionalSaveData(compound)
        handwheel.stop()
        val turret = mainTurretRuntime()
        turret?.restoreHandwheelAngles(compound)
        entityData.set(TARGET_PITCH, turret?.pitch ?: compound.getFloat("Pitch"))
        entityData.set(TARGET_YAW, turret?.yaw ?: compound.getFloat("Yaw"))
        setChanged()
    }

    override fun interact(player: Player, hand: InteractionHand): InteractionResult {
        val result = super.interact(player, hand)
        if (result != InteractionResult.PASS) return result

        val stack = player.mainHandItem
        val lookingObb = getLookingObb(player, player.entityInteractionRange())
        val level = this.level()

        if (stack.isEmpty) {
            if (player.isShiftKeyDown) {
                if (lookingObb === hoe1) {
                    if (level is ServerLevel) {
                        entityData.set(BODY_YAW, entityData.get(BODY_YAW) + 0.2f * interactionTick.toFloat())
                        interactionTick++
                        if (cooldown == 0) {
                            cooldown = 6
                        }
                    }
                    player.swing(InteractionHand.MAIN_HAND)
                }

                if (lookingObb === hoe2) {
                    if (level is ServerLevel) {
                        entityData.set(
                            BODY_YAW,
                            entityData.get(BODY_YAW) - 0.2f * interactionTick.toFloat()
                        )
                        interactionTick++
                        if (cooldown == 0) {
                            cooldown = 6
                        }
                    }
                    player.swing(InteractionHand.MAIN_HAND)
                }
            } else {
                // 取出炮弹
                player.swing(InteractionHand.MAIN_HAND)

                if (level is ServerLevel && cooldown == 0) {
                    for (i in barrelObbs.indices) {
                        if (lookingObb === barrelObbs[i] && !getItems()[i].isEmpty) {
                            player.addItem(getItems()[i].copyWithCount(1))
                            val vec3 = vector3dToVec3(barrelObbs[i].center)
                            level.playSound(
                                null,
                                vec3.x,
                                vec3.y,
                                vec3.z,
                                ModSounds.TYPE_63_RELOAD.get(),
                                SoundSource.PLAYERS,
                                1f,
                                random.nextFloat() * 0.1f + 0.9f
                            )
                            cooldown = 5
                            getItems()[i] = ItemStack.EMPTY
                            setChanged()
                        }
                    }
                }
            }

            if (lookingObb === yawController || lookingObb === pitchController) {
                if (level.isClientSide) {
                    com.atsuishio.superbwarfare.event.ClientEventHandler.activeHandwheel = id
                } else {
                    turnHandwheel(player, lookingObb === pitchController)
                }
                return InteractionResult.sidedSuccess(level.isClientSide)
            }
        }

        if (stack.item is MediumRocketItem) {
            for (i in barrelObbs.indices) {
                if (lookingObb === barrelObbs[i] && getItems()[i].isEmpty && level is ServerLevel && cooldown == 0) {
                    this.setItem(i, stack.copyWithCount(1))
                    if (!player.isCreative) {
                        stack.shrink(1)
                    }
                    val vec3 = vector3dToVec3(barrelObbs[i].center)
                    level.playSound(
                        null,
                        vec3.x,
                        vec3.y,
                        vec3.z,
                        ModSounds.TYPE_63_RELOAD.get(),
                        SoundSource.PLAYERS,
                        1f,
                        random.nextFloat() * 0.1f + 0.9f
                    )
                    cooldown = 5
                    setChanged()
                }
                player.swing(InteractionHand.MAIN_HAND)
            }
        }

        if (cooldown == 0 && (stack.`is`(ModTags.Items.TOOLS_CROWBAR) || stack.`is`(Items.FLINT_AND_STEEL))) {
            // 发射
            if (lookingAtBarrel(player)) {
                // 精准发射
                for (i in barrelObbs.indices) {
                    if (lookingObb === barrelObbs[i] && getItems()[i].item is MediumRocketItem) {
                        shoot(player, i)
                        getItems()[i] = ItemStack.EMPTY
                        setChanged()
                    }
                }

                player.swing(InteractionHand.MAIN_HAND)
            } else {
                // 顺序发射
                for (i in 0..11) {
                    if (getItems()[i].item is MediumRocketItem) {
                        shoot(player, i)
                        getItems()[i] = ItemStack.EMPTY
                        setChanged()

                        player.swing(InteractionHand.MAIN_HAND)
                        return InteractionResult.SUCCESS
                    }
                }
            }
        }

        return InteractionResult.FAIL
    }

    fun lookingAtBarrel(player: Player): Boolean {
        val lookingObb = getLookingObb(player, player.entityInteractionRange())

        for (i in 0..11) {
            if (lookingObb === barrelObbs[i]) {
                return true
            }
        }

        return false
    }

    internal fun lookingAtHandwheel(player: Player): Boolean {
        val hit = getLookingObb(player, player.entityInteractionRange())
        return hit === pitchController || hit === yawController
    }

    internal fun updateHandwheel(player: Player, held: Boolean) {
        if (!handwheel.ownedBy(player.id)) return
        if (!held || !player.isAlive || player.isSpectator || !player.mainHandItem.isEmpty) {
            stopHandwheel()
            return
        }
        val hit = getLookingObb(player, player.entityInteractionRange())
        if (hit !== pitchController && hit !== yawController) {
            stopHandwheel()
            return
        }
        turnHandwheel(player, hit === pitchController)
    }

    private fun turnHandwheel(player: Player, pitch: Boolean) {
        if (!handwheel.ownedBy(player.id) || pitch != handwheel.pitch) stopHandwheel()
        val delta = handwheel.step(player.id, pitch, player.isShiftKeyDown, level().gameTime)
        if (delta == 0f) return
        val key = if (pitch) TARGET_PITCH else TARGET_YAW
        val target = entityData.get(key) + delta * (mainTurretRuntime()?.traverseScale ?: 1f)
        entityData.set(key, if (pitch) Mth.clamp(target, -turretMaxPitch, -turretMinPitch)
            else Mth.clamp(target, -turretMaxYaw, -turretMinYaw))
        playHandwheelSound(vector3dToVec3((if (pitch) pitchController else yawController).center))
    }

    private fun stopHandwheel() {
        if (!handwheel.stop()) return
        // Discard accumulated servo lead so a blocked or lagging axis cannot keep chasing it.
        if (handwheel.pitch) entityData.set(TARGET_PITCH, getTurretPitch(0, 1f))
        else entityData.set(TARGET_YAW, getTurretYaw(0, 1f))
    }

    private fun playHandwheelSound(vec3: Vec3) {
        val level = this.level()
        if (level is ServerLevel) {
            if (cooldown <= 0) {
                cooldown = 6
                level.playSound(
                    null,
                    vec3.x,
                    vec3.y,
                    vec3.z,
                    ModSounds.HAND_WHEEL_ROT.get(),
                    SoundSource.PLAYERS,
                    1f,
                    random.nextFloat() * 0.05f + 0.975f
                )
            }
        }
    }

    fun shoot(player: Player?, i: Int) {
        val stack = getItems()[i]
        val item = stack.item

        if (item !is MediumRocketItem) {
            return
        }

        val gunData = getGunData(item.type.toString()) ?: return

        val shootVelocity = getProjectileVelocity(gunData)
        val shootSpread = getProjectileSpread(gunData)
        val shootGravity = getProjectileGravity(gunData)

        val obb = barrelObbs[i]
        val shootPos = vector3dToVec3(obb.center)

        val entityToSpawn = MediumRocketEntity(
            ModEntities.MEDIUM_ROCKET.get(),
            shootPos.x,
            shootPos.y,
            shootPos.z,
            level(),
            gunData.get(GunProp.DAMAGE).toFloat(),
            gunData.get(GunProp.EXPLOSION_RADIUS).toFloat(),
            gunData.get(GunProp.EXPLOSION_DAMAGE).toFloat(),
            0f,
            0,
            item.type,
            gunData.get(GunProp.SPREAD_AMOUNT),
            gunData.get(GunProp.SPREAD_ANGLE)
        )
        entityToSpawn.durability(gunData.get(GunProp.AP_DURABILITY))
        entityToSpawn.setCustomGravity(shootGravity)
        gunData.get(GunProp.PROJECTILE_MASS)?.let { entityToSpawn.projectileMassKg = it }
        entityToSpawn.owner = player
        entityToSpawn.sourceVehicleId = uuid

        val barrelVector = getBarrelVector(0, 1f)
        entityToSpawn.shoot(barrelVector.x, barrelVector.y, barrelVector.z, shootVelocity, shootSpread)
        level().addFreshEntity(entityToSpawn)

        val sound = gunData.get(GunProp.SOUND_INFO).fire3P
        if (sound != null) {
            level().playSound(
                null,
                shootPos.x,
                shootPos.y,
                shootPos.z,
                sound,
                SoundSource.PLAYERS,
                gunData.get(GunProp.SOUND_RADIUS).toFloat(),
                random.nextFloat() * 0.1f + 0.95f
            )
        }

        cooldown = 10

        gunData.shakePlayers(this)
    }

    override fun baseTick() {
        setTurretYawO(0, getTurretYaw(0))
        setTurretPitchO(0, getTurretPitch(0))
        leftWheelRotO = this.leftWheelRot
        rightWheelRotO = this.rightWheelRot

        super.baseTick()

        val physicsManaged = VehiclePhysics.isManaged(this)
        if (!physicsManaged) {
            val fluidFloat = 0.052 * getSubmergedHeight(this)
            this.setDeltaMovement(this.deltaMovement.add(0.0, fluidFloat, 0.0))

            if (this.onGround()) {
                val f0 = 0.35f + 0.5f * abs(90 - calculateAngle(this.deltaMovement, this.getViewVector(1f)).toFloat()) / 90
                this.setDeltaMovement(
                    this.deltaMovement
                        .add(this.getViewVector(1f).normalize().scale(0.05 * deltaMovement.dot(getViewVector(1f))))
                )
                this.setDeltaMovement(this.deltaMovement.multiply(f0.toDouble(), 0.99, f0.toDouble()))
            } else {
                this.setDeltaMovement(this.deltaMovement.multiply(0.99, 0.99, 0.99))
            }

            if (this.isInWater) {
                val f1 = (0.7f - (0.04f * Math.min(
                    getSubmergedHeight(this),
                    this.bbHeight.toDouble()
                )) + 0.08f * abs(
                    90 - calculateAngle(this.deltaMovement, this.getViewVector(1f)).toFloat()
                ) / 90).toFloat()
                this.deltaMovement = this.deltaMovement.add(
                    this.getViewVector(1f).normalize().scale(0.04 * deltaMovement.dot(getViewVector(1f)))
                )
                this.deltaMovement = this.deltaMovement.multiply(f1.toDouble(), 0.85, f1.toDouble())
            }
        }

        if (cooldown > 0) {
            cooldown--
        }

        interactionTick *= 0.94
        if (!level().isClientSide && handwheel.expired(level().gameTime)) stopHandwheel()

        if (level() is ServerLevel) {
            entityData.set(SHOOT_PITCH, getXRotFromVector(getBarrelVector(0, 1f)).toFloat())
            entityData.set(SHOOT_YAW, -getYRotFromVector(getBarrelVector(0, 1f)).toFloat())
        }

        val bodyYawStep = entityData.get(BODY_YAW) * 0.8f
        entityData.set(BODY_YAW, bodyYawStep)
        if (physicsManaged) {
            val linear = VehiclePhysics.currentVelocity(this)?.scale(0.05) ?: deltaMovement
            val s0 = linear.dot(this.getViewVector(1f))
            this.leftWheelRot = (this.leftWheelRot - 1.167 * s0).toFloat()
            this.rightWheelRot = (this.rightWheelRot - 1.167 * s0).toFloat()
            if (abs(bodyYawStep) > 0.005f) {
                VehiclePhysics.angularImpulse(this, Vec3(0.0, -Math.toRadians(bodyYawStep.toDouble()) * 10.0, 0.0))
            }
        } else {
            yRot += bodyYawStep
        }

        this.refreshDimensions()
    }

    override fun tickTurrets() {
        super.tickTurrets()
        if (level().isClientSide || isWreck || !VehiclePhysics.isManaged(this)) return
        val turret = mainTurretRuntime() ?: return
        // No seated gunner. Keep both local settings after the base tick clears unmanned aim.
        turret.holdHandwheelAngles(handwheelYaw, handwheelPitch)
    }

    override fun travel() {
        setTurretYaw(0, Mth.clamp(entityData.get(TARGET_YAW), -turretMaxYaw, -turretMinYaw))
        setTurretPitch(0, Mth.clamp(entityData.get(TARGET_PITCH), -turretMaxPitch, -turretMinPitch))

        val s0 = deltaMovement.dot(this.getViewVector(1f))

        this.leftWheelRot = (this.leftWheelRot - 1.167 * s0).toFloat()
        this.rightWheelRot = (this.rightWheelRot - 1.167 * s0).toFloat()
    }

    fun getShootPos(pPartialTicks: Float): Vec3 {
        val transform = getBarrelTransform(0, pPartialTicks)
        val rootPosition = transformPosition(transform, 0.0, 0.000625, -0.44625)
        return Vec3(rootPosition.x, rootPosition.y, rootPosition.z)
    }

    override var maxStackSize: Int = 1

    override fun canPlaceItem(slot: Int, stack: ItemStack): Boolean {
        return false
    }

    override fun setChanged() {
        super.setChanged()
        val list = arrayListOf<Int>()
        for (item in this.getItems()) {
            val i = item.item
            if (i is MediumRocketItem) {
                list.add(i.type.ordinal)
            } else {
                list.add(-1)
            }
        }
        this.entityData.set(LOADED_AMMO, list)
    }

    companion object {
        @JvmField
        val TARGET_PITCH: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(Type63Entity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        val TARGET_YAW: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(Type63Entity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        val BODY_YAW: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(Type63Entity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        val SHOOT_PITCH: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(Type63Entity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        val SHOOT_YAW: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(Type63Entity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        val LOADED_AMMO: EntityDataAccessor<List<Int>> = SynchedEntityData.defineId(
            Type63Entity::class.java,
            ModSerializers.INT_LIST_SERIALIZER.get()
        )
    }
}
