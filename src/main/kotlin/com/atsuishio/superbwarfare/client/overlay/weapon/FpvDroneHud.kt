package com.atsuishio.superbwarfare.client.overlay.weapon

import com.atsuishio.superbwarfare.Mod.Companion.loc
import com.atsuishio.superbwarfare.client.RenderHelper
import com.atsuishio.superbwarfare.client.overlay.DecoyOverlayHelper
import com.atsuishio.superbwarfare.client.overlay.OverlayTraceHandler
import com.atsuishio.superbwarfare.client.overlay.VehicleHudOverlay.renderKillIndicatorDynamic
import com.atsuishio.superbwarfare.client.overlay.VehicleMainWeaponHudOverlay
import com.atsuishio.superbwarfare.client.overlay.VehicleMainWeaponHudOverlay.renderEnergyInfo
import com.atsuishio.superbwarfare.entity.vehicle.base.RCEntity
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleVecUtils.getXRotFromVector
import com.atsuishio.superbwarfare.event.ClientEventHandler
import com.atsuishio.superbwarfare.event.ClientMouseHandler
import com.atsuishio.superbwarfare.tools.FormatTool.format0D
import com.atsuishio.superbwarfare.tools.FormatTool.format1DZ
import com.atsuishio.superbwarfare.tools.MathTool.getGradientColor
import com.atsuishio.superbwarfare.tools.canBeSeen
import com.atsuishio.superbwarfare.tools.localPlayer
import com.atsuishio.superbwarfare.tools.worldToScreen
import com.mojang.blaze3d.platform.GlStateManager
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.math.Axis
import net.minecraft.client.CameraType
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.renderer.GameRenderer
import net.minecraft.network.chat.Component
import net.minecraft.util.Mth
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.Vec3
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.api.distmarker.OnlyIn
import net.minecraftforge.client.gui.overlay.ForgeGui
import net.minecraftforge.event.TickEvent
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod
import org.joml.Math

/**
 * FPV 无人机 HUD：复制自 [HelicopterHud]，并适配了无人机没有座舱武器（getGunData 为 null）的情况。
 */
@OnlyIn(Dist.CLIENT)
@Mod.EventBusSubscriber(Dist.CLIENT)
object FpvDroneHud {
    const val ID: String = "@FPVDrone"

    val DRONE_BASE = loc("textures/overlay/vehicle/drone/drone_base.png")
    val HUD_LINE = loc("textures/overlay/vehicle/drone/hud_line.png")
    val COMPASS = loc("textures/overlay/vehicle/drone/compass.png")
    val BLOCK = loc("textures/overlay/misc/block_white.png")
    val BATTERY_FRAME = loc("textures/overlay/vehicle/drone/battery_frame.png")
    val PLAYER_DIRECTION = loc("textures/overlay/vehicle/drone/player_direction.png")
    val RELEASE = loc("textures/overlay/vehicle/drone/release.png")

    private const val RELEASE_INDICATOR_MS = 2000L
    private const val RELEASE_FADE_MS = 350L
    private var releaseIndicatorStart = 0L

    fun onMountReleased() {
        releaseIndicatorStart = System.currentTimeMillis()
    }

    private var lerpVy = 1f


    fun render(
        vehicle: VehicleEntity,
        player: Player,
        gui: ForgeGui,
        guiGraphics: GuiGraphics,
        partialTick: Float,
        screenWidth: Int,
        screenHeight: Int
    ) {
        val mc = gui.minecraft
        val poseStack = guiGraphics.pose()
        val index = vehicle.getSeatIndex(player)
        val data = vehicle.getGunData(index)
        val color = vehicle.hudColor

        poseStack.pushPose()
        RenderSystem.disableDepthTest()
        RenderSystem.depthMask(false)
        RenderSystem.enableBlend()
        RenderSystem.setShader { GameRenderer.getPositionTexShader() }
        RenderSystem.blendFuncSeparate(
            GlStateManager.SourceFactor.SRC_ALPHA,
            GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA,
            GlStateManager.SourceFactor.ONE,
            GlStateManager.DestFactor.ZERO
        )
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f)


