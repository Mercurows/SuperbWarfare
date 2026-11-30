package com.atsuishio.superbwarfare.item.misc

import com.atsuishio.superbwarfare.entity.vehicle.base.RCEntity
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.entity.vehicle.remote.RemoteControl
import com.atsuishio.superbwarfare.init.RegistryName
import com.atsuishio.superbwarfare.world.saveddata.RemoteBindingData
import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.InteractionResultHolder
import net.minecraft.world.entity.EquipmentSlotGroup
import net.minecraft.world.entity.ai.attributes.AttributeModifier
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.component.ItemAttributeModifiers
import net.minecraft.world.level.Level
import net.minecraft.core.component.DataComponents
import net.minecraft.world.item.component.CustomData
import java.util.UUID

@RegistryName("monitor")
open class MonitorItem : Item(Properties().stacksTo(1)) {
    open fun bindTo(vehicle: RCEntity, player: Player, hand: InteractionHand): InteractionResult {
        val stack = player.getItemInHand(hand)
        if (stack.item !== this || player.isSpectator || player.distanceToSqr(vehicle) > 36.0) return InteractionResult.FAIL
        if (player is ServerPlayer) {
            val bindings = RemoteBindingData.get(player.server)
            val monitorId = if (vehicle.canBindRemoteControl(player)) bindings.bind(player, bindingId(stack), vehicle.uuid) else null
            if (monitorId == null) {
                player.displayClientMessage(Component.translatable("tips.superbwarfare.monitor.denied"), true)
                return InteractionResult.FAIL
            }
            CustomData.update(DataComponents.CUSTOM_DATA, stack) { it.putUUID(BINDING_ID, monitorId) }
            bindings.recordVehicleLocation(vehicle)
            player.displayClientMessage(Component.translatable("tips.superbwarfare.monitor.linked"), true)
        }
        return InteractionResult.sidedSuccess(player.level().isClientSide)
    }

    override fun use(level: Level, player: Player, hand: InteractionHand): InteractionResultHolder<ItemStack> {
        val stack = player.getItemInHand(hand)
        if (player is ServerPlayer) {
            if (RemoteControl.endSession(player)) return InteractionResultHolder.consume(stack)
            val bindings = RemoteBindingData.get(player.server)
            val monitorId = bindingId(stack)
            if (player.isShiftKeyDown && !player.isPassenger) {
                if (bindings.unbind(player, monitorId)) {
                    CustomData.update(DataComponents.CUSTOM_DATA, stack) { it.remove(BINDING_ID) }
                    player.displayClientMessage(Component.translatable("tips.superbwarfare.monitor.unlinked"), true)
                }
                return InteractionResultHolder.consume(stack)
            }
            if (monitorId == null) {
                bindings.claimLegacyBinding(player)?.let { id ->
                    CustomData.update(DataComponents.CUSTOM_DATA, stack) { it.putUUID(BINDING_ID, id) }
                }
            }
            RemoteControl.connect(player, hand)
        }
        return InteractionResultHolder.sidedSuccess(stack, level.isClientSide)
    }

    override fun getDefaultAttributeModifiers(stack: ItemStack): ItemAttributeModifiers {
        val list = ArrayList(super.getDefaultAttributeModifiers(stack).modifiers())
        list.addAll(
            listOf(
                ItemAttributeModifiers.Entry(
                    Attributes.ATTACK_DAMAGE,
                    AttributeModifier(BASE_ATTACK_DAMAGE_ID, 2.0, AttributeModifier.Operation.ADD_VALUE),
                    EquipmentSlotGroup.MAINHAND
                )
            )
        )

        return ItemAttributeModifiers(list, true)
    }

    override fun shouldCauseReequipAnimation(oldStack: ItemStack?, newStack: ItemStack?, slotChanged: Boolean) = false

    companion object {
        private const val BINDING_ID = "RemoteBindingId"

        @JvmStatic
        fun bindingId(stack: ItemStack): UUID? {
            if (stack.item !is MonitorItem) return null
            val tag = stack.get(DataComponents.CUSTOM_DATA)?.copyTag() ?: return null
            return if (tag.hasUUID(BINDING_ID)) tag.getUUID(BINDING_ID) else null
        }

        @JvmStatic
        fun isCarrierMonitor(player: Player, stack: ItemStack): Boolean =
            player.vehicle is VehicleEntity && player.vehicle !is RCEntity && stack.item is MonitorItem
    }
}
