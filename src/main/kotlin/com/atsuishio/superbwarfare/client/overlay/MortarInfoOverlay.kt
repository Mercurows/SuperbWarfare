package com.atsuishio.superbwarfare.client.overlay

import com.atsuishio.superbwarfare.client.overlay.components.CENTER
import com.atsuishio.superbwarfare.client.overlay.components.StringComponent
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleVecUtils
import com.atsuishio.superbwarfare.tools.FormatTool.format1D
import com.atsuishio.superbwarfare.tools.RangeTool.getRange
import com.atsuishio.superbwarfare.tools.plus
import net.minecraft.network.chat.Component
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.api.distmarker.OnlyIn

@OnlyIn(Dist.CLIENT)
object MortarInfoOverlay : CommonOverlay("mortar_info") {
    val BASE_POINT = CENTER.offset(-90F, -26F)
    val PITCH = StringComponent(BASE_POINT)
    val YAW = StringComponent(BASE_POINT.offsetY(10F))
    val RANGE = StringComponent(BASE_POINT.offsetY(20F))

    init {
        registerComponents(PITCH, YAW, RANGE)
    }

    override fun shouldRender(): Boolean {
        val reach = OverlayTraceHandler.playerReachEntity
        return super.shouldRender() && reach is VehicleEntity && reach.showMortarInfoOverlay()
    }

    override fun RenderContext.preRender() {
        val mortar = OverlayTraceHandler.playerReachEntity as? VehicleEntity ?: return
        if (!mortar.showMortarInfoOverlay()) return

        val shootVec = mortar.getShootVec("Main", mc.partialTick)
        val xRot = VehicleVecUtils.getXRotFromVector(shootVec)
        val yRot = -VehicleVecUtils.getYRotFromVector(shootVec)

        PITCH.component =
            Component.translatable("tips.superbwarfare.mortar.pitch") + format1D(xRot, "°")

        YAW.component = Component.translatable("tips.superbwarfare.mortar.yaw") + format1D(yRot, "°")

        RANGE.component = Component.translatable("tips.superbwarfare.mortar.range") + format1D(
            getRange(
                xRot,
                mortar.getProjectileVelocity("Main").toDouble(),
                mortar.getProjectileGravity("Main").toDouble()
            ).toInt().coerceAtLeast(0).toDouble(), "m"
        )
    }
}
