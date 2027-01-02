package com.atsuishio.superbwarfare.client.overlay

import com.atsuishio.superbwarfare.tools.mc
import net.minecraft.client.gui.GuiGraphics
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.api.distmarker.OnlyIn
import net.minecraftforge.client.gui.overlay.ForgeGui

private const val SIGHT_SCALE = 4

@OnlyIn(Dist.CLIENT)
internal inline fun GuiGraphics.withVehicleSightScale(draw: (Int, Int) -> Unit) {
    val window = mc.window
    val scale = (SIGHT_SCALE / window.guiScale).toFloat()
    val pose = pose()
    pose.pushPose()
    try {
        pose.scale(scale, scale, 1f)
        // Match Window's rounded-up GUI dimensions at 4x, even on odd-sized framebuffers.
        draw((window.width + SIGHT_SCALE - 1) / SIGHT_SCALE, (window.height + SIGHT_SCALE - 1) / SIGHT_SCALE)
    } finally {
        pose.popPose()
    }
}

@OnlyIn(Dist.CLIENT)
abstract class VehicleSightOverlay(id: String) : CommonOverlay(id) {
    final override fun render(
        gui: ForgeGui, guiGraphics: GuiGraphics, partialTick: Float, screenWidth: Int, screenHeight: Int
    ) {
        guiGraphics.withVehicleSightScale { width, height ->
            super.render(gui, guiGraphics, partialTick, width, height)
        }
    }
}
