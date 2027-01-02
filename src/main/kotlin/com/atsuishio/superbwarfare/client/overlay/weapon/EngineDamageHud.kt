package com.atsuishio.superbwarfare.client.overlay.weapon

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics

internal fun drawEngineDamage(gui: GuiGraphics, vehicle: VehicleEntity) {
    var y = 12
    fun indicator(label: String) {
        gui.drawString(Minecraft.getInstance().font, "$label  OFF", 8, y, 0xff5555)
        y += 10
    }
    val engines = vehicle.computed().engines
    if (engines.isEmpty()) {
        if (vehicle.mainEngineDamaged && vehicle.mainEngineHealth <= 0f) indicator("MAIN")
        if (vehicle.subEngineDamaged && vehicle.subEngineHealth <= 0f) indicator("TAIL")
    } else if (!vehicle.engineStates.isEmpty) {
        engines.forEachIndexed { index, engine ->
            if (vehicle.isEngineDamaged(engine.id) && vehicle.engineHealth(engine.id) <= 0f) indicator("ENG " + (index + 1))
        }
    }
}
