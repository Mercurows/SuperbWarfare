package com.atsuishio.superbwarfare.entity.vehicle

import com.atsuishio.superbwarfare.annotation.ExcludeBvrSync
import com.atsuishio.superbwarfare.client.animation.AnimationPlayType
import com.atsuishio.superbwarfare.entity.getValue
import com.atsuishio.superbwarfare.entity.setValue
import com.atsuishio.superbwarfare.entity.vehicle.base.SpArtilleryEntity
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleWeaponUtils
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import com.atsuishio.superbwarfare.physics.VehiclePhysicsUnits
import com.atsuishio.superbwarfare.tools.ParticleTool
import com.atsuishio.superbwarfare.tools.VectorTool
import com.atsuishio.superbwarfare.tools.angleTo
import net.minecraft.ChatFormatting
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.chat.Component
import net.minecraft.network.syncher.EntityDataAccessor
import net.minecraft.network.syncher.EntityDataSerializers
import net.minecraft.network.syncher.SynchedEntityData
import net.minecraft.server.level.ServerLevel
import net.minecraft.util.Mth
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3

open class Fh77bwEntity(type: EntityType<Fh77bwEntity>, world: Level) : SpArtilleryEntity(type, world) {
    private var wasClose = false
    private var wasOut = false
    private val stow = Fh77bwStow()
    open var close by CLOSE
    open var opened by OPENED
    open var out by OUT
    open var hoeUp by HOE_UP

    /** 原生物理托管时读取 Bullet 实时速度并换算为方块/tick，确保驻锄抬升、行军锁归位与停车开火校验生效。 */
    private fun currentMotionPerTick(): Vec3 =
        VehiclePhysics.currentVelocity(this)?.scale(1.0 / VehiclePhysicsUnits.TICKS_PER_SECOND) ?: deltaMovement

    /** The cab and steering wheel share the same interpolated joint sample, in radians. */
    fun getCabYaw(partialTicks: Float): Float =
        VehiclePhysics.renderState(this, partialTicks).chassis["cab"]?.yaw() ?: 0f

    override fun baseTick() {
        if (!level().isClientSide) {
            hoeUp = forwardInputDown || backInputDown || currentMotionPerTick().horizontalDistanceSqr() > 0.004
        }
        boneRuntime.fadePose("animation.fh_77bw.hoe_up", hoeUp, 20)
        if (!isWreck) updateTravelLock()
        super.baseTick()

        if (level().isClientSide) {
            val ctx = anim?.context ?: return
            if (close && !wasClose) {
                ctx.stopAnimation("animation.fh_77bw.open", 80)
            } else if (!close && wasClose) {
                ctx.playAnimation("animation.fh_77bw.open", AnimationPlayType.LOOP, 80)
            }

            if (out && !wasOut) {
                ctx.playAnimation("animation.fh_77bw.out", AnimationPlayType.LOOP, 80)
            } else if (!out && wasOut) {
                ctx.stopAnimation("animation.fh_77bw.out", 80)
            }

            wasClose = close
            wasOut = out
        }

        if (!lockTurret) {
            power = 0f
        }
    }

    private fun updateTravelLock() {
        val manned = getNthEntity(turretControllerSeatFor(0)) != null
        val moving = forwardInputDown || backInputDown || currentMotionPerTick().horizontalDistanceSqr() > 0.007
        val joint = VehiclePhysics.solvedArticulationState(this)
        val yaw = joint?.let { Mth.wrapDegrees(Math.toDegrees(it.turretYawRad.toDouble()).toFloat()) } ?: wrappedTurretYRot
        val pitch = joint?.let { Math.toDegrees(it.barrelPitchRad.toDouble()).toFloat() } ?: getTurretPitch(0)
        val locked = stow.updateLock(manned, moving, lockTurret, yaw, pitch)
        if (!level().isClientSide) lockTurret = locked
        if (!manned && lockTurret) {
            setTurretYaw(0, 0f)
            setTurretPitch(0, 0f)
        }
        if (level().isClientSide) return
        if (manned) {
            if (lookAngle.angleTo(getShootVec("Main", 1f)) > 25) opened = true
            close = opened
            if (opened) out = true
        } else {
            opened = false
            if (stow.returning || locked) {
                close = locked || (stow.lowering && Mth.abs(pitch) <= 0.5f)
                if (Mth.abs(yaw) < 25f) out = false
            }
        }
    }

