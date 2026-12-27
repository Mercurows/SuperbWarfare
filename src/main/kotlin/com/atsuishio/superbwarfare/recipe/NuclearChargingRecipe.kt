package com.atsuishio.superbwarfare.recipe

import com.atsuishio.superbwarfare.init.ModRecipes
import com.mojang.serialization.Codec
import com.mojang.serialization.MapCodec
import com.mojang.serialization.codecs.RecordCodecBuilder
import net.minecraft.core.HolderLookup
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.codec.ByteBufCodecs
import net.minecraft.network.codec.StreamCodec
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.crafting.*
import net.minecraft.world.level.Level

class NuclearChargingRecipe(
    val ingredient: Ingredient,
    val count: Int,
    val energy: Int,
    val duration: Int,
    val result: ItemStack = ItemStack.EMPTY
) : Recipe<SingleRecipeInput> {
    init {
        require(count in 1..64 && energy > 0 && duration > 0)
        require(result.isEmpty || result.count <= result.maxStackSize)
    }

    override fun matches(input: SingleRecipeInput, level: Level) =
        input.item().count >= count && ingredient.test(input.item())

    override fun assemble(input: SingleRecipeInput, registries: HolderLookup.Provider) = result.copy()
    override fun getResultItem(registries: HolderLookup.Provider) = result.copy()
    override fun isSpecial() = true
    override fun canCraftInDimensions(width: Int, height: Int) = width > 0 && height > 0
    override fun getType(): RecipeType<NuclearChargingRecipe> = ModRecipes.NUCLEAR_CHARGING_TYPE.get()
    override fun getSerializer(): RecipeSerializer<NuclearChargingRecipe> = Serializer

    object Serializer : RecipeSerializer<NuclearChargingRecipe> {
        private val codec: MapCodec<NuclearChargingRecipe> = RecordCodecBuilder.mapCodec { builder ->
            builder.group(
                Ingredient.CODEC_NONEMPTY.fieldOf("ingredient").forGetter(NuclearChargingRecipe::ingredient),
                Codec.intRange(1, 64).fieldOf("count").forGetter(NuclearChargingRecipe::count),
                Codec.intRange(1, Int.MAX_VALUE).fieldOf("energy").forGetter(NuclearChargingRecipe::energy),
                Codec.intRange(1, Int.MAX_VALUE).fieldOf("duration").forGetter(NuclearChargingRecipe::duration),
                ItemStack.CODEC.optionalFieldOf("result", ItemStack.EMPTY).forGetter(NuclearChargingRecipe::result)
            ).apply(builder, ::NuclearChargingRecipe)
        }

        private val stream: StreamCodec<RegistryFriendlyByteBuf, NuclearChargingRecipe> = StreamCodec.composite(
            Ingredient.CONTENTS_STREAM_CODEC, NuclearChargingRecipe::ingredient,
            ByteBufCodecs.VAR_INT, NuclearChargingRecipe::count,
            ByteBufCodecs.VAR_INT, NuclearChargingRecipe::energy,
            ByteBufCodecs.VAR_INT, NuclearChargingRecipe::duration,
            ItemStack.OPTIONAL_STREAM_CODEC, NuclearChargingRecipe::result,
            ::NuclearChargingRecipe
        )

        override fun codec() = codec
        override fun streamCodec() = stream
    }
}
