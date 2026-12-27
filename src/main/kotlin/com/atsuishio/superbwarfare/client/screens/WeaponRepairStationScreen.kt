package com.atsuishio.superbwarfare.client.screens

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.block.entity.WeaponRepairStationBlockEntity
import com.atsuishio.superbwarfare.inventory.menu.WeaponRepairStationMenu
import com.sighs.apricityui.init.Document
import com.sighs.apricityui.init.Element
import com.sighs.apricityui.layout.Position
import com.sighs.apricityui.render.Base
import com.sighs.apricityui.render.Drawer
import com.sighs.apricityui.screen.ApricityContainerMenu
import com.sighs.apricityui.screen.ApricityContainerScreen
import com.sighs.apricityui.spi.AuiItemRenderRequest
import com.sighs.apricityui.spi.AuiServices
import net.minecraft.Util
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.network.chat.Component
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.inventory.InventoryMenu
import net.minecraft.world.item.ItemStack
import kotlin.math.roundToInt

/** AUI owns real container slots and their input; only synchronized server data drives the station. */
open class WeaponRepairStationScreen(menu: ApricityContainerMenu, inventory: Inventory, title: Component) :
    ApricityContainerScreen<ApricityContainerMenu>(menu, inventory, title) {
    private val station get() = menu as WeaponRepairStationMenu
    private var generation = -1L
    private var boundDocument: Document? = null
    private data class FloatingItem(val stack: ItemStack, val centerX: Int, val centerY: Int, val overlay: String?)
    private val floatingItems = mutableListOf<FloatingItem>()
    private val styles = mutableMapOf<String, String>()
    private val elements = mutableMapOf<String, Element>()
    private var firstFrameReady = false
    private var resourceWaitStartedAt = 0L

    override fun init() {
        floatingItems.clear()
        super.init()
        syncStation()
    }

    override fun containerTick() {
        super.containerTick()
        syncStation()
    }

    override fun render(graphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        val doc = linkedDocument ?: return
        Document.withContext(doc).use {
            renderDocument(graphics, mouseX, mouseY, partialTick, doc)
        }
    }

    private fun renderDocument(graphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float, doc: Document) {
        if (boundDocument !== doc || !doc.isCurrentGeneration(generation)) syncStation()
        syncLayout(doc)
        if (!firstFrameReady) {
            if (!stationResourcesReady(doc)) {
                graphics.fill(0, 0, width, height, 0x78000000.toInt())
                return
            }
            commitScreenLayout(doc)
            firstFrameReady = true
        }
        floatingItems.clear()
        super.render(graphics, mouseX, mouseY, partialTick)
        renderLabelsAndIcons(graphics)
        renderFloatingItems(graphics)
        renderStationTooltip(graphics, mouseX, mouseY)
    }

    private fun stationResourcesReady(doc: Document): Boolean {
        doc.flushPendingStyleUpdates()
        val family = element(doc, "repair-layout")?.computedStyle?.fontFamily
        if (family?.contains("Minecraft", ignoreCase = true) == true) return true
        return Util.getMillis() - resourceWaitStartedAt >= 5_000L
    }

    private fun commitScreenLayout(doc: Document) {
        Document.runWithContext(doc) {
            // The base container's initial slot binding may have measured the root in MC GUI units.
            // Rebuild it in the document's CSS viewport before exposing any geometry or painting.
            doc.markDirty(Drawer.RELAYOUT or Drawer.REPAINT or Drawer.REORDER)
            doc.commitRenderState()
        }
    }

    override fun mouseClicked(mouseX: Double, mouseY: Double, button: Int) =
        !firstFrameReady || inputInDocument { super.mouseClicked(mouseX, mouseY, button) }

    override fun mouseReleased(mouseX: Double, mouseY: Double, button: Int) =
        !firstFrameReady || inputInDocument { super.mouseReleased(mouseX, mouseY, button) }

    override fun mouseDragged(mouseX: Double, mouseY: Double, button: Int, dragX: Double, dragY: Double) =
        !firstFrameReady || inputInDocument { super.mouseDragged(mouseX, mouseY, button, dragX, dragY) }

    override fun mouseScrolled(mouseX: Double, mouseY: Double, scrollX: Double, scrollY: Double) =
        !firstFrameReady || inputInDocument { super.mouseScrolled(mouseX, mouseY, scrollX, scrollY) }

    override fun keyPressed(keyCode: Int, scanCode: Int, modifiers: Int) =
        inputInDocument { super.keyPressed(keyCode, scanCode, modifiers) }

    private fun inputInDocument(action: () -> Boolean): Boolean {
        val doc = linkedDocument ?: return false
        return Document.withContext(doc).use { action() }
    }

    // AUI's default floating ItemNode is fixed at scale=1. Capture the native position,
    // including returning-stack animations, then paint with the inventory icon's actual GUI size.
    override fun captureFloatingItem(stack: ItemStack, relativeX: Int, relativeY: Int, overlayText: String?) {
        if (!stack.isEmpty) floatingItems += FloatingItem(stack.copy(), relativeX + guiLeft + 8, relativeY + guiTop + 8, overlayText)
    }

    private fun renderFloatingItems(graphics: GuiGraphics) {
        if (floatingItems.isEmpty()) return
        val iconScale = guiScale.toFloat()
        graphics.flush()
        Base.pushGuiItemZ(150f, 200f)
        try {
            for (item in floatingItems) {
                val pose = graphics.pose()
                pose.pushPose()
                try {
                    pose.translate(item.centerX.toDouble(), item.centerY.toDouble(), Base.getFlatOverlayZ().toDouble())
                    pose.scale(iconScale, iconScale, 1f)
                    pose.translate(-8.0, -8.0, 0.0)
                    AuiServices.items().render(AuiItemRenderRequest(pose, item.stack, 0, true, item.overlay, 0f, false))
                    Base.commitLocalDraws()
                    graphics.flush()
                } finally {
                    pose.popPose()
                }
            }
        } finally {
            Base.popGuiItemZ()
        }
    }

    private fun meterTooltip(mouseX: Int, mouseY: Int): Component? {
        val x = (mouseX - panelX) / guiScale
        val y = (mouseY - panelY) / guiScale
        if (y !in 20.0..<62.0) return null
        val key = "container.superbwarfare.weapon_repair_station"
        return when {
            x in 44.0..<56.0 -> Component.translatable("$key.energy")
                .append(" ${station.energy} / ${station.capacity}")
            x in 120.0..<132.0 -> {
                val item = station.getSlot(0).item
                val value = if (item.isDamageableItem) {
                    "${(item.maxDamage - item.damageValue).coerceIn(0, item.maxDamage)} / ${item.maxDamage}"
                } else "— / —"
                Component.translatable("$key.durability").append(" $value")
            }
            else -> null
        }
    }

    /** AUI's item decorators can write above vanilla's tooltip Z. Paint one tooltip after all items. */
    private fun renderStationTooltip(graphics: GuiGraphics, mouseX: Int, mouseY: Int) {
        if (!station.carried.isEmpty || floatingItems.isNotEmpty()) return
        val meter = meterTooltip(mouseX, mouseY)
        val stack = if (meter == null) {
            val index = findSlotIndexAt(mouseX.toDouble(), mouseY.toDouble())
            station.slots.getOrNull(index)?.item?.takeUnless { it.isEmpty } ?: return
        } else null
        graphics.flush()
        val pose = graphics.pose()
        pose.pushPose()
        try {
            pose.translate(0.0, 0.0, Base.getFlatOverlayZ().toDouble())
            if (meter != null) graphics.renderTooltip(font, meter, mouseX, mouseY)
            else graphics.renderTooltip(font, stack!!, mouseX, mouseY)
            graphics.flush()
        } finally {
            pose.popPose()
        }
    }

    private fun syncStation() {
        val doc = linkedDocument ?: return
        Document.runWithContext(doc) { syncStation(doc) }
    }

    private fun syncStation(doc: Document) {
        if (boundDocument !== doc || !doc.isCurrentGeneration(generation)) {
            boundDocument = doc
            generation = doc.refreshGeneration
            styles.clear(); elements.clear()
            firstFrameReady = false
            resourceWaitStartedAt = Util.getMillis()
            doc.getElementById("toggle")?.addEventListener("click") {
                minecraft?.gameMode?.handleInventoryButtonClick(station.containerId, 0)
            }
        }
        val item = station.getSlot(0).item
        val damage = if (item.isDamageableItem) item.damageValue.coerceAtLeast(0) else 0
        val max = if (item.isDamageableItem) item.maxDamage else 0
        val ratio = if (max > 0) ((max - damage).toDouble() / max).coerceIn(0.0, 1.0) else 0.0
        val energy = station.energy.toDouble() / station.capacity.coerceAtLeast(1)
        style(doc, "energy-fill", "height: ${(energy.coerceIn(0.0, 1.0) * 40).roundToInt()}px;")
        style(doc, "health-fill", "height: ${(ratio * 40).roundToInt()}px;")
        style(doc, "toggle", "background-color: ${if (station.enabled) "#14776c" else "#643536"};")
        syncLayout(doc)
    }

    private var guiScale = 1.0
    private var panelX = 0
    private var panelY = 0
    private val equipmentIcons = listOf("helmet", "chestplate", "leggings", "boots", "shield").map {
        Mod.mcloc("item/empty_armor_slot_$it")
    }

    private fun syncLayout(doc: Document) {
        val scale = minOf(1.0, width / 176.0, height / 178.0)
        panelX = ((width - 176 * scale) / 2).toInt()
        panelY = ((height - 178 * scale) / 2).toInt()
        guiScale = scale
        val origin = doc.guiToDocumentPosition(Position(panelX.toDouble(), panelY.toDouble()))
        val end = doc.guiToDocumentPosition(Position(panelX + 176 * scale, panelY.toDouble()))
        val transform = "left: ${origin.x}px; top: ${origin.y}px; transform: scale(${(end.x - origin.x) / 176});"
        if (styles["repair-layout"] == transform) return
        firstFrameReady = false
        style(doc, "repair-layout", transform)
    }

    private fun renderLabelsAndIcons(graphics: GuiGraphics) {
        val pose = graphics.pose()
        pose.pushPose()
        try {
            pose.translate(panelX.toDouble(), panelY.toDouble(), Base.getFlatOverlayZ().toDouble())
            pose.scale(guiScale.toFloat(), guiScale.toFloat(), 1f)
            graphics.drawString(font, title, 8, 7, 0xE0EBE9, false)
            if (station.enabled && station.energy >= station.energyCost &&
                WeaponRepairStationBlockEntity.canRepair(station.getSlot(0).item)
            ) {
                // Sweep the 24px recess without crossing the beveled frame.
                val y = 29 + (Util.getMillis() % 960 / 40).toInt()
                graphics.fill(76, maxOf(29, y - 3), 100, y, 0x5024EDC0)
                graphics.fill(76, y, 100, y + 1, 0xE096FFEA.toInt())
            }
            val atlas = minecraft!!.getTextureAtlas(InventoryMenu.BLOCK_ATLAS)
            equipmentIcons.forEachIndexed { index, icon ->
                if (!station.getSlot(index + 1).hasItem()) {
                    val x = if (index == 4) 98 else 8 + index * 18
                    graphics.blit(x, 71, 0, 16, 16, atlas.apply(icon))
                }
            }
            graphics.flush()
        } finally {
            pose.popPose()
        }
    }

    private fun style(doc: Document, id: String, value: String) {
        if (styles[id] == value) return
        element(doc, id)?.let { it.setAttribute("style", value); styles[id] = value }
    }

    private fun element(doc: Document, id: String): Element? =
        elements[id] ?: doc.getElementById(id)?.also { elements[id] = it }
}
