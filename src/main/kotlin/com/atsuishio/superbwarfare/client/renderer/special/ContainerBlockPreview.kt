package com.atsuishio.superbwarfare.client.renderer.special

import com.atsuishio.superbwarfare.block.ContainerBlock
import com.atsuishio.superbwarfare.block.ContainerSpace
import com.atsuishio.superbwarfare.block.entity.ContainerBlockEntity
import com.atsuishio.superbwarfare.client.renderer.ModRenderTypes
import com.atsuishio.superbwarfare.init.ModTags
import com.atsuishio.superbwarfare.tools.localPlayer
import com.atsuishio.superbwarfare.tools.mc
import net.minecraft.client.Minecraft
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
        if (blockEntity !is ContainerBlockEntity) return

        // 获取实体信息
        val entityType = blockEntity.entityType ?: return
        val entityTag = blockEntity.entityTag

        // 安全空间 = 载具真正部署后的动态包围盒向外取整，方向取集装箱实际朝向。
        val space = ContainerSpace.compute(level, blockEntity.blockPos, entityType, entityTag, blockEntity.blockState.getValue(ContainerBlock.FACING))
            ?: return

        val poseStack = event.poseStack
        poseStack.pushPose()
        val pos = blockEntity.blockPos
        val view = mc.gameRenderer.mainCamera.position
        // 相机相对坐标：顶点直接用世界坐标即可。
        poseStack.translate(-view.x, -view.y, -view.z)

        // 预览框与空间检查用的是同一组方块：从最小方块到最大方块的外边界。
        val aabb = space.blockBounds
        val startX = aabb.minX.toFloat() - 0.001f
        val startY = aabb.minY.toFloat() - 0.001f
        val startZ = aabb.minZ.toFloat() - 0.001f
        val endX = aabb.maxX.toFloat() + 0.001f
        val endY = aabb.maxY.toFloat() + 0.001f
        val endZ = aabb.maxZ.toFloat() + 0.001f

        val hasEnoughSpace = ContainerSpace.hasEnoughSpace(level, pos, space)

        val red = if (hasEnoughSpace) 0 else 1
        val green = 1 - red
        val blue = 0.0f
        val alpha = 0.2f

        val builder = Minecraft.getInstance().renderBuffers().bufferSource().getBuffer(ModRenderTypes.BLOCK_OVERLAY)
        val m4f = poseStack.last().pose()

        // east
        builder.vertex(m4f, startX, startY, startZ).color(red.toFloat(), green.toFloat(), blue, alpha).endVertex()
        builder.vertex(m4f, startX, endY, startZ).color(red.toFloat(), green.toFloat(), blue, alpha).endVertex()
        builder.vertex(m4f, endX, endY, startZ).color(red.toFloat(), green.toFloat(), blue, alpha).endVertex()
        builder.vertex(m4f, endX, startY, startZ).color(red.toFloat(), green.toFloat(), blue, alpha).endVertex()

        // west
        builder.vertex(m4f, startX, startY, endZ).color(red.toFloat(), green.toFloat(), blue, alpha).endVertex()
        builder.vertex(m4f, endX, startY, endZ).color(red.toFloat(), green.toFloat(), blue, alpha).endVertex()
        builder.vertex(m4f, endX, endY, endZ).color(red.toFloat(), green.toFloat(), blue, alpha).endVertex()
        builder.vertex(m4f, startX, endY, endZ).color(red.toFloat(), green.toFloat(), blue, alpha).endVertex()

        // south
        builder.vertex(m4f, endX, startY, startZ).color(red.toFloat(), green.toFloat(), blue, alpha).endVertex()
        builder.vertex(m4f, endX, endY, startZ).color(red.toFloat(), green.toFloat(), blue, alpha).endVertex()
        builder.vertex(m4f, endX, endY, endZ).color(red.toFloat(), green.toFloat(), blue, alpha).endVertex()
        builder.vertex(m4f, endX, startY, endZ).color(red.toFloat(), green.toFloat(), blue, alpha).endVertex()

        // north
        builder.vertex(m4f, startX, startY, startZ).color(red.toFloat(), green.toFloat(), blue, alpha).endVertex()
        builder.vertex(m4f, startX, startY, endZ).color(red.toFloat(), green.toFloat(), blue, alpha).endVertex()
        builder.vertex(m4f, startX, endY, endZ).color(red.toFloat(), green.toFloat(), blue, alpha).endVertex()
        builder.vertex(m4f, startX, endY, startZ).color(red.toFloat(), green.toFloat(), blue, alpha).endVertex()

        // top
        builder.vertex(m4f, startX, endY, startZ).color(red.toFloat(), green.toFloat(), blue, alpha).endVertex()
        builder.vertex(m4f, endX, endY, startZ).color(red.toFloat(), green.toFloat(), blue, alpha).endVertex()
        builder.vertex(m4f, endX, endY, endZ).color(red.toFloat(), green.toFloat(), blue, alpha).endVertex()
        builder.vertex(m4f, startX, endY, endZ).color(red.toFloat(), green.toFloat(), blue, alpha).endVertex()

        // bottom
        builder.vertex(m4f, startX, startY, startZ).color(red.toFloat(), green.toFloat(), blue, alpha).endVertex()
        builder.vertex(m4f, endX, startY, startZ).color(red.toFloat(), green.toFloat(), blue, alpha).endVertex()
        builder.vertex(m4f, endX, startY, endZ).color(red.toFloat(), green.toFloat(), blue, alpha).endVertex()
        builder.vertex(m4f, startX, startY, endZ).color(red.toFloat(), green.toFloat(), blue, alpha).endVertex()

        poseStack.popPose()
    }
}
