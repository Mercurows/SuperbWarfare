package com.atsuishio.superbwarfare.entity.vehicle

import com.atsuishio.superbwarfare.entity.getValue
import com.atsuishio.superbwarfare.entity.setValue
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.entity.vehicle.model.SyncedBonePose
import com.atsuishio.superbwarfare.entity.vehicle.model.VehicleBoneRuntime
import com.atsuishio.superbwarfare.entity.vehicle.model.VehicleSkeleton
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.syncher.EntityDataAccessor
import net.minecraft.network.syncher.EntityDataSerializers
import net.minecraft.network.syncher.SynchedEntityData
import net.minecraft.server.level.ServerLevel
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.DyeItem
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.level.Level
import org.joml.Quaternionf
import org.joml.Vector3f

open class AirSheepEntity(type: EntityType<AirSheepEntity>, world: Level) : VehicleEntity(type, world) {
    companion object {
        private val BASKET_BONES = setOf("move_basket")
        private val BASKET_OFFSET = SynchedEntityData.defineId(AirSheepEntity::class.java, EntityDataSerializers.VECTOR3)
        private val BASKET_ROTATION = SynchedEntityData.defineId(AirSheepEntity::class.java, EntityDataSerializers.QUATERNION)
        @JvmField
        val COLOR_ID: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(AirSheepEntity::class.java, EntityDataSerializers.INT)

        /** Maps dye color ID to wool item, mirroring vanilla [net.minecraft.world.entity.animal.Sheep.ITEM_BY_DYE] */
        private val WOOL_BY_DYE_COLOR = arrayOf(
            Items.WHITE_WOOL, Items.ORANGE_WOOL, Items.MAGENTA_WOOL, Items.LIGHT_BLUE_WOOL,
            Items.YELLOW_WOOL, Items.LIME_WOOL, Items.PINK_WOOL, Items.GRAY_WOOL,
            Items.LIGHT_GRAY_WOOL, Items.CYAN_WOOL, Items.PURPLE_WOOL, Items.BLUE_WOOL,
            Items.BROWN_WOOL, Items.GREEN_WOOL, Items.RED_WOOL, Items.BLACK_WOOL
        )
    }

    override fun defineSynchedData(builder: SynchedEntityData.Builder) {
        super.defineSynchedData(builder)
        builder.define(COLOR_ID, 0)
        builder.define(BASKET_OFFSET, Vector3f())
        builder.define(BASKET_ROTATION, Quaternionf())
    }

    internal override val movingHullBones get() = BASKET_BONES
    private val suspension = if (world.isClientSide) null else AirSheepBasket()
    private val lastOffset = Vector3f()
    private val offset = Vector3f()
    private val lastRotation = Quaternionf()
    private val basketRotation = Quaternionf()

    internal override fun tickMovingHull() {
        lastOffset.set(offset)
        lastRotation.set(basketRotation)
        suspension?.let {
            it.step(VehicleBoneRuntime.modelToWorld(this, 1f))
            val c = it.center
            entityData.set(BASKET_OFFSET, Vector3f(c.x.toFloat(), (c.y - AirSheepBasket.RIM_Y).toFloat(), c.z.toFloat()))
            entityData.set(BASKET_ROTATION, Quaternionf(it.rotation))
        }
        offset.set(entityData.get(BASKET_OFFSET))
        basketRotation.set(entityData.get(BASKET_ROTATION))
    }

    internal fun basketOffset(t: Float) = lastOffset.lerp(offset, t, Vector3f())
    internal fun basketOrientation(t: Float) = lastRotation.slerp(basketRotation, t, Quaternionf())

    internal override fun poseMovingHull(model: VehicleSkeleton, partialTick: Float) {
        val p = basketOffset(partialTick)
        val q = basketOrientation(partialTick)
        model.setBoneLocalPose("move_basket", SyncedBonePose(
            "move_basket", p.x.toDouble(), p.y.toDouble(), p.z.toDouble(),
            q.x.toDouble(), q.y.toDouble(), q.z.toDouble(), q.w.toDouble(), 1.0, 1.0, 1.0
        ))
    }

    var colorId by COLOR_ID

    override fun addAdditionalSaveData(compound: CompoundTag) {
        super.addAdditionalSaveData(compound)
        compound.putInt("ColorId", colorId)
    }

    public override fun readAdditionalSaveData(compound: CompoundTag) {
        super.readAdditionalSaveData(compound)
        colorId = compound.getInt("ColorId")
    }

    override fun interact(player: Player, hand: InteractionHand): InteractionResult {
        val stack = player.mainHandItem
        if (stack.item is DyeItem) {
            if (customName != null && customName!!.string == "jeb_") return InteractionResult.PASS
            val stackColor = (stack.item as DyeItem).dyeColor.id

            if (colorId == stackColor) {
                return super.interact(player, hand)
            }

            colorId = stackColor

            if (!player.isCreative) {
                stack.shrink(1)
            }
            this.level().playSound(null, this, SoundEvents.BONE_MEAL_USE, this.soundSource, 1f, 1f)
            return InteractionResult.sidedSuccess(this.level().isClientSide())
        }
        return super.interact(player, hand)
    }

    override fun destroy() {
        val level = this.level()
        if (level is ServerLevel) {
            val x = this.x
            val y = this.y
            val z = this.z
            level.explode(null, x, y, z, 0f, Level.ExplosionInteraction.NONE)

            // Drop raw mutton and color-matched wool (mirrors vanilla Sheep drops)
            val woolItem = WOOL_BY_DYE_COLOR.getOrElse(colorId) { Items.WHITE_WOOL }
            val mutton = ItemEntity(level, x, (y + 1), z, ItemStack(Items.MUTTON))
            val wool = ItemEntity(level, x, (y + 1), z, ItemStack(woolItem))
            val boat = ItemEntity(level, x, (y + 1), z, ItemStack(Items.OAK_BOAT))

            mutton.setPickUpDelay(10)
            wool.setPickUpDelay(10)

            boat.setPickUpDelay(10)

            level.addFreshEntity(mutton)
            level.addFreshEntity(wool)
            level.addFreshEntity(boat)
        }
        super.destroy()
        this.discard()
    }
}
