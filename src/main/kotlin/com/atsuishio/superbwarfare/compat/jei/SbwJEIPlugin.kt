package com.atsuishio.superbwarfare.compat.jei

import com.atsuishio.superbwarfare.Mod.Companion.loc
import com.atsuishio.superbwarfare.client.screens.BlueprintResearchTableScreen
import com.atsuishio.superbwarfare.compat.jei.PotionMortarShellRecipeMaker.createRecipes
import com.atsuishio.superbwarfare.client.screens.NuclearChargingStationScreen
import com.atsuishio.superbwarfare.init.ModItems
import com.atsuishio.superbwarfare.init.ModRecipes
import com.atsuishio.superbwarfare.item.gun.GunItem
import com.atsuishio.superbwarfare.item.projectile.SeaMineItem
import com.atsuishio.superbwarfare.recipe.UpgradeRecipe
import com.atsuishio.superbwarfare.tools.NBTTool
import com.atsuishio.superbwarfare.tools.clientLevel
import mezz.jei.api.IModPlugin
import mezz.jei.api.JeiPlugin
import mezz.jei.api.constants.RecipeTypes
import mezz.jei.api.ingredients.subtypes.ISubtypeInterpreter
import mezz.jei.api.ingredients.subtypes.UidContext
import mezz.jei.api.recipe.RecipeIngredientRole
import mezz.jei.api.registration.*
import mezz.jei.api.runtime.IJeiRuntime
import net.minecraft.core.Holder
import net.minecraft.core.NonNullList
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.chat.Component
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.alchemy.Potion
import net.minecraft.world.item.alchemy.PotionContents
import net.minecraft.world.item.crafting.*
import net.neoforged.neoforge.common.Tags
import net.neoforged.neoforge.common.crafting.DataComponentIngredient
import java.util.*
import java.util.function.Function
import javax.annotation.ParametersAreNonnullByDefault

@JeiPlugin
class SbwJEIPlugin : IModPlugin {
    override fun getPluginUid(): ResourceLocation {
        return loc("jei_plugin")
    }

    override fun onRuntimeAvailable(jeiRuntime: IJeiRuntime) {
        Companion.jeiRuntime = jeiRuntime
    }

    override fun registerCategories(registration: IRecipeCategoryRegistration) {
        registration.addRecipeCategories(GunPerksCategory(registration.jeiHelpers.guiHelper))
        registration.addRecipeCategories(GunPerkUsagesCategory(registration.jeiHelpers.guiHelper))
        registration.addRecipeCategories(GunAttachmentsCategory(registration.jeiHelpers.guiHelper))
        registration.addRecipeCategories(GunAttachmentUsagesCategory(registration.jeiHelpers.guiHelper))
        registration.addRecipeCategories(VehicleAssemblingCategory(registration.jeiHelpers.guiHelper))
        registration.addRecipeCategories(ResearchingCategory(registration.jeiHelpers.guiHelper))
        registration.addRecipeCategories(NuclearChargingCategory(registration.jeiHelpers.guiHelper))
    }

    override fun registerRecipeCatalysts(registration: IRecipeCatalystRegistration) {
        registration.addRecipeCatalyst(ItemStack(ModItems.NUCLEAR_CHARGING_STATION.get()), NuclearChargingCategory.TYPE)
        registration.addRecipeCatalyst(ItemStack(ModItems.REFORGING_TABLE.get()), GunPerksCategory.TYPE)
        registration.addRecipeCatalyst(ItemStack(ModItems.REFORGING_TABLE.get()), GunPerkUsagesCategory.TYPE)
        registration.addRecipeCatalyst(
            ItemStack(ModItems.VEHICLE_ASSEMBLING_TABLE.get()),
            VehicleAssemblingCategory.TYPE
        )
        registration.addRecipeCatalyst(
            ItemStack(ModItems.BLUEPRINT_RESEARCH_TABLE.get()),
            ResearchingCategory.TYPE
        )
    }

