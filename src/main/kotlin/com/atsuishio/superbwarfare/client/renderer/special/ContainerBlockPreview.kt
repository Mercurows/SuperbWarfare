package com.atsuishio.superbwarfare.client.renderer.special

import com.atsuishio.superbwarfare.block.ContainerBlock
import com.atsuishio.superbwarfare.block.ContainerSpace
import com.atsuishio.superbwarfare.block.entity.ContainerBlockEntity
import com.atsuishio.superbwarfare.client.renderer.ModRenderTypes
import com.atsuishio.superbwarfare.init.ModTags
import com.atsuishio.superbwarfare.tools.localPlayer
import com.atsuishio.superbwarfare.tools.mc
import net.minecraft.client.renderer.LevelRenderer
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.HitResult
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.client.event.RenderLevelStageEvent
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod.EventBusSubscriber

@EventBusSubscriber(bus = EventBusSubscriber.Bus.FORGE, value = [Dist.CLIENT])
object ContainerBlockPreview {
    @SubscribeEvent
    fun render(event: RenderLevelStageEvent) {
        if (event.stage != RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) return

        val player = localPlayer ?: return
        // 仅在手持撬棍时检测
        val item = player.mainHandItem
        if (!item.`is`(ModTags.Items.TOOLS_CROWBAR)) return

        val level = player.level()
        val look = player.lookAngle

        // 查找玩家看向方块
        val distance = 32
        val start = player.position().add(0.0, player.eyeHeight.toDouble(), 0.0)
        val end = player.position().add(look.x * distance, look.y * distance + player.eyeHeight, look.z * distance)
        val context = ClipContext(start, end, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player)
        val result = player.level().clip(context)

        if (result.type == HitResult.Type.MISS) return

        // 获取集装箱
        val blockEntity = level.getBlockEntity(result.blockPos)
        if (blockEntity !is ContainerBlockEntity || blockEntity.blockState.getValue(ContainerBlock.OPENED)) return

        // 获取实体信息
        val entityType = blockEntity.entityType ?: return
        val entityTag = blockEntity.entityTag

        // 安全空间 = 载具真正部署后的动态包围盒向外取整，方向取集装箱实际朝向
        val space = ContainerSpace.compute(level, blockEntity.blockPos, entityType, entityTag, blockEntity.blockState.getValue(ContainerBlock.FACING))
            ?: return

        val bounds = space.blockBounds
        val canOpen = ContainerSpace.hasEnoughSpace(level, blockEntity.blockPos, space)
        val occupied = canOpen && level.getEntitiesOfClass(LivingEntity::class.java, bounds) {
            it.isAlive && !it.isSpectator && it !is ArmorStand
        }.isNotEmpty()

        val red = if (!canOpen || occupied) 1f else 0f
        val green = if (canOpen) 1f else 0f

        val camera = event.camera.position
        val outline = bounds.inflate(0.002).move(-camera.x, -camera.y, -camera.z)
        val buffers = mc.renderBuffers().bufferSource()
        val lines = ModRenderTypes.CONTAINER_OUTLINE
        LevelRenderer.renderLineBox(event.poseStack, buffers.getBuffer(lines), outline, red, green, 0f, 1f)
        buffers.endBatch(lines)
    }
}
