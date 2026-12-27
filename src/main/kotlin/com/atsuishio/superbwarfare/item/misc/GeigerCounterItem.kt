package com.atsuishio.superbwarfare.item.misc

import com.atsuishio.superbwarfare.capability.living.RadiationCapability
import com.atsuishio.superbwarfare.init.ModSounds
import com.atsuishio.superbwarfare.init.RegistryName
import net.minecraft.ChatFormatting
import net.minecraft.network.chat.Component
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.InteractionResultHolder
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.TooltipFlag
import net.minecraft.world.level.Level
import kotlin.math.roundToInt

@RegistryName("geiger_counter")
open class GeigerCounterItem : Item(Properties().stacksTo(1)) {
    override fun appendHoverText(
        stack: ItemStack,
        context: TooltipContext,
        tooltipComponents: MutableList<Component>,
        isAdvanced: TooltipFlag
    ) {
        super.appendHoverText(stack, context, tooltipComponents, isAdvanced)
        tooltipComponents.add(Component.translatable("des.superbwarfare.geiger_counter").withStyle(ChatFormatting.GRAY))
    }

    override fun use(
        level: Level,
        player: Player,
        usedHand: InteractionHand
    ): InteractionResultHolder<ItemStack> {
        if (!level.isClientSide) {
            val stack = player.getItemInHand(usedHand)
            val dose = RadiationCapability.getDosage(player)
            player.displayClientMessage(
                Component.translatable(
                    "des.superbwarfare.geiger_counter.count",
                    player.displayName,
                    dose
                ).withStyle(doseTextColor(dose.roundToInt())), true
            )
            return InteractionResultHolder.success(stack)
        }

        return super.use(level, player, usedHand)
    }

    override fun interactLivingEntity(
        stack: ItemStack,
        player: Player,
        interactionTarget: LivingEntity,
        usedHand: InteractionHand
    ): InteractionResult {
        if (!player.level().isClientSide) {
            val dose = RadiationCapability.getDosage(interactionTarget)
            player.displayClientMessage(
                Component.translatable(
                    "des.superbwarfare.geiger_counter.count",
                    interactionTarget.displayName,
                    dose
                ).withStyle(doseTextColor(dose.roundToInt())), true
            )
            return InteractionResult.SUCCESS
        }

        return super.interactLivingEntity(stack, player, interactionTarget, usedHand)
    }

    private fun doseTextColor(dose: Int): ChatFormatting {
        return if (dose < 600) {
            ChatFormatting.GREEN
        } else if (dose < 2000) {
            ChatFormatting.YELLOW
        } else if (dose < 4000) {
            ChatFormatting.RED
        } else {
            ChatFormatting.DARK_RED
        }
    }

    override fun inventoryTick(stack: ItemStack, level: Level, entity: Entity, slot: Int, selected: Boolean) {
        if (!level.isClientSide || entity !is Player) return

        val chance = soundChance(RadiationCapability.getDosage(entity)) ?: return
        if (level.random.nextFloat() >= chance) return
        entity.playSound(ModSounds.GEIGER.get(), SOUND_VOLUME, SOUND_PITCH)
    }

    private fun soundChance(dosage: Float): Float? {
        if (dosage <= 0f || dosage > SOUND_STOP_DOSAGE) return null
        if (dosage >= SOUND_FASTEST_DOSAGE) return 1f
        val interval = SOUND_SLOWEST_INTERVAL -
                (SOUND_SLOWEST_INTERVAL - 1f) * dosage / SOUND_FASTEST_DOSAGE
        return 1f / interval
    }

    companion object {
        private const val SOUND_VOLUME = 0.5f
        private const val SOUND_PITCH = 1f

        /** 剂量达到该值后间隔不再缩短，保持 1 刻一次 */
        private const val SOUND_FASTEST_DOSAGE = 4000f

        /** 剂量超过该值后不再播放音效（恰好等于时仍按 1 刻一次播放） */
        private const val SOUND_STOP_DOSAGE = 8000f

        /** 剂量趋近于 0 时的期望播放间隔 */
        private const val SOUND_SLOWEST_INTERVAL = 100f
    }
}
