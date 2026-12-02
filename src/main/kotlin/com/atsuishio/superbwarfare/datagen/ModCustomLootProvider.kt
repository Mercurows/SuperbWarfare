package com.atsuishio.superbwarfare.datagen

import com.atsuishio.superbwarfare.Mod.Companion.loc
import com.atsuishio.superbwarfare.init.ModItems
import com.atsuishio.superbwarfare.init.ModPerks
import net.minecraft.core.registries.Registries
import net.minecraft.data.loot.LootTableSubProvider
import net.minecraft.resources.ResourceKey
import net.minecraft.world.item.Item
import net.minecraft.world.item.Items
import net.minecraft.world.level.ItemLike
import net.minecraft.world.level.storage.loot.LootPool
import net.minecraft.world.level.storage.loot.LootTable
import net.minecraft.world.level.storage.loot.entries.LootItem
import net.minecraft.world.level.storage.loot.entries.LootPoolSingletonContainer
import net.minecraft.world.level.storage.loot.entries.NestedLootTable
import net.minecraft.world.level.storage.loot.functions.LootItemFunction
import net.minecraft.world.level.storage.loot.functions.SetItemCountFunction
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition
import net.minecraft.world.level.storage.loot.predicates.LootItemRandomChanceCondition
import net.minecraft.world.level.storage.loot.providers.number.ConstantValue
import net.minecraft.world.level.storage.loot.providers.number.UniformGenerator
import net.neoforged.neoforge.registries.DeferredHolder
import java.util.function.BiConsumer

private fun containers(name: String): ResourceKey<LootTable> {
    return ResourceKey.create(Registries.LOOT_TABLE, loc("containers/$name"))
}

private fun chests(name: String): ResourceKey<LootTable> {
    return ResourceKey.create(Registries.LOOT_TABLE, loc("chests/$name"))
}

private fun singleItem(item: ItemLike, weight: Int): LootPool.Builder {
    return singleItem(item, 1f, 0f, weight, 0)
}

private fun singleItem(item: ItemLike, rolls: Float, bonus: Float, weight: Int, quality: Int): LootPool.Builder {
    return LootPool.lootPool().setRolls(ConstantValue.exactly(rolls)).setBonusRolls(ConstantValue.exactly(bonus))
        .add(LootItem.lootTableItem(item).setWeight(weight).setQuality(quality))
}

private fun multiItems(rolls: Float, bonus: Float, vararg triplet: ItemEntry): LootPool.Builder {
    val builder =
        LootPool.lootPool().setRolls(ConstantValue.exactly(rolls)).setBonusRolls(ConstantValue.exactly(bonus))
    for (t in triplet) {
        val entry: LootPoolSingletonContainer.Builder<out LootPoolSingletonContainer.Builder<*>?> =
            LootItem.lootTableItem(t.item).setWeight(t.weight).setQuality(t.quality)
        for (c in t.conditions) {
            entry.`when`(c)
        }
        for (f in t.functions) {
            entry.apply(f)
        }
        builder.add(entry)
    }
    return builder
}

private typealias ItemRegistryType = DeferredHolder<Item, *>


private operator fun BiConsumer<ResourceKey<LootTable>, LootTable.Builder>.plusAssign(builder: LootTableBuilder) {
    accept(builder.key, builder.builder)
}

private class LootTableBuilder(val key: ResourceKey<LootTable>, val builder: LootTable.Builder) {

//    fun addSingleItem(
//        item: ItemRegistryType,
//        weight: Int,
//    ) {
//        addSingleItem(item.get(), weight)
//    }

    fun addSingleItem(
        item: Item,
        weight: Int,
    ) {
        builder.withPool(singleItem(item, weight))
    }

    fun addSingleItem(
        item: ItemRegistryType,
        rolls: Float = 1f,
        bonus: Float = 0f,
        weight: Int,
        quality: Int = 0,
        block: LootPool.Builder.() -> Unit = {}
    ) {
        builder.withPool(
            singleItem(item.get(), rolls, bonus, weight, quality)
                .apply(block)
        )
    }

    class MultiItemsBuilder {
        val entries = mutableSetOf<ItemEntry>()

        fun withWeight(weight: Int, vararg items: ItemRegistryType) {
            items.forEach { it weighted weight }
        }

        infix fun ItemRegistryType.weighted(weight: Int): ItemEntry {
            return ItemEntry(this.get(), weight).also { entries += it }
        }