    // TODO 正确注册subtypes
    override fun registerRecipes(registration: IRecipeRegistration) {
        val level = clientLevel ?: return
        val recipeManager = level.recipeManager

        val guns = BuiltInRegistries.ITEM.stream().filter { item: Item? -> item is GunItem }
            .map { obj -> obj.defaultInstance }.toList()

        registration.addRecipes(GunPerksCategory.TYPE, guns)
        registration.addRecipes(GunPerkUsagesCategory.TYPE, GunPerkUsagesCategory.createRecipes(guns))
        registration.addRecipes(GunAttachmentsCategory.TYPE, GunAttachmentsCategory.createRecipes(guns))
        registration.addRecipes(GunAttachmentUsagesCategory.TYPE, GunAttachmentUsagesCategory.createRecipes(guns))
        registration.addRecipes(
            VehicleAssemblingCategory.TYPE,
            recipeManager.getAllRecipesFor(ModRecipes.VEHICLE_ASSEMBLING_TYPE.get())
                .map { it.value }
        )

        registration.addRecipes(
            ResearchingCategory.TYPE,
            recipeManager.getAllRecipesFor(ModRecipes.RESEARCHING_TYPE.get())
                .map { it.value }
                .filterNot { it.result.getResult().isEmpty }
        )
        registration.addRecipes(
            NuclearChargingCategory.TYPE,
            recipeManager.getAllRecipesFor(ModRecipes.NUCLEAR_CHARGING_TYPE.get()).map { it.value }
        )

        registration.addItemStackInfo(
            ItemStack(ModItems.ANCIENT_CPU.get()),
            Component.translatable("jei.superbwarfare.ancient_cpu")
        )
        registration.addItemStackInfo(
            ItemStack(ModItems.CHARGING_STATION.get()),
            Component.translatable("jei.superbwarfare.charging_station")
        )

        val specialCraftingRecipes = createRecipes()
        recipeManager.getAllRecipesFor(RecipeType.CRAFTING).map { it.value }.filterIsInstance<UpgradeRecipe>()
            .flatMap { listOf(it.base, it.getResultItem(level.registryAccess()).item) }
            .distinct()
            .forEach { item ->
                registration.addItemStackInfo(ItemStack(item), Component.translatable("jei.superbwarfare.upgrade"))
            }

        registration.addRecipes(RecipeTypes.CRAFTING, specialCraftingRecipes)
        registration.addRecipes(RecipeTypes.CRAFTING, createSeaMineRecipes())
    }

    private fun createSeaMineRecipes(): List<RecipeHolder<CraftingRecipe>> = buildList {
        val group = "superbwarfare.sea_mine"
        val iron = Ingredient.of(Tags.Items.INGOTS_IRON)
        fun mine(length: Int = 0) = DataComponentIngredient.of(true, SeaMineItem.makeInstance(chainLength = length))
        add(RecipeHolder(loc("jei/sea_mine/ballast"), ShapedRecipe(
            group, CraftingBookCategory.MISC,
            ShapedRecipePattern(3, 3, NonNullList.of(Ingredient.EMPTY,
                Ingredient.EMPTY, iron, Ingredient.EMPTY,
                iron, mine(), iron,
                Ingredient.EMPTY, iron, Ingredient.EMPTY), Optional.empty()),
            SeaMineItem.makeInstance(ballast = true)
        )))
        for (length in 1..8) {
            val ingredients = NonNullList.create<Ingredient>().apply {
                add(mine())
                repeat(length) { add(Ingredient.of(Items.CHAIN)) }
            }
            add(RecipeHolder(loc("jei/sea_mine/chain_$length"), ShapelessRecipe(
                group, CraftingBookCategory.MISC, SeaMineItem.makeInstance(chainLength = length), ingredients
            )))
        }
        for (length in 1 until SeaMineItem.MAX_CHAIN_LENGTH) {
            add(RecipeHolder(loc("jei/sea_mine/extend_$length"), ShapelessRecipe(
                group, CraftingBookCategory.MISC, SeaMineItem.makeInstance(chainLength = length + 1),
                NonNullList.of(Ingredient.EMPTY, mine(length), Ingredient.of(Items.CHAIN))
            )))
        }
    }

