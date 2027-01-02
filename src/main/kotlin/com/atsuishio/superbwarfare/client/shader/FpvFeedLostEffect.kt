package com.atsuishio.superbwarfare.client.shader

import com.mojang.blaze3d.pipeline.TextureTarget
import com.mojang.blaze3d.platform.GlStateManager
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.BufferUploader
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.Tesselator
import com.atsuishio.superbwarfare.client.overlay.weapon.FpvDroneHud
import com.atsuishio.superbwarfare.client.overlay.withVehicleSightScale
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.mojang.blaze3d.vertex.VertexFormat
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.renderer.GameRenderer
import net.minecraftforge.client.gui.overlay.ForgeGui
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.api.distmarker.OnlyIn
import net.minecraftforge.client.event.ClientPlayerNetworkEvent
import net.minecraftforge.client.event.RenderGuiEvent
import net.minecraftforge.eventbus.api.EventPriority
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod
import org.lwjgl.opengl.GL11
import org.lwjgl.opengl.GL30
import java.util.Random

/**
 * FPV 图传丢失效果：
 * 1. 载具被摧毁/引爆/撞毁时，冻结最后渲染的一帧（含 drone 滤镜）1 秒，期间叠加信号故障；
 * 2. 随后黑屏并在中央显示白色大字 NO IMAGE，持续 1 秒；
 * 3. 结束后恢复正常画面。
 *
 * 最后一帧由 [VehicleCameraShaderHandler] 在应用载具滤镜后持续捕获。
 */
@OnlyIn(Dist.CLIENT)
@Mod.EventBusSubscriber(value = [Dist.CLIENT], bus = Mod.EventBusSubscriber.Bus.FORGE)
object FpvFeedLostEffect {
    private const val FREEZE_MS = 1000L
    private const val NO_IMAGE_MS = 1000L

    private enum class Phase { IDLE, FREEZE, NO_IMAGE }

    private var phase = Phase.IDLE
    private var phaseStart = 0L
    private var hasFrame = false
    private var target: TextureTarget? = null
    private var lastVehicle: VehicleEntity? = null
    private val random = Random()

