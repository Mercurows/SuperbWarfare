package com.atsuishio.superbwarfare.network.turret

import net.minecraft.resources.ResourceKey
import net.minecraft.world.InteractionHand
import net.minecraft.world.level.Level
import java.util.*

class TurretTargetingSession(
    val id: UUID,
    val playerUUID: UUID,
    val towerUUID: UUID,
    /** Server-selected turret id, or the empty string for the unbound group. */
    val scopeId: String,
    val dimension: ResourceKey<Level>,
    val hand: InteractionHand,
    private var expiresAtTick: Long,
) {
    var lastRequestId: Int = Int.MIN_VALUE

    var lastRequestTick: Long? = null

    var lastResult: TurretTargetingResult? = null

    fun isExpired(now: Long): Boolean = now > this.expiresAtTick

    fun renew(now: Long) {
        this.expiresAtTick = now + LIFETIME_TICKS
    }

    fun allowsRequest(now: Long, cooldown: Long): Boolean =
        TurretTargetingRateLimit.allows(now, this.lastRequestTick, cooldown)

    fun markRequest(now: Long) {
        this.lastRequestTick = now
    }

    companion object {
        const val LIFETIME_TICKS = 6000L
    }
}
