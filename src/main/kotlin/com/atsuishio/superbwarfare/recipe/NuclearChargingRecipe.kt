package com.atsuishio.superbwarfare.recipe

import com.atsuishio.superbwarfare.init.ModRecipes
import com.google.gson.JsonObject
import net.minecraft.core.RegistryAccess
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.resources.ResourceLocation
import net.minecraft.util.GsonHelper
import net.minecraft.world.Container
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.crafting.Ingredient
import net.minecraft.world.item.crafting.Recipe
import net.minecraft.world.item.crafting.RecipeSerializer
import net.minecraft.world.item.crafting.ShapedRecipe
import net.minecraft.world.level.Level

class NuclearChargingRecipe(
    private val recipeId: ResourceLocation,
    val ingredient: Ingredient,
    val count: Int,
    val energy: Int,
    val duration: Int,
    private val result: ItemStack = ItemStack.EMPTY
) : Recipe<Container> {
    init {
        require(count in 1..64 && duration > 0 && energy > 0) { "Invalid nuclear charging recipe $recipeId" }
        require(result.isEmpty || result.count <= minOf(64, result.maxStackSize))
    }

    override fun matches(container: Container, level: Level): Boolean {
        val stack = container.getItem(0)
        return stack.count >= count && ingredient.test(stack)
    }

    override fun assemble(container: Container, registryAccess: RegistryAccess) = result.copy()
    override fun getResultItem(registryAccess: RegistryAccess) = result.copy()
    override fun isSpecial() = true
    override fun canCraftInDimensions(width: Int, height: Int) = width * height >= 1
    override fun getId() = recipeId
    override fun getType() = ModRecipes.NUCLEAR_CHARGING_TYPE.get()
    override fun getSerializer() = ModRecipes.NUCLEAR_CHARGING_SERIALIZER.get()

    class Serializer : RecipeSerializer<NuclearChargingRecipe> {
        override fun fromJson(id: ResourceLocation, json: JsonObject) = NuclearChargingRecipe(
            id, Ingredient.fromJson(json.get("ingredient")), GsonHelper.getAsInt(json, "count", 1),
            GsonHelper.getAsInt(json, "energy"), GsonHelper.getAsInt(json, "duration"),
            if (json.has("result")) ShapedRecipe.itemStackFromJson(GsonHelper.getAsJsonObject(json, "result"))
            else ItemStack.EMPTY
        )

        override fun fromNetwork(id: ResourceLocation, buffer: FriendlyByteBuf) = NuclearChargingRecipe(
            id, Ingredient.fromNetwork(buffer), buffer.readVarInt(), buffer.readVarInt(), buffer.readVarInt(),
            buffer.readItem()
        )

        override fun toNetwork(buffer: FriendlyByteBuf, recipe: NuclearChargingRecipe) {
            recipe.ingredient.toNetwork(buffer)
            buffer.writeVarInt(recipe.count)
            buffer.writeVarInt(recipe.energy)
            buffer.writeVarInt(recipe.duration)
            buffer.writeItem(recipe.result)
        }
    }
}
