package com.atsuishio.superbwarfare.inventory.menu

import com.atsuishio.superbwarfare.block.entity.ChargingStationBlockEntity
import com.atsuishio.superbwarfare.init.ModMenuTypes
import com.atsuishio.superbwarfare.network.dataslot.ContainerEnergyData
import com.atsuishio.superbwarfare.network.dataslot.SimpleEnergyData
import net.minecraft.world.Container
import net.minecraft.world.SimpleContainer
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.MenuType
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.crafting.RecipeType
import net.minecraft.world.level.Level
import net.minecraftforge.common.ForgeHooks
import net.minecraftforge.common.capabilities.ForgeCapabilities

open class ChargingStationMenu protected constructor(
    type: MenuType<*>,
    id: Int,
    inventory: Inventory,
    private val container: Container,
    protected val containerData: ContainerEnergyData,
    fuelSlot: Slot,
    vararg extraSlots: Slot
) : EnergyMenu(type, id, containerData) {
    @JvmOverloads
    constructor(
        id: Int,
        inventory: Inventory,
        container: Container = SimpleContainer(2),
        containerData: ContainerEnergyData = SimpleEnergyData(ChargingStationBlockEntity.MAX_DATA_COUNT)
    ) : this(ModMenuTypes.CHARGING_STATION_MENU.get(), id, inventory, container, containerData, Slot(container, 0, 44, 54))

    protected val level: Level = inventory.player.level()

    init {
        addSlot(fuelSlot)
        addSlot(ChargingSlot(container, 1, 116, 54))
        extraSlots.forEach { addSlot(it) }
        checkContainerSize(container, slots.size)

        for (i in 0..2) {
            for (j in 0..8) {
                this.addSlot(Slot(inventory, j + i * 9 + 9, 8 + j * 18 + X_OFFSET, 84 + i * 18 + Y_OFFSET))
            }
        }

        for (k in 0..8) {
            this.addSlot(Slot(inventory, k, 8 + k * 18 + X_OFFSET, 142 + Y_OFFSET))
        }
    }

    override fun quickMoveStack(pPlayer: Player, pIndex: Int): ItemStack {
        val slot = slots[pIndex]
        if (!slot.hasItem()) return ItemStack.EMPTY

        val stack = slot.item
        val original = stack.copy()
        val playerStart = slots.size - Inventory.INVENTORY_SIZE
        val hotbarStart = slots.size - Inventory.getSelectionSize()
        val moved = when {
            pIndex < playerStart -> moveItemStackTo(stack, playerStart, slots.size, pIndex != 0)
            stack.getCapability(ForgeCapabilities.ENERGY).isPresent -> moveItemStackTo(stack, 1, 2, true)
            isFuel(stack) -> moveItemStackTo(stack, 0, 1, false)
            pIndex < hotbarStart -> moveItemStackTo(stack, hotbarStart, slots.size, false)
            else -> moveItemStackTo(stack, playerStart, hotbarStart, false)
        }
        if (!moved || stack.count == original.count) return ItemStack.EMPTY

        if (stack.isEmpty) slot.setByPlayer(ItemStack.EMPTY) else slot.setChanged()
        slot.onTake(pPlayer, stack)
        return original
    }

    protected open fun isFuel(stack: ItemStack) =
        ForgeHooks.getBurnTime(stack, RecipeType.SMELTING) > 0 || stack.getFoodProperties(null) != null

    override fun stillValid(pPlayer: Player): Boolean {
        return this.container.stillValid(pPlayer)
    }

    val fuelTick: Long
        get() = this.containerData[0]

    val maxFuelTick: Long
        get() = this.containerData[1]

    val energy: Long
        get() = this.containerData[2]

    fun showRange(): Boolean {
        return this.containerData[3] == 1L
    }

    fun setShowRange(showRange: Boolean) {
        this.containerData[3] = if (showRange) 1L else 0L
    }

    internal class ChargingSlot(pContainer: Container, pSlot: Int, pX: Int, pY: Int) : Slot(pContainer, pSlot, pX, pY)
    companion object {
        const val X_OFFSET: Int = 0
        const val Y_OFFSET: Int = 0
    }
}
