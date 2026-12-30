package com.atsuishio.superbwarfare.item.container

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.api.event.RegisterContainersEvent
import com.atsuishio.superbwarfare.block.prepareContainerDeployment
import com.atsuishio.superbwarfare.client.renderer.item.ContainerBlockItemRenderer
import com.atsuishio.superbwarfare.config.server.VehicleConfig
import com.atsuishio.superbwarfare.data.vehicle.VehicleData
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.init.ModBlockEntities
import com.atsuishio.superbwarfare.init.ModBlocks
import com.atsuishio.superbwarfare.init.ModEntities
import com.atsuishio.superbwarfare.init.RegistryName
import com.atsuishio.superbwarfare.tools.component1
import com.atsuishio.superbwarfare.tools.component2
import com.atsuishio.superbwarfare.tools.component3
import com.atsuishio.superbwarfare.tools.mc
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.chat.Component
import net.minecraft.tags.DamageTypeTags
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.InteractionResultHolder
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.damagesource.DamageTypes
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.context.BlockPlaceContext
import net.minecraft.world.item.context.UseOnContext
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.HitResult
import net.minecraftforge.client.extensions.common.IClientItemExtensions
import net.minecraftforge.eventbus.api.EventPriority
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod.EventBusSubscriber
import org.joml.Math
import java.util.function.Consumer
import kotlin.jvm.optionals.getOrNull

@RegistryName("container")
class ContainerBlockItem : BlockItem(ModBlocks.CONTAINER.get(), Properties().stacksTo(1).fireResistant()) {
    override fun canBeHurtBy(pDamageSource: DamageSource): Boolean {
        return super.canBeHurtBy(pDamageSource) && !pDamageSource.`is`(DamageTypeTags.IS_EXPLOSION) && !pDamageSource.`is`(
            DamageTypes.CACTUS
        )
    }

    override fun useOn(context: UseOnContext): InteractionResult {
        return InteractionResult.PASS
    }

    override fun use(level: Level, player: Player, hand: InteractionHand): InteractionResultHolder<ItemStack?> {
        val playerPOVHitResult = getPlayerPOVHitResult(level, player, ClipContext.Fluid.ANY)
        if (playerPOVHitResult.type == HitResult.Type.MISS) {
            return super.use(level, player, hand)
        }
        val blockHitResult = playerPOVHitResult.withPosition(playerPOVHitResult.blockPos.above())
        val result = super.useOn(UseOnContext(player, hand, blockHitResult))
        return InteractionResultHolder(result, player.getItemInHand(hand))
    }

    override fun placeBlock(
        context: BlockPlaceContext,
        state: BlockState
    ): Boolean {
        val tag = getBlockEntityData(context.itemInHand)
        val entityType = tag?.getString("EntityType")?.takeIf { it.isNotEmpty() }
            ?.let { EntityType.byString(it).getOrNull() }
        val forceQuickPlacement = entityType?.let { VehicleData.getDefault(it).forceQuickPlacement } == true
        if (!forceQuickPlacement && !VehicleConfig.PLACE_VEHICLES_DIRECTLY.get()) {
            return super.placeBlock(context, state)
        }

        // TODO 打开空间检测，优化这部分代码
        if (tag == null || entityType == null) return false
        val level = context.level
        if (level.isClientSide) return true
        val entity = entityType.create(level) ?: return false

        entity.load(tag.getCompound("Entity"))
        // Evaluate instance overrides and admission predicates before consuming the container.
        if (entity !is VehicleEntity || com.atsuishio.superbwarfare.api.physics.VehiclePhysicsRegistry.runtimeModel(entity, entity.computed()) == null) {
            com.atsuishio.superbwarfare.physics.VehiclePhysics.notifyUnavailable(context.player)
            return false
        }
        val (x, y, z) = context.clickedPos
        entity.setPos(
            x + 0.5 + (2 * Math.random() - 1) * 0.1f,
            y + 0.5 + (2 * Math.random() - 1) * 0.1f,
            z + 0.5 + (2 * Math.random() - 1) * 0.1f
        )

        val direction = context.nearestLookingDirection
        entity.prepareContainerDeployment(direction.toYRot())
        return level.addFreshEntity(entity)
    }

