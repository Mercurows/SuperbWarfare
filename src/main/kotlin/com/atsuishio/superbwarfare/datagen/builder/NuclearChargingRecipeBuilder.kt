package com.atsuishio.superbwarfare.datagen.builder

import com.atsuishio.superbwarfare.init.ModRecipes
import com.google.gson.JsonObject
import net.minecraft.data.recipes.FinishedRecipe
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.item.Item
import net.minecraft.world.item.crafting.Ingredient
import net.minecraftforge.registries.ForgeRegistries
import java.util.function.Consumer

class NuclearChargingRecipeBuilder(
    private val ingredient: Ingredient,
    private val count: Int,
    private val energy: Int,
    private val duration: Int,
    private val result: Item? = null
) {
    fun save(writer: Consumer<FinishedRecipe>, id: ResourceLocation) {
        require(count in 1..64 && energy > 0 && duration > 0)
        writer.accept(object : FinishedRecipe {
            override fun getId() = id.withPrefix("nuclear_charging_station/")
            override fun getType() = ModRecipes.NUCLEAR_CHARGING_SERIALIZER.get()

            override fun serializeRecipeData(json: JsonObject) {
                json.add("ingredient", ingredient.toJson())
                json.addProperty("count", count)
                json.addProperty("energy", energy)
                json.addProperty("duration", duration)
                if (result != null) json.add("result", JsonObject().apply {
                    addProperty("item", ForgeRegistries.ITEMS.getKey(result).toString())
                })
            }

            override fun serializeAdvancement(): JsonObject? = null
            override fun getAdvancementId(): ResourceLocation? = null
        })
    }
}
