package com.atsuishio.superbwarfare.client.renderer.special

import com.atsuishio.superbwarfare.block.ContainerBlock
import com.atsuishio.superbwarfare.block.ContainerSpace
import com.atsuishio.superbwarfare.block.entity.ContainerBlockEntity
import com.atsuishio.superbwarfare.client.renderer.ModRenderTypes
import com.atsuishio.superbwarfare.compat.CompatHolder
import com.atsuishio.superbwarfare.init.ModTags
import com.atsuishio.superbwarfare.tools.OBB
import com.atsuishio.superbwarfare.tools.localPlayer
import com.atsuishio.superbwarfare.tools.mc
import net.minecraft.client.renderer.LevelRenderer
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.HitResult
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.client.event.RenderLevelStageEvent
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.ModList
import net.minecraftforge.fml.common.Mod.EventBusSubscriber
import org.joml.Quaternionf

@EventBusSubscriber(bus = EventBusSubscriber.Bus.FORGE, value = [Dist.CLIENT])
object ContainerBlockPreview {
    private val hasPlatforms = ModList.get().isLoaded(CompatHolder.VALKYRIEN_SKIES)
    @SubscribeEvent
    fun render(event: RenderLevelStageEvent) {
        if (event.stage != RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) return

        val player = localPlayer ?: return
        // 仅在手持撬棍时检测
        val item = player.mainHandItem
        if (!item.`is`(ModTags.Items.TOOLS_CROWBAR)) return

        val level = player.level()

        // 查找玩家看向方块
        val start = player.getEyePosition(event.partialTick)
        val end = start.add(player.getViewVector(event.partialTick).scale(32.0))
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
        val box = if (hasPlatforms) VSPreview.bounds(level, blockEntity.blockPos, bounds) else null
        val canOpen = ContainerSpace.hasEnoughSpace(level, blockEntity.blockPos, space)
        val search = if (box == null) bounds else OBB.getWorldAABB(box)
        val occupied = canOpen && level.getEntitiesOfClass(LivingEntity::class.java, search) {
            it.isAlive && !it.isSpectator && it !is ArmorStand && (box == null || OBB.isColliding(box, it.boundingBox))
        }.isNotEmpty()

        val red = if (!canOpen || occupied) 1f else 0f
        val green = if (canOpen) 1f else 0f

        val camera = event.camera.position
        val buffers = mc.renderBuffers().bufferSource()
        val lines = ModRenderTypes.CONTAINER_OUTLINE
        val pose = event.poseStack
        pose.pushPose()
        try {
            val outline = if (box == null) bounds.move(-camera.x, -camera.y, -camera.z) else {
                val c = box.center
                pose.translate(c.x - camera.x, c.y - camera.y, c.z - camera.z)
                pose.mulPose(Quaternionf().set(box.rotation))
                val e = box.extents
                AABB(-e.x, -e.y, -e.z, e.x, e.y, e.z)
            }
            LevelRenderer.renderLineBox(pose, buffers.getBuffer(lines), outline.inflate(0.002), red, green, 0f, 1f)
        } finally {
            pose.popPose()
        }
        buffers.endBatch(lines)
    }
}
