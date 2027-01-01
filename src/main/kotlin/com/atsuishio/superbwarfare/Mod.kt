package com.atsuishio.superbwarfare

import com.atsuishio.superbwarfare.api.event.RegisterContainersEvent
import com.atsuishio.superbwarfare.api.event.RegisterVehiclePhysicsEvent
import com.atsuishio.superbwarfare.client.MouseMovementHandler
import com.atsuishio.superbwarfare.client.renderer.ModParticleRenderTypes
import com.atsuishio.superbwarfare.client.renderer.scope.ScopeLensShader
import com.atsuishio.superbwarfare.client.sound.SpatialAudioClient
import com.atsuishio.superbwarfare.compat.CompatHolder
import com.atsuishio.superbwarfare.compat.acceleratedrendering.AcceleratedRenderingCompat
import com.atsuishio.superbwarfare.compat.clothconfig.ClothConfigHelper
import com.atsuishio.superbwarfare.compat.coldsweat.ColdSweatCompatHandler
import com.atsuishio.superbwarfare.compat.movingplatform.MovingPlatformCompat
import com.atsuishio.superbwarfare.compat.tacz.TACZGunEventHandler
import com.atsuishio.superbwarfare.config.CLIENT_CONFIG
import com.atsuishio.superbwarfare.config.COMMON_CONFIG
import com.atsuishio.superbwarfare.config.SERVER_CONFIG
import com.atsuishio.superbwarfare.data.CustomData
import com.atsuishio.superbwarfare.entity.vehicle.ai.targeting.TurretTargetConditionRegistry
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.init.*
import com.atsuishio.superbwarfare.network.initializeNetwork
import com.atsuishio.superbwarfare.sound.SoundLimit
import com.atsuishio.superbwarfare.tiers.ModArmorMaterial
import net.minecraft.network.chat.Component
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.packs.PackType
import net.minecraft.server.packs.repository.Pack
import net.minecraft.server.packs.repository.PackSource
import net.neoforged.api.distmarker.Dist
import net.neoforged.bus.api.EventPriority
import net.neoforged.bus.api.IEventBus
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.ModContainer
import net.neoforged.fml.ModLoader
import net.neoforged.fml.common.Mod
import net.neoforged.fml.config.ModConfig
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent
import net.neoforged.fml.loading.FMLEnvironment
import net.neoforged.neoforge.client.event.ClientTickEvent
import net.neoforged.neoforge.client.event.RegisterShadersEvent
import net.neoforged.neoforge.common.NeoForge
import net.neoforged.neoforge.event.AddPackFindersEvent
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent
import net.neoforged.neoforge.event.tick.ServerTickEvent
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent
import net.neoforged.neoforge.registries.DataPackRegistryEvent
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.Logger
import thedarkcolour.kotlinforforge.neoforge.forge.MOD_BUS
import java.util.*
import java.util.concurrent.ConcurrentLinkedQueue

private typealias Task = AbstractMap.SimpleEntry<Runnable, Int>

@Mod(com.atsuishio.superbwarfare.Mod.MODID)
class Mod(bus: IEventBus, container: ModContainer) {
    init {
        with(container) {
            registerConfig(ModConfig.Type.CLIENT, CLIENT_CONFIG)
            registerConfig(ModConfig.Type.COMMON, COMMON_CONFIG)
            registerConfig(ModConfig.Type.SERVER, SERVER_CONFIG)
        }

        ModPerks.register(bus)
        TestLoader.register(bus)
        ModSerializers.REGISTRY.register(bus)
        ModSounds.REGISTRY.register(bus)
        ModBlocks.REGISTRY.register(bus)
        ModBlockEntities.REGISTRY.register(bus)
        ModItems.register(bus)
        ModDataComponents.register(bus)
        ModTabs.TABS.register(bus)
        ModEntities.REGISTRY.register(bus)
        ModMobEffects.REGISTRY.register(bus)
        ModParticleTypes.REGISTRY.register(bus)
        ModPotions.register(bus)
        ModMenuTypes.REGISTRY.register(bus)
        ModVillagers.register(bus)
        ModRecipes.register(bus)
        ModArmorMaterial.MATERIALS.register(bus)
        ModAttributes.ATTRIBUTES.register(bus)
        ModCriteriaTriggers.REGISTRY.register(bus)
        ModDataAttachments.ATTACHMENT_TYPES.register(bus)
        ModCommandArguments.COMMAND_ARGUMENT_TYPES.register(bus)

        bus.addListener<FMLClientSetupEvent> { onClientSetup(it) }
        bus.addListener<FMLCommonSetupEvent> { onCommonSetup(bus, it) }
        bus.addListener<FMLCommonSetupEvent> { ModItems.registerDispenserBehavior() }

        bus.addListener<RegisterPayloadHandlersEvent> { initializeNetwork(it) }
        bus.addListener<AddPackFindersEvent> { onRegisterBuiltInResourcePacks(it) }
        bus.addListener<DataPackRegistryEvent.NewRegistry> { ModDatapackRegistries.onNewRegistry(it) }
        bus.addListener<RegisterShadersEvent> { ModParticleRenderTypes.onRegisterShaders(it) }
        bus.addListener<RegisterShadersEvent> { ScopeLensShader.onRegisterShaders(it) }

        if (FMLEnvironment.dist == Dist.CLIENT) {
            CompatHolder.hasMod(CompatHolder.CLOTH_CONFIG) { ClothConfigHelper.registerScreen() }
        }

        if (ColdSweatCompatHandler.hasMod()) {
            NeoForge.EVENT_BUS.addListener(ColdSweatCompatHandler::onPlayerInVehicle)
        }

        if (TACZGunEventHandler.compatCondition()) {
            NeoForge.EVENT_BUS.addListener(TACZGunEventHandler::entityHurtByTACZGun)
        }

        NeoForge.EVENT_BUS.register(this)

        if (FMLEnvironment.dist == Dist.CLIENT) {
            SoundLimit.init()
        }

        CustomData.load()
    }

