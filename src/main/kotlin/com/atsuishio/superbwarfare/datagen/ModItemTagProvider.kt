package com.atsuishio.superbwarfare.datagen

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.data.attachment.AttachmentSlots
import com.atsuishio.superbwarfare.data.gun.value.AttachmentType
import com.atsuishio.superbwarfare.init.ModItems
import com.atsuishio.superbwarfare.init.ModPerks
import com.atsuishio.superbwarfare.init.ModTags
import com.atsuishio.superbwarfare.init.ModTags.commonItemTag
import com.atsuishio.superbwarfare.item.misc.PerkItem
import com.atsuishio.superbwarfare.perk.Perk
import net.minecraft.core.HolderLookup
import net.minecraft.core.component.DataComponents
import net.minecraft.data.PackOutput
import net.minecraft.data.tags.ItemTagsProvider
import net.minecraft.tags.ItemTags
import net.minecraft.world.item.Item
import net.minecraft.world.item.Items
import net.minecraft.world.item.Rarity
import net.minecraft.world.level.block.Block
import net.neoforged.neoforge.common.Tags
import net.neoforged.neoforge.common.data.ExistingFileHelper
import net.neoforged.neoforge.registries.DeferredHolder
import java.util.concurrent.CompletableFuture

typealias PerkRegistry = DeferredHolder<Perk, out Perk>

