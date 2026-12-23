package com.atsuishio.superbwarfare.client.screens

import com.atsuishio.superbwarfare.network.turret.TurretTargetingOpenData
import com.atsuishio.superbwarfare.network.turret.TurretTargetingResult
import com.atsuishio.superbwarfare.tools.mc
import net.minecraft.nbt.CompoundTag
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.api.distmarker.OnlyIn
import java.util.*

@OnlyIn(Dist.CLIENT)
object TurretTargetingClient {
    private var pendingSession: UUID? = null

    private var pages: MutableMap<Int, TurretTargetingOpenData> = mutableMapOf()

    private var totalPages = 0

    @JvmStatic
    fun handleOpen(data: TurretTargetingOpenData) {
        if (this.pendingSession != data.sessionId) {
            this.pendingSession = data.sessionId
            this.pages = mutableMapOf()
            this.totalPages = data.totalPages
        }
        this.pages[data.page] = data
        this.totalPages = maxOf(this.totalPages, data.totalPages)
        if (this.pages.size < this.totalPages) return
        val ordered = (0 until this.totalPages).mapNotNull { this.pages[it] }
        this.pendingSession = null
        this.pages = mutableMapOf()
        val first = ordered.firstOrNull() ?: return
        val merged = TurretTargetingOpenData(
            first.sessionId,
            first.towerUUID,
            first.towerName,
            first.limits,
            ordered.firstNotNullOfOrNull { (it.config as? CompoundTag)?.takeUnless { tag -> tag.isEmpty } } ?: CompoundTag(),
            ordered.flatMap { it.catalog }.distinctBy { it.id },
            0,
            1,
        )
        val current = mc.screen
        if (current is TurretTargetingScreen && current.sessionId == merged.sessionId) return
        mc.setScreen(TurretTargetingScreen(merged))
    }

    @JvmStatic
    fun handleResult(result: TurretTargetingResult) {
        (mc.screen as? TurretTargetingScreen)?.handleResult(result)
    }
}
