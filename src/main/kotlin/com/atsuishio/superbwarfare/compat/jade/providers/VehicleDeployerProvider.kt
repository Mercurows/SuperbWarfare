package com.atsuishio.superbwarfare.compat.jade.providers

import com.atsuishio.superbwarfare.Mod.Companion.loc
import com.atsuishio.superbwarfare.block.ContainerBlock.Companion.getEntityTranslationKey
import com.atsuishio.superbwarfare.block.ContainerSpace
import com.atsuishio.superbwarfare.block.VehicleDeployerBlock
import com.atsuishio.superbwarfare.block.entity.VehicleDeployerBlockEntity
import net.minecraft.ChatFormatting
import net.minecraft.core.Direction
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.chat.Component
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.EntityType
import snownee.jade.api.BlockAccessor
import snownee.jade.api.IBlockComponentProvider
import snownee.jade.api.IServerDataProvider
import snownee.jade.api.ITooltip
import snownee.jade.api.config.IPluginConfig

object VehicleDeployerProvider : IBlockComponentProvider, IServerDataProvider<BlockAccessor> {
    private val ID = loc("vehicle_deployer")

    override fun appendTooltip(iTooltip: ITooltip, blockAccessor: BlockAccessor, iPluginConfig: IPluginConfig?) {
        val entityType = EntityType.byString(blockAccessor.serverData.getString("EntityType"))
        if (entityType.isEmpty) return

        // 实体名称显示
        val registerName = EntityType.getKey(entityType.get()).toString()
        val translationKey = getEntityTranslationKey(registerName)
        iTooltip.add(
            Component.translatable(translationKey ?: "des.superbwarfare.container.empty")
                .withStyle(ChatFormatting.GRAY)
        )

        // 所需尺寸显示：与集装箱一样，使用载具实际部署后的动态包围盒向上取整。
        val size = blockAccessor.serverData.getString("SpaceSize")
        if (size.isNotEmpty()) {
            iTooltip.add(Component.literal(size).withStyle(ChatFormatting.YELLOW))
        }
    }

    override fun getUid(): ResourceLocation {
        return ID
    }

    override fun appendServerData(compoundTag: CompoundTag, blockAccessor: BlockAccessor) {
        val blockEntity = blockAccessor.blockEntity as VehicleDeployerBlockEntity
        val entityData = blockEntity.entityData
        compoundTag.putString("EntityType", entityData.getString("EntityType"))

        val entityType = EntityType.byString(entityData.getString("EntityType")).orElse(null) ?: return
        val tag = if (entityData.contains("Entity")) entityData.getCompound("Entity") else null
        val state = blockAccessor.blockState
        val facing = if (state.hasProperty(VehicleDeployerBlock.FACING)) state.getValue(VehicleDeployerBlock.FACING)
        else Direction.NORTH
        // 部署位置是部署器上方方块的中心（deploy() 里 y + 1.5）。
        ContainerSpace.compute(blockAccessor.level, blockAccessor.position.above(), entityType, tag, facing)?.let {
            compoundTag.putString("SpaceSize", it.displaySize)
        }
    }
}