    override fun registerItemSubtypes(registration: ISubtypeRegistration) {
        registration.registerSubtypeInterpreter(ModItems.SEA_MINE.get(), object : ISubtypeInterpreter<ItemStack> {
            override fun getSubtypeData(ingredient: ItemStack, context: UidContext): Any =
                "${SeaMineItem.hasBallast(ingredient)};${SeaMineItem.chainLength(ingredient)}"

            @Deprecated("Deprecated in Java")
            override fun getLegacyStringSubtypeInfo(ingredient: ItemStack, context: UidContext): String =
                getSubtypeData(ingredient, context).toString()
        })
        registration.registerSubtypeInterpreter(ModItems.CONTAINER.get(), object : ISubtypeInterpreter<ItemStack> {
            override fun getSubtypeData(ingredient: ItemStack, context: UidContext): Any {
                val data = ingredient.get(DataComponents.BLOCK_ENTITY_DATA)
                val tag = if (data != null) data.copyTag() else CompoundTag()
                if (tag.contains("EntityType")) {
                    return tag.getString("EntityType")
                }
                return ""
            }

            @Deprecated("Deprecated in Java")
            @ParametersAreNonnullByDefault
            override fun getLegacyStringSubtypeInfo(ingredient: ItemStack, context: UidContext): String {
                return getSubtypeData(ingredient, context).toString()
            }
        })

        registration.registerSubtypeInterpreter(
            ModItems.POTION_MORTAR_SHELL.get(),
            object : ISubtypeInterpreter<ItemStack> {
                @ParametersAreNonnullByDefault
                override fun getSubtypeData(ingredient: ItemStack, context: UidContext): Any? {
                    val contents = ingredient.get(DataComponents.POTION_CONTENTS) ?: return null
                    return contents.potion().orElse(null)
                }

                @Deprecated("Deprecated in Java")
                @ParametersAreNonnullByDefault
                override fun getLegacyStringSubtypeInfo(ingredient: ItemStack, context: UidContext): String {
                    if (ingredient.componentsPatch.isEmpty) {
                        return ""
                    }
                    val contents =
                        ingredient.getOrDefault(DataComponents.POTION_CONTENTS, PotionContents.EMPTY)
                    val itemDescriptionId = ingredient.item.descriptionId
                    val potionEffectId =
                        contents.potion().map(Function { obj: Holder<Potion?>? -> obj!!.registeredName })
                            .orElse("none")
                    return "$itemDescriptionId.effect_id.$potionEffectId"
                }
            })

        registration.registerSubtypeInterpreter(ModItems.C4_BOMB.get(), object : ISubtypeInterpreter<ItemStack> {
            @ParametersAreNonnullByDefault
            override fun getSubtypeData(ingredient: ItemStack, context: UidContext): Any {
                return NBTTool.getTag(ingredient).getBoolean("Control")
            }

            @Deprecated("Deprecated in Java")
            @ParametersAreNonnullByDefault
            override fun getLegacyStringSubtypeInfo(ingredient: ItemStack, context: UidContext): String {
                return getSubtypeData(ingredient, context).toString()
            }
        })
    }

    override fun registerGuiHandlers(registration: IGuiHandlerRegistration) {
        registration.addRecipeClickArea(
            NuclearChargingStationScreen::class.java,
            45, 38, 13, 13, NuclearChargingCategory.TYPE
        )
        registration.addRecipeClickArea(
            BlueprintResearchTableScreen::class.java,
            64, 23, 48, 12, ResearchingCategory.TYPE
        )
    }

    companion object {
        private var jeiRuntime: IJeiRuntime? = null

        fun getJeiRuntime(): Optional<IJeiRuntime> {
            return Optional.ofNullable<IJeiRuntime>(jeiRuntime)
        }

        /**
         * Code based on @Mafuyu404's [TACZ-addon](https://github.com/Mafuyu404/TACZ-addon)
         */
        @JvmStatic
        fun showRecipes(itemStack: ItemStack): Boolean {
            val result = booleanArrayOf(false)
            getJeiRuntime().ifPresent { jeiRuntime ->
                jeiRuntime.ingredientManager.getIngredientTypeChecked(itemStack)
                    .ifPresent { type ->
                        jeiRuntime.recipesGui.show(
                            jeiRuntime.jeiHelpers.focusFactory
                                .createFocus(RecipeIngredientRole.OUTPUT, type, itemStack)
                        )
                        result[0] = true
                    }
            }
            return result[0]
        }
    }
}
