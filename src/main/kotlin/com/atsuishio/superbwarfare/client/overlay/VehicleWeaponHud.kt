package com.atsuishio.superbwarfare.client.overlay

import com.atsuishio.superbwarfare.client.overlay.VehicleInfoHud.style
import com.atsuishio.superbwarfare.client.overlay.VehicleInfoHud.text
import com.atsuishio.superbwarfare.client.overlay.VehicleInfoHud.texture
import com.atsuishio.superbwarfare.client.overlay.VehicleInfoHud.visible
import com.atsuishio.superbwarfare.data.gun.AmmoConsumer
import com.atsuishio.superbwarfare.data.gun.GunData
import com.atsuishio.superbwarfare.data.gun.GunProp
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.event.ClientEventHandler
import com.atsuishio.superbwarfare.event.ManualAircraftControls
import com.atsuishio.superbwarfare.init.ModKeyMappings
import com.sighs.apricityui.init.Document
import kotlinx.serialization.json.JsonPrimitive
import net.minecraft.Util
import net.minecraft.client.KeyMapping
import net.minecraft.client.resources.language.I18n
import net.minecraft.world.entity.player.Player
import kotlin.math.roundToInt

internal object VehicleWeaponHud {
    private const val INFO = "superbwarfare:textures/overlay/vehicle/info/"
    private const val SLOTS = 9
    private data class Selection(
        val vehicle: Int, val seat: Int, val slot: Int, val ammo: Int, val icon: String, val preview: String?
    )
    private var selection: Selection? = null
    private var outgoing: Selection? = null
    private var started = 0L

    fun reset() {
        selection = null
        outgoing = null
    }

    fun update(doc: Document, player: Player, vehicle: VehicleEntity, width: Int, height: Int, offset: Int) = with(doc) {
        val seatIndex = vehicle.getSeatIndex(player)
        val seat = vehicle.getSeat(seatIndex)
        val slot = if (seat != null) vehicle.getWeaponIndex(seatIndex) else -1
        val gun = if (slot in 0 until SLOTS) vehicle.getGunData(seatIndex, slot) else null
        if (seat == null || gun == null || !vehicle.banHand(player)) {
            visible("weapons", false)
            reset()
            return@with
        }

        val rows = getElementById("weapon-list") ?: return@with
        if (rows.childElementCount == 0) {
            rows.innerHTML = (0 until SLOTS).joinToString("") { i ->
                """<div class="weapon-row" id="row-$i">
                   <div class="preview-clip" id="preview-$i">
                       <div class="preview" id="slide-$i"><texture id="leaving-$i"></texture><texture id="next-$i"></texture></div>
                   </div>
                   <div class="weapon-slot"><div class="weapon-art"><texture id="previous-$i"></texture><texture id="gun-$i"></texture></div>
                   <span class="number" id="num-$i">${i + 1}</span></div></div>"""
            }
        }
        visible("weapons", true)
        val consumers = gun.get(GunProp.AMMO_CONSUMER)
        val multiple = consumers.size > 1
        val ammo = gun.selectedAmmoType.get()
        // 与 EditMessage 的正向循环一致。首种弹药通常继承武器基础图标。
        val preview = if (multiple) {
            val next = consumers[(ammo + 1).mod(consumers.size)]
            (next.override?.get("Icon") as? JsonPrimitive)?.content
                ?: next.icon.takeUnless { it.endsWith("/empty.png") } ?: gun.getDefault().icon.toString()
        } else null
        val current = Selection(vehicle.id, seatIndex, slot, ammo, gun.get(GunProp.ICON).toString(), preview)
        val now = Util.getMillis()
        if (current != selection) {
            outgoing = selection?.takeIf { it.vehicle == vehicle.id && it.seat == seatIndex }
            started = now
            selection = current
        }
        val t = ((now - started) / 180f).coerceIn(0f, 1f)
        val progress = t * (2f - t)
        if (t >= 1f) outgoing = null
        val previous = outgoing
        val replacing = previous?.slot == slot
        val weapons = seat.weapons()
        var count = 0
        for (i in 0 until SLOTS) {
            val data = if (i == slot) gun else weapons.getOrNull(i)?.let { vehicle.getGunData(it) }
            visible("row-$i", data != null)
            if (data == null) continue
            count++
            val selected = slot == i
            texture("gun-$i", if (selected) current.icon else data.get(GunProp.ICON).toString())
            val moving = selected && replacing
            visible("previous-$i", moving)
            if (moving && previous != null) {
                texture("previous-$i", previous.icon)
                style("previous-$i", "transform", "translate(${(progress * 72).roundToInt()}px, 0px)")
            }
            val shift = if (moving) ((progress - 1f) * 72).roundToInt() else 0
            style("gun-$i", "transform", "translate(${shift}px, 0px)")
            style("gun-$i", "opacity", if (selected) "1" else "0.55")
            style("num-$i", "background-color", if (selected) "#fff" else "#000")
            style("num-$i", "color", if (selected) "#000" else "#fff")
            visible("preview-$i", selected && multiple)
            if (selected && preview != null) {
                texture("next-$i", preview)
                // 仅选中武器时展开预览框。切弹时固定底色和分隔线，只滚动贴图。
                val slide = if (replacing) 0 else ((1f - progress) * 70).roundToInt()
                style("slide-$i", "transform", "translate(${slide}px, 0px)")
                val leaving = previous?.preview?.takeIf { replacing }
                visible("leaving-$i", leaving != null)
                val advance = if (replacing) (progress * 70).roundToInt() else 70
                if (leaving != null) {
                    texture("leaving-$i", leaving)
                    style("leaving-$i", "transform", "translate(${advance}px, 0px)")
                }
                style("next-$i", "transform", "translate(${advance - 70}px, 0px)")
            }
        }
        val decoy = vehicle.hasDecoy() && vehicle.firstPassenger == player
        val thermal = seat.hasThermalImaging
        hint("release", if (vehicle.hasSmokeDecoy()) "smoke" else "flare", ManualAircraftControls.decoyKey(), decoy)
        hint("thermal", "thermal", ModKeyMappings.ACTIVE_THERMAL_IMAGING, thermal)
        hint("ammo", "ammo", ModKeyMappings.FIRE_MODE, multiple)
        val hints = listOf(decoy, thermal, multiple).count { it }
        val scale = minOf(0.6f, width * 0.30f / 158, (height * 0.50f - offset - 6) / (count * 23 + hints * 15 + 72))
        style("weapons", "bottom", "${6 + offset}px")
        style("weapons", "transform", "scale(${scale.coerceAtLeast(0f)})")
        // 主面板原地闪换，不移动弹药数字和进度条。
        texture("main-icon", current.icon)
        val flash = if (previous == null) 1f else 0.15f + 0.85f * kotlin.math.abs(2f * progress - 1f)
        style("main-icon", "opacity", flash.toString())
        ammunition(vehicle, gun)
        systems(vehicle, decoy, thermal)
    }

