package com.atsuishio.superbwarfare.client.overlay

import com.atsuishio.superbwarfare.Mod.Companion.loc
import com.atsuishio.superbwarfare.client.RenderHelper
import com.atsuishio.superbwarfare.client.animation.AnimationTimer
import com.atsuishio.superbwarfare.client.applyFontConfig
import com.atsuishio.superbwarfare.config.server.MiscConfig
import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineType
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.event.ManualAircraftControls
import com.atsuishio.superbwarfare.init.ModItems
import com.atsuishio.superbwarfare.init.ModKeyMappings
import com.atsuishio.superbwarfare.tools.localPlayer
import com.atsuishio.superbwarfare.tools.mc
import com.sighs.apricityui.ApricityUI
import com.sighs.apricityui.init.Document
import com.sighs.apricityui.render.Base
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonPrimitive
import net.minecraft.Util
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.resources.language.I18n
import net.minecraft.world.entity.player.Player
import net.neoforged.api.distmarker.Dist
import net.neoforged.api.distmarker.OnlyIn
import top.theillusivec4.curios.api.CuriosApi
import kotlin.math.ceil
import kotlin.math.roundToInt

@OnlyIn(Dist.CLIENT)
object VehicleHudOverlay : CommonOverlay("vehicle_hud") {
    private const val PATH = "superbwarfare/vehicle_info.html"
    private var document: Document? = null
    private var generation = -1L
    private val values = mutableMapOf<String, String>()
    private val rosterTimer = AnimationTimer(180, 130).apply { endBackward(0L) }

    private val HIT_MARKER = loc("textures/overlay/crosshair/hit_marker.png")
    private val HIT_MARKER_VEHICLE = loc("textures/overlay/crosshair/hit_marker_vehicle.png")
    private val HEADSHOT_MARKER = loc("textures/overlay/crosshair/headshot_marker.png")
    private val KILL_MARKER_1 = loc("textures/overlay/crosshair/kill_marker_1.png")
    private val KILL_MARKER_2 = loc("textures/overlay/crosshair/kill_marker_2.png")
    private val KILL_MARKER_3 = loc("textures/overlay/crosshair/kill_marker_3.png")
    private val KILL_MARKER_4 = loc("textures/overlay/crosshair/kill_marker_4.png")

    private var visible = false
    private var needsWarmUp = false
    val isActive get() = visible && document?.isActive == true

    private fun hide() {
        visible = false
        VehicleWeaponHud.reset()
        rosterTimer.endBackward(0L)
    }

    internal fun close() {
        document?.remove()
        document = null
        generation = -1L
        needsWarmUp = false
        hide()
        values.clear()
    }

    override fun shouldRender(): Boolean {
        val visible = super.shouldRender() && localPlayer?.vehicle is VehicleEntity
        if (!visible && this.visible) hide()
        return visible
    }

    private fun ensureDocument(): Document? {
        val doc = document?.takeIf { it.isActive } ?: run {
            close()
            ApricityUI.createDocument(PATH)?.also { document = it } ?: return null
        }
        if (generation != doc.refreshGeneration) {
            // 禁止 AUI 在 RenderGuiEvent.Post 再画一次，否则会盖住原版聊天。
            doc.isManuallyRendered = true
            values.clear()
            VehicleWeaponHud.reset()
            Document.runWithContext(doc) {
                doc.applyFontConfig()
                VehicleWeaponHud.prepareRows(doc)
            }
            generation = doc.refreshGeneration
        }
        return doc
    }

    internal fun preload() {
        needsWarmUp = ensureDocument() != null
    }

    // 仅在加载地形时预绘一次。若没有加载画面，正常 HUD 绘制会直接接管。
    internal fun warmUp(graphics: GuiGraphics) {
        if (!needsWarmUp) return
        needsWarmUp = false
        val doc = document?.takeIf { it.isActive } ?: return
        val pose = graphics.pose()
        pose.pushPose()
        try {
            pose.translate(0f, graphics.guiHeight() * 2f, 0f)
            draw(graphics, doc)
        } finally {
            pose.popPose()
        }
    }

    override fun RenderContext.render() {
        val vehicle = player.vehicle as? VehicleEntity ?: return
        val doc = ensureDocument() ?: return
        needsWarmUp = false
        visible = true
        Document.runWithContext(doc) {
            doc.applyFontConfig()
            doc.update(player, vehicle)
            VehicleWeaponHud.update(doc, player, vehicle, screenWidth)
        }

        draw(guiGraphics, doc)
    }

