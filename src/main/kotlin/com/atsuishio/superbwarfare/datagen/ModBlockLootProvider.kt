package com.atsuishio.superbwarfare.datagen

import com.atsuishio.superbwarfare.block.BlueprintResearchTableBlock
import com.atsuishio.superbwarfare.block.VehicleAssemblingTableBlock
import com.atsuishio.superbwarfare.block.property.BlockPart
import com.atsuishio.superbwarfare.init.ModBlocks
import com.atsuishio.superbwarfare.init.ModItems
import com.mojang.datafixers.util.Pair
import net.minecraft.advancements.critereon.StatePropertiesPredicate
import net.minecraft.data.loot.BlockLootSubProvider
import net.minecraft.world.flag.FeatureFlags
import net.minecraft.world.item.Item
import net.minecraft.world.item.enchantment.Enchantments
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.properties.BedPart
import net.minecraft.world.level.storage.loot.LootPool
import net.minecraft.world.level.storage.loot.LootTable
import net.minecraft.world.level.storage.loot.entries.LootItem
import net.minecraft.world.level.storage.loot.functions.ApplyBonusCount
import net.minecraft.world.level.storage.loot.functions.CopyNbtFunction
import net.minecraft.world.level.storage.loot.functions.SetItemCountFunction
import net.minecraft.world.level.storage.loot.predicates.LootItemBlockStatePropertyCondition
import net.minecraft.world.level.storage.loot.providers.nbt.ContextNbtProvider
import net.minecraft.world.level.storage.loot.providers.number.ConstantValue
import net.minecraft.world.level.storage.loot.providers.number.UniformGenerator

