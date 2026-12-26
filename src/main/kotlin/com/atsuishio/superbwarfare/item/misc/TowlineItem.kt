package com.atsuishio.superbwarfare.item.misc

import com.atsuishio.superbwarfare.config.server.VehicleConfig
import com.atsuishio.superbwarfare.entity.misc.CatapultShuttleEntity
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.init.RegistryName
import com.atsuishio.superbwarfare.item.IVehicleInteract
import com.atsuishio.superbwarfare.tools.EntityFindUtil
import com.atsuishio.superbwarfare.tools.NBTTool
import com.atsuishio.superbwarfare.tools.getOrCreateTag
import com.atsuishio.superbwarfare.tools.tag
import net.minecraft.ChatFormatting
import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerLevel
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.entity.*
import net.minecraft.world.entity.decoration.HangingEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.TooltipFlag
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.neoforge.entity.PartEntity
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent

@RegistryName("towline")
open class TowlineItem : Item(Properties().stacksTo(1)), IVehicleInteract {
    override fun appendHoverText(
        stack: ItemStack,
        context: TooltipContext,
        tooltipComponents: MutableList<Component>,
        tooltipFlag: TooltipFlag
    ) {
        val tag = stack.tag
        val target = tag?.getString(TAG_TOW_TARGET)
        if (!target.isNullOrBlank()) {
            tooltipComponents.add(
                Component.translatable("des.superbwarfare.towline.target_selected")
                    .withStyle(ChatFormatting.GOLD)
            )
        } else {
            tooltipComponents.add(
                Component.translatable("des.superbwarfare.towline.hint")
                    .withStyle(ChatFormatting.GRAY)
            )
        }
    }