    private fun draw(guiGraphics: GuiGraphics, doc: Document) {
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

    private fun Document.updatePartHealth(vehicle: VehicleEntity) {
        val rows = mutableListOf<Pair<String, Int>>()
        fun part(key: String, hp: Float, max: Float, number: Int? = null) {
            if (max <= 0f || !max.isFinite() || !hp.isFinite() || hp >= max) return
            val label = I18n.get("hud.superbwarfare.vehicle.part.$key")
            // Reserve 0% for destruction and hide the row only at true full health.
            val percent = if (hp <= 0f) 0 else (hp / max * 100).roundToInt().coerceIn(1, 99)
            rows.add((if (number == null) label else "$label $number") to percent)
        }

        val data = vehicle.computed()
        val tracked = data.physics.tracked != null
        part(if (tracked) "left_track" else "left_wheels", vehicle.leftWheelHealth, vehicle.getLeftWheelMaxHealth())
        part(if (tracked) "right_track" else "right_wheels", vehicle.rightWheelHealth, vehicle.getRightWheelMaxHealth())
        part("engine", vehicle.mainEngineHealth, vehicle.getMainEngineMaxHealth())
        part(if (data.engineType == EngineType.HELICOPTER) "tail_rotor" else "sub_engine",
            vehicle.subEngineHealth, vehicle.getSubEngineMaxHealth())
        if (!vehicle.engineStates.isEmpty) data.engines.forEachIndexed { index, engine ->
            part("engine", vehicle.engineHealth(engine.id), engine.maxHealth, if (data.engines.size > 1) index + 1 else null)
        }
        val turrets = vehicle.turrets
        turrets.forEachIndexed { index, turret ->
            part("turret", turret.health, turret.maxHealth, if (turrets.size > 1) index + 1 else null)
        }

        visible("parts", rows.isNotEmpty())
        if (rows.isEmpty()) return
        val panel = getElementById("parts") ?: return
        if (panel.childElementCount != rows.size) {
            values.keys.removeAll { it.startsWith("part-") }
            panel.innerHTML = rows.indices.joinToString("") { i ->
                """<div class="part-row"><span class="part-label" id="part-label-$i"></span><div class="part-track"><div class="part-fill" id="part-fill-$i"></div></div><span class="part-hp" id="part-hp-$i"></span></div>"""
            }
        }
        rows.forEachIndexed { i, (label, percent) ->
            text("part-label-$i", label)
            text("part-hp-$i", "$percent%")
            style("part-fill-$i", "width", "$percent%")
        }
    }

    private fun Document.update(player: Player, vehicle: VehicleEntity) {
        updatePartHealth(vehicle)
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
        val computed = vehicle.computed()
        val gearControl = computed.engineType == EngineType.AIRCRAFT &&
            (computed.engineInfo["HasGear"]?.jsonPrimitive?.booleanOrNull ?: true)
        val wheeled = (computed.engineType == EngineType.AIRCRAFT ||
            computed.engineType == EngineType.HELICOPTER ||
            computed.engineType == EngineType.TOM6) && computed.wheels.isNotEmpty()
        val gear = gearControl || wheeled
        val mode = when (computed.engineType) {
            EngineType.HELICOPTER -> "hover"
            EngineType.FPV_DRONE -> "fine"
            else -> null
        }
        visible("gear", gear)
        visible("hover", mode == "hover")
        visible("fine", mode == "fine")
        if (gear) style("gear", "opacity", if (gearControl) (1.0 - 0.65 * vehicle.synchedGearRot).toString() else "1")
        if (mode != null) style(mode, "opacity", if (vehicle.hoverMode) "1" else "0.35")

        val modifier = ManualAircraftControls.seatModifier(player)
        visible("switch", seats.size > 1)
        text("modifier", I18n.get("hud.superbwarfare.vehicle.keys", modifier.translatedKeyMessage.string))
        text("switch-label", I18n.get("hud.superbwarfare.vehicle.seat"))
        text("exit-key", ModKeyMappings.DISMOUNT.translatedKeyMessage.string)
        text("exit-label", I18n.get("hud.superbwarfare.vehicle.exit"))
        visible("action", driver && (gearControl || mode != null))
        if (driver && (gearControl || mode != null)) {
            text("action-key", ModKeyMappings.MOVE_SPACE.translatedKeyMessage.string)
            text("action-label", listOfNotNull(if (gearControl) "gear" else null, mode)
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
                    """<div class="seat"><span>[${index + 1}]</span><texture class="icon" src="superbwarfare:textures/overlay/vehicle/info/$role.png" /><span class="name"></span></div>"""
                }
            }
            roster.children.forEachIndexed { index, row ->
                val occupant = seats[index]
                row.classList.toggle("current", occupant == player)
                row.classList.toggle("empty", occupant == null)
                val name = occupant?.let(::passengerName) ?: "—"
                row.querySelector(".name")?.let { if (it.textContent != name) it.textContent = name }
            }
        }
        // 底边固定，裁剪区向上展开，同时将按键提示顶起。
        style("roster", "height", "${(progress * seats.size * 15).roundToInt()}px")
        style("roster", "opacity", progress.toString())
    }

