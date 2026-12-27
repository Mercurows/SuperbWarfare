package com.atsuishio.superbwarfare.physics.tracked

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import net.minecraft.server.level.ServerPlayer

/**
 * M0 status surface for the former Bullet terrain/collision debug view.
 *
 * The old service subscribed every loaded tracked runtime and forwarded live
 * Bullet mesh and multibody-collider snapshots. Those runtimes were removed
 * with Spark Core 1.x; no subscription is created and no debug packet is sent.
 * The command and keybind stay registered and report the explicit unavailable
 * state instead of crashing or drawing stale data.
 *
 * MIGRATION-TODO(CORE-11): reintroduce native diagnostics on top of the new
 * world/rigid-body snapshots when those exist.
 */
object TrackedTerrainDebugService {
    private const val UNAVAILABLE: String =
        "物理调试不可用：MIGRATION-TODO(CORE-11) 尚未接入 Spark Core 2.0.0 原生根刚体"

    fun watchingAnyone(): Boolean = false

    fun watching(player: ServerPlayer): Boolean = false

    fun show(player: ServerPlayer): String = UNAVAILABLE

    fun hide(player: ServerPlayer) = Unit

    @Suppress("UNUSED_PARAMETER")
    fun status(player: ServerPlayer, ridden: VehicleEntity?): List<String> =
        listOf(UNAVAILABLE)
}