    override fun aimUnmannedTurret() {
        if (!stow.returning) return super.aimUnmannedTurret()
        val turret = getTurret(0) ?: return
        VehicleWeaponUtils.aimTurretLocal(this, turret, 0f, 0f)
    }

    override fun holdsUnmannedTurretServo() = lockTurret || stow.returning || super.holdsUnmannedTurretServo()

    override fun beforeShoot(living: LivingEntity?, weaponName: String?) {
        val level = living?.level()
        if (level is ServerLevel && weaponName == "Main") {
            ParticleTool.spawnBigCannonMuzzleParticles(getShootVec("Main", 1f), getShootPos("Main", 1f), level, this)
        }
    }

    override fun turretYawSpeedFor(turret: com.atsuishio.superbwarfare.entity.vehicle.turret.VehicleTurretRuntime): Float =
        if (turret === getTurret(0) && lockTurret) 0f else super.turretYawSpeedFor(turret)

    override fun turretPitchSpeedFor(turret: com.atsuishio.superbwarfare.entity.vehicle.turret.VehicleTurretRuntime): Float =
        if (turret === getTurret(0) && lockTurret) 0f else super.turretPitchSpeedFor(turret)

    override val turretTurnXSpeed: Float
        get() = if (lockTurret) 0f else super.turretTurnXSpeed

    override val turretTurnYSpeed: Float
        get() = if (lockTurret) 0f else super.turretTurnYSpeed

    override val customTurretMinPitch: Float
        get() = if (lockTurret) 0f else stow.clearance(wrappedTurretYRot)

    override fun canShoot(living: LivingEntity?): Boolean {
        if (living == getNthEntity(1)) {
            if (VectorTool.calculateAngle(getUpVec(1f), Vec3(0.0, 1.0, 0.0)) > 1) {
                if (living is Player) {
                    living.displayClientMessage(
                        Component.translatable("tips.superbwarfare.fh77bw.body_tilted").withStyle(ChatFormatting.RED),
                        true
                    )
                }
                return false
            }
            if (currentMotionPerTick().lengthSqr() > 0.001) {
                if (living is Player) {
                    living.displayClientMessage(
                        Component.translatable("tips.superbwarfare.fh77bw.not_stopped").withStyle(ChatFormatting.RED),
                        true
                    )
                }
                return false
            }
        }
        return super.canShoot(living)
    }

    companion object {
        @JvmField
        @ExcludeBvrSync("Close")
        val CLOSE: EntityDataAccessor<Boolean> =
            SynchedEntityData.defineId(Fh77bwEntity::class.java, EntityDataSerializers.BOOLEAN)

        @JvmField
        @ExcludeBvrSync("Opened")
        val OPENED: EntityDataAccessor<Boolean> =
            SynchedEntityData.defineId(Fh77bwEntity::class.java, EntityDataSerializers.BOOLEAN)

        @JvmField
        @ExcludeBvrSync("Out")
        val OUT: EntityDataAccessor<Boolean> =
            SynchedEntityData.defineId(Fh77bwEntity::class.java, EntityDataSerializers.BOOLEAN)

        @JvmField
        @ExcludeBvrSync("HoeUp")
        val HOE_UP: EntityDataAccessor<Boolean> =
            SynchedEntityData.defineId(Fh77bwEntity::class.java, EntityDataSerializers.BOOLEAN)
    }

    override fun defineSynchedData(builder: SynchedEntityData.Builder) {
        super.defineSynchedData(builder)

        with(builder) {
            define(CLOSE, true)
            define(OPENED, false)
            define(OUT, false)
            define(HOE_UP, false)
        }
    }

    override fun addAdditionalSaveData(compound: CompoundTag) {
        super.addAdditionalSaveData(compound)
        compound.putBoolean("Close", close)
        compound.putBoolean("Opened", opened)
        compound.putBoolean("Out", out)
        compound.putBoolean("HoeUp", hoeUp)
    }

    override fun readAdditionalSaveData(compound: CompoundTag) {
        super.readAdditionalSaveData(compound)
        if (compound.contains("Close")) {
            close = compound.getBoolean("Close")
        }
        if (compound.contains("Opened")) {
            opened = compound.getBoolean("Opened")
        }
        if (compound.contains("Out")) {
            out = compound.getBoolean("Out")
        }
        if (compound.contains("HoeUp")) {
            hoeUp = compound.getBoolean("HoeUp")
        }
    }
}
