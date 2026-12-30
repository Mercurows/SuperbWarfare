package com.atsuishio.superbwarfare.block

import com.atsuishio.superbwarfare.block.entity.ContainerBlockEntity
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.init.ModBlockEntities
import com.atsuishio.superbwarfare.init.ModSounds
import com.atsuishio.superbwarfare.init.ModTags
import com.atsuishio.superbwarfare.resource.vehicle.VehicleResource
import com.mojang.serialization.MapCodec
import net.minecraft.ChatFormatting
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.component.DataComponents
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.chat.Component
import net.minecraft.resources.ResourceLocation
import net.minecraft.sounds.SoundSource
import net.minecraft.world.InteractionHand
import net.minecraft.world.ItemInteractionResult
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.Item.TooltipContext
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.TooltipFlag
import net.minecraft.world.item.context.BlockPlaceContext
import net.minecraft.world.level.BlockGetter
import net.minecraft.world.level.Level
import net.minecraft.world.level.LevelReader
import net.minecraft.world.level.block.*
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.entity.BlockEntityTicker
import net.minecraft.world.level.block.entity.BlockEntityType
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.StateDefinition
import net.minecraft.world.level.block.state.properties.BooleanProperty
import net.minecraft.world.level.block.state.properties.DirectionProperty
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.shapes.CollisionContext
import net.minecraft.world.phys.shapes.VoxelShape

@Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
open class ContainerBlock :
    BaseEntityBlock(Properties.of().sound(SoundType.METAL).strength(3.0f).noOcclusion().requiresCorrectToolForDrops()) {
    init {
        this.registerDefaultState(
            this.stateDefinition.any()
                .setValue(FACING, Direction.NORTH)
                .setValue(OPENED, false)
        )
    }

    override fun useItemOn(
        stack: ItemStack,
        state: BlockState,
        level: Level,
        pos: BlockPos,
        player: Player,
        hand: InteractionHand,
        hitResult: BlockHitResult
    ): ItemInteractionResult {
        val blockEntity = level.getBlockEntity(pos)
        if (level.isClientSide
            || state.getValue(OPENED)
            || blockEntity !is ContainerBlockEntity
            || hand == InteractionHand.OFF_HAND
        ) return ItemInteractionResult.FAIL

        if (!stack.`is`(ModTags.Items.TOOLS_CROWBAR)) {
            player.displayClientMessage(Component.translatable("des.superbwarfare.container.fail.crowbar"), true)
            return ItemInteractionResult.FAIL
        }

        if (!hasEntity(level, pos)) {
            player.displayClientMessage(Component.translatable("des.superbwarfare.container.fail.empty"), true)
            return ItemInteractionResult.FAIL
        }

        if (canOpen(level, pos, blockEntity.entityType, blockEntity.entityTag)) {
            level.setBlockAndUpdate(pos, state.setValue(OPENED, true))
            level.playSound(
                null,
                BlockPos.containing(pos.x.toDouble(), pos.y.toDouble(), pos.z.toDouble()),
                ModSounds.OPEN.get(),
                SoundSource.BLOCKS,
                1f,
                1f
            )

            return ItemInteractionResult.SUCCESS
        } else {
            player.displayClientMessage(Component.translatable("des.superbwarfare.container.fail.open"), true)
            return ItemInteractionResult.FAIL
        }
    }

    fun hasEntity(pLevel: Level, pPos: BlockPos): Boolean {
        val blockEntity = pLevel.getBlockEntity(pPos)
        if (blockEntity !is ContainerBlockEntity) return false
        return blockEntity.entityTag != null || blockEntity.entityType != null
    }

    override fun <T : BlockEntity?> getTicker(
        pLevel: Level,
        pState: BlockState,
        pBlockEntityType: BlockEntityType<T>
    ): BlockEntityTicker<T?>? {
        if (!pLevel.isClientSide) {
            return createTickerHelper<ContainerBlockEntity, T>(
                pBlockEntityType,
                ModBlockEntities.CONTAINER.get(),
                ContainerBlockEntity::serverTick
            )
        }
        return null
    }

    override fun appendHoverText(
        stack: ItemStack,
        context: TooltipContext,
        tooltip: MutableList<Component>,
        flag: TooltipFlag
    ) {
        super.appendHoverText(stack, context, tooltip, flag)

        val data = stack.get(DataComponents.BLOCK_ENTITY_DATA)
        val tag = if (data != null) data.copyTag() else CompoundTag()
        if (tag.contains("EntityType")) {
            val type = tag.getString("EntityType")
            val location = ResourceLocation.tryParse(type) ?: return
            var entity: Entity? = null

            val info =
                Component.translatableWithFallback("info." + location.namespace + "." + location.path, "")
            val hasDescription = !info.string.isEmpty()

            if (hasDescription) {
                if (flag.hasShiftDown()) {
                    // 详细描述
                    tooltip.add(info.withStyle(ChatFormatting.GRAY))
                    tooltip.add(Component.empty())
                    tooltip.add(
                        Component.translatableWithFallback(
                            "info.${location.namespace}.mod_id",
                            location.namespace
                        ).withStyle(ChatFormatting.ITALIC).withStyle(ChatFormatting.AQUA)
                    )
                } else {
                    tooltip.add(
                        Component.translatable(
                            "des.superbwarfare.container.info",
                            Component.literal("[Shift]").withStyle(ChatFormatting.AQUA)
                        ).withStyle(ChatFormatting.GRAY)
                    )
                }
            }

            val entityType = EntityType.byString(type).orElse(null)
            val level = context.level()
            if (entityType != null && level is Level) {
                entity = entityType.create(level)
                val entityTag = if (tag.contains("Entity")) tag.getCompound("Entity") else null
                if (entity != null && entityTag != null) {
                    entity.load(entityTag)
                }

                // 物品栏里没有具体朝向，取默认朝向即可：显示的是“长 x 宽 x 高”，四个水平朝向结果一致。
                ContainerSpace.compute(level, BlockPos.ZERO, entityType, entityTag, Direction.NORTH)?.let {
                    tooltip.add(Component.literal(it.displaySize).withStyle(ChatFormatting.YELLOW))
                }
            }

            if (entity is VehicleEntity) {
                VehicleResource.compute(entity).sponsor?.let { tooltip.add(it.tooltipLine()) }
            }
        }
    }

    override fun getShape(state: BlockState, world: BlockGetter, pos: BlockPos, context: CollisionContext): VoxelShape {
        return if (state.getValue(OPENED)) box(1.0, 0.0, 1.0, 15.0, 14.0, 15.0)
        else box(0.0, 0.0, 0.0, 16.0, 15.0, 16.0)
    }

    override fun codec() = CODEC

    override fun getRenderShape(state: BlockState): RenderShape {
        return RenderShape.ENTITYBLOCK_ANIMATED
    }

    override fun newBlockEntity(blockPos: BlockPos, blockState: BlockState): BlockEntity? {
        return ContainerBlockEntity(blockPos, blockState)
    }

    override fun createBlockStateDefinition(builder: StateDefinition.Builder<Block?, BlockState?>) {
        builder.add(FACING).add(OPENED)
    }

    override fun getStateForPlacement(context: BlockPlaceContext): BlockState? {
        return this.defaultBlockState()
            .setValue(FACING, context.horizontalDirection.opposite)
            .setValue(OPENED, false)
    }

    override fun getCloneItemStack(
        state: BlockState,
        target: HitResult,
        level: LevelReader,
        pos: BlockPos,
        player: Player
    ): ItemStack {
        val itemStack = super.getCloneItemStack(state, target, level, pos, player)
        level.getBlockEntity(pos, ModBlockEntities.CONTAINER.get())
            .ifPresent { blockEntity ->
                blockEntity.saveToItem(itemStack, level.registryAccess())
            }
        return itemStack
    }

    companion object {
        @JvmField
        val FACING: DirectionProperty = HorizontalDirectionalBlock.FACING

        @JvmField
        val OPENED: BooleanProperty = BooleanProperty.create("opened")

        @JvmField
        val CODEC: MapCodec<ContainerBlock> = simpleCodec { _ -> ContainerBlock() }

        @JvmStatic
        fun canOpen(pLevel: Level, pPos: BlockPos, entityType: EntityType<*>?, tag: CompoundTag?): Boolean {
            if (entityType == null) return false

            val state = pLevel.getBlockState(pPos)
            val facing = if (state.hasProperty(FACING)) state.getValue(FACING) else Direction.NORTH
            val space = ContainerSpace.compute(pLevel, pPos, entityType, tag, facing) ?: return false
            return ContainerSpace.hasEnoughSpace(pLevel, pPos, space)
        }

        @JvmStatic
        fun getEntityTranslationKey(path: String): String? {
            val parts = path.split(":".toRegex()).dropLastWhile { it.isEmpty() }.toTypedArray()
            return if (parts.size > 1) {
                "entity.${parts[0]}.${parts[1]}"
            } else {
                null
            }
        }
    }
}