class ModBlockLootProvider : BlockLootSubProvider(mutableSetOf<Item>(), FeatureFlags.REGISTRY.allFlags()) {
    override fun generate() {
        this.dropSelf(ModBlocks.SANDBAG.get())
        this.dropSelf(ModBlocks.BARBED_WIRE.get())
        this.dropSelf(ModBlocks.JUMP_PAD.get())
        this.dropSelf(ModBlocks.HIGH_ENERGY_EXPLOSIVES_BLOCK.get())
        this.dropSelf(ModBlocks.BOOBY_TRAP.get())
        this.dropSelf(ModBlocks.DRAGON_TEETH.get())
        this.dropSelf(ModBlocks.REFORGING_TABLE.get())
        this.dropSelf(ModBlocks.RESONANCE_BASE.get())
        this.dropSelf(ModBlocks.WEAPON_REPAIR_STATION.get())
        this.dropSelf(ModBlocks.LEAD_BLOCK.get())
        this.dropSelf(ModBlocks.STEEL_BLOCK.get())
        this.dropSelf(ModBlocks.TUNGSTEN_BLOCK.get())
        this.dropSelf(ModBlocks.CEMENTED_CARBIDE_BLOCK.get())
        this.dropSelf(ModBlocks.SILVER_BLOCK.get())
        this.dropSelf(ModBlocks.URANIUM_BLOCK.get())
        this.dropSelf(ModBlocks.CREATIVE_CHARGING_STATION.get())
        this.dropSelf(ModBlocks.FUMO_25.get())
        this.dropSelf(ModBlocks.TRIPOD.get())
        this.dropSelf(ModBlocks.ITEM_DISPLAY_BOARD.get())
        this.dropSelf(ModBlocks.SHELF.get())
        this.dropSelf(ModBlocks.VEHICLE_DEPLOYER.get())
        this.dropSelf(ModBlocks.AIRCRAFT_CATAPULT.get())
        this.dropSelf(ModBlocks.CATAPULT_CONTROLLER.get())
        this.dropSelf(ModBlocks.SUPERB_ITEM_INTERFACE.get())
        this.dropSelf(ModBlocks.CREATIVE_SUPERB_ITEM_INTERFACE.get())
        this.dropSelf(ModBlocks.RAW_GALENA_BLOCK.get())
        this.dropSelf(ModBlocks.RAW_SCHEELITE_BLOCK.get())
        this.dropSelf(ModBlocks.RAW_SILVER_BLOCK.get())
        this.dropSelf(ModBlocks.RAW_URANIUM_BLOCK.get())
        this.dropSelf(ModBlocks.SULFUR_BLOCK.get())
        this.dropSelf(ModBlocks.NITER_BLOCK.get())
        this.add(
            ModBlocks.BLUEPRINT_RESEARCH_TABLE.get(),
            this.applyExplosionDecay(
                ModBlocks.BLUEPRINT_RESEARCH_TABLE.get(), LootTable.lootTable().withPool(
                    LootPool.lootPool().add(
                        LootItem.lootTableItem(ModBlocks.BLUEPRINT_RESEARCH_TABLE.get()).`when`(
                            LootItemBlockStatePropertyCondition.hasBlockStateProperties(
                                ModBlocks.BLUEPRINT_RESEARCH_TABLE.get()
                            ).setProperties(
                                StatePropertiesPredicate.Builder.properties()
                                    .hasProperty(BlueprintResearchTableBlock.PART, BedPart.FOOT)
                            )
                        ).otherwise(LootItem.lootTableItem(Blocks.AIR))
                    )
                )
            )
        )
        this.add(
            ModBlocks.VEHICLE_ASSEMBLING_TABLE.get(),
            this.applyExplosionDecay(
                ModBlocks.VEHICLE_ASSEMBLING_TABLE.get(), LootTable.lootTable().withPool(
                    LootPool.lootPool().add(
                        LootItem.lootTableItem(ModBlocks.VEHICLE_ASSEMBLING_TABLE.get()).`when`(
                            LootItemBlockStatePropertyCondition.hasBlockStateProperties(
                                ModBlocks.VEHICLE_ASSEMBLING_TABLE.get()
                            ).setProperties(
                                StatePropertiesPredicate.Builder.properties()
                                    .hasProperty(VehicleAssemblingTableBlock.BLOCK_PART, BlockPart.FLB)
                            )
                        ).otherwise(LootItem.lootTableItem(Blocks.AIR))
                    )
                )
            )
        )
        this.dropSelf(ModBlocks.BIOGAS_GENERATOR.get())

        this.add(
            ModBlocks.CHARGING_STATION.get(), createCopyNBTDrops(
                ModBlocks.CHARGING_STATION.get(),
                listOf(
                    Pair.of("Energy", "BlockEntityTag.Energy"),
                    Pair.of("id", "BlockEntityTag.id")
                )
            )
        )
        // TODO 修改成和充电站类似的
        this.dropSelf(ModBlocks.NUCLEAR_CHARGING_STATION.get())

        this.add(ModBlocks.GALENA_ORE.get(), this.createOreDrop(ModBlocks.GALENA_ORE.get(), ModItems.GALENA.get()))
        this.add(
            ModBlocks.SCHEELITE_ORE.get(),
            this.createOreDrop(ModBlocks.SCHEELITE_ORE.get(), ModItems.SCHEELITE.get())
        )
        this.add(ModBlocks.SILVER_ORE.get(), this.createOreDrop(ModBlocks.SILVER_ORE.get(), ModItems.RAW_SILVER.get()))
        this.add(
            ModBlocks.URANIUM_ORE.get(),
            this.createOreDrop(ModBlocks.URANIUM_ORE.get(), ModItems.RAW_URANIUM.get())
        )
        this.add(ModBlocks.SULFUR_ORE.get(), this.createSulfurDrop(ModBlocks.SULFUR_ORE.get()))
        this.add(ModBlocks.NITER_ORE.get(), this.createNiterDrop(ModBlocks.NITER_ORE.get()))

        this.add(
            ModBlocks.DEEPSLATE_GALENA_ORE.get(),
            this.createOreDrop(ModBlocks.DEEPSLATE_GALENA_ORE.get(), ModItems.GALENA.get())
        )
        this.add(
            ModBlocks.DEEPSLATE_SCHEELITE_ORE.get(),
            this.createOreDrop(ModBlocks.DEEPSLATE_SCHEELITE_ORE.get(), ModItems.SCHEELITE.get())
        )
        this.add(
            ModBlocks.DEEPSLATE_SILVER_ORE.get(),
            this.createOreDrop(ModBlocks.DEEPSLATE_SILVER_ORE.get(), ModItems.RAW_SILVER.get())
        )
        this.add(
            ModBlocks.DEEPSLATE_URANIUM_ORE.get(),
            this.createOreDrop(ModBlocks.DEEPSLATE_URANIUM_ORE.get(), ModItems.RAW_URANIUM.get())
        )
        this.add(ModBlocks.DEEPSLATE_SULFUR_ORE.get(), this.createSulfurDrop(ModBlocks.DEEPSLATE_SULFUR_ORE.get()))
        this.add(ModBlocks.DEEPSLATE_NITER_ORE.get(), this.createNiterDrop(ModBlocks.DEEPSLATE_NITER_ORE.get()))

        this.add(
            ModBlocks.CONTAINER.get(), LootTable.lootTable().withPool(
                this.applyExplosionCondition(
                    ModBlocks.CONTAINER.get(),
                    LootPool.lootPool().setRolls(ConstantValue.exactly(1f))
                        .add(LootItem.lootTableItem(ModBlocks.CONTAINER.get()))
                        .apply(
                            CopyNbtFunction.copyData(ContextNbtProvider.BLOCK_ENTITY)
                                .copy("Entity", "BlockEntityTag.Entity")
                                .copy("EntityType", "BlockEntityTag.EntityType")
                        )
                )
            )
        )
        this.add(
            ModBlocks.SMALL_CONTAINER.get(), LootTable.lootTable().withPool(
                this.applyExplosionCondition(
                    ModBlocks.SMALL_CONTAINER.get(),
                    LootPool.lootPool().setRolls(ConstantValue.exactly(1f))
                        .add(LootItem.lootTableItem(ModBlocks.SMALL_CONTAINER.get()))
                        .apply(
                            CopyNbtFunction.copyData(ContextNbtProvider.BLOCK_ENTITY)
                                .copy("LootTable", "BlockEntityTag.LootTable")
                                .copy("LootTableSeed", "BlockEntityTag.LootTableSeed")
                        )
                )
            )
        )
        this.add(
            ModBlocks.LUCKY_CONTAINER.get(), LootTable.lootTable().withPool(
                this.applyExplosionCondition(
                    ModBlocks.LUCKY_CONTAINER.get(),
                    LootPool.lootPool().setRolls(ConstantValue.exactly(1f))
                        .add(LootItem.lootTableItem(ModBlocks.LUCKY_CONTAINER.get()))
                        .apply(
                            CopyNbtFunction.copyData(ContextNbtProvider.BLOCK_ENTITY)
                                .copy("Location", "BlockEntityTag.Location")
                                .copy("Icon", "BlockEntityTag.Icon")
                        )
                )
            )
        )
    }

