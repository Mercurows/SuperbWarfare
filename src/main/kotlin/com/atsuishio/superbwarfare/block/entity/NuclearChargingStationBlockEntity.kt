package com.atsuishio.superbwarfare.block.entity

import com.atsuishio.superbwarfare.init.ModBlockEntities
import com.atsuishio.superbwarfare.init.ModRecipes
import com.atsuishio.superbwarfare.inventory.menu.NuclearChargingStationMenu
import com.atsuishio.superbwarfare.network.dataslot.ContainerEnergyData
import net.minecraft.core.BlockPos
import net.minecraft.core.HolderLookup
import net.minecraft.world.item.crafting.SingleRecipeInput
import net.minecraft.core.Direction
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.chat.MutableComponent
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.state.BlockState
import net.neoforged.neoforge.energy.EnergyStorage

class NuclearChargingStationBlockEntity(pos: BlockPos, state: BlockState) : ChargingStationBlockEntity(
    ModBlockEntities.NUCLEAR_CHARGING_STATION.get(), pos, state, SLOT_COUNT
) {
    private var power = 0
    private var generatedThisTick = 0
    private var pending = ItemStack.EMPTY
    private val nuclearData = object : ContainerEnergyData by dataAccess {
        override fun get(index: Int) = if (index == POWER_INDEX) generatedThisTick.toLong() else dataAccess[index]
        override fun getCount() = DATA_COUNT
    }

    override fun createEnergyStorage() = EnergyStorage(CAPACITY)
    override fun transferSpeed() = TRANSFER_SPEED

    override fun getDisplayName(): MutableComponent = blockState.block.name

    override fun createMenu(pContainerId: Int, pPlayerInventory: Inventory, pPlayer: Player) =
        NuclearChargingStationMenu(pContainerId, pPlayerInventory, this, nuclearData)

    override fun getSlotsForFace(pSide: Direction) =
        if (pSide == Direction.DOWN) intArrayOf(OUTPUT) else intArrayOf(0)

    override fun canPlaceItem(slot: Int, stack: ItemStack) =
        slot == 1 || (slot == 0 && level?.let { accepts(it, stack) } == true)

    override fun canPlaceItemThroughFace(pIndex: Int, pItemStack: ItemStack, pDirection: Direction?) =
        pIndex == 0 && pDirection != Direction.DOWN && canPlaceItem(pIndex, pItemStack)

    override fun canTakeItemThroughFace(pIndex: Int, pStack: ItemStack, pDirection: Direction) =
        pIndex == OUTPUT && pDirection == Direction.DOWN

    private fun fits(result: ItemStack): Boolean {
        val output = getItem(OUTPUT)
        return output.isEmpty || (ItemStack.isSameItemSameComponents(output, result) &&
                output.count + result.count <= minOf(output.maxStackSize, maxStackSize))
    }

    override fun tickFuel(level: Level, storage: EnergyStorage) {
        generatedThisTick = 0
        val full = storage.energyStored >= storage.maxEnergyStored
        if (fuelTick <= 0) {
            if (getItem(0).isEmpty) return
            val input = SingleRecipeInput(getItem(0))
            val recipe = level.recipeManager.getRecipeFor(ModRecipes.NUCLEAR_CHARGING_TYPE.get(), input, level)
                .orElse(null)?.value ?: return
            val result = recipe.assemble(input, level.registryAccess())
            if (result.isEmpty && full) return
            if (!result.isEmpty && !fits(result)) return

            removeItem(0, recipe.count)
            pending = result
            power = recipe.energy
            maxFuelTick = recipe.duration
            fuelTick = maxFuelTick
        }

        // Processing can finish without a power sink. Pure fuels pause when full.
        if (pending.isEmpty && full) return
        if (!pending.isEmpty && !fits(pending)) return
        generatedThisTick = storage.receiveEnergy(power, false)
        if (--fuelTick == 0) {
            if (!pending.isEmpty) {
                val output = getItem(OUTPUT)
                if (output.isEmpty) setItem(OUTPUT, pending) else output.grow(pending.count)
                pending = ItemStack.EMPTY
            }
            power = 0
        }
        setChanged()
    }

    override fun saveAdditional(pTag: CompoundTag, registries: HolderLookup.Provider) {
        super.saveAdditional(pTag, registries)
        pTag.putInt("Power", power)
        if (!pending.isEmpty) pTag.put("Pending", pending.save(registries))
    }

    override fun loadAdditional(pTag: CompoundTag, registries: HolderLookup.Provider) {
        super.loadAdditional(pTag, registries)
        power = pTag.getInt("Power")
        pending = if (pTag.contains("Pending")) ItemStack.parseOptional(registries, pTag.getCompound("Pending")) else ItemStack.EMPTY
    }

    companion object {
        const val SLOT_COUNT = 3
        const val POWER_INDEX = MAX_DATA_COUNT
        const val DATA_COUNT = POWER_INDEX + 1
        const val CAPACITY = 1_024_000_000
        const val TRANSFER_SPEED = 4_000_000
        const val OUTPUT = 2

        // Allow partial batches to accumulate in the input slot.
        fun accepts(level: Level, stack: ItemStack) =
            level.recipeManager.getAllRecipesFor(ModRecipes.NUCLEAR_CHARGING_TYPE.get())
                .any { it.value.ingredient.test(stack) }
    }
}
