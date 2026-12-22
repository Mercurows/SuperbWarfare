package com.atsuishio.superbwarfare.item.misc

import com.atsuishio.superbwarfare.capability.living.RadiationCapability
import com.atsuishio.superbwarfare.init.RegistryName
import com.atsuishio.superbwarfare.mobeffect.RadiationMobEffect
import net.minecraft.ChatFormatting
import net.minecraft.network.chat.Component
import net.minecraft.sounds.SoundEvents
import net.minecraft.sounds.SoundSource
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.InteractionResultHolder
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.TooltipFlag
import net.minecraft.world.item.UseAnim
import net.minecraft.world.level.Level

@RegistryName("rad_away")
open class RadAwayItem : Item(Properties().stacksTo(16)) {
    override fun appendHoverText(
        stack: ItemStack,
        level: Level?,
        tooltip: MutableList<Component>,
        flag: TooltipFlag
    ) {
        tooltip.add(Component.translatable("des.superbwarfare.rad_away_1").withStyle(ChatFormatting.GRAY))
        tooltip.add(Component.translatable("des.superbwarfare.rad_away_2").withStyle(ChatFormatting.GRAY))
    }

    override fun use(level: Level, player: Player, hand: InteractionHand): InteractionResultHolder<ItemStack> {
        val stack = player.getItemInHand(hand)
        if (RadiationCapability.getDosage(player) <= 0f) return InteractionResultHolder.fail(stack)

        player.startUsingItem(hand)
        return InteractionResultHolder.consume(stack)
    }

    override fun finishUsingItem(stack: ItemStack, level: Level, entity: LivingEntity): ItemStack {
        if (!level.isClientSide) reduceRadiationDose(stack, entity, entity)
        return super.finishUsingItem(stack, level, entity)
    }

    open fun reduceRadiationDose(stack: ItemStack, user: LivingEntity, target: LivingEntity, amount: Float = -500f) {
        RadiationMobEffect.reduceLevel(target)
        RadiationCapability.addDosage(target, amount)

        target.level().playSound(
            null,
            target.onPos,
            SoundEvents.HONEY_DRINK,
            SoundSource.PLAYERS,
            0.8f,
            1.2f
        )

        if (user is Player) {
            user.cooldowns.addCooldown(this, 20)
            if (user.isCreative) return
        }
        stack.shrink(1)
    }

    override fun getUseAnimation(stack: ItemStack): UseAnim = UseAnim.DRINK

    override fun getUseDuration(stack: ItemStack): Int = 20

    override fun interactLivingEntity(
        stack: ItemStack,
        player: Player,
        interactionTarget: LivingEntity,
        usedHand: InteractionHand
    ): InteractionResult {
        if (!player.isShiftKeyDown || player.isSpectator || interactionTarget === player) {
            return super.interactLivingEntity(stack, player, interactionTarget, usedHand)
        }
        if (!interactionTarget.isAlive || player.cooldowns.isOnCooldown(this)) return InteractionResult.FAIL

        if (!player.level().isClientSide) {
            if (RadiationCapability.getDosage(interactionTarget) <= 0f) return InteractionResult.FAIL
            reduceRadiationDose(stack, player, interactionTarget)
        }
        return InteractionResult.sidedSuccess(player.level().isClientSide)
    }
}
