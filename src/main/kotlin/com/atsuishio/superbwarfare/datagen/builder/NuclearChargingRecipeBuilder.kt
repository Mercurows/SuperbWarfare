package com.atsuishio.superbwarfare.datagen.builder

import com.atsuishio.superbwarfare.recipe.NuclearChargingRecipe
import net.minecraft.data.recipes.RecipeOutput
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.crafting.Ingredient

class NuclearChargingRecipeBuilder(
    private val ingredient: Ingredient,
    private val count: Int,
    private val energy: Int,
    private val duration: Int,
    private val result: Item? = null
) {
    fun save(writer: RecipeOutput, id: ResourceLocation) {
        val recipe = NuclearChargingRecipe(ingredient, count, energy, duration, result?.defaultInstance ?: ItemStack.EMPTY)
        writer.accept(id.withPrefix("nuclear_charging_station/"), recipe, null)
    }
}