    override fun place(pContext: BlockPlaceContext): InteractionResult {
        val stack = pContext.itemInHand
        val player = pContext.player
        val res = super.place(pContext)

        if (player != null) {
            val tag = getBlockEntityData(stack)
            if (tag != null && tag.get("Entity") != null) {
                if (player.level().isClientSide && res == InteractionResult.SUCCESS) {
                    player.inventory.removeItem(stack)
                }
                if (!player.level().isClientSide && res == InteractionResult.CONSUME) {
                    player.inventory.removeItem(stack)
                }
            }
        }
        return res
    }

    override fun getName(stack: ItemStack): Component {
        val tag = getBlockEntityData(stack)
        var args = Component.translatable("des.superbwarfare.container.empty")
        if (tag != null && tag.contains("EntityType")) {
            val type = tag.getString("EntityType")
            val entityType = EntityType.byString(type)
            if (entityType.isPresent) {
                args = Component.translatable(entityType.get().descriptionId)
            }
        }
        return Component.translatable("item.superbwarfare.container", args)
    }

    override fun initializeClient(consumer: Consumer<IClientItemExtensions?>) {
        super.initializeClient(consumer)
        consumer.accept(object : IClientItemExtensions {
            private val renderer by lazy { ContainerBlockItemRenderer(mc.blockEntityRenderDispatcher, mc.entityModels) }
            override fun getCustomRenderer() = renderer
        })
    }

    @EventBusSubscriber(modid = Mod.MODID, bus = EventBusSubscriber.Bus.MOD)
    companion object {
        @SubscribeEvent(priority = EventPriority.HIGH)
        fun registerContainers(event: RegisterContainersEvent) {
            // Full roster; only vehicles enabled in GroundVehicleAllowlist are
            // exposed, so parked vehicles never appear in the vehicle tab and
            // never roll from container loot.
            listOf(
                ModEntities.WHEEL_CHAIR,
                ModEntities.SODAYO_PICK_UP,
                ModEntities.SODAYO_PICK_UP_HMG,
                ModEntities.SODAYO_PICK_UP_TOW,
                ModEntities.SODAYO_PICK_UP_ROCKET,
                ModEntities.TRUCK,
                ModEntities.TYPE_63,
                ModEntities.TOW,
                ModEntities.MK_42,
                ModEntities.MLE_1934,
                ModEntities.BL_132,
                ModEntities.HPJ_11,
                ModEntities.LASER_TOWER,
                ModEntities.WAVEFORCE_TOWER,
                ModEntities.ANNIHILATOR,
                ModEntities.TINY_SPEEDBOAT,
                ModEntities.SPEEDBOAT,
                ModEntities.LAV_150,
                ModEntities.LAV_25,
                ModEntities.BMP_2,
                ModEntities.BRADLEY,
                ModEntities.LAV_AD,
                ModEntities.PRISM_TANK,
                ModEntities.ZTZ_99A,
                ModEntities.T_90A,
                ModEntities.M_1A_2,
                ModEntities.YX_100,
                ModEntities.PLZ_05,
                ModEntities.FH_77BW,
                ModEntities.DRONE,
                ModEntities.FPV_DRONE,
                ModEntities.AH_6,
                ModEntities.MI_28,
                ModEntities.TOM_6,
                ModEntities.KV_16,
                ModEntities.JU_87,
                ModEntities.A_10A,
                ModEntities.AC_130H,
                ModEntities.AIR_SHEEP,
                ModEntities.HAPPIEST_GHAST,
                ModEntities.KIROV,
            ).forEach { type ->
                if (com.atsuishio.superbwarfare.physics.GroundVehicleAllowlist
                        .contains(EntityType.getKey(type.get()).toString())
                ) event.add(type.get())
            }
        }

        @JvmStatic
        fun createInstance(entity: Entity): ItemStack {
            val stack = ItemStack(ModBlocks.CONTAINER.get())
            val tag = CompoundTag()
            tag.put("Entity", if (entity is VehicleEntity) entity.serializeForContainer() else entity.serializeNBT())
            tag.putString("EntityType", EntityType.getKey(entity.type).toString())
            setBlockEntityData(stack, ModBlockEntities.CONTAINER.get(), tag)
            return stack
        }

        @JvmStatic
        fun createInstance(entityType: EntityType<*>): ItemStack {
            val stack = ItemStack(ModBlocks.CONTAINER.get())
            val tag = CompoundTag()
            tag.putString("EntityType", EntityType.getKey(entityType).toString())
            setBlockEntityData(stack, ModBlockEntities.CONTAINER.get(), tag)
            return stack
        }
    }
}
