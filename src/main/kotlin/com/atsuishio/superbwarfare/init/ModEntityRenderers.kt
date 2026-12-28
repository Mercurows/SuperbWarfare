package com.atsuishio.superbwarfare.init

import com.atsuishio.superbwarfare.client.renderer.entity.*
import com.atsuishio.superbwarfare.client.renderer.projectile.*
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.client.event.EntityRenderersEvent
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod

@Mod.EventBusSubscriber(bus = Mod.EventBusSubscriber.Bus.MOD, value = [Dist.CLIENT])
object ModEntityRenderers {
    @SubscribeEvent
    fun registerEntityRenderers(event: EntityRenderersEvent.RegisterRenderers) {
        with(event) {
            TestLoader.defaultRendererRegisteredVehicles.forEach { type ->
                registerEntityRenderer(type, ::BasicVehicleRenderer)
            }
            TestLoader.registeredProjectiles.forEach { type ->
                registerEntityRenderer(type, ::BasicProjectileRenderer)
            }

            registerEntityRenderer(ModEntities.REFORGING_LASER.get(), ::ReforgingLaserRenderer)
            registerEntityRenderer(ModEntities.HIGH_ENERGY_LASER.get(), ::HighEnergyLaserRenderer)
            registerEntityRenderer(ModEntities.REFORGING_GRAVITY_BALL.get(), ::ReforgingGravityBallRenderer)
            registerEntityRenderer(ModEntities.REFORGING_LIGHTNING_BALL.get(), ::ReforgingLightningBallRenderer)
            registerEntityRenderer(ModEntities.MORTAR.get(), ::MortarRenderer)
            registerEntityRenderer(ModEntities.SENPAI.get(), ::SenpaiRenderer)
            registerEntityRenderer(ModEntities.CREEPING_SENPAI.get(), ::CreepingSenpaiRenderer)
            registerEntityRenderer(ModEntities.HIGH_ENERGY_EXPLOSIVES.get(), ::HighEnergyExplosivesRenderer)
            registerEntityRenderer(ModEntities.CLAYMORE.get(), ::ClaymoreRenderer)
            registerEntityRenderer(ModEntities.SEA_MINE.get(), ::SeaMineRenderer)
            registerEntityRenderer(ModEntities.C4.get(), ::C4Renderer)
            registerEntityRenderer(ModEntities.TASER_BULLET.get(), ::BasicProjectileRenderer)
            registerEntityRenderer(ModEntities.GUN_GRENADE.get(), ::BasicProjectileRenderer)
            registerEntityRenderer(ModEntities.SMALL_GRENADE.get(), ::BasicProjectileRenderer)
            registerEntityRenderer(ModEntities.MINI_BOMB.get(), ::BasicProjectileRenderer)
            registerEntityRenderer(ModEntities.SMOKE_GUN_GRENADE.get(), ::BasicProjectileRenderer)
            registerEntityRenderer(ModEntities.TARGET.get(), ::TargetRenderer)
            registerEntityRenderer(ModEntities.FAST_ROPE.get(), ::FastRopeRenderer)
            registerEntityRenderer(ModEntities.RC_OPERATOR_BODY.get(), ::RCOperatorBodyRenderer)
            registerEntityRenderer(ModEntities.DRONE.get(), ::BasicVehicleRenderer)
            registerEntityRenderer(ModEntities.FPV_DRONE.get(), ::BasicVehicleRenderer)
            registerEntityRenderer(ModEntities.DPS_GENERATOR.get(), ::DPSGeneratorRenderer)
            registerEntityRenderer(ModEntities.RPG_ROCKET_TBG.get(), ::BasicProjectileRenderer)
            registerEntityRenderer(ModEntities.RPG_ROCKET_STANDARD.get(), ::BasicProjectileRenderer)
            registerEntityRenderer(ModEntities.SMALL_ROCKET.get(), ::BasicProjectileRenderer)
            registerEntityRenderer(ModEntities.MEDIUM_ROCKET.get(), ::BasicProjectileRenderer)
            registerEntityRenderer(ModEntities.MORTAR_SHELL.get(), ::BasicProjectileRenderer)
            registerEntityRenderer(ModEntities.CANNON_SHELL.get(), ::BasicProjectileRenderer)
            registerEntityRenderer(ModEntities.PROJECTILE.get(), ::ProjectileEntityRenderer)
            registerEntityRenderer(ModEntities.MK_42.get(), ::BasicArtilleryRenderer)
            registerEntityRenderer(ModEntities.HAND_GRENADE.get(), ::BasicProjectileRenderer)
            registerEntityRenderer(ModEntities.RGO_GRENADE.get(), ::BasicProjectileRenderer)
            registerEntityRenderer(ModEntities.TYPE_88_CLUSTER_GRENADES.get(), ::BasicProjectileRenderer)
            registerEntityRenderer(ModEntities.SPLIT_TYPE_88_GRENADE.get(), ::BasicProjectileRenderer)
            registerEntityRenderer(ModEntities.M18_SMOKE_GRENADE.get(), ::BasicProjectileRenderer)
            registerEntityRenderer(ModEntities.M84_STUN_GRENADE.get(), ::BasicProjectileRenderer)
            registerEntityRenderer(ModEntities.DECOY_GRENADE.get(), ::BasicProjectileRenderer)
            registerEntityRenderer(ModEntities.MOLOTOV.get(), ::BasicProjectileRenderer)
            registerEntityRenderer(ModEntities.MLE_1934.get(), ::BasicArtilleryRenderer)
            registerEntityRenderer(ModEntities.JAVELIN_MISSILE.get(), ::BasicProjectileRenderer)
            registerEntityRenderer(ModEntities.ANNIHILATOR.get(), ::AnnihilatorRenderer)
            registerEntityRenderer(ModEntities.SPEEDBOAT.get(), ::BasicVehicleRenderer)
            registerEntityRenderer(ModEntities.TINY_SPEEDBOAT.get(), ::TinySpeedboatRenderer)
            registerEntityRenderer(ModEntities.WHEEL_CHAIR.get(), ::WheelChairRenderer)
            registerEntityRenderer(ModEntities.AH_6.get(), ::BasicVehicleRenderer)
            registerEntityRenderer(ModEntities.FLARE_DECOY.get(), ::FlareDecoyEntityRenderer)
            registerEntityRenderer(ModEntities.CATAPULT_SHUTTLE.get(), ::CatapultShuttleRenderer)
            registerEntityRenderer(
                ModEntities.WHITE_PHOSPHORUS_PROJECTILE.get(),
                ::WhitePhosphorusProjectileEntityRenderer
            )
            registerEntityRenderer(ModEntities.PRISMATIC_BOLT.get(), ::PrismaticBoltEntityRenderer)
            registerEntityRenderer(ModEntities.SMOKE_DECOY.get(), ::SmokeDecoyEntityRenderer)
            registerEntityRenderer(ModEntities.LAV_150.get(), ::BasicVehicleRenderer)
            registerEntityRenderer(ModEntities.SMALL_CANNON_SHELL.get(), ::SmallCannonShellEntityRenderer)
            registerEntityRenderer(ModEntities.TOM_6.get(), ::BasicVehicleRenderer)
            registerEntityRenderer(ModEntities.MELON_BOMB.get(), ::MelonBombEntityRenderer)
            registerEntityRenderer(ModEntities.BMP_2.get(), ::Bmp2Renderer)
            registerEntityRenderer(ModEntities.WIRE_GUIDE_MISSILE.get(), ::BasicProjectileRenderer)
            registerEntityRenderer(ModEntities.LASER_TOWER.get(), ::LaserTowerRenderer)
            registerEntityRenderer(ModEntities.YX_100.get(), ::Yx100Renderer)
            registerEntityRenderer(ModEntities.PRISM_TANK.get(), ::PrismTankRenderer)
            registerEntityRenderer(ModEntities.SWARM_DRONE.get(), ::BasicProjectileRenderer)
            registerEntityRenderer(ModEntities.HPJ_11.get(), ::Hpj11Renderer)
            registerEntityRenderer(ModEntities.A_10A.get(), ::BasicVehicleRenderer)
            registerEntityRenderer(ModEntities.AIR_SHEEP.get(), ::AirSheepRenderer)
            registerEntityRenderer(ModEntities.HAPPIEST_GHAST.get(), ::HappiestGhastRenderer)
            registerEntityRenderer(ModEntities.KIROV.get(), ::BasicVehicleRenderer)
            registerEntityRenderer(ModEntities.MK_82.get(), ::BasicProjectileRenderer)
            registerEntityRenderer(ModEntities.MK_84.get(), ::BasicProjectileRenderer)
            registerEntityRenderer(ModEntities.BOR_57.get(), ::BasicProjectileRenderer)
            registerEntityRenderer(ModEntities.SC_50.get(), ::BasicProjectileRenderer)
            registerEntityRenderer(ModEntities.SC_250.get(), ::BasicProjectileRenderer)
            registerEntityRenderer(ModEntities.AGM_65.get(), ::BasicProjectileRenderer)
            registerEntityRenderer(ModEntities.BLU_43.get(), ::Blu43Renderer)
            registerEntityRenderer(ModEntities.TM_62.get(), ::Tm62Renderer)
            registerEntityRenderer(ModEntities.PTKM_1R.get(), ::Ptkm1rRenderer)
            registerEntityRenderer(ModEntities.PTKM_PROJECTILE.get(), ::BasicProjectileRenderer)
            registerEntityRenderer(ModEntities.TYPE_63.get(), ::BasicVehicleRenderer)
            registerEntityRenderer(ModEntities.MEDICAL_KIT.get(), ::MedicalKitEntityRenderer)
            registerEntityRenderer(ModEntities.BL_132.get(), ::BasicArtilleryRenderer)
            registerEntityRenderer(ModEntities.GRAPESHOT.get(), ::GrapeshotRenderer)
            registerEntityRenderer(ModEntities.SUPER_STAR_PROJECTILE.get(), ::SuperStarProjectileRenderer)
            registerEntityRenderer(ModEntities.SWORD_WAVE.get(), ::SwordWaveRenderer)
            registerEntityRenderer(ModEntities.VEHICLE_ASSEMBLING_TABLE.get(), ::VehicleAssemblingTableVehicleRenderer)
            registerEntityRenderer(ModEntities.WAVEFORCE_TOWER.get(), ::WaveforceTowerRenderer)
            registerEntityRenderer(ModEntities.IGLA_MISSILE.get(), ::BasicProjectileRenderer)
            registerEntityRenderer(ModEntities.RU_9M336_MISSILE.get(), ::BasicProjectileRenderer)
            registerEntityRenderer(ModEntities.RU_9M100_MISSILE.get(), ::BasicProjectileRenderer)
            registerEntityRenderer(ModEntities.RU_3M14_MISSILE.get(), ::BasicProjectileRenderer)
            registerEntityRenderer(ModEntities.TRUCK.get(), ::BasicVehicleRenderer)
            registerEntityRenderer(ModEntities.SODAYO_PICK_UP.get(), ::BasicVehicleRenderer)
            registerEntityRenderer(ModEntities.SODAYO_PICK_UP_HMG.get(), ::BasicVehicleRenderer)
            registerEntityRenderer(ModEntities.SODAYO_PICK_UP_ROCKET.get(), ::BasicVehicleRenderer)
            registerEntityRenderer(ModEntities.SODAYO_PICK_UP_TOW.get(), ::BasicVehicleRenderer)
            registerEntityRenderer(ModEntities.TOW.get(), ::BasicVehicleRenderer)
            registerEntityRenderer(ModEntities.STEEL_COIL.get(), ::SteelCoilRenderer)
            registerEntityRenderer(ModEntities.MI_28.get(), ::BasicVehicleRenderer)
            registerEntityRenderer(ModEntities.KH_39.get(), ::BasicProjectileRenderer)
            registerEntityRenderer(ModEntities.PLZ_05.get(), ::Plz05Renderer)
            registerEntityRenderer(ModEntities.FH_77BW.get(), ::BasicArtilleryRenderer)
            registerEntityRenderer(ModEntities.LAV_AD.get(), ::LavAdRenderer)
            registerEntityRenderer(ModEntities.KV_16.get(), ::BasicVehicleRenderer)
            registerEntityRenderer(ModEntities.JU_87.get(), ::BasicVehicleRenderer)
            registerEntityRenderer(ModEntities.T_90A.get(), ::BasicVehicleRenderer)
            registerEntityRenderer(ModEntities.M_1A_2.get(), ::BasicVehicleRenderer)
            registerEntityRenderer(ModEntities.BRADLEY.get(), ::BradleyRenderer)
            registerEntityRenderer(ModEntities.TURRET_WRECK.get(), ::TurretWreckRenderer)
            registerEntityRenderer(ModEntities.LAV_25.get(), ::BasicVehicleRenderer)
            registerEntityRenderer(ModEntities.ZTZ_99A.get(), ::BasicVehicleRenderer)
            registerEntityRenderer(ModEntities.EDD.get(), ::EDDRenderer)
            registerEntityRenderer(ModEntities.AC_130H.get(), ::BasicVehicleRenderer)
            registerEntityRenderer(ModEntities.FIM_92_MISSILE.get(), ::BasicProjectileRenderer)
            registerEntityRenderer(ModEntities.FOOD_RAIN_ATOM_BOMB.get()) {
                BasicProjectileRenderer(it, modelScale = 4f)
            }
            registerEntityRenderer(ModEntities.FOOD_RAIN_ITEM.get(), ::FoodRainItemRenderer)
            registerEntityRenderer(ModEntities.SMELLY_BOY.get()) {
                BasicProjectileRenderer(it, modelScale = 4f)
            }
        }
    }
}