    /** 由 [VehicleCameraShaderHandler] 在载具图传滤镜处理完成后调用，保存最后一帧。 */
    fun capture(minecraft: Minecraft, vehicle: VehicleEntity) {
        if (phase != Phase.IDLE) return
        lastVehicle = vehicle
        val main = minecraft.mainRenderTarget
        if (main.width <= 0 || main.height <= 0) return

        var capture = target
        if (capture == null || capture.width != main.width || capture.height != main.height) {
            capture?.destroyBuffers()
            capture = TextureTarget(main.width, main.height, false, Minecraft.ON_OSX)
            target = capture
            hasFrame = false
        }

        val prevDraw = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING)
        val prevRead = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING)
        try {
            GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, main.frameBufferId)
            GlStateManager._glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, capture.frameBufferId)
            GlStateManager._glBlitFrameBuffer(
                0, 0, main.width, main.height,
                0, 0, capture.width, capture.height,
                GL11.GL_COLOR_BUFFER_BIT, GL11.GL_NEAREST
            )
            hasFrame = true
        } finally {
            GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, prevRead)
            GlStateManager._glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, prevDraw)
        }
    }

    /** 服务端在载具销毁时调用（经 [com.atsuishio.superbwarfare.network.message.receive.FpvFeedLostMessage]）。 */
    fun onFeedLost() {
        if (phase != Phase.IDLE) return
        phase = if (hasFrame) Phase.FREEZE else Phase.NO_IMAGE
        phaseStart = System.currentTimeMillis()
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    fun onRenderGui(event: RenderGuiEvent.Post) {
        if (phase == Phase.IDLE) return

        val gui = event.guiGraphics
        val now = System.currentTimeMillis()
        when (phase) {
            Phase.FREEZE -> {
                if (now - phaseStart >= FREEZE_MS) {
                    phase = Phase.NO_IMAGE
                    phaseStart = now
                    renderNoImage(gui)
                } else {
                    renderFreeze(gui)
                }
            }

            Phase.NO_IMAGE -> {
                if (now - phaseStart >= NO_IMAGE_MS) {
                    phase = Phase.IDLE
                } else {
                    renderNoImage(gui)
                }
            }

            Phase.IDLE -> {}
        }
    }

    @SubscribeEvent
    fun onLogout(event: ClientPlayerNetworkEvent.LoggingOut) {
        phase = Phase.IDLE
        hasFrame = false
        lastVehicle = null
        target?.destroyBuffers()
        target = null
    }

    // ---------------------------------------------------------------------

    private fun renderFreeze(gui: GuiGraphics) {
        val capture = target ?: return
        val w = gui.guiWidth()
        val h = gui.guiHeight()
        if (w <= 0 || h <= 0 || capture.width <= 0 || capture.height <= 0) return

        RenderSystem.disableDepthTest()
        RenderSystem.depthMask(false)
        RenderSystem.enableBlend()
        RenderSystem.defaultBlendFunc()
        RenderSystem.setShader { GameRenderer.getPositionTexShader() }
        RenderSystem.setShaderTexture(0, capture.colorTextureId)

        // 整帧亮度闪烁
        val flicker = 0.82f + random.nextFloat() * 0.25f
        RenderSystem.setShaderColor(flicker, flicker, flicker, 1f)

        val pose = gui.pose()
        pose.pushPose()
        drawCapture(pose, 0f, 0f, w.toFloat(), h.toFloat(), 0f, 0f, 1f, 1f)

        // 随机横向撕裂条带
        repeat(7) {
            val bandY = random.nextFloat() * h * 0.92f
            val bandHeight = h * (0.035f + random.nextFloat() * 0.12f)
            val offsetX = (random.nextFloat() - 0.5f) * w * 0.12f
            val vTop = 1f - bandY / h
            val vBottom = 1f - (bandY + bandHeight) / h
            drawCapture(pose, offsetX, bandY, w.toFloat(), bandHeight, 0f, vBottom, 1f, vTop)
        }
        pose.popPose()

        RenderSystem.setShaderColor(1f, 1f, 1f, 1f)

        // 冻结期间继续绘制 FPV 无人机 HUD，增加"图传卡住但仪表还在"的沉浸感
        renderFrozenHud(gui)

        // 随机像素噪块
        repeat(28) {
            val x = random.nextFloat() * w
            val y = random.nextFloat() * h
            val bw = 2f + random.nextFloat() * w * 0.06f
            val bh = 1f + random.nextFloat() * h * 0.02f
            val gray = 40 + random.nextInt(180)
            val alpha = 0x40 + random.nextInt(0x80)
            val color = (alpha shl 24) or (gray shl 16) or (gray shl 8) or gray
            gui.fill(x.toInt(), y.toInt(), (x + bw).toInt(), (y + bh).toInt(), color)
        }

        // 偶发整屏闪白/闪黑
        if (random.nextInt(5) == 0) gui.fill(0, 0, w, h, 0x30FFFFFF)
        if (random.nextInt(9) == 0) gui.fill(0, 0, w, h, 0x40000000)

        RenderSystem.enableDepthTest()
        RenderSystem.depthMask(true)
    }

    /** 在冻结画面上继续绘制 FPV 无人机 HUD（载具已被摧毁时也照常显示）。 */
    private fun renderFrozenHud(gui: GuiGraphics) {
        val minecraft = Minecraft.getInstance()
        val player = minecraft.player ?: return
        val vehicle = lastVehicle ?: return
        val forgeGui = minecraft.gui as? ForgeGui ?: return
        if (vehicle.computed().hudType != FpvDroneHud.ID) return

        runCatching {
            RenderSystem.setShaderColor(1f, 1f, 1f, 1f)
            RenderSystem.enableBlend()
            RenderSystem.defaultBlendFunc()
            gui.withVehicleSightScale { width, height ->
                FpvDroneHud.render(vehicle, player, forgeGui, gui, 1f, width, height)
            }
        }
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f)
        RenderSystem.enableBlend()
        RenderSystem.defaultBlendFunc()
    }

    private fun renderNoImage(gui: GuiGraphics) {
        val w = gui.guiWidth()
        val h = gui.guiHeight()
        gui.fill(0, 0, w, h, 0xFF000000.toInt())

        val font = Minecraft.getInstance().font
        val text = "NO IMAGE"
        val pose = gui.pose()
        pose.pushPose()
        pose.translate(w / 2.0, h / 2.0, 0.0)
        pose.scale(4f, 4f, 1f)
        gui.drawString(
            font,
            text,
            -font.width(text) / 2,
            -font.lineHeight / 2,
            0xFFFFFFFF.toInt(),
            false
        )
        pose.popPose()
    }

    /** 画一张目标纹理；vBottom 对应屏幕底部，vTop 对应顶部（FBO 纹理原点在左下）。 */
    private fun drawCapture(
        pose: PoseStack,
        x: Float,
        y: Float,
        width: Float,
        height: Float,
        u0: Float,
        vBottom: Float,
        u1: Float,
        vTop: Float
    ) {
        val matrix = pose.last().pose()
        val builder = Tesselator.getInstance().builder
        builder.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX)
        builder.vertex(matrix, x, y + height, 0f).uv(u0, vBottom).endVertex()
        builder.vertex(matrix, x + width, y + height, 0f).uv(u1, vBottom).endVertex()
        builder.vertex(matrix, x + width, y, 0f).uv(u1, vTop).endVertex()
        builder.vertex(matrix, x, y, 0f).uv(u0, vTop).endVertex()
        BufferUploader.drawWithShader(builder.end())
    }
}