    @SubscribeEvent
    @Suppress("unused")
    private fun tick(event: ServerTickEvent.Post) {
        executeWork(SERVER_QUEUE)
    }

    @SubscribeEvent
    @Suppress("unused")
    private fun tick(event: ClientTickEvent.Post) = executeWork(CLIENT_QUEUE)

    private fun executeWork(workQueueC: MutableCollection<Task>) {
        workQueueC.removeAll(
            workQueueC
                .onEach { it.setValue(it.value - 1) }
                .filter { it.value <= 0 }
                .onEach { it.key.run() }
                .toSet()
        )
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    fun onVehicleJoin(event: EntityJoinLevelEvent) {
        val vehicle = event.entity as? VehicleEntity ?: return
        val level = event.level as? ServerLevel ?: return
        MovingPlatformCompat.placeVehicle(vehicle, level)
    }

    private fun onCommonSetup(bus: IEventBus, event: FMLCommonSetupEvent) {
        bus.post(RegisterContainersEvent())
        event.enqueueWork { ModLoader.postEvent(RegisterVehiclePhysicsEvent()) }
        event.enqueueWork { ModGameRules.bootstrap() }
        event.enqueueWork { TurretTargetConditionRegistry.bootstrap() }
    }

    private fun onClientSetup(event: FMLClientSetupEvent) {
        MouseMovementHandler.init()
        // 加速渲染是可选客户端模组；这里只探一次"它在不在"，不在的话整条兼容路径都不会被走到
        AcceleratedRenderingCompat.init()
        event.enqueueWork { com.atsuishio.superbwarfare.compat.controllable.ControllableCompatHolder.registerClientBindings() }
        event.enqueueWork { SpatialAudioClient.install() }
    }

    private fun onRegisterBuiltInResourcePacks(event: AddPackFindersEvent) {
        event.addPackFinders(
            loc("resourcepacks/sbw_legacy"),
            PackType.CLIENT_RESOURCES,
            Component.translatable("pack.superbwarfare.sbw_legacy"),
            PackSource.BUILT_IN,
            false,
            Pack.Position.TOP
        )
    }

    companion object {
        const val MODID: String = "superbwarfare"

        @JvmField
        val ATTRIBUTE_MODIFIER: ResourceLocation = loc("attribute_modifier")

        @JvmField
        val LOGGER: Logger = LogManager.getLogger(com.atsuishio.superbwarfare.Mod::class.java)

        @JvmStatic
        fun loc(path: String): ResourceLocation = ResourceLocation.fromNamespaceAndPath(MODID, path)

        @JvmStatic
        fun mcloc(path: String): ResourceLocation = rl(ResourceLocation.DEFAULT_NAMESPACE, path)

        @JvmStatic
        fun rl(location: String): ResourceLocation = ResourceLocation.parse(location)

        @JvmStatic
        fun rl(namespace: String, path: String): ResourceLocation = ResourceLocation.fromNamespaceAndPath(namespace, path)

        private val SERVER_QUEUE = ConcurrentLinkedQueue<Task>()
        private val CLIENT_QUEUE = ConcurrentLinkedQueue<Task>()

        @JvmStatic
        fun queueServerWork(tick: Int, action: Runnable) = SERVER_QUEUE.add(AbstractMap.SimpleEntry(action, tick))

        @JvmStatic
        fun queueClientWork(tick: Int, action: Runnable) = CLIENT_QUEUE.add(AbstractMap.SimpleEntry(action, tick))
    }
}

fun registerToEventBus(obj: Any) = NeoForge.EVENT_BUS.register(obj)

fun registerToModBus(obj: Any) = MOD_BUS.register(obj)