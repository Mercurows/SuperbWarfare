package com.atsuishio.superbwarfare.datagen

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.init.ModEntities
import com.atsuishio.superbwarfare.init.ModTags
import net.minecraft.core.HolderLookup
import net.minecraft.core.registries.Registries
import net.minecraft.data.PackOutput
import net.minecraft.data.tags.EntityTypeTagsProvider
import net.minecraft.tags.TagKey
import net.minecraft.world.entity.EntityType
import net.minecraftforge.common.data.ExistingFileHelper
import java.util.concurrent.CompletableFuture

class ModEntityTypeTagProvider(
    pOutput: PackOutput,
    pProvider: CompletableFuture<HolderLookup.Provider>,
    existingFileHelper: ExistingFileHelper
) : EntityTypeTagsProvider(pOutput, pProvider, Mod.MODID, existingFileHelper) {
    override fun addTags(pProvider: HolderLookup.Provider) {
        this.tag(ModTags.EntityTypes.AERIAL_BOMB).add(
            ModEntities.MELON_BOMB.get(),
            ModEntities.MK_82.get(),
            ModEntities.MK_84.get(),
            ModEntities.BOR_57.get(),
            ModEntities.SC_50.get(),
            ModEntities.SC_250.get(),
            ModEntities.RU_3M14_MISSILE.get()
        )

        this.tag(ModTags.EntityTypes.DESTROYABLE_PROJECTILE).add(
            ModEntities.AGM_65.get(),
            ModEntities.JAVELIN_MISSILE.get(),
            ModEntities.MELON_BOMB.get(),
            ModEntities.MK_82.get(),
            ModEntities.MK_84.get(),
            ModEntities.BOR_57.get(),
            ModEntities.SWARM_DRONE.get(),
            ModEntities.WIRE_GUIDE_MISSILE.get(),
            ModEntities.RU_3M14_MISSILE.get()
        )

        this.tag(ModTags.EntityTypes.DECOY).add(
            ModEntities.SMOKE_DECOY.get(),
            ModEntities.FLARE_DECOY.get()
        )

        this.tag(ModTags.EntityTypes.NO_EXPERIENCE).add(ModEntities.TARGET.get(), ModEntities.DPS_GENERATOR.get())
            .addOptional(Mod.rl("dummmmmmy", "target_dummy"))
            .addOptional(Mod.rl("powerful_dummy", "test_dummy"))

        this.tag(ModTags.EntityTypes.CAN_REPAIR).add(
            EntityType.IRON_GOLEM
        ).addOptional(Mod.rl("touhou_little_maid", "maid"))

        this.tag(ModTags.EntityTypes.MINE).add(
            ModEntities.BLU_43.get(),
            ModEntities.TM_62.get(),
            ModEntities.PTKM_1R.get(),
            ModEntities.CLAYMORE.get(),
            ModEntities.PTKM_PROJECTILE.get()
        )

        this.tag(ModTags.EntityTypes.AT_ROCKET).add(
            ModEntities.RPG_ROCKET_STANDARD.get(),
            ModEntities.RPG_ROCKET_TBG.get()
        )

        this.tag(ModTags.EntityTypes.AA_MISSILE).add(
            ModEntities.IGLA_MISSILE.get(),
            ModEntities.RU_9M336_MISSILE.get(),
            ModEntities.RU_9M100_MISSILE.get(),
            ModEntities.FIM_92_MISSILE.get()
        )

        this.tag(ModTags.EntityTypes.BEAM).add(
            ModEntities.HIGH_ENERGY_LASER.get(),
            ModEntities.REFORGING_LASER.get()
        )

        this.tag(ModTags.EntityTypes.SEEK_BLACKLIST).add(
            EntityType.ITEM,
            EntityType.ARMOR_STAND,
            EntityType.EXPERIENCE_ORB,
            EntityType.ITEM_DISPLAY,
            EntityType.FALLING_BLOCK,
            EntityType.ITEM_FRAME,
            EntityType.FIREWORK_ROCKET,
            EntityType.GLOW_ITEM_FRAME,
            EntityType.AREA_EFFECT_CLOUD,
            ModEntities.CLAYMORE.get(),
            ModEntities.C4.get()
        ).addOptional(Mod.rl("touhou_little_maid", "power_point"))
            .addOptional(Mod.rl("evilcraft", "vengeance_spirit"))
            .addOptional(Mod.rl("mts", "builder_rendering"))
            .addOptional(Mod.rl("create", "carriage_contraption"))
            .addOptional(Mod.rl("create", "stationary_contraption"))
            .addOptional(Mod.rl("create", "gantry_contraption"))
            .addOptional(Mod.rl("create", "super_glue"))
            .addOptional(Mod.rl("zombiekit", "flares"))

        // 载具 OBB 不能支撑/携带/推挤这些实体。
        // 原版技术性实体：没有正常物理运动能力，或附属于方块/世界状态，被 OBB 顶起后只会被错误地搬走。
        this.tag(ModTags.EntityTypes.VEHICLE_OBB_BLACKLIST).add(
            EntityType.AREA_EFFECT_CLOUD,
            EntityType.FALLING_BLOCK,
            EntityType.END_CRYSTAL,
            EntityType.EVOKER_FANGS,
            EntityType.EYE_OF_ENDER,
            EntityType.LIGHTNING_BOLT,
            EntityType.ITEM_FRAME,
            EntityType.GLOW_ITEM_FRAME,
            EntityType.PAINTING,
            EntityType.LEASH_KNOT,
            EntityType.ITEM_DISPLAY,
            EntityType.BLOCK_DISPLAY,
            EntityType.TEXT_DISPLAY,
            EntityType.MARKER,
            EntityType.INTERACTION
        )
            // 机械动力：各类动态结构（旋转/平移/龙门/列车）以及 seat、超级胶水等附属技术实体。
            // 使用 addOptional，未安装机械动力时不会强制要求这些实体类型存在。
            .addOptional(Mod.rl("create", "contraption"))
            .addOptional(Mod.rl("create", "stationary_contraption"))
            .addOptional(Mod.rl("create", "gantry_contraption"))
            .addOptional(Mod.rl("create", "carriage_contraption"))
            .addOptional(Mod.rl("create", "super_glue"))
            .addOptional(Mod.rl("create", "seat"))
            .addOptional(Mod.rl("create", "crafting_blueprint"))

        this.tag(ModTags.EntityTypes.BIOGAS_GENERATOR_WHITELIST).add(
            EntityType.PLAYER,
            EntityType.VILLAGER,
            EntityType.WANDERING_TRADER,
        ).addTag(ModTags.EntityTypes.SENPAI)
            .addOptional(Mod.rl("touhou_little_maid", "maid"))

        this.tag(ModTags.EntityTypes.SENPAI).add(
            ModEntities.SENPAI.get(),
            ModEntities.CREEPING_SENPAI.get()
        )

        this.tag(
            TagKey.create(
                Registries.ENTITY_TYPE,
                Mod.rl("touhou_little_maid", "maid_vehicle_rotate_blocklist")
            )
        ).add(
            ModEntities.TYPE_63.get(),
            ModEntities.MK_42.get(),
            ModEntities.HPJ_11.get(),
            ModEntities.MLE_1934.get(),
            ModEntities.BL_132.get(),
            ModEntities.ANNIHILATOR.get(),
            ModEntities.LASER_TOWER.get(),
            ModEntities.WAVEFORCE_TOWER.get(),
            ModEntities.TOW.get(),
            ModEntities.SPEEDBOAT.get(),
            ModEntities.TINY_SPEEDBOAT.get(),
            ModEntities.WHEEL_CHAIR.get(),
            ModEntities.LAV_150.get(),
            ModEntities.LAV_AD.get(),
            ModEntities.LAV_25.get(),
            ModEntities.BMP_2.get(),
            ModEntities.BRADLEY.get(),
            ModEntities.ZTZ_99A.get(),
            ModEntities.T_90A.get(),
            ModEntities.M_1A_2.get(),
            ModEntities.YX_100.get(),
            ModEntities.PRISM_TANK.get(),
            ModEntities.PLZ_05.get(),
            ModEntities.FH_77BW.get(),
            ModEntities.TOM_6.get(),
            ModEntities.AH_6.get(),
            ModEntities.MI_28.get(),
            ModEntities.KV_16.get(),
            ModEntities.JU_87.get(),
            ModEntities.A_10A.get(),
            ModEntities.AC_130H.get(),
            ModEntities.AIR_SHEEP.get(),
            ModEntities.HAPPIEST_GHAST.get(),
            ModEntities.KIROV.get(),
            ModEntities.MORTAR.get(),
            ModEntities.VEHICLE_ASSEMBLING_TABLE.get(),
            ModEntities.SODAYO_PICK_UP.get(),
            ModEntities.SODAYO_PICK_UP_HMG.get(),
            ModEntities.SODAYO_PICK_UP_ROCKET.get(),
            ModEntities.SODAYO_PICK_UP_TOW.get(),
            ModEntities.TRUCK.get(),
        )
    }
}