        infix fun Item.weighted(weight: Int): ItemEntry {
            return ItemEntry(this, weight).also { entries += it }
        }

//        infix fun ItemEntry.withQuality(quality: Int): ItemEntry {
//            return ItemEntry(this.item, this.weight, quality).also {
//                entries -= this
//                entries += it
//            }
//        }

        infix fun ItemEntry.withCount(count: Int) {
            setCount(count)
        }

        infix fun ItemEntry.withCount(range: IntRange) {
            setCountBetween(range.first, range.last)
        }
    }

    fun addMultiItems(rolls: Float, bonus: Float, block: MultiItemsBuilder.() -> Unit) {
        builder.withPool(multiItems(rolls, bonus, *MultiItemsBuilder().apply(block).entries.toTypedArray<ItemEntry>()))
    }

    fun addMultiItems(
        rolls: Float,
        bonus: Float,
        block: MultiItemsBuilder.() -> Unit,
        poolModifier: LootPool.Builder.() -> Unit
    ) {
        builder.withPool(
            multiItems(rolls, bonus, *MultiItemsBuilder().apply(block).entries.toTypedArray<ItemEntry>()).apply(
                poolModifier
            )
        )
    }

}

private fun buildLootTable(key: ResourceKey<LootTable>, block: LootTableBuilder.() -> Unit): LootTableBuilder {
    return LootTableBuilder(key, LootTable.lootTable()).apply(block)
}

