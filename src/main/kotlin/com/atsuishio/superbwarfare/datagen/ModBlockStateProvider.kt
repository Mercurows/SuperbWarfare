package com.atsuishio.superbwarfare.datagen

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.block.BoobyTrapBlock
import com.atsuishio.superbwarfare.block.ItemDisplayBoardBlock
import com.atsuishio.superbwarfare.init.ModBlocks
import net.minecraft.core.Direction
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.data.PackOutput
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.level.block.Block
import net.neoforged.neoforge.client.model.generators.BlockStateProvider
import net.neoforged.neoforge.client.model.generators.ConfiguredModel
import net.neoforged.neoforge.client.model.generators.ModelFile.UncheckedModelFile
import net.neoforged.neoforge.common.data.ExistingFileHelper
import net.neoforged.neoforge.registries.DeferredHolder

class ModBlockStateProvider(output: PackOutput, exFileHelper: ExistingFileHelper) :
    BlockStateProvider(output, Mod.MODID, exFileHelper) {
    override fun registerStatesAndModels() {
        horizontalBlock(ModBlocks.BARBED_WIRE.get(), UncheckedModelFile(modLoc("block/barbed_wire")))
        simpleBlock(ModBlocks.HIGH_ENERGY_EXPLOSIVES_BLOCK.get(), models().cubeBottomTop(
            "high_energy_explosives_block", modLoc("block/high_energy_explosives_block_side"),
            modLoc("block/high_energy_explosives_block_bottom"), modLoc("block/high_energy_explosives_block_top")))
        val boobyTrapOn = models().cubeAll("booby_trap", modLoc("block/booby_trap"))
        val boobyTrapOff = models().cubeAll("booby_trap_off", modLoc("block/booby_trap_off"))
        getVariantBuilder(ModBlocks.BOOBY_TRAP.get()).forAllStates { state ->
            ConfiguredModel.builder().modelFile(if (state.getValue(BoobyTrapBlock.OFF)) boobyTrapOff else boobyTrapOn).build()
        }
        horizontalBlock(ModBlocks.JUMP_PAD.get(), UncheckedModelFile(modLoc("block/jump_pad")))
        horizontalBlock(ModBlocks.REFORGING_TABLE.get(), UncheckedModelFile(modLoc("block/reforging_table")))
        horizontalBlock(ModBlocks.WEAPON_REPAIR_STATION.get(), UncheckedModelFile(modLoc("block/weapon_repair_station")))
        simpleBlock(ModBlocks.RESONANCE_BASE.get(), models().getBuilder("resonance_base")
            .texture("particle", mcLoc("block/gray_glazed_terracotta")))
        simpleBlock(ModBlocks.SHELF.get(), models().cubeAll("shelf", modLoc("bedrock/block/shelf_top"))
            .texture("particle", mcLoc("block/white_concrete")))
        horizontalBlock(ModBlocks.CONTAINER.get(), UncheckedModelFile(modLoc("block/container")))
        horizontalBlock(ModBlocks.SMALL_CONTAINER.get(), UncheckedModelFile(modLoc("block/small_container")))
        horizontalBlock(ModBlocks.LUCKY_CONTAINER.get(), UncheckedModelFile(modLoc("block/container")))
        horizontalBlock(
            ModBlocks.CHARGING_STATION.get(), models().cube(
                "charging_station",
                modLoc("block/charging_station_bottom"),
                modLoc("block/charging_station_top"),
                modLoc("block/charging_station_front"),
                modLoc("block/charging_station_side"),
                modLoc("block/charging_station_side"),
                modLoc("block/charging_station_side")
            ).texture("particle", modLoc("block/charging_station_front"))
        )
        horizontalBlock(
            ModBlocks.CREATIVE_CHARGING_STATION.get(), models().cube(
                "creative_charging_station",
                modLoc("block/creative_charging_station_bottom"),
                modLoc("block/creative_charging_station_top"),
                modLoc("block/creative_charging_station_front"),
                modLoc("block/creative_charging_station_side"),
                modLoc("block/creative_charging_station_side"),
                modLoc("block/creative_charging_station_side")
            ).texture("particle", modLoc("block/creative_charging_station_front"))
        )
        horizontalBlock(
            ModBlocks.NUCLEAR_CHARGING_STATION.get(), models().cube(
                "nuclear_charging_station",
                modLoc("block/nuclear_charging_station_bottom"),
                modLoc("block/nuclear_charging_station_top"),
                modLoc("block/nuclear_charging_station_front"),
                modLoc("block/nuclear_charging_station_side"),
                modLoc("block/nuclear_charging_station_side"),
                modLoc("block/nuclear_charging_station_side")
            ).texture("particle", modLoc("block/nuclear_charging_station_front"))
        )
        horizontalBlock(
            ModBlocks.VEHICLE_DEPLOYER.get(), models().cubeBottomTop(
                "vehicle_deployer", modLoc("block/vehicle_deployer_side"),
                modLoc("block/vehicle_deployer_bottom"), modLoc("block/vehicle_deployer_top")
            ).texture("particle", modLoc("block/vehicle_deployer_bottom"))
        )
        horizontalBlock(
            ModBlocks.VEHICLE_ASSEMBLING_TABLE.get(),
            UncheckedModelFile(modLoc("block/vehicle_assembling_table"))
        )
        horizontalBlock(
            ModBlocks.BLUEPRINT_RESEARCH_TABLE.get(),
            UncheckedModelFile(modLoc("block/blueprint_research_table"))
        )
        simpleBlock(
            ModBlocks.BIOGAS_GENERATOR.get(), models().cubeBottomTop(
                "biogas_generator",
                modLoc("block/biogas_generator_side"),
                modLoc("block/biogas_generator_bottom"),
                modLoc("block/biogas_generator_top")
            ).texture("particle", modLoc("block/biogas_generator_side"))
        )

        horizontalBlock(
            ModBlocks.CATAPULT_CONTROLLER.get(), models().cube(
                "catapult_controller",
                modLoc("block/vehicle_deployer_bottom"),
                modLoc("block/aircraft_catapult_controller_top"),
                modLoc("block/aircraft_catapult_controller_side"),
                modLoc("block/aircraft_catapult_controller_side"),
                modLoc("block/aircraft_catapult_side2"),
                modLoc("block/aircraft_catapult_side2")
            ).texture("particle", modLoc("block/aircraft_catapult_top"))
        )

        horizontalBlock(
            ModBlocks.AIRCRAFT_CATAPULT.get(), models().cube(
                "aircraft_catapult",
                modLoc("block/vehicle_deployer_bottom"),
                modLoc("block/aircraft_catapult_top"),
                modLoc("block/aircraft_catapult_side"),
                modLoc("block/aircraft_catapult_side"),
                modLoc("block/aircraft_catapult_side2"),
                modLoc("block/aircraft_catapult_side2")
            ).texture("particle", modLoc("block/aircraft_catapult_top"))
        )

        directionalBlock(
            ModBlocks.SUPERB_ITEM_INTERFACE.get(), models().cubeBottomTop(
                "superb_item_interface",
                modLoc("block/superb_item_interface_side"),
                modLoc("block/superb_item_interface_bottom"),
                modLoc("block/superb_item_interface_top")
            ).texture("particle", modLoc("block/superb_item_interface_bottom"))
        )

        directionalBlock(
            ModBlocks.CREATIVE_SUPERB_ITEM_INTERFACE.get(), models().cubeBottomTop(
                "creative_superb_item_interface",
                modLoc("block/creative_superb_item_interface_side"),
                modLoc("block/creative_superb_item_interface_bottom"),
                modLoc("block/creative_superb_item_interface_top")
            ).texture("particle", modLoc("block/creative_superb_item_interface_bottom"))
        )

        blockWithItem(ModBlocks.GALENA_ORE)
        blockWithItem(ModBlocks.DEEPSLATE_GALENA_ORE)
        blockWithItem(ModBlocks.SCHEELITE_ORE)
        blockWithItem(ModBlocks.DEEPSLATE_SCHEELITE_ORE)
        blockWithItem(ModBlocks.LEAD_BLOCK)
        blockWithItem(ModBlocks.STEEL_BLOCK)
        blockWithItem(ModBlocks.TUNGSTEN_BLOCK)
        blockWithItem(ModBlocks.CEMENTED_CARBIDE_BLOCK)
        blockWithItem(ModBlocks.SILVER_ORE)
        blockWithItem(ModBlocks.DEEPSLATE_SILVER_ORE)
        blockWithItem(ModBlocks.SILVER_BLOCK)
        blockWithItem(ModBlocks.URANIUM_ORE)
        blockWithItem(ModBlocks.DEEPSLATE_URANIUM_ORE)
        blockWithItem(ModBlocks.URANIUM_BLOCK)
        blockWithItem(ModBlocks.SULFUR_ORE)
        blockWithItem(ModBlocks.DEEPSLATE_SULFUR_ORE)
        blockWithItem(ModBlocks.SULFUR_BLOCK)
        blockWithItem(ModBlocks.NITER_ORE)
        blockWithItem(ModBlocks.DEEPSLATE_NITER_ORE)
        blockWithItem(ModBlocks.NITER_BLOCK)
        blockWithItem(ModBlocks.RAW_GALENA_BLOCK)
        blockWithItem(ModBlocks.RAW_SCHEELITE_BLOCK)
        blockWithItem(ModBlocks.RAW_SILVER_BLOCK)
        blockWithItem(ModBlocks.RAW_URANIUM_BLOCK)

        horizontalBlock(ModBlocks.FUMO_25.get(), UncheckedModelFile(modLoc("block/fumo_25")))
        simpleBlock(ModBlocks.TRIPOD.get(), UncheckedModelFile(modLoc("block/tripod")))

        getVariantBuilder(ModBlocks.ITEM_DISPLAY_BOARD.get()).forAllStatesExcept({ state ->
            val facing = state.getValue(ItemDisplayBoardBlock.FACING)
            val (rotationX, rotationY) = when (facing) {
                Direction.DOWN -> 90 to 0
                Direction.UP -> 270 to 0
                Direction.NORTH -> 0 to 0
                Direction.EAST -> 0 to 90
                Direction.SOUTH -> 0 to 180
                Direction.WEST -> 0 to 270
            }
            ConfiguredModel.builder()
                .modelFile(UncheckedModelFile(modLoc("block/item_display_board")))
                .rotationX(rotationX)
                .rotationY(rotationY)
                .build()
        }, ItemDisplayBoardBlock.ROTATION)
    }

    private fun name(block: Block): String {
        return key(block).getPath()
    }

    private fun key(block: Block): ResourceLocation {
        return BuiltInRegistries.BLOCK.getKey(block)
    }

    private fun blockItem(blockRegistryObject: DeferredHolder<Block, out Block>) {
        simpleBlockItem(
            blockRegistryObject.get(), UncheckedModelFile(
                Mod.MODID + ":block/" + BuiltInRegistries.BLOCK.getKey(blockRegistryObject.get()).path
            )
        )
    }

    private fun blockWithItem(blockRegistryObject: DeferredHolder<Block, out Block>) {
        simpleBlockWithItem(blockRegistryObject.get(), cubeAll(blockRegistryObject.get()))
    }
}