class ModItemTagProvider(
    packOutput: PackOutput,
    providerCompletableFuture: CompletableFuture<HolderLookup.Provider>,
    tagLookupCompletableFuture: CompletableFuture<TagLookup<Block>>,
    existingFileHelper: ExistingFileHelper
) : ItemTagsProvider(packOutput, providerCompletableFuture, tagLookupCompletableFuture, Mod.MODID, existingFileHelper) {
    override fun addTags(pProvider: HolderLookup.Provider) {
        this.tag(Tags.Items.DUSTS).addTags(
            commonItemTag("dusts/coal_coke"),
            commonItemTag("dusts/coal"),
            commonItemTag("dusts/iron"),
            commonItemTag("dusts/tungsten"),
            commonItemTag("dusts/scheelite"),
            commonItemTag("dusts/sulfur")
        )
        this.tag(commonItemTag("dusts/coal_coke")).add(ModItems.COAL_POWDER.get())
        this.tag(commonItemTag("dusts/coal")).add(ModItems.COAL_POWDER.get())
        this.tag(commonItemTag("dusts/iron")).add(ModItems.IRON_POWDER.get())
        this.tag(commonItemTag("dusts/tungsten")).add(ModItems.TUNGSTEN_POWDER.get())
        this.tag(commonItemTag("dusts/scheelite")).add(ModItems.TUNGSTEN_POWDER.get())
        this.tag(commonItemTag("dusts/sulfur")).add(ModItems.SULFUR.get())

        this.tag(Tags.Items.GEMS).addTags(
            commonItemTag("gems/niter")
        )
        this.tag(commonItemTag("gems/niter")).add(ModItems.NITER.get())

        this.tag(Tags.Items.INGOTS).addTags(
            commonItemTag("ingots/lead"),
            commonItemTag("ingots/steel"),
            commonItemTag("ingots/tungsten"),
            commonItemTag("ingots/silver"),
            commonItemTag("ingots/scheelite"),
            commonItemTag("ingots/uranium")
        )
        this.tag(commonItemTag("ingots/lead")).add(ModItems.LEAD_INGOT.get())
        this.tag(commonItemTag("ingots/steel")).add(ModItems.STEEL_INGOT.get())
        this.tag(commonItemTag("ingots/tungsten")).add(ModItems.TUNGSTEN_INGOT.get())
        // 这个tag仅用于其他mod配方兼容，自己家配方不用这个
        this.tag(commonItemTag("ingots/scheelite")).add(ModItems.TUNGSTEN_INGOT.get())
        this.tag(commonItemTag("ingots/silver")).add(ModItems.SILVER_INGOT.get())
        this.tag(commonItemTag("ingots/uranium")).add(ModItems.URANIUM_INGOT.get())

        this.tag(ModTags.Items.INGOTS_CEMENTED_CARBIDE).add(ModItems.CEMENTED_CARBIDE_INGOT.get())

        this.tag(Tags.Items.STORAGE_BLOCKS).addTags(
            commonItemTag("storage_blocks/lead"),
            commonItemTag("storage_blocks/steel"),
            commonItemTag("storage_blocks/tungsten"),
            commonItemTag("storage_blocks/silver"),
            commonItemTag("storage_blocks/uranium"),
            commonItemTag("storage_blocks/sulfur"),
            commonItemTag("storage_blocks/niter"),
            commonItemTag("storage_blocks/raw_lead"),
            commonItemTag("storage_blocks/raw_tungsten"),
            commonItemTag("storage_blocks/raw_silver"),
            commonItemTag("storage_blocks/raw_scheelite"),
            commonItemTag("storage_blocks/raw_uranium"),
        )
        this.tag(commonItemTag("storage_blocks/lead")).add(ModItems.LEAD_BLOCK.get())
        this.tag(commonItemTag("storage_blocks/steel")).add(ModItems.STEEL_BLOCK.get())
        this.tag(commonItemTag("storage_blocks/tungsten")).add(ModItems.TUNGSTEN_BLOCK.get())
        this.tag(commonItemTag("storage_blocks/scheelite")).add(ModItems.TUNGSTEN_BLOCK.get())
        this.tag(commonItemTag("storage_blocks/silver")).add(ModItems.SILVER_BLOCK.get())
        this.tag(commonItemTag("storage_blocks/uranium")).add(ModItems.URANIUM_BLOCK.get())
        this.tag(commonItemTag("storage_blocks/sulfur")).add(ModItems.SULFUR_BLOCK.get())
        this.tag(commonItemTag("storage_blocks/niter")).add(ModItems.NITER_BLOCK.get())

        this.tag(commonItemTag("storage_blocks/raw_lead")).add(ModItems.RAW_GALENA_BLOCK.get())
        this.tag(commonItemTag("storage_blocks/raw_tungsten")).add(ModItems.RAW_SCHEELITE_BLOCK.get())
        this.tag(commonItemTag("storage_blocks/raw_scheelite")).add(ModItems.RAW_SCHEELITE_BLOCK.get())
        this.tag(commonItemTag("storage_blocks/raw_silver")).add(ModItems.RAW_SILVER_BLOCK.get())
        this.tag(commonItemTag("storage_blocks/raw_uranium")).add(ModItems.RAW_URANIUM_BLOCK.get())

        this.tag(ModTags.Items.STORAGE_BLOCK_CEMENTED_CARBIDE).add(ModItems.CEMENTED_CARBIDE_BLOCK.get())

        this.tag(Tags.Items.ORES)
            .addTags(
                commonItemTag("ores/lead"),
                commonItemTag("ores/tungsten"),
                commonItemTag("ores/scheelite"),
                commonItemTag("ores/silver"),
                commonItemTag("ores/uranium"),
                commonItemTag("ores/sulfur"),
                commonItemTag("ores/niter")
            )
        this.tag(commonItemTag("ores/lead")).add(ModItems.GALENA_ORE.get(), ModItems.DEEPSLATE_GALENA_ORE.get())
        this.tag(commonItemTag("ores/tungsten"))
            .add(ModItems.SCHEELITE_ORE.get(), ModItems.DEEPSLATE_SCHEELITE_ORE.get())
        this.tag(commonItemTag("ores/scheelite"))
            .add(ModItems.SCHEELITE_ORE.get(), ModItems.DEEPSLATE_SCHEELITE_ORE.get())
        this.tag(commonItemTag("ores/silver")).add(ModItems.SILVER_ORE.get(), ModItems.DEEPSLATE_SILVER_ORE.get())
        this.tag(commonItemTag("ores/uranium")).add(ModItems.URANIUM_ORE.get(), ModItems.DEEPSLATE_URANIUM_ORE.get())
        this.tag(commonItemTag("ores/sulfur")).add(ModItems.SULFUR_ORE.get(), ModItems.DEEPSLATE_SULFUR_ORE.get())
        this.tag(commonItemTag("ores/niter")).add(ModItems.NITER_ORE.get(), ModItems.DEEPSLATE_NITER_ORE.get())

        this.tag(Tags.Items.RAW_MATERIALS).addTags(
            commonItemTag("raw_materials/lead"),
            commonItemTag("raw_materials/tungsten"),
            commonItemTag("raw_materials/scheelite"),
            commonItemTag("raw_materials/silver"),
            commonItemTag("raw_materials/uranium"),
        )
        this.tag(commonItemTag("raw_materials/lead")).add(ModItems.GALENA.get())
        this.tag(commonItemTag("raw_materials/tungsten")).add(ModItems.SCHEELITE.get())
        this.tag(commonItemTag("raw_materials/scheelite")).add(ModItems.SCHEELITE.get())
        this.tag(commonItemTag("raw_materials/silver")).add(ModItems.RAW_SILVER.get())
        this.tag(commonItemTag("raw_materials/uranium")).add(ModItems.RAW_URANIUM.get())

        this.tag(Tags.Items.ORE_RATES_SINGULAR).add(
            ModItems.GALENA_ORE.get(), ModItems.DEEPSLATE_GALENA_ORE.get(),
            ModItems.SCHEELITE_ORE.get(), ModItems.DEEPSLATE_SCHEELITE_ORE.get(),
            ModItems.SILVER_ORE.get(), ModItems.DEEPSLATE_SILVER_ORE.get(),
            ModItems.URANIUM_ORE.get(), ModItems.DEEPSLATE_URANIUM_ORE.get(),
            ModItems.SULFUR_ORE.get(), ModItems.DEEPSLATE_SULFUR_ORE.get(),
            ModItems.NITER_ORE.get(), ModItems.DEEPSLATE_NITER_ORE.get()
        )

        this.tag(Tags.Items.ORES_IN_GROUND_STONE).add(
            ModItems.GALENA_ORE.get(),
            ModItems.SCHEELITE_ORE.get(),
            ModItems.SILVER_ORE.get(),
            ModItems.URANIUM_ORE.get(),
            ModItems.SULFUR_ORE.get(),
            ModItems.NITER_ORE.get()
        )
        this.tag(Tags.Items.ORES_IN_GROUND_DEEPSLATE).add(
            ModItems.DEEPSLATE_GALENA_ORE.get(),
            ModItems.DEEPSLATE_SCHEELITE_ORE.get(),
            ModItems.DEEPSLATE_SILVER_ORE.get(),
            ModItems.DEEPSLATE_URANIUM_ORE.get(),
            ModItems.DEEPSLATE_SULFUR_ORE.get(),
            ModItems.DEEPSLATE_NITER_ORE.get()
        )

        this.tag(commonItemTag("plates"))
            .addTags(commonItemTag("plates/copper"), commonItemTag("plates/steel"), commonItemTag("plates/plastic"))
        this.tag(commonItemTag("plates/copper")).add(ModItems.COPPER_PLATE.get())
        this.tag(commonItemTag("plates/steel")).add(ModItems.STEEL_PLATE.get())
        this.tag(commonItemTag("plates/plastic")).add(ModItems.ENGINEERING_PLASTIC.get())

        this.tag(commonItemTag("tools/crowbar")).add(ModItems.CROWBAR.get())

        this.tag(ModTags.Items.HAMMER).add(
            ModItems.HAMMER.get(),
            ModItems.GOLDEN_HAMMER.get(),
            ModItems.STEEL_HAMMER.get(),
            ModItems.DIAMOND_HAMMER.get(),
            ModItems.CEMENTED_CARBIDE_HAMMER.get(),
            ModItems.NETHERITE_HAMMER.get()
        )
        this.tag(ModTags.Items.TOOLS_HAMMER).addTag(ModTags.Items.HAMMER)

        this.tag(Tags.Items.ARMORS).add(
            ModItems.RU_HELMET_6B47.get(),
            ModItems.US_HELMET_PASGT.get(),
            ModItems.GE_HELMET_M_35.get(),
            ModItems.RU_CHEST_6B43.get(),
            ModItems.US_CHEST_IOTV.get()
        )

        this.tag(ItemTags.CHEST_ARMOR).add(
            ModItems.RU_CHEST_6B43.get(),
            ModItems.US_CHEST_IOTV.get()
        )
        this.tag(ItemTags.CHEST_ARMOR_ENCHANTABLE).add(
            ModItems.RU_CHEST_6B43.get(),
            ModItems.US_CHEST_IOTV.get()
        )

        this.tag(ItemTags.HEAD_ARMOR).add(
            ModItems.RU_HELMET_6B47.get(),
            ModItems.US_HELMET_PASGT.get(),
            ModItems.GE_HELMET_M_35.get()
        )
        this.tag(ItemTags.HEAD_ARMOR_ENCHANTABLE).add(
            ModItems.RU_HELMET_6B47.get(),
            ModItems.US_HELMET_PASGT.get(),
            ModItems.GE_HELMET_M_35.get()
        )

        this.tag(ModTags.Items.RESEARCH_FUEL).add(Items.GUNPOWDER, Items.GLOWSTONE_DUST, Items.REDSTONE, Items.SUGAR)

        // 专门给其他模组添加动画用的枪械武器分类 tag
        this.tag(ModTags.Items.ANIMATED_PISTOL).add(
            ModItems.TASER.get(),
            ModItems.GLOCK_17.get(),
            ModItems.GLOCK_18.get(),
            ModItems.MP_443.get(),
            ModItems.M_1911.get(),
            ModItems.TRACHELIUM.get(),
            ModItems.REPAIR_TOOL.get(),
            ModItems.GRAVITY_GUN.get(),
            ModItems.SUPERB_GRAVITY_GUN.get()
        )
        this.tag(ModTags.Items.ANIMATED_SNIPER).add(
            ModItems.MOSIN_NAGANT.get(),
            ModItems.SVD.get(),
            ModItems.AWM.get(),
            ModItems.NTW_20.get()
        )
        this.tag(ModTags.Items.ANIMATED_RIFLE).add(
            ModItems.AK_47.get(),
            ModItems.AK_12.get(),
            ModItems.A_762.get(),
            ModItems.SKS.get(),
            ModItems.M_4.get(),
            ModItems.HK_416.get(),
            ModItems.QBZ_95.get(),
            ModItems.QBZ_191.get(),
            ModItems.INSIDIOUS.get(),
            ModItems.MK_14.get(),
            ModItems.MARLIN.get(),
            ModItems.K_98.get(),
            ModItems.HANYANG_88.get(),
            ModItems.HANYANG_88_RE.get(),
            ModItems.M_98B.get(),
            ModItems.SENTINEL.get(),
            ModItems.HUNTING_RIFLE.get(),
            ModItems.QL_1031.get()
        )
        this.tag(ModTags.Items.ANIMATED_SHOTGUN).add(
            ModItems.HOMEMADE_SHOTGUN.get(),
            ModItems.M_870.get(),
            ModItems.M_1897.get(),
            ModItems.AA_12.get(),
            ModItems.M_79.get(),
            ModItems.GP_25.get(),
            ModItems.SECONDARY_CATACLYSM.get()
        )
        this.tag(ModTags.Items.ANIMATED_SMG).add(
            ModItems.MP_5.get(),
            ModItems.VECTOR.get()
        )
        this.tag(ModTags.Items.ANIMATED_RPG).add(
            ModItems.RPG.get(),
            ModItems.JAVELIN.get(),
            ModItems.IGLA_9K38.get()
        )
        this.tag(ModTags.Items.ANIMATED_MG).add(
            ModItems.DEVOTION.get(),
            ModItems.RPK.get(),
            ModItems.M_60.get(),
            ModItems.M_2_HB.get()
        )
        this.tag(ModTags.Items.ANIMATED_MINIGUN).add(
            ModItems.MINIGUN.get()
        )

        ModItems.GUNS.getEntries().forEach {
            this.tag(ModTags.Items.GUN).add(it.get())
        }

        this.tag(ModTags.Items.SMG).add(ModItems.VECTOR.get(), ModItems.MP_5.get())
        this.tag(ModTags.Items.RIFLE).add(
            ModItems.M_4.get(),
            ModItems.HK_416.get(),
            ModItems.SKS.get(),
            ModItems.MK_14.get(),
            ModItems.MARLIN.get(),
            ModItems.AK_47.get(),
            ModItems.AK_12.get(),
            ModItems.A_762.get(),
            ModItems.QBZ_95.get(),
            ModItems.QBZ_191.get()
        )
        this.tag(ModTags.Items.SNIPER_RIFLE).add(
            ModItems.HUNTING_RIFLE.get(),
            ModItems.SENTINEL.get(),
            ModItems.NTW_20.get(),
            ModItems.SVD.get(),
            ModItems.M_98B.get(),
            ModItems.K_98.get(),
            ModItems.HANYANG_88.get(),
            ModItems.HANYANG_88_RE.get(),
            ModItems.MOSIN_NAGANT.get(),
            ModItems.AWM.get(),
            ModItems.QL_1031.get()
        )
        this.tag(ModTags.Items.SHOTGUN)
            .add(ModItems.HOMEMADE_SHOTGUN.get(), ModItems.M_870.get(), ModItems.M_1897.get(), ModItems.AA_12.get())
        this.tag(ModTags.Items.MACHINE_GUN).add(ModItems.MINIGUN.get(), ModItems.M_2_HB.get())
        this.tag(ModTags.Items.LAUNCHER).add(
            ModItems.RPG.get(), ModItems.JAVELIN.get(), ModItems.IGLA_9K38.get(),
            ModItems.M_79.get(), ModItems.GP_25.get(), ModItems.SECONDARY_CATACLYSM.get(),
            ModItems.SUPER_STAR_SHOOTER.get()
        )

        this.tag(ModTags.Items.MILITARY_ARMOR).add(ModItems.RU_CHEST_6B43.get(), ModItems.US_CHEST_IOTV.get())

        this.tag(ModTags.Items.BLUEPRINT).addTags(
            ModTags.Items.COMMON_BLUEPRINT, ModTags.Items.RARE_BLUEPRINT, ModTags.Items.EPIC_BLUEPRINT,
            ModTags.Items.LEGENDARY_BLUEPRINT, ModTags.Items.CANNON_BLUEPRINT
        )

        this.tag(ModTags.Items.COMMON_BLUEPRINT).add(
            ModItems.GLOCK_17_BLUEPRINT.get(),
            ModItems.MP_443_BLUEPRINT.get(),
            ModItems.MARLIN_BLUEPRINT.get(),
            ModItems.TASER_BLUEPRINT.get(),
            ModItems.M_1911_BLUEPRINT.get(),
        )

        this.tag(ModTags.Items.RARE_BLUEPRINT).add(
            ModItems.GLOCK_18_BLUEPRINT.get(),
            ModItems.M_79_BLUEPRINT.get(),
            ModItems.M_4_BLUEPRINT.get(),
            ModItems.SKS_BLUEPRINT.get(),
            ModItems.M_870_BLUEPRINT.get(),
            ModItems.AK_47_BLUEPRINT.get(),
            ModItems.K_98_BLUEPRINT.get(),
            ModItems.MOSIN_NAGANT_BLUEPRINT.get(),
            ModItems.HANYANG_88_BLUEPRINT.get(),
            ModItems.M_2_HB_BLUEPRINT.get(),
            ModItems.HK_416_BLUEPRINT.get(),
            ModItems.AK_12_BLUEPRINT.get(),
            ModItems.QBZ_95_BLUEPRINT.get(),
            ModItems.RPG_BLUEPRINT.get(),
            ModItems.M_1897_BLUEPRINT.get(),
            ModItems.MP_5_BLUEPRINT.get(),
            ModItems.NAIL_GUN_BLUEPRINT.get(),
        )

        this.tag(ModTags.Items.EPIC_BLUEPRINT).add(
            ModItems.BOCEK_BLUEPRINT.get(),
            ModItems.RPK_BLUEPRINT.get(),
            ModItems.VECTOR_BLUEPRINT.get(),
            ModItems.MK_14_BLUEPRINT.get(),
            ModItems.M_60_BLUEPRINT.get(),
            ModItems.SVD_BLUEPRINT.get(),
            ModItems.M_98B_BLUEPRINT.get(),
            ModItems.DEVOTION_BLUEPRINT.get(),
            ModItems.INSIDIOUS_BLUEPRINT.get(),
            ModItems.QBZ_191_BLUEPRINT.get(),
            ModItems.AWM_BLUEPRINT.get(),
            ModItems.IGLA_BLUEPRINT.get(),
            ModItems.SENTINEL_BLUEPRINT.get(),
            ModItems.HUNTING_RIFLE_BLUEPRINT.get(),
            ModItems.GP_25_BLUEPRINT.get(),
        )

        this.tag(ModTags.Items.LEGENDARY_BLUEPRINT).add(
            ModItems.AA_12_BLUEPRINT.get(),
            ModItems.NTW_20_BLUEPRINT.get(),
            ModItems.MINIGUN_BLUEPRINT.get(),
            ModItems.JAVELIN_BLUEPRINT.get(),
            ModItems.HANYANG_88_RE_BLUEPRINT.get(),
            ModItems.MK_42_BLUEPRINT.get(),
            ModItems.MLE_1934_BLUEPRINT.get(),
            ModItems.ANNIHILATOR_BLUEPRINT.get(),
            ModItems.HPJ_11_BLUEPRINT.get(),
            ModItems.BL_132_BLUEPRINT.get(),
            ModItems.A_762_BLUEPRINT.get(),
        )

        this.tag(ModTags.Items.SUPERB_BLUEPRINT).add(
            ModItems.SUPER_STAR_SHOOTER_BLUEPRINT.get(),
            ModItems.RAUBTIER_BLUEPRINT.get(),
            ModItems.REFORGING_BLUEPRINT.get(),
        )

        this.tag(ModTags.Items.VIRTUAL_BLUEPRINT).add(
            ModItems.TRACHELIUM_BLUEPRINT.get(),
            ModItems.SECONDARY_CATACLYSM_BLUEPRINT.get(),
            ModItems.QL_1031_BLUEPRINT.get()
        )

        this.tag(ModTags.Items.CANNON_BLUEPRINT).add(
            ModItems.MK_42_BLUEPRINT.get(), ModItems.MLE_1934_BLUEPRINT.get(), ModItems.ANNIHILATOR_BLUEPRINT.get(),
            ModItems.HPJ_11_BLUEPRINT.get(), ModItems.BL_132_BLUEPRINT.get()
        )

        this.tag(ModTags.Items.ENLARGED_COMMON_BLUEPRINT)
            .addTags(ModTags.Items.COMMON_BLUEPRINT, ModTags.Items.RARE_BLUEPRINT)
        this.tag(ModTags.Items.ENLARGED_RARE_BLUEPRINT)
            .addTags(ModTags.Items.RARE_BLUEPRINT, ModTags.Items.EPIC_BLUEPRINT)
        this.tag(ModTags.Items.ENLARGED_EPIC_BLUEPRINT)
            .addTags(ModTags.Items.EPIC_BLUEPRINT, ModTags.Items.LEGENDARY_BLUEPRINT)
        this.tag(ModTags.Items.ENLARGED_LEGENDARY_BLUEPRINT)
            .addTags(ModTags.Items.LEGENDARY_BLUEPRINT, ModTags.Items.SUPERB_BLUEPRINT)

        val swords = arrayOf<Item>(
            ModItems.MILITARY_SHOVEL.get(),
            ModItems.CROWBAR.get(),
            ModItems.CEMENTED_CARBIDE_SWORD.get(),
            ModItems.KNIFE.get(),
            ModItems.KNIFE_6KH2.get(),
            ModItems.KNIFE_SEITENGEWEHR_84.get(),
            ModItems.KNIFE_HANYANG_88_RE_STANDARD.get(),
            ModItems.KNIFE_M1917.get(),
            ModItems.MIAODAO.get(),
            ModItems.T_BATON.get(),
            ModItems.ELECTRIC_BATON.get(),
            ModItems.STEEL_PIPE.get(),
            ModItems.HAMMER.get(),
            ModItems.GOLDEN_HAMMER.get(),
            ModItems.STEEL_HAMMER.get(),
            ModItems.DIAMOND_HAMMER.get(),
            ModItems.CEMENTED_CARBIDE_HAMMER.get(),
            ModItems.NETHERITE_HAMMER.get(),
            ModItems.FIRE_AXE.get()
        )

        this.tag(ItemTags.SWORDS).add(*swords)
        this.tag(ItemTags.SWORD_ENCHANTABLE).add(*swords)

        this.tag(ItemTags.AXES).add(ModItems.MILITARY_SHOVEL.get(), ModItems.CEMENTED_CARBIDE_AXE.get())
        this.tag(ItemTags.SHOVELS).add(ModItems.MILITARY_SHOVEL.get(), ModItems.CEMENTED_CARBIDE_SHOVEL.get())
        this.tag(ItemTags.HOES).add(ModItems.MILITARY_SHOVEL.get(), ModItems.CEMENTED_CARBIDE_HOE.get())
        this.tag(ItemTags.PICKAXES).add(ModItems.CEMENTED_CARBIDE_PICKAXE.get())

        this.tag(ItemTags.MINING_ENCHANTABLE).add(
            ModItems.MILITARY_SHOVEL.get(),
            ModItems.CEMENTED_CARBIDE_AXE.get(),
            ModItems.CEMENTED_CARBIDE_SHOVEL.get(),
            ModItems.CEMENTED_CARBIDE_PICKAXE.get()
        )
        this.tag(ItemTags.VANISHING_ENCHANTABLE).add(
            ModItems.MILITARY_SHOVEL.get(),
            ModItems.CEMENTED_CARBIDE_AXE.get(),
            ModItems.CEMENTED_CARBIDE_SHOVEL.get(),
            ModItems.CEMENTED_CARBIDE_PICKAXE.get(),
            ModItems.CEMENTED_CARBIDE_HOE.get(),
            ModItems.CEMENTED_CARBIDE_SWORD.get()
        )
        this.tag(ItemTags.DURABILITY_ENCHANTABLE).add(
            ModItems.MILITARY_SHOVEL.get(),
            ModItems.CEMENTED_CARBIDE_AXE.get(),
            ModItems.CEMENTED_CARBIDE_SHOVEL.get(),
            ModItems.CEMENTED_CARBIDE_PICKAXE.get(),
            ModItems.CEMENTED_CARBIDE_HOE.get(),
            ModItems.CEMENTED_CARBIDE_SWORD.get()
        )

        this.addPerkTags()
        this.addAttachmentTags()
    }

    private fun addPerkTags() {
        ModItems.PERKS.entries.forEach {
            val item = it.get()
            if (item is PerkItem) {
                when (item.perk.type) {
                    Perk.Type.AMMO -> {
                        this.tag(ModTags.Items.AMMO_PERK).add(item)
                        if (item.perk != ModPerks.BEAST_BULLET.get()) {
                            this.tag(ModTags.Items.RESEARCHABLE_AMMO_PERK).add(item)
                        }
                    }

                    Perk.Type.FUNCTIONAL -> {
                        this.tag(ModTags.Items.FUNCTIONAL_PERK).add(item)
                        this.tag(ModTags.Items.RESEARCHABLE_FUNCTIONAL_PERK).add(item)
                    }

                    Perk.Type.DAMAGE -> {
                        this.tag(ModTags.Items.DAMAGE_PERK).add(item)
                        this.tag(ModTags.Items.RESEARCHABLE_DAMAGE_PERK).add(item)
                    }
                }
            }
        }

        this.tag(ModTags.Items.RESEARCHABLE_AMMO_PERK_COMMON).add(
            perkItem(ModPerks.FLAME_BLADE),
            perkItem(ModPerks.SILVER_BLADE),
            perkItem(ModPerks.AQUA_BULLET),
            perkItem(ModPerks.POISONOUS_BULLET),
            perkItem(ModPerks.INCENDIARY_BULLET),
            perkItem(ModPerks.JHP_BULLET),
            perkItem(ModPerks.LONGER_WIRE),
            perkItem(ModPerks.RIOT_BULLET),
            perkItem(ModPerks.SILVER_BULLET)
        )
        this.tag(ModTags.Items.RESEARCHABLE_AMMO_PERK_RARE).add(
            perkItem(ModPerks.FROSTMOURNE),
            perkItem(ModPerks.CUPID_ARROW),
            perkItem(ModPerks.ARRSOW_DISCORD),
            perkItem(ModPerks.HE_BULLET),
            perkItem(ModPerks.MICRO_MISSILE),
            perkItem(ModPerks.AP_BULLET),
            perkItem(ModPerks.SUPER_HEAVY_BULLET),
            perkItem(ModPerks.SHATTER_CAPS),
            perkItem(ModPerks.ACID_BULLET)
        )
        this.tag(ModTags.Items.RESEARCHABLE_AMMO_PERK_EPIC).add(
            perkItem(ModPerks.BLADE_BULLET),
            perkItem(ModPerks.HOMING_BULLET),
            perkItem(ModPerks.CHAIN_LIGHTNING),
            perkItem(ModPerks.PHASE_PENETRATING_BULLET),
            perkItem(ModPerks.PHOSPHORUS_FLAME_BULLET),
            perkItem(ModPerks.CLUSTER_BOMB),
            perkItem(ModPerks.RUSTED_BLADE)
        )
        this.tag(ModTags.Items.RESEARCHABLE_AMMO_PERK_LEGENDARY).add(
            perkItem(ModPerks.IRRADIATION_BULLET)
        )

        this.tag(ModTags.Items.RESEARCHABLE_FUNCTIONAL_PERK_COMMON).add(
            perkItem(ModPerks.EAGER_EDGE),
            perkItem(ModPerks.FIELD_DOCTOR),
            perkItem(ModPerks.TRIPLE_TAP),
            perkItem(ModPerks.POWERFUL_ATTRACTION),
            perkItem(ModPerks.QUICKDRAW),
            perkItem(ModPerks.SNAPSHOT_SIGHTS)
        )
        this.tag(ModTags.Items.RESEARCHABLE_FUNCTIONAL_PERK_RARE).add(
            perkItem(ModPerks.CAST_NO_SHADOWS),
            perkItem(ModPerks.POWERFUL_COOLER),
            perkItem(ModPerks.SUBSISTENCE),
            perkItem(ModPerks.FOURTH_TIMES_CHARM),
            perkItem(ModPerks.HEAL_CLIP),
            perkItem(ModPerks.REGENERATION)
        )
        this.tag(ModTags.Items.RESEARCHABLE_FUNCTIONAL_PERK_EPIC).add(
            perkItem(ModPerks.BACKPACK_LINKED_MAGAZINE),
            perkItem(ModPerks.ADRENALINE_RUSH),
            perkItem(ModPerks.TURBO_CHARGER),
            perkItem(ModPerks.STRIVING_FOR_PERFECTION),
            perkItem(ModPerks.SHADOWS_OF_SWORD)
        )
        this.tag(ModTags.Items.RESEARCHABLE_FUNCTIONAL_PERK_LEGENDARY).add(
            perkItem(ModPerks.PRACTICE_MAKES_PERFECT),
            perkItem(ModPerks.INTELLIGENT_CHIP)
        )

        this.tag(ModTags.Items.RESEARCHABLE_DAMAGE_PERK_COMMON).add(
            perkItem(ModPerks.BRAIN_STORM),
            perkItem(ModPerks.DESPERADO),
            perkItem(ModPerks.FIREFLY),
            perkItem(ModPerks.GUTSHOT_STRAIGHT),
            perkItem(ModPerks.HEAD_SEEKER),
            perkItem(ModPerks.HIGH_IMPACT_RESERVES),
            perkItem(ModPerks.MAGNIFICENT_HOWL),
            perkItem(ModPerks.VOLT_OVERLOAD)
        )
        this.tag(ModTags.Items.RESEARCHABLE_DAMAGE_PERK_RARE).add(
            perkItem(ModPerks.CRUSHING_FORCE),
            perkItem(ModPerks.KILLING_TALLY),
            perkItem(ModPerks.KILL_CLIP),
            perkItem(ModPerks.MONSTER_HUNTER),
            perkItem(ModPerks.ONE_TWO_PUNCH),
            perkItem(ModPerks.STEADY_RESOLVE),
            perkItem(ModPerks.VORPAL_WEAPON)
        )
        this.tag(ModTags.Items.RESEARCHABLE_DAMAGE_PERK_EPIC).add(
            perkItem(ModPerks.FAIR_MEANS),
            perkItem(ModPerks.TARGET_LOCK),
            perkItem(ModPerks.BATTLE_OF_WITS),
            perkItem(ModPerks.STOP_GAP),
            perkItem(ModPerks.INVISIBLE_BLADE_SHARPNESS)
        )
        this.tag(ModTags.Items.RESEARCHABLE_DAMAGE_PERK_LEGENDARY).add(
            perkItem(ModPerks.SOUL_REAVER)
        )
    }

    private fun perkItem(perk: PerkRegistry): Item {
        return ModItems.PERK_ITEMS[perk]!!.get()
    }

    /**
     * 槽位 → 该槽位已注册的配件物品。
     *
     * tag 结构（`attachment/<桶>`、`attachment/<桶>/<稀有度>`、可研究配件的汇总）**全部由
     * [AttachmentSlots] 注册表生成**，这里只负责"哪个物品属于哪个槽位"：
     * 新增一个配件物品时把 `RegistryObject` 追加到对应槽位的列表里即可，新增槽位则再加一个键。
     */
    private fun attachmentItemsBySlot(): Map<AttachmentType, List<DeferredHolder<Item, out Item>>> = mapOf(
        AttachmentType.STOCK to listOf(
            ModItems.OEM_STOCK_LIGHT,
            ModItems.OEM_STOCK_HEAVY,
            ModItems.STOCK_UBR,
            ModItems.STOCK_PRS,
            ModItems.STOCK_AR_TACTICAL,
            ModItems.STOCK_ZENIT_PT_1,
            ModItems.STOCK_STR,
            ModItems.STOCK_ELITE,
            ModItems.STEEL_PIPE_STOCK
        ),
        AttachmentType.MAGAZINE to listOf(
            ModItems.MAGAZINE_EXTEND,
            ModItems.MAGAZINE_EXTEND_PRO
        ),
        AttachmentType.MUZZLE to listOf(
            ModItems.MEOWLENCER,
            ModItems.HISSILENCER,
            ModItems.SILAOWUNCER,
            ModItems.MILENCER,
            ModItems.RU_SILENCER,
            ModItems.MUZZLE_BRAKE_RU,
            ModItems.MUZZLE_BRAKE_AR,
            ModItems.MUZZLE_BREAK_BIRDCAGE,
            ModItems.MUZZLE_ZENIT_DTK_1,
            ModItems.MUZZLE_COMPENSATOR_R_17,
            ModItems.SILENCER_SUPERB_12,
            ModItems.SILENCER_50_CAL,
            ModItems.AR_SILENCER,
            ModItems.HANDGUN_SILENCER,
            ModItems.OSPREY_SILENCER,
            ModItems.LOUDSPEAKER,
            ModItems.TRIANGULAR_MUZZLE,
            ModItems.LINEAR_MUZZLE,
            ModItems.CROSS_MUZZLE,
            ModItems.STAR_MUZZLE,
            ModItems.LOVE_MUZZLE,
            ModItems.STEEL_PIPE_SILENCER,
            // 刺刀是枪口配件的一种（`IsBayonet`），住同一个 tag
            ModItems.BAYONET_M_9,
            ModItems.BAYONET_6KH2,
            ModItems.BAYONET_SEITENGEWEHR_84,
            ModItems.BAYONET_HANYANG_88_RE_STANDARD,
            ModItems.BAYONET_M_91_30,
            ModItems.BAYONET_TRIANGULAR,
            ModItems.BAYONET_M1917
        ),
        AttachmentType.SCOPE to listOf(
            ModItems.SCOPE_RAISER,
            ModItems.SCOPE_COYOTE,
            ModItems.SCOPE_AIMPOINT_T2,
            ModItems.SCOPE_HANDGUN_RED_DOT,
            ModItems.SCOPE_EOTECH_551,
            ModItems.SCOPE_DRS_TH,
            ModItems.SCOPE_OKP_7,
            ModItems.SCOPE_PKAS,
            ModItems.SCOPE_BRUISER,
            ModItems.SCOPE_ACOG,
            ModItems.SCOPE_1P_78,
            ModItems.SCOPE_SPYGLASS,
            ModItems.SCOPE_PSO_1,
            ModItems.SCOPE_PU,
            ModItems.SCOPE_PK_A,
            ModItems.SCOPE_RANGER,
            ModItems.SCOPE_QMK171,
            ModItems.SCOPE_HAMR,
            ModItems.SCOPE_ELCAN_4X,
            ModItems.SCOPE_LPVO,
            ModItems.SCOPE_SNIPER,
            ModItems.SCOPE_HANYANG_88_RE_STANDARD,
            ModItems.SCOPE_WINEFOX,
            ModItems.STEEL_PIPE_SCOPE
        ),
        AttachmentType.GRIP to listOf(
            ModItems.VERTICAL_GRIP,
            ModItems.GRIP_RECTANGLE_VERTICAL,
            ModItems.TRIANGLE_GRIP,
            ModItems.GRIP_VERTICAL_PINEAPPLE,
            ModItems.GRIP_CQR_GEN2,
            ModItems.GRIP_VERTICAL_BIPOD,
            ModItems.STEEL_PIPE_GRIP
        ),
        AttachmentType.SUBWEAPON to listOf(
            ModItems.SUB_WEAPON_GP_25
        ),
        AttachmentType.CHARM to listOf(
            ModItems.CHARM_PIG,
            ModItems.CHARM_BEE,
            ModItems.CHARM_CHEST,
            ModItems.CHARM_AXOLOTL,
            ModItems.CHARM_COW,
            ModItems.CHARM_SNOWGOLEM,
            ModItems.CHARM_SMALL_CONTAINER,
            ModItems.CHARM_SHEEP,
            ModItems.CHARM_CHICKEN,
            ModItems.CHARM_PUFFERFISH,
            ModItems.CHARM_DOG_TAG,
            ModItems.CHARM_ZOMBIE_HEAD,
            ModItems.CHARM_SKELETON_SKULL,
            ModItems.CHARM_CREEPER_HEAD,
            ModItems.CHARM_AXOLOTL_BLUE,
            ModItems.CHARM_MOOSHROOM,
            ModItems.CHARM_PIGLIN_HEAD,
            ModItems.CHARM_CONTAINER,
            ModItems.CHARM_M67_GRENADE,
            ModItems.CHARM_CAKE,
            ModItems.CHARM_SPIDER_HEAD,
            ModItems.CHARM_FUKAMIZU_FISH,
            ModItems.CHARM_WITHER_SKELETON_SKULL,
            ModItems.CHARM_NETHER_STAR,
            ModItems.CHARM_CONDUIT,
            ModItems.CHARM_RICE_CAKE_FOX_LOLITA,
            ModItems.CHARM_WINEFOX_TAIL,
            ModItems.CHARM_ELDER_GUARDIAN,
            ModItems.CHARM_SUI_CONTAINER,
            ModItems.CHARM_STARS_IL,
            ModItems.CHARM_MK_82,
            ModItems.CHARM_GOLDEN_APPLE,
            ModItems.CHARM_ORANGE_PLUSHIE,
            ModItems.CHARM_HAKUREI_REIMU,
            ModItems.CHARM_KIRISAME_MARISA,
            ModItems.CHARM_FLANDRE_SCARLET,
            ModItems.CHARM_SAIGYOUJI_YUYUKO,
            ModItems.CHARM_HOURAISAN_KAGUYA,
            ModItems.CHARM_MOON_HEART,
            ModItems.CHARM_TYPE_88_CLUSTER_GRENADES,
            ModItems.CHARM_SEPT_WOLVES,
            ModItems.CHARM_ANCIENT_CPU,
            ModItems.CHARM_DRAGON_HEAD,
            ModItems.CHARM_THE_EMPERORS_NEW_CHARM,
            ModItems.CHARM_BEAST,
            ModItems.CHARM_CRYSTAL_POPCORN,
            ModItems.CHARM_GOLDEN_RINGO_GUN_KING_MEDAL,
            ModItems.CHARM_BEACON,
            ModItems.CHARM_SENPAI,
            ModItems.CHARM_MRAHC,
            ModItems.CHARM_EXPERIENCE_BOTTLE,
            ModItems.CHARM_TOTEM_OF_UNDYING,
            ModItems.CHARM_CHIRAM_CORE,
            ModItems.CHARM_LILY,
            ModItems.CHARM_HIRU_HEAD,
            ModItems.CHARM_SWISS_COIL,
            ModItems.CHARM_INSIGNIA_OF_THE_HEART_SEEKER,
            ModItems.CHARM_COOING_BELL,
            ModItems.CHARM_TEMPERED_FEATHER,
            ModItems.CHARM_RADIANT_VOW
        ),
        AttachmentType.LOWER_RAIL to listOf(
            ModItems.LOWER_RAIL_BIPOD,
            ModItems.PEQ_15,
            ModItems.PISTOL_LASER,
            ModItems.HANDGUN_SHIELD,
            ModItems.SUREFIRE_X400_ULTRA_FLASHLIGHT
        ),
        AttachmentType.UPPER_RAIL to listOf(
            ModItems.PEQ_15,
            ModItems.PISTOL_LASER,
            ModItems.STANDARD_GUN_SHIELD,
            ModItems.HYPERION_SHIELD_MODULE,
            ModItems.SUREFIRE_X400_ULTRA_FLASHLIGHT
        ),
        AttachmentType.LEFT_RAIL to listOf(
            ModItems.PEQ_15,
            ModItems.PISTOL_LASER,
            ModItems.RANGE_FINDER,
            ModItems.SUREFIRE_X400_ULTRA_FLASHLIGHT
        ),
        AttachmentType.RIGHT_RAIL to listOf(
            ModItems.PEQ_15,
            ModItems.PISTOL_LASER,
            ModItems.SUREFIRE_X400_ULTRA_FLASHLIGHT
        ),
    )

    private fun addAttachmentTags() {
        val items = attachmentItemsBySlot()

        // 总 tag：所有槽位的并集
        this.tag(ModTags.Items.ATTACHMENT).addTags(
            *AttachmentSlots.ALL
                .mapNotNull { ModTags.Items.ATTACHMENT_BY_SLOT[it.type] }
                .toTypedArray()
        )

        for (slot in AttachmentSlots.ALL) {
            val typeTag = ModTags.Items.ATTACHMENT_BY_SLOT[slot.type] ?: continue
            val rarityTags = ModTags.Items.ATTACHMENT_RARITY_SUFFIXES
                .mapNotNull { (rarity, _) -> ModTags.Items.attachmentRarityTag(slot.type, rarity) }

            this.tag(typeTag).addTags(*rarityTags.toTypedArray())
            // 即使某个稀有度一个配件都没有，也把空 tag 声明出来，保持文件树稳定
            rarityTags.forEach { this.tag(it) }

            items[slot.type].orEmpty().forEach { addAttachmentItem(it, slot.type) }
        }

        // "可研究配件"：各槽位同稀有度的子 tag 的并集
        for ((rarity, researchable) in ModTags.Items.ATTACHMENT_RESEARCHABLE_BY_RARITY) {
            this.tag(researchable).addTags(
                *AttachmentSlots.ALL
                    .filter { it.researchable }
                    .mapNotNull { ModTags.Items.attachmentRarityTag(it.type, rarity) }
                    .toTypedArray()
            )
        }

        // 皮卡汀尼标准瞄准镜：标准导轨枪械通用的那一组镜，顺序与枪械 Scope 列表保持一致。
        // 枪械的 AvailableAttachments.Scope 里写 "#superbwarfare:attachment/scope/picatinny" 即可整组引用。
        this.tag(ModTags.Items.ATTACHMENT_SCOPE_PICATINNY).add(
            ModItems.SCOPE_RAISER.get(),
            ModItems.SCOPE_COYOTE.get(),
            ModItems.SCOPE_AIMPOINT_T2.get(),
            ModItems.SCOPE_EOTECH_551.get(),
            ModItems.SCOPE_DRS_TH.get(),
            ModItems.SCOPE_OKP_7.get(),
            ModItems.SCOPE_PKAS.get(),
            ModItems.SCOPE_BRUISER.get(),
            ModItems.SCOPE_RANGER.get(),
            ModItems.SCOPE_1P_78.get(),
            ModItems.SCOPE_PK_A.get(),
            ModItems.SCOPE_ACOG.get(),
            ModItems.SCOPE_QMK171.get(),
            ModItems.SCOPE_HAMR.get(),
            ModItems.SCOPE_ELCAN_4X.get(),
            ModItems.SCOPE_LPVO.get(),
            ModItems.SCOPE_SNIPER.get(),
            ModItems.SCOPE_HANYANG_88_RE_STANDARD.get(),
            ModItems.SCOPE_WINEFOX.get(),
            ModItems.SCOPE_SPYGLASS.get(),
            ModItems.STEEL_PIPE_SCOPE.get(),
        )

        // 其余槽位的通用配件 tag，条目顺序取现有枪械列表的多数派顺序
        this.tag(ModTags.Items.ATTACHMENT_GRIP_STANDARD).add(
            ModItems.VERTICAL_GRIP.get(),
            ModItems.GRIP_VERTICAL_PINEAPPLE.get(),
            ModItems.GRIP_VERTICAL_BIPOD.get(),
            ModItems.GRIP_RECTANGLE_VERTICAL.get(),
            ModItems.TRIANGLE_GRIP.get(),
            ModItems.GRIP_CQR_GEN2.get(),
            ModItems.STEEL_PIPE_GRIP.get(),
        )

        this.tag(ModTags.Items.ATTACHMENT_LOWER_RAIL_STANDARD).add(
            ModItems.LOWER_RAIL_BIPOD.get(),
            ModItems.PEQ_15.get(),
            ModItems.PISTOL_LASER.get(),
            ModItems.SUREFIRE_X400_ULTRA_FLASHLIGHT.get(),
        )

        this.tag(ModTags.Items.ATTACHMENT_UPPER_RAIL_STANDARD).add(
            ModItems.PEQ_15.get(),
            ModItems.STANDARD_GUN_SHIELD.get(),
            ModItems.PISTOL_LASER.get(),
            ModItems.HYPERION_SHIELD_MODULE.get(),
            ModItems.SUREFIRE_X400_ULTRA_FLASHLIGHT.get(),
        )

        this.tag(ModTags.Items.ATTACHMENT_LEFT_RAIL_STANDARD).add(
            ModItems.PEQ_15.get(),
            ModItems.RANGE_FINDER.get(),
            ModItems.PISTOL_LASER.get(),
            ModItems.SUREFIRE_X400_ULTRA_FLASHLIGHT.get(),
        )

        this.tag(ModTags.Items.ATTACHMENT_RIGHT_RAIL_STANDARD).add(
            ModItems.PEQ_15.get(),
            ModItems.PISTOL_LASER.get(),
            ModItems.SUREFIRE_X400_ULTRA_FLASHLIGHT.get(),
        )

        // stock_zenit_pt_1 是 AK 系专属，不进通用 tag
        this.tag(ModTags.Items.ATTACHMENT_STOCK_STANDARD).add(
            ModItems.STOCK_AR_TACTICAL.get(),
            ModItems.STOCK_ELITE.get(),
            ModItems.STOCK_STR.get(),
            ModItems.STOCK_UBR.get(),
            ModItems.STOCK_PRS.get(),
            ModItems.STEEL_PIPE_STOCK.get(),
        )

        this.tag(ModTags.Items.ATTACHMENT_SUBWEAPON_STANDARD).add(
            ModItems.SUB_WEAPON_GP_25.get(),
        )

        this.tag(ModTags.Items.ATTACHMENT_MUZZLE_STANDARD).add(
            ModItems.MEOWLENCER.get(),
            ModItems.HISSILENCER.get(),
            ModItems.SILAOWUNCER.get(),
            ModItems.LOUDSPEAKER.get(),
            ModItems.MILENCER.get(),
            ModItems.STEEL_PIPE_SILENCER.get(),
        )

        this.tag(ModTags.Items.ATTACHMENT_MUZZLE_RIFLE).add(
            ModItems.RU_SILENCER.get(),
            ModItems.MUZZLE_BRAKE_RU.get(),
            ModItems.MUZZLE_BRAKE_AR.get(),
            ModItems.MUZZLE_BREAK_BIRDCAGE.get(),
            ModItems.MUZZLE_ZENIT_DTK_1.get(),
            ModItems.MUZZLE_COMPENSATOR_R_17.get(),
            ModItems.AR_SILENCER.get(),
        )

        this.tag(ModTags.Items.FOOD_RAIN_FOODS).add(
            Items.BREAD, Items.COOKED_BEEF, Items.COOKED_CHICKEN, Items.BAKED_POTATO,
            Items.APPLE, Items.CARROT, Items.COOKIE, Items.PUMPKIN_PIE, Items.MELON_SLICE,
            Items.CAKE, Items.MUSHROOM_STEW, Items.GOLDEN_CARROT, Items.GOLDEN_APPLE,
            Items.COOKED_PORKCHOP, Items.COOKED_MUTTON, Items.COOKED_RABBIT,
            Items.COOKED_COD, Items.COOKED_SALMON
        )
    }

    /** 按物品自身的稀有度把它落进 [slot] 的对应子 tag */
    private fun addAttachmentItem(item: DeferredHolder<Item, out Item>, slot: AttachmentType) {
        val rarity = item.get().defaultInstance.getOrDefault(DataComponents.RARITY, Rarity.COMMON)
        val rarityTag = ModTags.Items.attachmentRarityTag(slot, rarity)
            ?: error("Unsupported attachment rarity for ${item.id}: $rarity")

        this.tag(rarityTag).add(item.get())
    }
}