class ModCustomLootProvider() : LootTableSubProvider {
    override fun generate(output: BiConsumer<ResourceKey<LootTable>, LootTable.Builder>) {

        output += buildLootTable(chests("ancient_cpu")) {
            addSingleItem(ModItems.ANCIENT_CPU, 1f, 1f, 1, 1) {
                `when` { LootItemRandomChanceCondition.randomChance(0.4f).build() }
            }
        }

        output += buildLootTable(chests("blue_print_common")) {
            addMultiItems(1f, 0f) {
                withWeight(
                    50,
                    ModItems.TASER_BLUEPRINT,
                    ModItems.GLOCK_17_BLUEPRINT,
                    ModItems.MP_443_BLUEPRINT,
                    ModItems.M_1911_BLUEPRINT,
                    ModItems.MARLIN_BLUEPRINT,
                )

                withWeight(
                    15,
                    ModItems.GLOCK_18_BLUEPRINT,
                    ModItems.M_79_BLUEPRINT,
                    ModItems.M_4_BLUEPRINT,
                    ModItems.SKS_BLUEPRINT,
                    ModItems.K_98_BLUEPRINT,
                    ModItems.MOSIN_NAGANT_BLUEPRINT,
                    ModItems.HANYANG_88_BLUEPRINT,
                    ModItems.AK_47_BLUEPRINT,
                    ModItems.M_870_BLUEPRINT,
                    ModItems.M_1897_BLUEPRINT,
                    ModItems.HK_416_BLUEPRINT,
                    ModItems.AK_12_BLUEPRINT,
                    ModItems.QBZ_95_BLUEPRINT,
                    ModItems.RPG_BLUEPRINT,
                    ModItems.M_2_HB_BLUEPRINT,
                    ModItems.MP_5_BLUEPRINT,
                    ModItems.HUNTING_RIFLE_BLUEPRINT,
                )

                withWeight(
                    1,
                    ModItems.SENTINEL_BLUEPRINT,
                    ModItems.GP_25_BLUEPRINT,
                    ModItems.BOCEK_BLUEPRINT,
                    ModItems.RPK_BLUEPRINT,
                    ModItems.VECTOR_BLUEPRINT,
                    ModItems.MK_14_BLUEPRINT,
                    ModItems.M_60_BLUEPRINT,
                    ModItems.SVD_BLUEPRINT,
                    ModItems.M_98B_BLUEPRINT,
                    ModItems.AWM_BLUEPRINT,
                    ModItems.DEVOTION_BLUEPRINT,
                    ModItems.INSIDIOUS_BLUEPRINT,
                    ModItems.QBZ_191_BLUEPRINT,
                    ModItems.IGLA_BLUEPRINT,
                )
            }

            addMultiItems(2f, 0f) {
                ModItems.HANDGUN_AMMO_BOX weighted 12 withCount 1..2
                ModItems.RIFLE_AMMO_BOX weighted 20 withCount 1..2
                ModItems.SNIPER_AMMO_BOX weighted 10 withCount 1..2
                ModItems.SHOTGUN_AMMO_BOX weighted 17 withCount 1..2
                ModItems.GRENADE_40MM weighted 6 withCount 1..3
                ModItems.RPG_ROCKET_TBG weighted 2 withCount 1..2
                ModItems.RPG_ROCKET_STANDARD weighted 2 withCount 1..2
                ModItems.MORTAR_SHELL weighted 6 withCount 1..4
                ModItems.CLAYMORE_MINE weighted 3 withCount 1..3
                ModItems.C4_BOMB weighted 1
            }
        }

        output += buildLootTable(chests("blue_print_rare")) {
            addMultiItems(1f, 0f) {
                ModItems.TASER_BLUEPRINT weighted 10
                ModItems.GLOCK_17_BLUEPRINT weighted 10
                ModItems.MP_443_BLUEPRINT weighted 10
                ModItems.M_1911_BLUEPRINT weighted 10
                ModItems.MARLIN_BLUEPRINT weighted 10

                ModItems.GLOCK_18_BLUEPRINT weighted 30
                ModItems.M_79_BLUEPRINT weighted 30
                ModItems.M_4_BLUEPRINT weighted 30
                ModItems.SKS_BLUEPRINT weighted 30
                ModItems.K_98_BLUEPRINT weighted 30
                ModItems.MOSIN_NAGANT_BLUEPRINT weighted 30
                ModItems.HANYANG_88_BLUEPRINT weighted 30
                ModItems.AK_47_BLUEPRINT weighted 30
                ModItems.M_870_BLUEPRINT weighted 30
                ModItems.M_1897_BLUEPRINT weighted 30
                ModItems.HK_416_BLUEPRINT weighted 30
                ModItems.AK_12_BLUEPRINT weighted 30
                ModItems.QBZ_95_BLUEPRINT weighted 30
                ModItems.RPG_BLUEPRINT weighted 30
                ModItems.M_2_HB_BLUEPRINT weighted 30

                ModItems.HUNTING_RIFLE_BLUEPRINT weighted 10
                ModItems.GP_25_BLUEPRINT weighted 10
                ModItems.SENTINEL_BLUEPRINT weighted 10
                ModItems.BOCEK_BLUEPRINT weighted 10
                ModItems.RPK_BLUEPRINT weighted 10
                ModItems.VECTOR_BLUEPRINT weighted 10
                ModItems.MK_14_BLUEPRINT weighted 10
                ModItems.M_60_BLUEPRINT weighted 10
                ModItems.SVD_BLUEPRINT weighted 10
                ModItems.M_98B_BLUEPRINT weighted 10
                ModItems.AWM_BLUEPRINT weighted 10
                ModItems.DEVOTION_BLUEPRINT weighted 10
                ModItems.INSIDIOUS_BLUEPRINT weighted 10
                ModItems.QBZ_191_BLUEPRINT weighted 10
                ModItems.IGLA_BLUEPRINT weighted 7

                ModItems.TRACHELIUM_BLUEPRINT weighted 5
                ModItems.SECONDARY_CATACLYSM_BLUEPRINT weighted 5
                ModItems.QL_1031_BLUEPRINT weighted 5

                ModItems.AA_12_BLUEPRINT weighted 3
                ModItems.NTW_20_BLUEPRINT weighted 3
                ModItems.MINIGUN_BLUEPRINT weighted 3
                ModItems.JAVELIN_BLUEPRINT weighted 3
                ModItems.HANYANG_88_RE_BLUEPRINT weighted 3
                ModItems.A_762_BLUEPRINT weighted 3
                ModItems.MK_42_BLUEPRINT weighted 3
                ModItems.MLE_1934_BLUEPRINT weighted 2
                ModItems.HPJ_11_BLUEPRINT weighted 2
                ModItems.BL_132_BLUEPRINT weighted 2
                ModItems.ANNIHILATOR_BLUEPRINT weighted 1
            }

            addMultiItems(2f, 0f) {
                ModItems.HANDGUN_AMMO_BOX weighted 12 withCount 1..3
                ModItems.RIFLE_AMMO_BOX weighted 20 withCount 1..3
                ModItems.SNIPER_AMMO_BOX weighted 10 withCount 1..3
                ModItems.SHOTGUN_AMMO_BOX weighted 17 withCount 1..3
                ModItems.GRENADE_40MM weighted 6 withCount 2..6
                ModItems.RPG_ROCKET_TBG weighted 2 withCount 2..4
                ModItems.RPG_ROCKET_STANDARD weighted 2 withCount 2..4
                ModItems.MORTAR_SHELL weighted 6 withCount 2..8
                ModItems.CLAYMORE_MINE weighted 3 withCount 2..6
                ModItems.C4_BOMB weighted 1 withCount 1..2
            }
        }

        output += buildLootTable(chests("blue_print_epic")) {
            addMultiItems(1f, 0f) {
                ModItems.SENTINEL_BLUEPRINT weighted 10
                ModItems.BOCEK_BLUEPRINT weighted 10
                ModItems.RPK_BLUEPRINT weighted 10
                ModItems.VECTOR_BLUEPRINT weighted 10
                ModItems.MK_14_BLUEPRINT weighted 10
                ModItems.M_60_BLUEPRINT weighted 10
                ModItems.SVD_BLUEPRINT weighted 10
                ModItems.M_98B_BLUEPRINT weighted 10
                ModItems.AWM_BLUEPRINT weighted 10
                ModItems.DEVOTION_BLUEPRINT weighted 10
                ModItems.INSIDIOUS_BLUEPRINT weighted 10
                ModItems.QBZ_191_BLUEPRINT weighted 10
                ModItems.IGLA_BLUEPRINT weighted 10

                ModItems.TRACHELIUM_BLUEPRINT weighted 15
                ModItems.SECONDARY_CATACLYSM_BLUEPRINT weighted 15
                ModItems.QL_1031_BLUEPRINT weighted 15

                ModItems.AA_12_BLUEPRINT weighted 20
                ModItems.NTW_20_BLUEPRINT weighted 20
                ModItems.MINIGUN_BLUEPRINT weighted 20
                ModItems.JAVELIN_BLUEPRINT weighted 15
                ModItems.HANYANG_88_RE_BLUEPRINT weighted 15
                ModItems.A_762_BLUEPRINT weighted 15
                ModItems.MK_42_BLUEPRINT weighted 10
                ModItems.MLE_1934_BLUEPRINT weighted 10
                ModItems.BL_132_BLUEPRINT weighted 7
                ModItems.HPJ_11_BLUEPRINT weighted 5
                ModItems.ANNIHILATOR_BLUEPRINT weighted 5
            }

            addMultiItems(2f, 0f) {
                ModItems.HANDGUN_AMMO_BOX weighted 12 withCount 2..4
                ModItems.RIFLE_AMMO_BOX weighted 20 withCount 2..4
                ModItems.SNIPER_AMMO_BOX weighted 10 withCount 2..4
                ModItems.SHOTGUN_AMMO_BOX weighted 17 withCount 2..4
                ModItems.HEAVY_AMMO weighted 10 withCount 10..24
                ModItems.GRENADE_40MM weighted 6 withCount 4..12
                ModItems.RPG_ROCKET_TBG weighted 2 withCount 4..8
                ModItems.RPG_ROCKET_STANDARD weighted 2 withCount 4..8
                ModItems.MORTAR_SHELL weighted 6 withCount 4..8
                ModItems.CLAYMORE_MINE weighted 3 withCount 4..12
                ModItems.C4_BOMB weighted 1 withCount 2..4
                ModItems.JAVELIN_MISSILE weighted 1 withCount 1..2
            }
        }

        output += buildLootTable(containers("blueprints")) {
            addMultiItems(1f, 0f, {}) {
                add(NestedLootTable.lootTableReference(containers("blueprints/common")).setWeight(50))
                add(NestedLootTable.lootTableReference(containers("blueprints/rare")).setWeight(30))
                add(NestedLootTable.lootTableReference(containers("blueprints/epic")).setWeight(15))
                add(NestedLootTable.lootTableReference(containers("blueprints/virtual")).setWeight(4))
                add(NestedLootTable.lootTableReference(containers("blueprints/legendary")).setWeight(1))
            }
        }

        output += buildLootTable(containers("blueprints/common")) {
            addMultiItems(1f, 0f) {
                withWeight(
                    1,
                    ModItems.GLOCK_17_BLUEPRINT,
                    ModItems.MP_443_BLUEPRINT,
                    ModItems.TASER_BLUEPRINT,
                    ModItems.MARLIN_BLUEPRINT,
                    ModItems.M_1911_BLUEPRINT,
                )
            }
        }

        output += buildLootTable(containers("blueprints/rare")) {
            addMultiItems(1f, 0f) {
                withWeight(
                    1,
                    ModItems.GLOCK_18_BLUEPRINT,
                    ModItems.M_79_BLUEPRINT,
                    ModItems.M_4_BLUEPRINT,
                    ModItems.SKS_BLUEPRINT,
                    ModItems.M_870_BLUEPRINT,
                    ModItems.M_1897_BLUEPRINT,
                    ModItems.AK_47_BLUEPRINT,
                    ModItems.K_98_BLUEPRINT,
                    ModItems.MOSIN_NAGANT_BLUEPRINT,
                    ModItems.HANYANG_88_BLUEPRINT,
                    ModItems.HK_416_BLUEPRINT,
                    ModItems.AK_12_BLUEPRINT,
                    ModItems.QBZ_95_BLUEPRINT,
                    ModItems.RPG_BLUEPRINT,
                    ModItems.M_2_HB_BLUEPRINT,
                    ModItems.MP_5_BLUEPRINT,
                    ModItems.NAIL_GUN_BLUEPRINT,
                )
            }
        }

        output += buildLootTable(containers("blueprints/epic")) {
            addMultiItems(1f, 0f) {
                withWeight(
                    1,
                    ModItems.HUNTING_RIFLE_BLUEPRINT,
                    ModItems.GP_25_BLUEPRINT,
                    ModItems.SENTINEL_BLUEPRINT,
                    ModItems.BOCEK_BLUEPRINT,
                    ModItems.RPK_BLUEPRINT,
                    ModItems.VECTOR_BLUEPRINT,
                    ModItems.MK_14_BLUEPRINT,
                    ModItems.M_60_BLUEPRINT,
                    ModItems.SVD_BLUEPRINT,
                    ModItems.M_98B_BLUEPRINT,
                    ModItems.AWM_BLUEPRINT,
                    ModItems.DEVOTION_BLUEPRINT,
                    ModItems.INSIDIOUS_BLUEPRINT,
                    ModItems.QBZ_191_BLUEPRINT,
                    ModItems.IGLA_BLUEPRINT,
                )
            }
        }

        output += buildLootTable(containers("blueprints/virtual")) {
            addMultiItems(1f, 0f) {
                withWeight(
                    1,
                    ModItems.TRACHELIUM_BLUEPRINT,
                    ModItems.SECONDARY_CATACLYSM_BLUEPRINT,
                    ModItems.QL_1031_BLUEPRINT,
                )
            }
        }

        output += buildLootTable(containers("blueprints/legendary")) {
            addMultiItems(1f, 0f) {
                withWeight(
                    1,
                    ModItems.AA_12_BLUEPRINT,
                    ModItems.NTW_20_BLUEPRINT,
                    ModItems.MINIGUN_BLUEPRINT,
                    ModItems.JAVELIN_BLUEPRINT,
                    ModItems.HANYANG_88_RE_BLUEPRINT,
                    ModItems.A_762_BLUEPRINT,

                    ModItems.MK_42_BLUEPRINT,
                    ModItems.MLE_1934_BLUEPRINT,
                    ModItems.ANNIHILATOR_BLUEPRINT,
                    ModItems.BL_132_BLUEPRINT,
                    ModItems.HPJ_11_BLUEPRINT,
                )
            }
        }

        output += buildLootTable(containers("blueprints/superb")) {
            addMultiItems(1f, 0f) {
                withWeight(
                    1,
                    ModItems.SUPER_STAR_SHOOTER_BLUEPRINT,
                    ModItems.REFORGING_BLUEPRINT,
                    ModItems.RAUBTIER_BLUEPRINT,
                )
            }
        }

        output += buildLootTable(containers("charms")) {
            addMultiItems(1f, 0f, {}) {
                add(NestedLootTable.lootTableReference(containers("charms/common")).setWeight(52))
                add(NestedLootTable.lootTableReference(containers("charms/rare")).setWeight(25))
                add(NestedLootTable.lootTableReference(containers("charms/epic")).setWeight(15))
                add(NestedLootTable.lootTableReference(containers("charms/legendary")).setWeight(5))
                add(NestedLootTable.lootTableReference(containers("charms/superb")).setWeight(1))
                add(NestedLootTable.lootTableReference(containers("charms/virtual")).setWeight(2))
            }
        }

        output += buildLootTable(containers("charms/common")) {
            addMultiItems(1f, 0f) {
                withWeight(
                    1,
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
                    ModItems.CHARM_CONTAINER,
                    ModItems.CHARM_M67_GRENADE,
                    ModItems.CHARM_CAKE,
                )
            }
        }

        output += buildLootTable(containers("charms/rare")) {
            addMultiItems(1f, 0f) {
                withWeight(
                    1,
                    ModItems.CHARM_ZOMBIE_HEAD,
                    ModItems.CHARM_SKELETON_SKULL,
                    ModItems.CHARM_CREEPER_HEAD,
                    ModItems.CHARM_AXOLOTL_BLUE,
                    ModItems.CHARM_MOOSHROOM,
                    ModItems.CHARM_PIGLIN_HEAD,
                    ModItems.CHARM_FUKAMIZU_FISH,
                    ModItems.CHARM_SPIDER_HEAD,
                    ModItems.CHARM_WITHER_SKELETON_SKULL,
                    ModItems.CHARM_ELDER_GUARDIAN,
                    ModItems.CHARM_MK_82,
                    ModItems.CHARM_GOLDEN_APPLE,
                )
            }
        }

        output += buildLootTable(containers("charms/epic")) {
            addMultiItems(1f, 0f) {
                withWeight(
                    1,
                    ModItems.CHARM_RICE_CAKE_FOX_LOLITA,
                    ModItems.CHARM_WINEFOX_TAIL,
                    ModItems.CHARM_STARS_IL,
                    ModItems.CHARM_ORANGE_PLUSHIE,
                    ModItems.CHARM_HAKUREI_REIMU,
                    ModItems.CHARM_KIRISAME_MARISA,
                    ModItems.CHARM_FLANDRE_SCARLET,
                    ModItems.CHARM_SAIGYOUJI_YUYUKO,
                    ModItems.CHARM_HOURAISAN_KAGUYA,
                    ModItems.CHARM_MOON_HEART,
                    ModItems.CHARM_TYPE_88_CLUSTER_GRENADES,
                )
            }
        }

        output += buildLootTable(containers("charms/legendary")) {
            addMultiItems(1f, 0f) {
                withWeight(
                    1,
                    ModItems.CHARM_SEPT_WOLVES,
                    ModItems.CHARM_ANCIENT_CPU,
                    ModItems.CHARM_DRAGON_HEAD,
                    ModItems.CHARM_THE_EMPERORS_NEW_CHARM,
                    ModItems.CHARM_BEAST,
                    ModItems.CHARM_CRYSTAL_POPCORN,
                    ModItems.CHARM_NETHER_STAR,
                    ModItems.CHARM_CONDUIT,
                    ModItems.CHARM_GOLDEN_RINGO_GUN_KING_MEDAL,
                    ModItems.CHARM_BEACON,
                )
            }
        }

        output += buildLootTable(containers("charms/superb")) {
            addMultiItems(1f, 0f) {
                withWeight(
                    1,
                    ModItems.CHARM_SENPAI,
                    ModItems.CHARM_MRAHC,
                    ModItems.CHARM_EXPERIENCE_BOTTLE,
                    ModItems.CHARM_TOTEM_OF_UNDYING,
                )
            }
        }

        output += buildLootTable(containers("charms/virtual")) {
            addMultiItems(1f, 0f) {
                withWeight(
                    1,
                    ModItems.CHARM_CHIRAM_CORE,
                    ModItems.CHARM_LILY,
                    ModItems.CHARM_HIRU_HEAD,
                    ModItems.CHARM_SUI_CONTAINER,
                    ModItems.CHARM_SWISS_COIL,
                    ModItems.CHARM_INSIGNIA_OF_THE_HEART_SEEKER,
                    ModItems.CHARM_COOING_BELL,
                    ModItems.CHARM_TEMPERED_FEATHER,
                    ModItems.CHARM_RADIANT_VOW,
                )
            }
        }

        output += buildLootTable(containers("common")) {
            addMultiItems(1f, 0f, {
                ModItems.EPIC_MATERIAL_PACK weighted 2
                ModItems.CEMENTED_CARBIDE_BLOCK weighted 2
                Items.EXPERIENCE_BOTTLE weighted 2 withCount 8
                ModItems.CRUST weighted 4 withCount 32
                ModItems.STEEL_BLOCK weighted 10 withCount 2
                Items.GOLD_BLOCK weighted 10 withCount 2
                ModItems.HANDGUN_AMMO weighted 4 withCount 64
                ModItems.RIFLE_AMMO weighted 4 withCount 64
                ModItems.SHOTGUN_AMMO weighted 4 withCount 32
                ModItems.SNIPER_AMMO weighted 4 withCount 32
                ModItems.HEAVY_AMMO weighted 4 withCount 16
                Items.COAL_BLOCK weighted 20 withCount 9
            }, {
                add(NestedLootTable.lootTableReference(containers("flags")).setWeight(30))
                add(NestedLootTable.lootTableReference(containers("blueprints")).setWeight(50))
                add(NestedLootTable.lootTableReference(containers("perks")).setWeight(50))
            })
        }

        output += buildLootTable(containers("flags")) {
            addSingleItem(Items.RED_BANNER, 1)
            addSingleItem(Items.ORANGE_BANNER, 1)
            addSingleItem(Items.YELLOW_BANNER, 1)
            addSingleItem(Items.GREEN_BANNER, 1)
            addSingleItem(Items.CYAN_BANNER, 1)
            addSingleItem(Items.BLUE_BANNER, 1)
            addSingleItem(Items.PURPLE_BANNER, 1)
            addSingleItem(Items.PINK_BANNER, 1)
        }

        output += buildLootTable(containers("perks")) {
            addMultiItems(1f, 0f, {}) {
                add(NestedLootTable.lootTableReference(containers("perks/ammo")))
                add(NestedLootTable.lootTableReference(containers("perks/functional")))
                add(NestedLootTable.lootTableReference(containers("perks/damage")))
            }
        }

        output += buildLootTable(containers("perks/ammo")) {
            addMultiItems(1f, 0f, {}) {
                add(NestedLootTable.lootTableReference(containers("perks/ammo/common")).setWeight(60))
                add(NestedLootTable.lootTableReference(containers("perks/ammo/rare")).setWeight(30))
                add(NestedLootTable.lootTableReference(containers("perks/ammo/epic")).setWeight(10))
            }
        }

        output += buildLootTable(containers("perks/functional")) {
            addMultiItems(1f, 0f, {}) {
                add(NestedLootTable.lootTableReference(containers("perks/functional/common")).setWeight(60))
                add(NestedLootTable.lootTableReference(containers("perks/functional/rare")).setWeight(30))
                add(NestedLootTable.lootTableReference(containers("perks/functional/epic")).setWeight(10))
            }
        }

        output += buildLootTable(containers("perks/damage")) {
            addMultiItems(1f, 0f, {}) {
                add(NestedLootTable.lootTableReference(containers("perks/damage/common")).setWeight(60))
                add(NestedLootTable.lootTableReference(containers("perks/damage/rare")).setWeight(30))
                add(NestedLootTable.lootTableReference(containers("perks/damage/epic")).setWeight(10))
            }
        }

        output += buildLootTable(containers("perks/ammo/common")) {
            addMultiItems(1f, 0f) {
                withWeight(
                    1,
                    perkItem(ModPerks.AQUA_BULLET),
                    perkItem(ModPerks.POISONOUS_BULLET),
                    perkItem(ModPerks.INCENDIARY_BULLET),
                    perkItem(ModPerks.JHP_BULLET),
                    perkItem(ModPerks.LONGER_WIRE),
                    perkItem(ModPerks.RIOT_BULLET),
                    perkItem(ModPerks.SILVER_BULLET),
                    perkItem(ModPerks.SILVER_BLADE),
                    perkItem(ModPerks.FLAME_BLADE),
                )
            }
        }

        output += buildLootTable(containers("perks/ammo/rare")) {
            addMultiItems(1f, 0f) {
                withWeight(
                    1,
                    perkItem(ModPerks.ARRSOW_DISCORD),
                    perkItem(ModPerks.CUPID_ARROW),
                    perkItem(ModPerks.HE_BULLET),
                    perkItem(ModPerks.MICRO_MISSILE),
                    perkItem(ModPerks.AP_BULLET),
                    perkItem(ModPerks.SUPER_HEAVY_BULLET),
                    perkItem(ModPerks.SHATTER_CAPS),
                    perkItem(ModPerks.ACID_BULLET),
                    perkItem(ModPerks.FROSTMOURNE),
                )
            }
        }

        output += buildLootTable(containers("perks/ammo/epic")) {
            addMultiItems(1f, 0f) {
                withWeight(
                    1,
                    perkItem(ModPerks.PHASE_PENETRATING_BULLET),
                    perkItem(ModPerks.PHOSPHORUS_FLAME_BULLET),
                    perkItem(ModPerks.CLUSTER_BOMB),
                    perkItem(ModPerks.HOMING_BULLET),
                    perkItem(ModPerks.CHAIN_LIGHTNING),
                    perkItem(ModPerks.BLADE_BULLET),
                    perkItem(ModPerks.RUSTED_BLADE),
                )
            }
        }

        output += buildLootTable(containers("perks/functional/common")) {
            addMultiItems(1f, 0f) {
                withWeight(
                    1,
                    perkItem(ModPerks.EAGER_EDGE),
                    perkItem(ModPerks.FIELD_DOCTOR),
                    perkItem(ModPerks.TRIPLE_TAP),
                    perkItem(ModPerks.POWERFUL_ATTRACTION),
                    perkItem(ModPerks.QUICKDRAW),
                    perkItem(ModPerks.SNAPSHOT_SIGHTS),
                )
            }
        }

        output += buildLootTable(containers("perks/functional/rare")) {
            addMultiItems(1f, 0f) {
                withWeight(
                    1,
                    perkItem(ModPerks.POWERFUL_COOLER),
                    perkItem(ModPerks.SUBSISTENCE),
                    perkItem(ModPerks.FOURTH_TIMES_CHARM),
                    perkItem(ModPerks.HEAL_CLIP),
                    perkItem(ModPerks.REGENERATION),
                    perkItem(ModPerks.CAST_NO_SHADOWS),
                )
            }
        }

        output += buildLootTable(containers("perks/functional/epic")) {
            addMultiItems(1f, 0f) {
                withWeight(
                    1,
                    perkItem(ModPerks.BACKPACK_LINKED_MAGAZINE),
                    perkItem(ModPerks.ADRENALINE_RUSH),
                    perkItem(ModPerks.TURBO_CHARGER),
                    perkItem(ModPerks.STRIVING_FOR_PERFECTION),
                    perkItem(ModPerks.SHADOWS_OF_SWORD),
                )
            }
        }

        output += buildLootTable(containers("perks/damage/common")) {
            addMultiItems(1f, 0f) {
                withWeight(
                    1,
                    perkItem(ModPerks.BRAIN_STORM),
                    perkItem(ModPerks.DESPERADO),
                    perkItem(ModPerks.FIREFLY),
                    perkItem(ModPerks.GUTSHOT_STRAIGHT),
                    perkItem(ModPerks.HEAD_SEEKER),
                    perkItem(ModPerks.HIGH_IMPACT_RESERVES),
                    perkItem(ModPerks.MAGNIFICENT_HOWL),
                    perkItem(ModPerks.VOLT_OVERLOAD),
                )
            }
        }

        output += buildLootTable(containers("perks/damage/rare")) {
            addMultiItems(1f, 0f) {
                withWeight(
                    1,
                    perkItem(ModPerks.KILLING_TALLY),
                    perkItem(ModPerks.KILL_CLIP),
                    perkItem(ModPerks.MONSTER_HUNTER),
                    perkItem(ModPerks.ONE_TWO_PUNCH),
                    perkItem(ModPerks.STEADY_RESOLVE),
                    perkItem(ModPerks.VORPAL_WEAPON),
                    perkItem(ModPerks.CRUSHING_FORCE),
                )
            }
        }

        output += buildLootTable(containers("perks/damage/epic")) {
            addMultiItems(1f, 0f) {
                withWeight(
                    1,
                    perkItem(ModPerks.FAIR_MEANS),
                    perkItem(ModPerks.TARGET_LOCK),
                    perkItem(ModPerks.BATTLE_OF_WITS),
                    perkItem(ModPerks.STOP_GAP),
                    perkItem(ModPerks.INVISIBLE_BLADE_SHARPNESS),
                )
            }
        }
    }

    private fun perkItem(perk: PerkRegistry) = ModItems.PERK_ITEMS[perk]!!
}

private class ItemEntry @JvmOverloads constructor(
    var item: ItemLike,
    var weight: Int,
    var quality: Int = 0
) {
    var conditions: MutableList<LootItemCondition.Builder> = ArrayList()
    var functions: MutableList<LootItemFunction.Builder> = ArrayList()

//    fun condition(condition: LootItemCondition.Builder): ItemEntry {
//        this.conditions.add(condition)
//        return this
//    }

    fun function(function: LootItemFunction.Builder): ItemEntry {
        this.functions.add(function)
        return this
    }

    fun setCountBetween(min: Int, max: Int): ItemEntry {
        return this.function(
            SetItemCountFunction.setCount(
                UniformGenerator.between(min.toFloat(), max.toFloat())
            )
        )
    }

    fun setCount(count: Int): ItemEntry {
        return this.function(SetItemCountFunction.setCount(ConstantValue.exactly(count.toFloat())))
    }
}