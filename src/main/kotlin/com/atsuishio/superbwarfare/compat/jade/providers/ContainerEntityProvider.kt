package com.atsuishio.superbwarfare.compat.jade.providers

import com.atsuishio.superbwarfare.Mod.Companion.loc
import com.atsuishio.superbwarfare.block.ContainerBlock
import com.atsuishio.superbwarfare.block.ContainerBlock.Companion.getEntityTranslationKey
import com.atsuishio.superbwarfare.block.ContainerSpace
import com.atsuishio.superbwarfare.block.entity.ContainerBlockEntity
import net.minecraft.ChatFormatting
import net.minecraft.network.chat.Component
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.EntityType
import snownee.jade.api.BlockAccessor
import snownee.jade.api.IBlockComponentProvider
import snownee.jade.api.ITooltip
import snownee.jade.api.config.IPluginConfig

object ContainerEntityProvider : IBlockComponentProvider {
    private val ID = loc("container_entity")

    override fun appendTooltip(iTooltip: ITooltip, blockAccessor: BlockAccessor, iPluginConfig: IPluginConfig?) {
        val container = blockAccessor.blockEntity as ContainerBlockEntity

        // 实体名称显示
        val registerName = EntityType.getKey(container.entityType).toString()
        val translationKey = getEntityTranslationKey(registerName)
        iTooltip.add(
            Component.translatable(translationKey ?: "des.superbwarfare.container.empty")
                .withStyle(ChatFormatting.GRAY)
        )

        // 所需尺寸显示
        val entityType = EntityType.byString(registerName).orElse(null)
        val space = if (entityType != null) {
            ContainerSpace.compute(
                blockAccessor.level,
                container.blockPos,
                entityType,
                container.entityTag,
                container.blockState.getValue(ContainerBlock.FACING)
            )
        } else {
            null
        }
        if (space != null) {
            iTooltip.add(Component.literal(space.displaySize).withStyle(ChatFormatting.YELLOW))
        }

        // 空间不足提示
        if (space == null || !ContainerSpace.hasEnoughSpace(blockAccessor.level, container.blockPos, space)) {
            iTooltip.add(Component.translatable("des.superbwarfare.container.fail.open").withStyle(ChatFormatting.RED))
        }
    }

    override fun getUid(): ResourceLocation {
        return ID
    }
}