    @JvmStatic
    fun renderKillIndicator(guiGraphics: GuiGraphics, w: Float, h: Float) {
        if (MiscConfig.HIDE_COMBAT_HUD.get()) return

        val posX = w / 2f - 8f
        val posY = h / 2f - 8f
        val rate = (40 - CrossHairOverlay.killIndicator * 5) / 5.5f

        if (CrossHairOverlay.hitIndicator > 0) {
            RenderHelper.blit(guiGraphics.pose(), HIT_MARKER, posX, posY, 16f, 16f)
        }

        if (CrossHairOverlay.vehicleIndicator > 0) {
            RenderHelper.blit(guiGraphics.pose(), HIT_MARKER_VEHICLE, posX, posY, 16f, 16f)
        }

        if (CrossHairOverlay.headIndicator > 0) {
            RenderHelper.blit(guiGraphics.pose(), HEADSHOT_MARKER, posX, posY, 16f, 16f)
        }

        if (CrossHairOverlay.killIndicator > 0) {
            val posX1 = w / 2f - 8f - 2 + rate
            val posY1 = h / 2f - 8f - 2 + rate
            val posX2 = w / 2f - 8f + 2 - rate
            val posY2 = h / 2f - 8f + 2 - rate

            RenderHelper.blit(guiGraphics.pose(), KILL_MARKER_1, posX1, posY1, 16f, 16f)
            RenderHelper.blit(guiGraphics.pose(), KILL_MARKER_2, posX2, posY1, 16f, 16f)
            RenderHelper.blit(guiGraphics.pose(), KILL_MARKER_3, posX1, posY2, 16f, 16f)
            RenderHelper.blit(guiGraphics.pose(), KILL_MARKER_4, posX2, posY2, 16f, 16f)
        }
    }

    @JvmStatic
    fun renderKillIndicatorDynamic(guiGraphics: GuiGraphics, posX: Float, posY: Float) {
        if (MiscConfig.HIDE_COMBAT_HUD.get()) return

        val rate = (40 - CrossHairOverlay.killIndicator * 5) / 5.5f

        if (CrossHairOverlay.hitIndicator > 0) {
            RenderHelper.blit(guiGraphics.pose(), HIT_MARKER, posX, posY, 16f, 16f)
        }

        if (CrossHairOverlay.vehicleIndicator > 0) {
            RenderHelper.blit(guiGraphics.pose(), HIT_MARKER_VEHICLE, posX, posY, 16f, 16f)
        }

        if (CrossHairOverlay.headIndicator > 0) {
            RenderHelper.blit(guiGraphics.pose(), HEADSHOT_MARKER, posX, posY, 16f, 16f)
        }

        if (CrossHairOverlay.killIndicator > 0) {
            val posX1 = posX - 2 + rate
            val posY1 = posY - 2 + rate
            val posX2 = posX + 2 - rate
            val posY2 = posY + 2 - rate

            RenderHelper.blit(guiGraphics.pose(), KILL_MARKER_1, posX1, posY1, 16f, 16f)
            RenderHelper.blit(guiGraphics.pose(), KILL_MARKER_2, posX2, posY1, 16f, 16f)
            RenderHelper.blit(guiGraphics.pose(), KILL_MARKER_3, posX1, posY2, 16f, 16f)
            RenderHelper.blit(guiGraphics.pose(), KILL_MARKER_4, posX2, posY2, 16f, 16f)
        }
    }

    private fun passengerName(passenger: net.minecraft.world.entity.Entity): String {
        if (passenger is Player) {
            val tag = CuriosApi.getCuriosInventory(passenger).orElse(null)
                ?.findFirstCurio(ModItems.DOG_TAG.get())?.orElse(null)?.stack()
            if (tag != null && tag.has(net.minecraft.core.component.DataComponents.CUSTOM_NAME)) return tag.hoverName.string
        }
        return passenger.name.string
    }
}
