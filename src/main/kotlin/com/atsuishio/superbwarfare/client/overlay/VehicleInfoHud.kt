package com.atsuishio.superbwarfare.client.overlay

import com.atsuishio.superbwarfare.client.animation.AnimationTimer
import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineInfo.Aircraft
import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineInfo.FpvDrone
import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineType
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.event.ManualAircraftControls
import com.atsuishio.superbwarfare.init.ModKeyMappings
import com.atsuishio.superbwarfare.tools.localPlayer
import com.atsuishio.superbwarfare.tools.mc
import com.sighs.apricityui.ApricityUI
import com.sighs.apricityui.init.Document
import com.sighs.apricityui.render.Base
import net.minecraft.Util
import net.minecraft.client.resources.language.I18n
import net.minecraft.world.entity.player.Player
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.api.distmarker.OnlyIn
import kotlin.math.ceil
import kotlin.math.roundToInt

@OnlyIn(Dist.CLIENT)
object VehicleInfoHud : CommonOverlay("vehicle_info") {
    private const val PATH = "superbwarfare/vehicle_info.html"
    private var document: Document? = null
    private var generation = -1L
    private val values = mutableMapOf<String, String>()
    private val rosterTimer = AnimationTimer(180, 130).apply { endBackward(0L) }

    val isActive get() = document?.isActive == true

    internal fun close() {
        document?.remove()
        document = null
        generation = -1L
        VehicleWeaponHud.reset()
        rosterTimer.endBackward(0L)
        values.clear()
    }

    override fun shouldRender(): Boolean {
        val player = localPlayer
        val visible = super.shouldRender() && player?.isCreative == true && player.vehicle is VehicleEntity
        if (!visible && document != null) close()
        return visible
    }

    override fun RenderContext.render() {
        val vehicle = player.vehicle as? VehicleEntity ?: return
        val compatHeight = VehicleHudOverlay.getArmorPlateCompatHeight(player)
        val doc = document?.takeIf { it.isActive } ?: run {
            close()
            ApricityUI.createDocument(PATH)?.also { document = it } ?: return
        }
        if (generation != doc.refreshGeneration) {
            // 禁止 AUI 在 RenderGuiEvent.Post 再画一次，否则会盖住原版聊天。
            doc.isManuallyRendered = true
            values.clear()
            VehicleWeaponHud.reset()
            generation = doc.refreshGeneration
        }
        Document.runWithContext(doc) {
            doc.update(player, vehicle, compatHeight)
            VehicleWeaponHud.update(doc, player, vehicle, screenWidth, screenHeight, compatHeight)
        }

        // 在载具瞄具之后、原版聊天之前绘制。和 VehicleHudOverlay 一样不写深度。
        guiGraphics.flush()
        Base.pushDepthTest(false)
        try {
            Base.drawOverlayDocument(guiGraphics.pose(), doc, 100f)
        } finally {
            Base.popDepthTest()
        }
    }

    internal fun Document.texture(id: String, src: String) {
        if (values["$id:src"] == src) return
        val node = getElementById(id) ?: return
        node.setAttribute("src", src)
        values["$id:src"] = src
    }

    internal fun Document.text(id: String, value: String) {
        if (values[id] == value) return
        val node = getElementById(id) ?: return
        node.textContent = value
        values[id] = value
    }

    internal fun Document.style(id: String, property: String, value: String) {
        val key = "$id:$property"
        if (values[key] == value) return
        val node = getElementById(id) ?: return
        node.setInlineStyleProperty(property, value)
        values[key] = value
    }

    internal fun Document.visible(id: String, show: Boolean) =
        style(id, "display", if (show) "flex" else "none")

    private fun Document.update(player: Player, vehicle: VehicleEntity, compatHeight: Int) {
        style("hud", "bottom", "${6 + compatHeight}px")
        val hp = (vehicle.health / vehicle.getMaxHealth().coerceAtLeast(1f)).coerceIn(0f, 1f)
        text("hp", "${(hp * 100).roundToInt()}%")
        style("fill", "width", "${(hp * 1000).roundToInt() / 10.0}%")
        text("life", ceil(player.health).toInt().toString())
        val powered = vehicle.hasEnergyStorage() && vehicle.maxEnergy > 0
        visible("battery", powered)
        if (powered) {
            val charge = (vehicle.energy * 100.0 / vehicle.maxEnergy).coerceIn(0.0, 100.0)
            text("charge", "${charge.roundToInt()}%")
        }

        val seats = vehicle.getOrderedPassengers()
        text("count", seats.count { it != null }.toString())
        text("speed", (vehicle.absoluteSpeed * 72).roundToInt().toString())
        val driver = player == vehicle.firstPassenger
        val gear = (vehicle.engineInfo as? Aircraft)?.hasGear == true
        val mode = when (vehicle.computed().engineType) {
            EngineType.HELICOPTER -> "hover"
            EngineType.FPV_DRONE -> if (vehicle.engineInfo is FpvDrone) "fine" else null
            else -> null
        }
        visible("gear", gear)
        visible("hover", mode == "hover")
        visible("fine", mode == "fine")
        if (gear) style("gear", "opacity", (1.0 - 0.65 * vehicle.synchedGearRot).toString())
        if (mode != null) style(mode, "opacity", if (vehicle.hoverMode) "1" else "0.35")

        val modifier = ManualAircraftControls.seatModifier(player)
        visible("switch", seats.size > 1)
        text("modifier", I18n.get("hud.superbwarfare.vehicle.keys", modifier.translatedKeyMessage.string))
        text("switch-label", I18n.get("hud.superbwarfare.vehicle.seat"))
        text("exit-key", ModKeyMappings.DISMOUNT.translatedKeyMessage.string)
        text("exit-label", I18n.get("hud.superbwarfare.vehicle.exit"))
        visible("action", driver && (gear || mode != null))
        if (driver && (gear || mode != null)) {
            text("action-key", ModKeyMappings.MOVE_SPACE.translatedKeyMessage.string)
            text("action-label", listOfNotNull(if (gear) "gear" else null, mode)
                .joinToString(" / ") { I18n.get("hud.superbwarfare.vehicle.$it") })
        }

        val now = Util.getMillis()
        val expanded = modifier.isDown && mc.screen == null && seats.size > 1
        if (expanded) rosterTimer.forward(now) else rosterTimer.backward(now)
        val t = rosterTimer.getProgress(now)
        val progress = t * t * (3f - 2f * t)
        if (expanded || t > 0f) {
            val roster = getElementById("roster") ?: return
            if (roster.childElementCount != seats.size) {
                roster.innerHTML = seats.indices.joinToString("") { index ->
                    val role = if (index == 0) "driver" else "passenger"
                    """<div class="seat"><span>[${index + 1}]</span><texture class="icon" src="superbwarfare:textures/overlay/vehicle/info/$role.png"></texture><span class="name"></span></div>"""
                }
            }
            roster.children.forEachIndexed { index, row ->
                val occupant = seats[index]
                row.classList.toggle("current", occupant == player)
                row.classList.toggle("empty", occupant == null)
                val name = occupant?.let(VehicleHudOverlay::passengerName) ?: "—"
                row.querySelector(".name")?.let { if (it.textContent != name) it.textContent = name }
            }
        }
        // 底边固定，裁剪区向上展开，同时将按键提示顶起。
        style("roster", "height", "${(progress * seats.size * 15).roundToInt()}px")
        style("roster", "opacity", progress.toString())
    }
}