    private fun Document.hint(id: String, label: String, key: KeyMapping, show: Boolean) {
        visible("$id-hint", show)
        if (show) {
            text("$id-label", I18n.get("hud.superbwarfare.vehicle.$label"))
            text("$id-key", key.translatedKeyMessage.string)
        }
    }

    private fun Document.bar(id: String, fraction: Double) =
        style(id, "width", "${(fraction.coerceIn(0.0, 1.0) * 1000).roundToInt() / 10.0}%")

    private fun amount(n: Int) = if (n == Int.MAX_VALUE) "∞" else n.coerceAtLeast(0).toString()

    private fun Document.ammunition(vehicle: VehicleEntity, gun: GunData) {
        val loaded = vehicle.getAmmo(gun)
        val energy = gun.selectedAmmoConsumer().type == AmmoConsumer.AmmoConsumeType.ENERGY
        val charge = vehicle.energy.toDouble() / vehicle.maxEnergy.coerceAtLeast(1)
        val reserve = !gun.useBackpackAmmo() && !energy && loaded != Int.MAX_VALUE
        text("loaded", if (energy) "${(charge * 100).roundToInt()}%" else amount(loaded))
        visible("reserve", reserve)
        if (reserve) {
            val backup = gun.backupAmmoCount.get().takeUnless { it == 0 } ?: gun.countBackupAmmo(vehicle)
            text("reserve", "/ ${amount(backup)}")
        }
        val heat = gun.heat.get()
        val overheated = gun.overHeat.get()
        visible("heat-track", heat > 0.0 || overheated)
        bar("heat-fill", heat / 100.0)
        style("heat-fill", "background-color", if (overheated) "#ff4040" else "#fff")

        val capacity = gun.get(GunProp.MAGAZINE)
        val fraction = when {
            gun.reloading() -> {
                val total = gun.get(if (gun.reload.empty()) GunProp.EMPTY_RELOAD_TIME else GunProp.NORMAL_RELOAD_TIME)
                1.0 - gun.reload.reloadTimer.get().toDouble() / total.coerceAtLeast(1)
            }
            energy -> charge
            capacity > 0 -> loaded.toDouble() / capacity
            loaded > 0 -> 1.0
            else -> 0.0
        }
        bar("ammo-fill", fraction)
    }

    private fun Document.systems(vehicle: VehicleEntity, decoy: Boolean, thermal: Boolean) {
        val automation = vehicle.automation
        visible("systems", decoy || thermal || automation != null)
        visible("decoy", decoy)
        if (decoy) {
            val count = vehicle.decoyCount
            val reloading = count == 0 && (vehicle.decoyItemCount > 0 || vehicle.hasCreativeAmmoBoxCached())
            texture("decoy-icon", INFO + if (vehicle.hasSmokeDecoy()) "smoke.png" else "flare.png")
            text("decoy-count", amount(count))
            style("decoy-icon", "opacity", if (count > 0) "1" else "0.45")
            visible("decoy-track", reloading)
            if (reloading) bar("decoy-fill", 1.0 - vehicle.decoyReloadCoolDown.toDouble() / vehicle.getDecoyReloadTime().coerceAtLeast(1))
        }
        fun status(available: Boolean, active: Boolean) = if (!available) "0.2" else if (active) "1" else "0.45"
        style("thermal-icon", "opacity", status(thermal, ClientEventHandler.activeThermalImaging))
        style("turret-icon", "opacity", status(automation != null, automation?.active == true))
    }
}
