package com.atsuishio.superbwarfare.compat.jei

import com.atsuishio.superbwarfare.Mod.Companion.loc
import com.atsuishio.superbwarfare.init.ModItems
import com.atsuishio.superbwarfare.recipe.NuclearChargingRecipe
import mezz.jei.api.gui.builder.IRecipeLayoutBuilder
import mezz.jei.api.gui.builder.ITooltipBuilder
import mezz.jei.api.gui.ingredient.IRecipeSlotsView
import mezz.jei.api.gui.placement.HorizontalAlignment
import mezz.jei.api.gui.widgets.IRecipeExtrasBuilder
import mezz.jei.api.helpers.IGuiHelper
import mezz.jei.api.recipe.IFocusGroup
import mezz.jei.api.recipe.RecipeType
import mezz.jei.api.recipe.category.AbstractRecipeCategory
import net.minecraft.core.RegistryAccess
import net.minecraft.network.chat.Component

class NuclearChargingCategory(helper: IGuiHelper) : AbstractRecipeCategory<NuclearChargingRecipe>(
    TYPE, Component.translatable(ModItems.NUCLEAR_CHARGING_STATION.get().descriptionId),
    helper.createDrawableItemLike(ModItems.NUCLEAR_CHARGING_STATION.get()), 122, 40
) {
    private val outputSlot = helper.outputSlot

    override fun getRegistryName(recipe: NuclearChargingRecipe) = recipe.id

    override fun setRecipe(builder: IRecipeLayoutBuilder, recipe: NuclearChargingRecipe, focuses: IFocusGroup) {
        builder.addInputSlot(1, 12).setStandardSlotBackground()
            .addItemStacks(recipe.ingredient.items.map { it.copyWithCount(recipe.count) })

        val result = recipe.getResultItem(RegistryAccess.EMPTY)
        if (!result.isEmpty) {
            builder.addOutputSlot(101, 12).setOutputSlotBackground().addItemStack(result)
        }
    }

    override fun createRecipeExtras(builder: IRecipeExtrasBuilder, recipe: NuclearChargingRecipe, focuses: IFocusGroup) {
        builder.addRecipeArrow().setPosition(45, 12)
        if (recipe.getResultItem(RegistryAccess.EMPTY).isEmpty) {
            builder.addDrawable(outputSlot, 96, 7)
        }

        val seconds = (recipe.duration / 20.0).toString().removeSuffix(".0")
        builder.addText(Component.literal("$seconds s"), 78, 10)
            .setTextAlignment(HorizontalAlignment.CENTER).setPosition(18, 1)
        builder.addText(Component.literal("${recipe.energy} FE/t"), 78, 10)
            .setTextAlignment(HorizontalAlignment.CENTER).setPosition(18, 30)
    }

    override fun getTooltip(
        tooltip: ITooltipBuilder, recipe: NuclearChargingRecipe, recipeSlotsView: IRecipeSlotsView,
        mouseX: Double, mouseY: Double
    ) {
        if (mouseX in 18.0..<96.0) {
            tooltip.add(Component.translatable("jei.superbwarfare.nuclear_charging_station.total",
                recipe.energy.toLong() * recipe.duration))
        }
    }

    companion object {
        val TYPE = RecipeType(loc("nuclear_charging_station"), NuclearChargingRecipe::class.java)
    }
}