        val pitch = VehicleHudQuat.pitch(vehicle, partialTick)
        val roll = VehicleHudQuat.roll(vehicle, partialTick)
        val speed = vehicle.deltaMovement.length() * 72
        lerpVy = Mth.lerp((0.021f * partialTick).toDouble(), lerpVy.toDouble(), vehicle.deltaMovement.y() * 20).toFloat()

        val x = screenWidth / 2f
        val y = screenHeight / 2f

        RenderHelper.blit(poseStack, DRONE_BASE,
            screenWidth / 2f - 128,
            screenHeight / 2f - 128,
            256f,
            256f,
            0f,
            0f,
            256f,
            256f,
            color)

        // 指南针
        RenderHelper.blit(
            poseStack,
            COMPASS,
            screenWidth.toFloat() / 2 - 128,
            6f,
            256f,
            17f,
            128 + (64f / 45 * VehicleHudQuat.yaw(vehicle, partialTick)),
            0f,
            512f,
            17f,
            color
        )

        poseStack.pushPose()
        poseStack.translate(0f,  -40 + -0.5f * pitch, 0f)
        poseStack.rotateAround(
            Axis.ZP.rotationDegrees(-VehicleHudQuat.roll(vehicle, partialTick)),
            screenWidth / 2f,
            screenHeight / 2f,
            0f
        )

        RenderHelper.blit(
            poseStack,
            HUD_LINE,
            screenWidth / 2f - 68.5f,
            screenHeight / 2f - 1,
            137f,
            2f,
            0f,
            0f,
            137f,
            2f,
            color
        )
        poseStack.popPose()

        // 滚转角度
        guiGraphics.drawString(
            Minecraft.getInstance().font, Component.literal("ROLL"),
            screenWidth / 2 - 160, screenHeight / 2 - 4, color, true
        )

        guiGraphics.drawString(
            Minecraft.getInstance().font, Component.literal((if(roll.toDouble() > 0) "   " else " - ") + format0D(Mth.abs(roll).toDouble())),
            screenWidth / 2 - 136, screenHeight / 2 - 4, color, true
        )

        // 俯仰角度
        guiGraphics.drawString(
            Minecraft.getInstance().font, Component.literal("PIT"),
            screenWidth / 2 - 160, screenHeight / 2 + 10, color, true
        )

        guiGraphics.drawString(
            Minecraft.getInstance().font, Component.literal((if(pitch.toDouble() > 0) "   " else " - ") + format0D(Mth.abs(pitch).toDouble())),
            screenWidth / 2 - 136, screenHeight / 2 + 10, color, true
        )

        //坐标
        guiGraphics.drawString(
            Minecraft.getInstance().font, Component.literal("X " + format0D(vehicle.x)),
            screenWidth / 2 + 106, screenHeight / 2 - 62, color, true
        )
        guiGraphics.drawString(
            Minecraft.getInstance().font, Component.literal("Z " + format0D(vehicle.z)),
            screenWidth / 2 + 106, screenHeight / 2 - 50, color, true
        )

        //海拔
        guiGraphics.drawString(
            Minecraft.getInstance().font, Component.literal("ALT " + format0D(vehicle.y) + " M"),
            screenWidth / 2 + 106, screenHeight / 2 + 32, color, true
        )

        val mounted = vehicle.mounts.slots()
            .firstOrNull { it.controlSeat == index }
            ?.let { slot -> vehicle.mounts.getInstalled(slot.id) }
        if (mounted != null) {
            guiGraphics.drawString(
                Minecraft.getInstance().font,
                Component.literal("${mounted.stack.hoverName.string} ${mounted.stack.count}"),
                screenWidth / 2 + 106, screenHeight / 2 + 42, color, true
            )
        }

        guiGraphics.drawString(
            Minecraft.getInstance().font, Component.literal("AIR"),
            screenWidth / 2 + 40, screenHeight / 2 + 70, color, true
        )

        //时速
        guiGraphics.drawString(
            Minecraft.getInstance().font, Component.literal(format0D(speed, " KMH")),
            screenWidth / 2 - 122, screenHeight / 2 + 84, color, true
        )

