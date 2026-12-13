package com.atsuishio.superbwarfare.item.misc

import com.atsuishio.superbwarfare.entity.vehicle.ai.targeting.TargetingConfig
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.init.RegistryName
import com.atsuishio.superbwarfare.network.turret.TurretTargetingService
import com.atsuishio.superbwarfare.serialization.decodeFromCompoundTag
import com.atsuishio.superbwarfare.serialization.encodeToCompoundTag
import net.minecraft.ChatFormatting
import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.InteractionResult
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.TooltipFlag
import net.minecraft.core.component.DataComponents
import net.minecraft.world.item.component.CustomData

@RegistryName("turret_configurator")
open class TurretConfiguratorItem : Item(Properties().stacksTo(1)) {

    override fun appendHoverText(
        stack: ItemStack,
        context: TooltipContext,
        tooltip: MutableList<Component>,
        flag: TooltipFlag,
    ) {
        val config = readCopiedConfig(stack)
        if (config == null) {
            tooltip.add(
                Component.translatable("des.superbwarfare.turret_configurator.empty")
                    .withStyle(ChatFormatting.GRAY)
            )
            return
        }
        tooltip.add(
            Component.translatable("des.superbwarfare.turret_configurator.copied", config.groups.size)
                .withStyle(ChatFormatting.GOLD)
        )
        tooltip.add(
            Component.translatable("des.superbwarfare.turret_configurator.copied_hint")
                .withStyle(ChatFormatting.GRAY)
        )
    }

    companion object {
        const val COPIED_CONFIG_KEY = "CopiedTargetingConfig"

        @JvmStatic
        fun writeCopiedConfig(stack: ItemStack, config: TargetingConfig) {
            CustomData.update(DataComponents.CUSTOM_DATA, stack) {
                it.put(COPIED_CONFIG_KEY, encodeToCompoundTag(TargetingConfig.serializer(), config.deepCopy()))
            }
        }

        @JvmStatic
        fun readCopiedConfig(stack: ItemStack): TargetingConfig? {
            val tag = stack.get(DataComponents.CUSTOM_DATA)?.copyTag()?.getCompound(COPIED_CONFIG_KEY) ?: return null
            if (tag.isEmpty) return null
            return try {
                decodeFromCompoundTag(TargetingConfig.serializer(), tag)
            } catch (_: Throwable) {
                null
            }
        }

        @JvmStatic
        fun clearCopiedConfig(stack: ItemStack) {
            CustomData.update(DataComponents.CUSTOM_DATA, stack) { it.remove(COPIED_CONFIG_KEY) }
        }

        @JvmStatic
        fun handleTurretInteraction(
            tower: VehicleEntity,
            player: Player,
            stack: ItemStack,
            scopeId: String,
        ): InteractionResult {
            val automation = tower.automation ?: return InteractionResult.PASS
            if (!automation.allowConfigurator) return InteractionResult.PASS
            if (player.level().isClientSide) return InteractionResult.SUCCESS
            val serverPlayer = player as? ServerPlayer ?: return InteractionResult.SUCCESS
            if (player.isShiftKeyDown) {
                return applyCopiedConfig(tower, serverPlayer, stack, scopeId)
            }
            if (TurretTargetingService.open(serverPlayer, tower, scopeId)) return InteractionResult.SUCCESS
            serverPlayer.displayClientMessage(
                Component.translatable("tips.superbwarfare.turret_configurator.not_permitted")
                    .withStyle(ChatFormatting.RED),
                true
            )
            return InteractionResult.SUCCESS
        }

        @JvmStatic
        fun applyCopiedConfig(
            tower: VehicleEntity,
            player: ServerPlayer,
            stack: ItemStack,
            scopeId: String,
        ): InteractionResult {
            val automation = tower.automation ?: return InteractionResult.PASS
            if (!automation.allowConfigurator) return InteractionResult.PASS
            val config = readCopiedConfig(stack)
            if (config == null) {
                player.displayClientMessage(
                    Component.translatable("tips.superbwarfare.turret_configurator.empty")
                        .withStyle(ChatFormatting.YELLOW),
                    true
                )
                return InteractionResult.SUCCESS
            }
            val scope = TurretTargetingService.editableScope(player, tower, scopeId)
            if (scope == null) {
                player.displayClientMessage(
                    Component.translatable("tips.superbwarfare.turret_configurator.not_permitted")
                        .withStyle(ChatFormatting.RED),
                    true
                )
                return InteractionResult.SUCCESS
            }
            if (scope.isTargetingAvailable && !scope.isTargetingUnavailable && config == scope.targetingConfig) {
                player.displayClientMessage(
                    Component.translatable("tips.superbwarfare.turret_configurator.unchanged")
                        .withStyle(ChatFormatting.GRAY),
                    true
                )
                return InteractionResult.SUCCESS
            }
            if (!scope.applyTargeting(config)) {
                player.displayClientMessage(
                    Component.translatable("tips.superbwarfare.turret_configurator.invalid")
                        .withStyle(ChatFormatting.RED),
                    true
                )
                return InteractionResult.SUCCESS
            }
            TurretTargetingService.closeForScope(tower.uuid, scopeId)
            player.displayClientMessage(
                Component.translatable("tips.superbwarfare.turret_configurator.applied")
                    .withStyle(ChatFormatting.GREEN),
                true
            )
            return InteractionResult.SUCCESS
        }
    }
}
