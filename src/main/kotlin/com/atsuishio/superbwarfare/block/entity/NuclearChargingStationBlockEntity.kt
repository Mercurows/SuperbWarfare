package com.atsuishio.superbwarfare.block.entity

import com.atsuishio.superbwarfare.init.ModBlockEntities
import com.atsuishio.superbwarfare.init.ModRecipes
import com.atsuishio.superbwarfare.inventory.menu.NuclearChargingStationMenu
import com.atsuishio.superbwarfare.network.dataslot.ContainerEnergyData
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.nbt.CompoundTag
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.state.BlockState
import net.minecraftforge.energy.EnergyStorage

class NuclearChargingStationBlockEntity(pos: BlockPos, state: BlockState) : ChargingStationBlockEntity(
    ModBlockEntities.NUCLEAR_CHARGING_STATION.get(), pos, state, SLOT_COUNT
) {
    private var power = 0
    private var pending = ItemStack.EMPTY
    private val nuclearData = object : ContainerEnergyData by dataAccess {
        override fun get(index: Int) = if (index == POWER_INDEX) power.toLong() else dataAccess[index]
        override fun getCount() = DATA_COUNT
    }

    override fun createEnergyStorage() = EnergyStorage(CAPACITY)
    override fun transferSpeed() = TRANSFER_SPEED

    override fun getDisplayName() = blockState.block.name

    override fun createMenu(id: Int, inventory: Inventory, player: Player) =
        NuclearChargingStationMenu(id, inventory, this, nuclearData)

    override fun getSlotsForFace(side: Direction) =
        if (side == Direction.DOWN) intArrayOf(OUTPUT) else intArrayOf(0)

    override fun canPlaceItem(slot: Int, stack: ItemStack) =
        slot == 1 || (slot == 0 && level?.let { accepts(it, stack) } == true)

    override fun canPlaceItemThroughFace(slot: Int, stack: ItemStack, direction: Direction?) =
        slot == 0 && direction != Direction.DOWN && canPlaceItem(slot, stack)

    override fun canTakeItemThroughFace(slot: Int, stack: ItemStack, direction: Direction) =
        slot == OUTPUT && direction == Direction.DOWN

    private fun fits(result: ItemStack): Boolean {
        val output = getItem(OUTPUT)
        return output.isEmpty || (ItemStack.isSameItemSameTags(output, result) &&
                output.count + result.count <= minOf(output.maxStackSize, maxStackSize))
    }

    override fun tickFuel(level: Level, storage: EnergyStorage) {
        val full = storage.energyStored >= storage.maxEnergyStored
        if (fuelTick <= 0) {
            if (getItem(0).isEmpty) return
            val recipe = level.recipeManager.getRecipeFor(ModRecipes.NUCLEAR_CHARGING_TYPE.get(), this, level)
                .orElse(null) ?: return
            val result = recipe.assemble(this, level.registryAccess())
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
        storage.receiveEnergy(power, false)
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

    override fun saveAdditional(tag: CompoundTag) {
        super.saveAdditional(tag)
        tag.putInt("Power", power)
        if (!pending.isEmpty) tag.put("Pending", pending.save(CompoundTag()))
    }

    override fun load(tag: CompoundTag) {
        super.load(tag)
        power = tag.getInt("Power")
        pending = if (tag.contains("Pending")) ItemStack.of(tag.getCompound("Pending")) else ItemStack.EMPTY
    }

    companion object {
        const val SLOT_COUNT = 3
        const val POWER_INDEX = ChargingStationBlockEntity.MAX_DATA_COUNT
        const val DATA_COUNT = POWER_INDEX + 1
        const val CAPACITY = 1_024_000_000
        const val TRANSFER_SPEED = 4_000_000
        const val OUTPUT = 2

        // Allow partial batches to accumulate in the input slot.
        fun accepts(level: Level, stack: ItemStack) =
            level.recipeManager.getAllRecipesFor(ModRecipes.NUCLEAR_CHARGING_TYPE.get()).any { it.ingredient.test(stack) }
    }
}