        //电池电量
        val e = vehicle.energy.toFloat() / vehicle.maxEnergy.toFloat()

        val colorE = if (vehicle.energy < 0.02 * vehicle.maxEnergy)
            -65536
        else if (vehicle.energy < 0.2 * vehicle.maxEnergy)
            0xFF6B00 else color

        RenderHelper.blit(poseStack, BLOCK,
            screenWidth / 2f - 60.5f,
            screenHeight / 2f + 93f - 8.5f * e,
            5f,
            8.5f * e,
            0f,
            0f,
            5f,
            8.5f * e,
            colorE)


        RenderHelper.blit(poseStack, BATTERY_FRAME,
            screenWidth / 2f - 62,
            screenHeight / 2f + 82,
            8f,
            12.5f,
            0f,
            0f,
            8f,
            12.5f,
            colorE)

        guiGraphics.drawString(
            Minecraft.getInstance().font, Component.literal(format0D(e * 100.0, " %")),
            screenWidth / 2 - 50, screenHeight / 2 + 84, colorE, true
        )


        // 时间（世界时间，HH:mm；MC 中 0 tick 对应 06:00）
        val worldTick = vehicle.level().dayTime % 24000L
        val minutesOfDay = ((worldTick + 6000L) % 24000L) * 6L / 100L
        val hour = (minutesOfDay / 60L).toString().padStart(2, '0')
        val minute = (minutesOfDay % 60L).toString().padStart(2, '0')
        guiGraphics.drawString(
            Minecraft.getInstance().font, Component.literal("$hour : $minute"),
            screenWidth / 2 + 40, screenHeight / 2 + 84, color, true
        )

        // 操作员假人方向：箭头朝上 = 无人机偏航正对假人；右侧显示与假人的距离
        if (vehicle is RCEntity) {
            val bodyPos = vehicle.getOperatorBodyPosition()
            if (bodyPos != null) {
                val bearing = Math.atan2(-(bodyPos.x - vehicle.x), bodyPos.z - vehicle.z) * Mth.RAD_TO_DEG
                val relative = Mth.wrapDegrees(bearing - VehicleHudQuat.yaw(vehicle, partialTick).toDouble()).toFloat()

                val arrowSize = 16f
                val arrowX = screenWidth / 2f + 96f
                val arrowY = screenHeight / 2f + 88f

                poseStack.pushPose()
                poseStack.rotateAround(Axis.ZP.rotationDegrees(relative), arrowX, arrowY, 0f)
                RenderHelper.blit(
                    poseStack, PLAYER_DIRECTION,
                    arrowX - arrowSize / 2f, arrowY - arrowSize / 2f,
                    arrowSize, arrowSize, 0f, 0f, 16f, 16f, color
                )
                poseStack.popPose()

                guiGraphics.drawString(
                    Minecraft.getInstance().font,
                    Component.literal(format0D(vehicle.position().distanceTo(bodyPos), " M")),
                    screenWidth / 2 + 114, screenHeight / 2 + 84, color, true
                )
            }
        }

        renderKillIndicatorDynamic(
            guiGraphics,
            x - 8f,
            y - 8f
        )

        val releaseElapsed = System.currentTimeMillis() - releaseIndicatorStart
        if (releaseIndicatorStart > 0L && releaseElapsed < RELEASE_INDICATOR_MS) {
            val alpha = if (releaseElapsed > RELEASE_INDICATOR_MS - RELEASE_FADE_MS) {
                ((RELEASE_INDICATOR_MS - releaseElapsed).toFloat() / RELEASE_FADE_MS).coerceIn(0f, 1f)
            } else {
                1f
            }
            val argb = ((alpha * 255).toInt() shl 24) or 0xFFFFFF
            val releaseWidth = 112.5f
            val releaseHeight = 67.5f
            RenderHelper.blit(
                poseStack,
                RELEASE,
                x - releaseWidth / 2f,
                y - releaseHeight / 2f,
                releaseWidth,
                releaseHeight,
                0f,
                0f,
                releaseWidth,
                releaseHeight,
                argb
            )
        }
        poseStack.popPose()
    }
}