    override fun getKnownBlocks(): Iterable<Block> {
        return Iterable { ModBlocks.REGISTRY.getEntries().stream().map { it.get() }.iterator() }
    }

    fun createCopyNBTDrops(pBlock: Block, paths: List<Pair<String, String>>): LootTable.Builder {
        val pool = LootPool.lootPool().setRolls(ConstantValue.exactly(1f)).add(LootItem.lootTableItem(pBlock))
        if (!paths.isEmpty()) {
            val copy = CopyNbtFunction.copyData(ContextNbtProvider.BLOCK_ENTITY)
            for (path in paths) {
                copy.copy(path.getFirst(), path.getSecond())
            }
            pool.apply(copy)
        }
        return LootTable.lootTable().withPool(this.applyExplosionCondition(pBlock, pool))
    }

    private fun createSulfurDrop(block: Block): LootTable.Builder {
        return createSilkTouchDispatchTable(
            block,
            this.applyExplosionDecay(
                block,
                LootItem.lootTableItem(ModItems.SULFUR.get())
                    .apply(SetItemCountFunction.setCount(UniformGenerator.between(4.0f, 5.0f)))
                    .apply(ApplyBonusCount.addUniformBonusCount(Enchantments.BLOCK_FORTUNE))
            )
        )
    }

    private fun createNiterDrop(block: Block): LootTable.Builder {
        return createSilkTouchDispatchTable(
            block,
            this.applyExplosionDecay(
                block,
                LootItem.lootTableItem(ModItems.NITER.get())
                    .apply(SetItemCountFunction.setCount(UniformGenerator.between(4.0f, 9.0f)))
                    .apply(ApplyBonusCount.addUniformBonusCount(Enchantments.BLOCK_FORTUNE))
            )
        )
    }
}