    override fun onInteractVehicle(
        vehicle: VehicleEntity,
        stack: ItemStack,
        player: Player,
        hand: InteractionHand
    ): InteractionResult? {
        if (player.level().isClientSide) return InteractionResult.SUCCESS

        val tag = stack.getOrCreateTag()
        val existingTarget = tag.getString(TAG_TOW_TARGET)

        // Shift+right-click: clear towing / clear stored target
        if (player.isShiftKeyDown) {
            val towedBy = vehicle.towedByUUID
            val towing = vehicle.towingUUID

            if (towedBy.isNotBlank() || towing.isNotBlank()) {
                vehicle.clearTowingInfo()

                player.displayClientMessage(
                    Component.translatable("tips.superbwarfare.towline.unlinked")
                        .withStyle(ChatFormatting.YELLOW),
                    true
                )
                player.playSound(SoundEvents.CHAIN_BREAK, 1.0f, 1.0f)
            }

            // Also clear stored target if present
            if (existingTarget.isNotBlank()) {
                clearTowTargetTag(stack)
                player.displayClientMessage(
                    Component.translatable("tips.superbwarfare.towline.selection_cleared")
                        .withStyle(ChatFormatting.GRAY),
                    true
                )
            }

            return InteractionResult.SUCCESS
        }

        if (existingTarget.isBlank()) {
            // First click: select the towing vehicle
            tag.putString(TAG_TOW_TARGET, vehicle.stringUUID)
            NBTTool.saveTag(stack, tag)
            player.displayClientMessage(
                Component.translatable(
                    "tips.superbwarfare.towline.select_towing",
                    vehicle.displayName
                ).withStyle(ChatFormatting.GREEN),
                true
            )
            player.playSound(SoundEvents.UI_CARTOGRAPHY_TABLE_TAKE_RESULT, 1.0f, 1.0f)
            return InteractionResult.SUCCESS
        }

    override fun interactLivingEntity(
        stack: ItemStack, player: Player, interactionTarget: LivingEntity, hand: InteractionHand
    ) = interact(stack, player, interactionTarget)

    private fun interact(stack: ItemStack, player: Player, target: Entity): InteractionResult {
        val level = player.level() as? ServerLevel ?: return InteractionResult.SUCCESS
        val registry = TowRegistry.get(level)
        val tag = stack.orCreateTag
        val selected = tag.getString(TAG_TOW_TARGET)
        val previous = selections.remove(player)
        clear(stack)

        fun result(key: String, vararg args: Any, success: Boolean = false): InteractionResult {
            player.displayClientMessage(Component.translatable("tips.superbwarfare.towline.$key", *args)
                .withStyle(if (success) ChatFormatting.GREEN else ChatFormatting.RED), true)
            return if (success) InteractionResult.SUCCESS else InteractionResult.FAIL
        }

        if (!target.isAlive || target.level() !== level || player.isSpectator ||
            target is VehicleEntity && target.locked) return result("target_lost")
        val anchor = TowAnchor.select(player, target) ?: return result("target_lost")
        if (player.isShiftKeyDown) {
            if (!registry.busy(target.uuid)) return result("selection_cleared", success = true)
            registry.clear(level, target.uuid)
            player.playSound(SoundEvents.CHAIN_BREAK, 1f, 1f)
            return result("unlinked", success = true)
        }

        val dimension = level.dimension().location().toString()
        if (selected.isBlank()) {
            if (target !is VehicleEntity) return InteractionResult.PASS
            if (target.towedByUUID.isNotBlank() || registry.incoming(target.uuid)) return result("already_linked")
            selections[player] = Selection(target.uuid, dimension, anchor)
            stack.orCreateTag.apply {
                putString(TAG_TOW_TARGET, target.stringUUID)
                putString("TowDimension", dimension)
                put("TowAnchor", anchor.save())
                putInt("TowEntityId", target.id)
            }
            player.playSound(SoundEvents.UI_CARTOGRAPHY_TABLE_TAKE_RESULT, 1f, 1f)
            return result("select_towing", target.displayName, success = true)
        }
        // 物品 NBT 仅供预览，实际挂点以服务端首次命中为准
        if (previous == null || previous.dimension != dimension || selected != previous.id.toString())
            return result("target_lost")
        val first = level.getEntity(previous.id) as? VehicleEntity ?: return result("target_lost")
        if (first === target) return result("same_entity")
        if (!first.isAlive || first.locked || target is Player && (target.isCreative || target.isSpectator) ||
            VehicleConfig.inConfigList(target.type, VehicleConfig.TOW_BLACK_LIST.get())) return result("target_lost")
        if (first.towedByUUID.isNotBlank() || registry.incoming(first.uuid) || registry.busy(target.uuid) ||
            target is VehicleEntity && target.towedByUUID.isNotBlank() ||
            target.persistentData.contains(CatapultShuttleEntity.TOWED_BY_SHUTTLE_TAG_KEY)) return result("already_linked")
        val d = previous.anchor.world(first).distanceTo(anchor.world(target))
        val max = VehicleConfig.TOW_MAX_DISTANCE.get()
        val limit = VehicleConfig.TOW_BREAK_DISTANCE.get().takeIf { it > 0 }?.coerceAtMost(max) ?: max
        if (!d.isFinite() || d > limit) return result("too_far", String.format("%.1f", d), limit)
        registry.connect(level, first, target, previous.anchor, anchor, TowAnchor.length(d))
        player.playSound(SoundEvents.CHAIN_PLACE, 1f, 1f)
        return result("linked", first.displayName, target.displayName, success = true)
    }

    override fun inventoryTick(stack: ItemStack, level: Level, entity: Entity, slotId: Int, isSelected: Boolean) {
        if (level.isClientSide || entity !is Player || stack.tag?.contains(TAG_TOW_TARGET) != true) return
        val selection = selections[entity]
        if (selection == null || selection.dimension != level.dimension().location().toString() ||
            selection.id.toString() != stack.tag?.getString(TAG_TOW_TARGET)) clear(stack)
    }

    private fun clear(stack: ItemStack) {
        val tag = stack.tag ?: return
        tag.remove(TAG_TOW_TARGET)
        tag.remove("TowDimension")
        tag.remove("TowAnchor")
        tag.remove("TowEntityId")
        if (tag.isEmpty) stack.tag = null
    }

    @EventBusSubscriber
    companion object {
        const val TAG_TOW_TARGET = "TowTarget"
        private val selections = WeakHashMap<Player, Selection>()

        @SubscribeEvent
        fun onEntityInteract(event: PlayerInteractEvent.EntityInteract) {
            val item = event.itemStack.item as? TowlineItem ?: return
            val raw = event.target
            val target = if (raw is PartEntity<*>) raw.parent else raw
            if (target is VehicleEntity || target is Display || target is HangingEntity ||
                target is AreaEffectCloud || target is LightningBolt || target is CatapultShuttleEntity) return
            if (!event.entity.isShiftKeyDown && event.itemStack.tag?.contains(TAG_TOW_TARGET) != true) return
            event.isCanceled = true
            event.cancellationResult = item.interact(event.itemStack, event.entity, target)
        }
    }
}
